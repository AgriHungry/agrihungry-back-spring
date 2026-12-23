package com.agrihungry.subscription.service;

import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentErrorCodes;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.gateway.PaymentGateway.PaymentSnapshot;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.BillingMethodRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.NoticeRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.PaymentRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구독의 주기 처리 한 번: 해지 예약 만료, 멈춘 PENDING 정리, 결과를 모르는 결제·환불 맞추기, 갱신·재시도 결제, 빌링키 삭제, 결제 실패 안내 메일.
 *
 * <p>행마다 <b>가져가기(짧은 트랜잭션: {@code FOR UPDATE SKIP LOCKED}로 잠그고 임대를 적는다) → 트랜잭션 밖의 결제사 호출 → 결과 기록(짧은 트랜잭션)</b>이다. 임대는 풀지 않고
 * 만료되게 둔다(같은 실행이 같은 행을 다시 집지 않고, 못 맞춘 행은 임대 길이 간격으로 다시 본다). 한 행의 실패는 다른 행을 막지 않는다.
 *
 * <p>한 실행은 시간 예산 안에서만 새 행을 가져가고, 결제사가 응답하지 못하면 남은 결제사 호출을 하지 않는다. 승인은 한 실행에 몇 건만 보낸다.
 *
 * <p>승인은 같은 주문으로 다시 보내지 않는다. 결제 결과를 모르는 구독은 맞추기가 끝나기 전에는 새로 청구하지 않는다. 트랜잭션 밖에서만 부른다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionCycle {

    static final String AUTO_REFUND_REASON = "구독 종료 뒤 승인된 결제 환불";

    /** 승인되지 않고 끝난 결제의 상태. */
    private static final Set<String> NOT_CHARGED_STATES = Set.of("ABORTED", "EXPIRED");

    private final SubscriptionProperties properties;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final BillingKeyCipher cipher;
    private final PaymentGateway gateway;
    private final SubscriptionLedger ledger;
    private final SubscriptionNotices notices;
    private final TransactionTemplate tx;
    private final Clock clock;

    private record Prepared(Charge charge, int cycle) {}

    /** 한 실행의 상태. 실행이 겹칠 수 있어 필드에 두지 않는다. */
    private static final class Run {
        private final Instant deadline;
        /** 결제사가 응답하지 못한다. 이 실행에서는 더 부르지 않는다. */
        private boolean providerDown;

        /** 메일 서버에 안내를 넘기지 못했다. 이 실행에서는 더 보내지 않는다. */
        private boolean mailDown;

        private int approvals;

        private Run(Instant deadline) {
            this.deadline = deadline;
        }

        private <T> GatewayResult<T> observe(GatewayResult<T> result) {
            if (result instanceof GatewayResult.Unknown<T> unknown && unknown.outage()) {
                providerDown = true;
            }
            return result;
        }
    }

    public void runOnce() {
        Run run = new Run(clock.instant().plus(properties.scheduler().runBudget()));
        step(run, "expire", () -> true, mapper::lockDueExpiry, this::leaseSubscription, this::expire);
        step(
                run,
                "stale-pending",
                () -> true,
                now -> mapper.lockStalePending(reconcileBefore(now), now),
                this::leaseSubscription,
                this::failStalePending);
        step(
                run,
                "reconcile-payment",
                () -> !run.providerDown,
                now -> mapper.lockStalePayment(reconcileBefore(now), now),
                this::leasePayment,
                payment -> reconcilePayment(run, payment));
        step(
                run,
                "reconcile-refund",
                () -> !run.providerDown,
                now -> mapper.lockStaleRefund(reconcileBefore(now), now),
                this::leasePayment,
                payment -> reconcileRefund(run, payment));
        step(
                run,
                "charge",
                () -> !run.providerDown
                        && run.approvals < properties.scheduler().maxApprovalsPerRun(),
                mapper::lockDueCharge,
                this::leaseSubscription,
                row -> charge(run, row));
        step(
                run,
                "delete-billing-key",
                () -> !run.providerDown,
                now -> mapper.lockDueDeletion(properties.scheduler().maxDeleteAttempts(), now),
                (row, until) -> mapper.leaseBillingMethod(row.id(), until),
                row -> deleteBillingKey(run, row));
        // 메일은 결제사와 무관하다. 결제 처리를 늦추지 않도록 마지막에 보낸다.
        step(
                run,
                "notice",
                () -> !run.mailDown,
                mapper::lockDueNotice,
                (row, until) -> mapper.leaseNotice(row.id(), until),
                row -> run.mailDown |= notices.deliver(row));
    }

    /** @param open 다음 행을 가져가도 되는지. 시간 예산을 넘으면 이것과 무관하게 가져가지 않는다 */
    private <T> void step(
            Run run,
            String name,
            BooleanSupplier open,
            Function<LocalDateTime, Optional<T>> lock,
            BiConsumer<T, LocalDateTime> lease,
            Consumer<T> process) {
        for (int i = 0; i < properties.scheduler().batchSize(); i++) {
            if (!clock.instant().isBefore(run.deadline) || !open.getAsBoolean()) {
                return;
            }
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

    private void charge(Run run, SubscriptionRow claimed) {
        if (appliedEarlierAttempt(run, claimed)) {
            return;
        }
        Optional<Prepared> prepared = inTx(() -> prepare(claimed.memberId(), claimed.id()));
        if (prepared.isEmpty()) {
            return;
        }
        Charge charge = prepared.get().charge();
        run.approvals++;
        switch (run.observe(gateway.approve(charge))) {
            case GatewayResult.Success<ApprovedPayment> success ->
                ledger.approved(
                        claimed.memberId(),
                        claimed.id(),
                        charge.orderId(),
                        prepared.get().cycle(),
                        success.value());
            case GatewayResult.Declined<ApprovedPayment> declined ->
                ledger.declined(
                        claimed.memberId(),
                        claimed.id(),
                        charge.orderId(),
                        declined.code(),
                        declined.providerFault() ? FailureKind.MERCHANT : FailureKind.CARD);
            case GatewayResult.Unknown<ApprovedPayment> unknown ->
                tx.executeWithoutResult(status -> mapper.unknown(charge.orderId(), SubscriptionTimes.now(clock)));
        }
    }

    /**
     * 새 승인을 보내기 전에, 이 회차에서 원인 모름으로 닫은 시도를 한 번 더 조회한다. 뒤늦게 결과가 생겼으면 그것을 반영한다.
     *
     * @return 새 승인을 보내면 안 되면 {@code true}(이전 시도를 반영했거나 확인하지 못했다)
     */
    private boolean appliedEarlierAttempt(Run run, SubscriptionRow claimed) {
        List<PaymentRow> closed = inTx(() -> mapper.attempts(claimed.id(), claimed.nextCycle())).stream()
                .filter(attempt -> FailureKind.UNCONFIRMED.name().equals(attempt.failureKind()))
                .toList();
        for (PaymentRow attempt : closed) {
            if (!(run.observe(gateway.findByOrderId(attempt.orderNo()))
                    instanceof GatewayResult.Success<Optional<PaymentSnapshot>> found)) {
                return true;
            }
            Optional<PaymentSnapshot> late =
                    found.value().filter(snapshot -> !NOT_CHARGED_STATES.contains(snapshot.status()));
            if (late.isPresent()) {
                inTx(() -> mapper.reopen(attempt.id(), SubscriptionTimes.now(clock)));
                apply(run, inTx(() -> mapper.findPayment(attempt.id()).orElseThrow()), late);
                return true;
            }
        }
        return false;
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
        int cycle = row.nextCycle();
        int attempt = mapper.attempts(subscriptionId, cycle).size() + 1;
        String orderNo = orderNo(subscriptionId, cycle, attempt, now);
        int amount = mapper.renewalAmount(subscriptionId, properties.plan().amount());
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

    private void reconcilePayment(Run run, PaymentRow payment) {
        if (!(run.observe(gateway.findByOrderId(payment.orderNo()))
                instanceof GatewayResult.Success<Optional<PaymentSnapshot>> found)) {
            alertIfOverdue("payment", payment.id(), payment.requestedAt());
            return;
        }
        apply(run, payment, found.value());
    }

    /** 결과를 모르던 결제에 조회 결과를 반영한다. */
    private void apply(Run run, PaymentRow payment, Optional<PaymentSnapshot> found) {
        // 조회하는 사이에 끝났거나 해지했을 수 있어 지금 읽는다.
        SubscriptionRow row = subscriptionOf(payment);
        String state = found.map(PaymentSnapshot::status).orElse("NOT_FOUND_PAYMENT");
        switch (state) {
            case "DONE" -> {
                ApprovedPayment approved = approvedOf(found.orElseThrow());
                if (payment.refundRequestedAt() != null) {
                    autoRefund(run, row.memberId(), payment, approved);
                    return;
                }
                switch (row.state()) {
                    case EXPIRED, FAILED -> autoRefund(run, row.memberId(), payment, approved);
                    case REFUNDING -> alertIfOverdue("payment", payment.id(), payment.requestedAt());
                    case PENDING, ACTIVE, PAST_DUE -> {
                        if (row.cancelScheduled()) {
                            autoRefund(run, row.memberId(), payment, approved);
                        } else {
                            ledger.approved(
                                    row.memberId(), row.id(), payment.orderNo(), payment.sequenceNo(), approved);
                        }
                    }
                }
            }
            case "CANCELED" -> ledger.canceled(row.memberId(), payment, approvedOf(found.orElseThrow()));
            case "ABORTED", "EXPIRED", "NOT_FOUND_PAYMENT" -> {
                String code = found.map(PaymentSnapshot::failureCode).orElse(null);
                ledger.declined(row.memberId(), row.id(), payment.orderNo(), code == null ? state : code, kindOf(code));
            }
            default -> alertIfOverdue("payment", payment.id(), payment.requestedAt());
        }
    }

    /** 승인되지 않고 끝난 결제의 사유 코드. 코드가 없거나 결과를 모른다는 코드면 원인 모름이다. */
    private static FailureKind kindOf(String code) {
        if (code == null) {
            return FailureKind.UNCONFIRMED;
        }
        return switch (PaymentErrorCodes.approval(code)) {
            case CARD, UNUSABLE_METHOD -> FailureKind.CARD;
            case NOT_MEMBER_FAULT -> FailureKind.MERCHANT;
            case INDETERMINATE -> FailureKind.UNCONFIRMED;
        };
    }

    /**
     * 끝났거나 해지한 구독에 승인된 결제를 전액 취소한다. 적용되지 않았거나 결과를 모르면 임대가 끝난 뒤의 실행이 조회하고 다시 보낸다(전액 취소는 두 번 환불되지 않는다).
     *
     * <p>횟수는 응답을 받은 뒤에 센다: 거절과 장애가 아닌 결과 불명만이다. 같은 멱등키는 이전 거절을 되풀이하므로 센 다음 시도는 새 키다. 장애(요청이 닿았는지 모른다)이거나 보내기 전후에
     * 멈췄으면 같은 키로 다시 보낸다. 상한 뒤에는 사람이 확인하도록 남긴다.
     */
    private void autoRefund(Run run, long memberId, PaymentRow payment, ApprovedPayment approved) {
        int max = properties.scheduler().maxRefundAttempts();
        if (payment.refundAttempts() >= max) {
            keepCharged(memberId, payment, approved, "AUTO_REFUND_NOT_APPLIED");
            return;
        }
        if (inTx(() -> mapper.requestAutoRefund(payment.id(), max, SubscriptionTimes.now(clock))) == 0) {
            return;
        }
        int attempt = payment.refundAttempts() + 1;
        String idempotencyKey = "autorefund-" + payment.orderNo() + "-" + attempt;
        switch (run.observe(gateway.cancel(approved.paymentKey(), AUTO_REFUND_REASON, idempotencyKey))) {
            case GatewayResult.Success<Void> success -> {
                ledger.canceled(memberId, payment, approved);
                log.warn("payment of an ended subscription refunded. paymentId={}", payment.id());
            }
            case GatewayResult.Declined<Void> declined -> {
                countRefundAttempt(payment);
                if (attempt >= max) {
                    keepCharged(memberId, payment, approved, declined.code());
                } else {
                    log.warn(
                            "auto refund refused; will retry. paymentId={} code={} attempts={}",
                            payment.id(),
                            declined.code(),
                            attempt);
                    alertIfOverdue("auto-refund", payment.id(), payment.refundRequestedAt());
                }
            }
            case GatewayResult.Unknown<Void> unknown -> {
                if (!unknown.outage()) {
                    countRefundAttempt(payment);
                }
                log.warn(
                        "auto refund result unknown. paymentId={} attempt={} outage={}",
                        payment.id(),
                        attempt,
                        unknown.outage());
                alertIfOverdue("auto-refund", payment.id(), payment.refundRequestedAt());
            }
        }
    }

    private void countRefundAttempt(PaymentRow payment) {
        tx.executeWithoutResult(status -> mapper.countRefundAttempt(payment.id(), SubscriptionTimes.now(clock)));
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
                "payment of an ended subscription was not refunded; 수동 환불 필요(refund manually). paymentId={} code={}",
                payment.id(),
                code);
    }

    private void reconcileRefund(Run run, PaymentRow payment) {
        SubscriptionRow row = subscriptionOf(payment);
        String state = run.observe(gateway.findByOrderId(payment.orderNo()))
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

    /** 결제사에 키가 없으면(성공) 암호문을 지운다. 장애는 횟수를 세지 않고 다시 한다. 그 밖의 모든 실패는 횟수를 세고 상한 뒤에는 그만둔다. */
    private void deleteBillingKey(Run run, BillingMethodRow row) {
        String cause;
        boolean outage = false;
        try {
            GatewayResult<Void> result =
                    run.observe(gateway.deleteBillingKey(cipher.decrypt(row.memberId(), row.billingKeyCipher())));
            outage = result instanceof GatewayResult.Unknown<Void> unknown && unknown.outage();
            cause = switch (result) {
                case GatewayResult.Success<Void> success -> null;
                case GatewayResult.Declined<Void> declined -> declined.code();
                case GatewayResult.Unknown<Void> unknown -> unknown.reason();
            };
        } catch (RuntimeException e) {
            cause = e.getClass().getSimpleName();
        }
        if (cause == null) {
            tx.executeWithoutResult(status -> mapper.markDeleted(row.id(), SubscriptionTimes.now(clock)));
            return;
        }
        int attempts = row.deleteAttempts();
        if (!outage) {
            tx.executeWithoutResult(status -> mapper.countDeleteAttempt(row.id(), SubscriptionTimes.now(clock)));
            attempts++;
        }
        if (attempts >= properties.scheduler().maxDeleteAttempts()) {
            log.error(
                    "billing key deletion gave up; delete manually. billingMethodId={} cause={} attempts={}",
                    row.id(),
                    cause,
                    attempts);
        } else {
            log.warn("billing key not deleted yet. billingMethodId={} cause={} attempts={}", row.id(), cause, attempts);
            alertIfOverdue("billing-key-deletion", row.id(), row.deleteRequestedAt());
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

    /** @param id {@code billing-key-deletion}이면 결제 수단 ID, 그 밖에는 결제 ID */
    private void alertIfOverdue(String kind, long id, LocalDateTime since) {
        if (since != null && !since.plus(properties.scheduler().alertAfter()).isAfter(SubscriptionTimes.now(clock))) {
            log.error("subscription result still unresolved. kind={} id={} since={}", kind, id, since);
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
            case NoticeRow notice -> notice.id();
            default -> 0;
        };
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }
}
