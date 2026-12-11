package com.agrihungry.subscription.service;

import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.gateway.PaymentGateway.PaymentSnapshot;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.BillingMethodRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.PaymentRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구독의 주기 처리 한 번: 해지 예약 만료, 멈춘 PENDING 정리, 결과를 모르는 결제·환불 맞추기, 갱신·재시도 결제, 빌링키 삭제.
 *
 * <p>행마다 <b>가져가기(짧은 트랜잭션: {@code FOR UPDATE SKIP LOCKED}로 잠그고 임대를 적는다) → 트랜잭션 밖의 결제사 호출 → 결과 기록(짧은 트랜잭션)</b>이다. 임대는 풀지 않고
 * 만료되게 둔다(같은 실행이 같은 행을 다시 집지 않고, 못 맞춘 행은 임대 길이 간격으로 다시 본다). 한 행의 실패는 다른 행을 막지 않는다.
 *
 * <p>승인은 다시 보내지 않는다. 결제 결과를 모르는 구독은 맞추기가 끝나기 전에는 새로 청구하지 않는다. 트랜잭션 밖에서만 부른다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionCycle {

    static final String AUTO_REFUND_REASON = "구독 종료 뒤 승인된 결제 환불";

    private final SubscriptionProperties properties;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final BillingKeyCipher cipher;
    private final PaymentGateway gateway;
    private final SubscriptionLedger ledger;
    private final TransactionTemplate tx;
    private final Clock clock;

    private record Prepared(Charge charge, int cycle) {}

    public void runOnce() {
        step("expire", mapper::lockDueExpiry, this::leaseSubscription, this::expire);
        step(
                "stale-pending",
                now -> mapper.lockStalePending(reconcileBefore(now), now),
                this::leaseSubscription,
                this::failStalePending);
        step(
                "reconcile-payment",
                now -> mapper.lockStalePayment(reconcileBefore(now), now),
                this::leasePayment,
                this::reconcilePayment);
        step(
                "reconcile-refund",
                now -> mapper.lockStaleRefund(reconcileBefore(now), now),
                this::leasePayment,
                this::reconcileRefund);
        step("charge", mapper::lockDueCharge, this::leaseSubscription, this::charge);
        step(
                "delete-billing-key",
                now -> mapper.lockDueDeletion(properties.scheduler().maxDeleteAttempts(), now),
                (row, until) -> mapper.leaseBillingMethod(row.id(), until),
                this::deleteBillingKey);
    }

    private <T> void step(
            String name,
            Function<LocalDateTime, Optional<T>> lock,
            BiConsumer<T, LocalDateTime> lease,
            Consumer<T> process) {
        for (int i = 0; i < properties.scheduler().batchSize(); i++) {
            Optional<T> claimed;
            try {
                claimed = inTx(() -> {
                    LocalDateTime now = SubscriptionTimes.now(clock);
                    Optional<T> row = lock.apply(now);
                    row.ifPresent(found ->
                            lease.accept(found, now.plus(properties.scheduler().lease())));
                    return row;
                });
            } catch (RuntimeException e) {
                log.error(
                        "subscription cycle claim failed. step={} cause={}",
                        name,
                        e.getClass().getSimpleName());
                return;
            }
            if (claimed.isEmpty()) {
                return;
            }
            try {
                process.accept(claimed.get());
            } catch (RuntimeException e) {
                // 원인 메시지에는 결제사 값이 섞일 수 있어 종류만 남긴다. 임대가 끝나면 다시 본다.
                log.error(
                        "subscription cycle row failed. step={} id={} cause={}",
                        name,
                        idOf(claimed.get()),
                        e.getClass().getSimpleName());
            }
        }
    }

    // ---------------------------------------------------------------- 만료·멈춘 PENDING

    private void expire(SubscriptionRow claimed) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(claimed.memberId());
            LocalDateTime now = SubscriptionTimes.now(clock);
            mapper.lockById(claimed.id()).ifPresent(row -> ledger.expireIfCancelDue(row, now));
        });
    }

    /** 빌링키 발급 전후에 멈춘 시작 요청. 청구한 적이 없다. */
    private void failStalePending(SubscriptionRow claimed) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(claimed.memberId());
            LocalDateTime now = SubscriptionTimes.now(clock);
            boolean stuck = mapper.lockById(claimed.id())
                            .filter(row -> row.state() == SubscriptionStatus.PENDING)
                            .isPresent()
                    && mapper.countPayments(claimed.id()) == 0;
            if (stuck) {
                mapper.markFailed(claimed.id(), now);
                ledger.requestKeyDeletion(claimed.memberId(), now);
            }
        });
    }

    // ---------------------------------------------------------------- 갱신·재시도

    private void charge(SubscriptionRow claimed) {
        Optional<Prepared> prepared = inTx(() -> prepare(claimed.memberId(), claimed.id()));
        if (prepared.isEmpty()) {
            return;
        }
        Charge charge = prepared.get().charge();
        switch (gateway.approve(charge)) {
            case GatewayResult.Success<ApprovedPayment> success ->
                ledger.approved(
                        claimed.memberId(),
                        claimed.id(),
                        charge.orderId(),
                        prepared.get().cycle(),
                        success.value());
            case GatewayResult.Declined<ApprovedPayment> declined ->
                ledger.declined(
                        claimed.memberId(), claimed.id(), charge.orderId(), declined.code(), declined.providerFault());
            case GatewayResult.Unknown<ApprovedPayment> unknown ->
                tx.executeWithoutResult(status -> mapper.unknown(charge.orderId(), SubscriptionTimes.now(clock)));
        }
    }

    /** 잠금 안에서 아직 청구할 때인지 다시 확인하고 결제 의도를 적는다. 복호화가 실패하면 의도도 남지 않는다. */
    private Optional<Prepared> prepare(long memberId, long subscriptionId) {
        boolean active =
                members.lockForUpdate(memberId).filter(MemberLock::active).isPresent();
        SubscriptionRow row = mapper.lockById(subscriptionId).orElseThrow();
        LocalDateTime now = SubscriptionTimes.now(clock);
        boolean due = (row.state() == SubscriptionStatus.ACTIVE || row.state() == SubscriptionStatus.PAST_DUE)
                && !row.cancelScheduled()
                && row.nextBillingAt() != null
                && !row.nextBillingAt().isAfter(now);
        if (!active || !due || mapper.countInFlight(subscriptionId) > 0) {
            return Optional.empty();
        }
        BillingMethodRow method =
                mapper.findBillingMethod(row.billingMethodId()).orElseThrow();
        String billingKey = cipher.decrypt(memberId, method.billingKeyCipher());
        int cycle = BillingPeriod.nextCycle(row.billingAnchorAt(), row.currentPeriodEnd());
        int attempt = mapper.countAttempts(subscriptionId, cycle) + 1;
        String orderNo = orderNo(subscriptionId, cycle, attempt, now);
        int amount = properties.plan().amount();
        mapper.insertPayment(subscriptionId, cycle, attempt, orderNo, amount, now);
        return Optional.of(new Prepared(
                new Charge(
                        billingKey,
                        method.customerKey(),
                        orderNo,
                        properties.plan().name(),
                        amount,
                        orderNo),
                cycle));
    }

    /** 시도마다 다른 주문 번호. 시각을 붙여 DB를 새로 만든 환경에서도 결제사의 이전 주문과 겹치지 않게 한다. */
    static String orderNo(long subscriptionId, int cycle, int attempt, LocalDateTime now) {
        return "sub-" + subscriptionId + "-" + cycle + "-" + attempt + "-" + now.toEpochSecond(ZoneOffset.UTC);
    }

    // ---------------------------------------------------------------- 결과 맞추기

    private void reconcilePayment(PaymentRow payment) {
        SubscriptionRow row = subscriptionOf(payment);
        if (!(gateway.findByOrderId(payment.orderNo())
                instanceof GatewayResult.Success<Optional<PaymentSnapshot>> found)) {
            alertIfOverdue("payment", payment.id(), payment.requestedAt());
            return;
        }
        String state = found.value().map(PaymentSnapshot::status).orElse("NOT_FOUND_PAYMENT");
        switch (state) {
            case "DONE" -> {
                ApprovedPayment approved = approvedOf(found.value().orElseThrow());
                // 조회하는 사이에 끝났을 수 있어 다시 읽는다.
                switch (subscriptionOf(payment).state()) {
                    case EXPIRED, FAILED -> autoRefund(row.memberId(), payment, approved);
                    case REFUNDING -> alertIfOverdue("payment", payment.id(), payment.requestedAt());
                    case PENDING, ACTIVE, PAST_DUE ->
                        ledger.approved(row.memberId(), row.id(), payment.orderNo(), payment.sequenceNo(), approved);
                }
            }
            case "CANCELED" ->
                ledger.canceled(
                        row.memberId(), payment, approvedOf(found.value().orElseThrow()));
            case "ABORTED", "EXPIRED", "NOT_FOUND_PAYMENT" ->
                ledger.declined(row.memberId(), row.id(), payment.orderNo(), state, false);
            default -> alertIfOverdue("payment", payment.id(), payment.requestedAt());
        }
    }

    /** 끝난 구독(탈퇴 등)에 승인된 결제를 전액 취소한다. 취소는 한 번만 보내고, 적용되지 않았으면 사람이 확인하도록 남긴다. */
    private void autoRefund(long memberId, PaymentRow payment, ApprovedPayment approved) {
        if (payment.refundRequestedAt() != null) {
            keepCharged(memberId, payment, approved, "AUTO_REFUND_NOT_APPLIED");
            return;
        }
        if (inTx(() -> mapper.requestAutoRefund(payment.id(), SubscriptionTimes.now(clock))) == 0) {
            return;
        }
        switch (gateway.cancel(approved.paymentKey(), AUTO_REFUND_REASON, "autorefund-" + payment.orderNo())) {
            case GatewayResult.Success<Void> success -> {
                ledger.canceled(memberId, payment, approved);
                log.warn("payment of an ended subscription refunded. paymentId={}", payment.id());
            }
            case GatewayResult.Declined<Void> declined -> {
                if (declined.providerFault()) {
                    // 처리되지 않았음이 확실하다. 설정을 고치면 다음 실행이 다시 보낸다.
                    tx.executeWithoutResult(
                            status -> mapper.clearAutoRefund(payment.id(), SubscriptionTimes.now(clock)));
                } else {
                    keepCharged(memberId, payment, approved, declined.code());
                }
            }
            case GatewayResult.Unknown<Void> unknown ->
                log.warn("auto refund result unknown. paymentId={}", payment.id());
        }
    }

    private void keepCharged(long memberId, PaymentRow payment, ApprovedPayment approved, String code) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            LocalDateTime now = SubscriptionTimes.now(clock);
            LocalDateTime approvedAt =
                    approved.approvedAt() == null ? now : SubscriptionTimes.at(approved.approvedAt());
            mapper.succeed(payment.orderNo(), approved.paymentKey(), approvedAt, now);
            mapper.declineRefund(payment.id(), code, now);
        });
        log.error(
                "payment of an ended subscription was not refunded; refund manually. paymentId={} code={}",
                payment.id(),
                code);
    }

    private void reconcileRefund(PaymentRow payment) {
        SubscriptionRow row = subscriptionOf(payment);
        String state = gateway.findByOrderId(payment.orderNo())
                        instanceof GatewayResult.Success<Optional<PaymentSnapshot>> found
                ? found.value().map(PaymentSnapshot::status).orElse("")
                : "";
        switch (state) {
            case "CANCELED" -> ledger.refundCompleted(row.memberId(), row.id(), payment.id());
            case "DONE" -> refundNotApplied(row, payment);
            default -> alertIfOverdue("refund", payment.id(), payment.refundRequestedAt());
        }
    }

    /** 환불이 되지 않았다. 환불 중이던 구독은 ACTIVE로 되돌려 다시 요청할 수 있게 한다. */
    private void refundNotApplied(SubscriptionRow claimed, PaymentRow payment) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(claimed.memberId());
            LocalDateTime now = SubscriptionTimes.now(clock);
            boolean refunding = mapper.lockById(claimed.id()).orElseThrow().state() == SubscriptionStatus.REFUNDING;
            mapper.restoreAfterRefund(claimed.id(), now);
            mapper.declineRefund(payment.id(), "REFUND_NOT_APPLIED", now);
            if (refunding) {
                log.warn("refund was not applied; subscription restored. subscriptionId={}", claimed.id());
            } else {
                log.error(
                        "requested refund was not applied and subscription already ended. paymentId={}", payment.id());
            }
        });
    }

    // ---------------------------------------------------------------- 빌링키 삭제

    private void deleteBillingKey(BillingMethodRow row) {
        switch (gateway.deleteBillingKey(cipher.decrypt(row.memberId(), row.billingKeyCipher()))) {
            case GatewayResult.Success<Void> success ->
                tx.executeWithoutResult(status -> mapper.markDeleted(row.id(), SubscriptionTimes.now(clock)));
            case GatewayResult.Declined<Void> declined -> {
                // 설정 문제는 시도 횟수로 세지 않는다(고치기 전에 모든 행이 상한에 이르지 않게).
                int attempts = row.deleteAttempts();
                if (!declined.providerFault()) {
                    tx.executeWithoutResult(
                            status -> mapper.countDeleteAttempt(row.id(), SubscriptionTimes.now(clock)));
                    attempts++;
                }
                log.error(
                        "billing key deletion refused. billingMethodId={} code={} attempts={} max={}",
                        row.id(),
                        declined.code(),
                        attempts,
                        properties.scheduler().maxDeleteAttempts());
            }
            case GatewayResult.Unknown<Void> unknown ->
                log.warn("billing key not deleted yet. billingMethodId={}", row.id());
        }
    }

    // ---------------------------------------------------------------- 공통

    private void leaseSubscription(SubscriptionRow row, LocalDateTime until) {
        mapper.leaseSubscription(row.id(), until);
    }

    private void leasePayment(PaymentRow row, LocalDateTime until) {
        mapper.leasePayment(row.id(), until);
    }

    private LocalDateTime reconcileBefore(LocalDateTime now) {
        return now.minus(properties.scheduler().reconcileAfter());
    }

    private SubscriptionRow subscriptionOf(PaymentRow payment) {
        return inTx(() -> mapper.lockById(payment.subscriptionId()).orElseThrow());
    }

    private void alertIfOverdue(String kind, long paymentId, LocalDateTime since) {
        if (since != null && !since.plus(properties.scheduler().alertAfter()).isAfter(SubscriptionTimes.now(clock))) {
            log.error("subscription result still unresolved. kind={} paymentId={} since={}", kind, paymentId, since);
        }
    }

    private static ApprovedPayment approvedOf(PaymentSnapshot snapshot) {
        return new ApprovedPayment(snapshot.paymentKey(), snapshot.approvedAt());
    }

    private static long idOf(Object row) {
        return switch (row) {
            case SubscriptionRow subscription -> subscription.id();
            case PaymentRow payment -> payment.id();
            case BillingMethodRow method -> method.id();
            default -> 0;
        };
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }
}
