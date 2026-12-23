package com.agrihungry.subscription.service;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.domain.MembershipTier;
import com.agrihungry.subscription.domain.PaymentStatus;
import com.agrihungry.subscription.domain.RefundPolicy;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.dto.SubscriptionResponses.BillingAuth;
import com.agrihungry.subscription.dto.SubscriptionResponses.Card;
import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
import com.agrihungry.subscription.dto.SubscriptionResponses.Payment;
import com.agrihungry.subscription.dto.SubscriptionResponses.Payments;
import com.agrihungry.subscription.dto.SubscriptionResponses.Plan;
import com.agrihungry.subscription.dto.SubscriptionResponses.Refund;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.gateway.PaymentGateway.IssuedBillingKey;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.BillingMethodRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.PaymentRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구독 시작·조회·해지·해지 취소·환불·카드 변경·결제 내역.
 *
 * <p><b>결제사 호출은 DB 트랜잭션 밖에서 한다.</b> 의도를 먼저 커밋하고(구독 PENDING·결제 REQUESTED, 또는 구독 REFUNDING) → 호출 → 결과를 적는다. 중간에 멈춰도 남은 행으로
 * 주기 처리({@link SubscriptionCycle})가 맞춘다. 승인·취소를 다시 보내지 않는다. 빌링키 삭제는 표시만 남기고 주기 처리가 한다.
 *
 * <p>상태를 바꾸는 트랜잭션은 회원 행을 먼저 잠근다. 같은 회원의 동시 요청은 여기서 직렬화되고 살아 있는 구독은 하나뿐이라 두 번 청구되지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionService {

    static final String REFUND_REASON = "구독 환불 요청";
    static final int HISTORY_LIMIT = 24;
    private static final String NO_SUBSCRIPTION = "NONE";

    private final SubscriptionProperties properties;
    private final AiProperties ai;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final BillingKeyCipher cipher;
    private final PaymentGateway gateway;
    private final SubscriptionLedger ledger;
    private final AuthRateLimiter rateLimiter;
    private final TransactionTemplate tx;
    private final Clock clock;

    public Plan plan() {
        Map<String, Integer> free = new TreeMap<>();
        ai.profiles().forEach((name, profile) -> free.put(name, profile.dailyLimit()));
        Map<String, Integer> plus = new LinkedHashMap<>();
        free.forEach(
                (name, limit) -> plus.put(name, properties.plan().dailyLimits().getOrDefault(name, limit)));
        SubscriptionProperties.Plan plan = properties.plan();
        // 테스트 결제만 한다(실제 키는 기동에서 거부).
        return new Plan(
                plan.code(),
                plan.name(),
                plan.amount(),
                "KRW",
                "P1M",
                free,
                plus,
                "P" + plan.refundWindow().toDays() + "D",
                plan.termsVersion(),
                true);
    }

    public MySubscription view(long memberId) {
        return tx.execute(status -> read(memberId));
    }

    /** 카드 등록에 쓸 customerKey. 회원마다 하나이며 다시 불러도 같다. */
    public BillingAuth billingAuth(long memberId) {
        return tx.execute(status -> {
            requireActiveMember(memberId);
            return new BillingAuth(
                    billingMethod(memberId, SubscriptionTimes.now(clock)).customerKey());
        });
    }

    // ---------------------------------------------------------------- 시작

    private record Intent(long subscriptionId, String customerKey) {}

    public MySubscription start(long memberId, String authKey, String termsVersion) {
        rateLimiter.checkSubscriptionCard(memberId);
        if (!properties.plan().termsVersion().equals(termsVersion)) {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_TERMS_VERSION_MISMATCH);
        }
        Intent intent = tx.execute(status -> reserve(memberId, termsVersion));

        IssuedBillingKey issued = switch (gateway.issueBillingKey(authKey, intent.customerKey())) {
            case GatewayResult.Success<IssuedBillingKey> success -> success.value();
            case GatewayResult.Declined<IssuedBillingKey> declined -> {
                log.warn("billing key issue declined. memberId={} code={}", memberId, declined.code());
                throw abandon(memberId, intent, declinedError(declined.providerFault()));
            }
            case GatewayResult.Unknown<IssuedBillingKey> unknown -> {
                // 청구 전이다. 발급됐더라도 빌링키를 모르므로 이 시도는 버린다.
                throw abandon(memberId, intent, ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
            }
        };

        Optional<Charge> charge;
        AtomicReference<StoredKey> written = new AtomicReference<>();
        try {
            charge = tx.execute(status -> prepareCharge(memberId, intent, issued, written));
        } catch (RuntimeException e) {
            compensate(memberId, intent, issued, written.get());
            throw e;
        }
        if (charge.isEmpty()) {
            // 그 사이 탈퇴했다. 청구하지 않는다.
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        charge(memberId, intent.subscriptionId(), charge.get());
        return view(memberId);
    }

    /** 동의를 기록하고 PENDING 구독으로 자리를 잡는다. */
    private Intent reserve(long memberId, String termsVersion) {
        requireActiveMember(memberId);
        LocalDateTime now = SubscriptionTimes.now(clock);
        // 해지 예약한 기간이 지난 구독은 주기 처리를 기다리지 않고 여기서 끝낸다.
        mapper.findLive(memberId).flatMap(row -> mapper.lockById(row.id())).ifPresent(live -> {
            if (!ledger.expireIfCancelDue(live, now)) {
                throw new BusinessException(ErrorCode.SUBSCRIPTION_ALREADY_EXISTS);
            }
        });
        mapper.insertConsent(memberId, termsVersion, now);
        String customerKey = billingMethod(memberId, now).customerKey();
        long id = mapper.insertPending(memberId, properties.plan().code(), now);
        return new Intent(id, customerKey);
    }

    /**
     * 빌링키를 발급받고 저장 트랜잭션이 실패했다. 발급된 키를 지워 보고 시작을 끝낸다. 시작을 끝내지 못하면 주기 처리가 멈춘 PENDING을 정리한다.
     *
     * @param written 실패한 트랜잭션이 키를 쓴 결제 수단. 커밋 단계의 실패면 저장돼 있을 수 있다. 쓰기 전에 실패했으면 {@code null}
     */
    private void compensate(long memberId, Intent intent, IssuedBillingKey issued, StoredKey written) {
        deleteNewKey(memberId, intent.customerKey(), issued, written);
        try {
            tx.executeWithoutResult(status -> {
                members.lockForUpdate(memberId);
                LocalDateTime now = SubscriptionTimes.now(clock);
                mapper.markFailed(intent.subscriptionId(), now);
                ledger.requestKeyDeletion(memberId, now);
            });
        } catch (RuntimeException e) {
            log.error(
                    "subscription start not rolled back. subscriptionId={} cause={}",
                    intent.subscriptionId(),
                    e.getClass().getSimpleName());
        }
    }

    private BusinessException abandon(long memberId, Intent intent, ErrorCode code) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            mapper.markFailed(intent.subscriptionId(), SubscriptionTimes.now(clock));
        });
        return new BusinessException(code);
    }

    /** 빌링키를 저장하고 결제 의도를 남긴다. 그 사이 탈퇴했으면 빌링키에 삭제 표시만 하고 빈 값이다. */
    private Optional<Charge> prepareCharge(
            long memberId, Intent intent, IssuedBillingKey issued, AtomicReference<StoredKey> written) {
        boolean active =
                members.lockForUpdate(memberId).filter(MemberLock::active).isPresent();
        LocalDateTime now = SubscriptionTimes.now(clock);
        BillingMethodRow latest = billingMethod(memberId, now);
        long methodId = latest.unused() ? latest.id() : mapper.insertBillingMethod(memberId, intent.customerKey(), now);
        String cipherText = cipher.encrypt(memberId, issued.billingKey());
        mapper.storeBillingKey(
                methodId, cipherText, truncate(issued.cardIssuerCode(), 10), truncate(issued.cardLast4(), 4), now);
        written.set(new StoredKey(methodId, cipherText));
        boolean stillPending = mapper.lockById(intent.subscriptionId())
                .filter(row -> row.state() == SubscriptionStatus.PENDING)
                .isPresent();
        if (!active || !stillPending) {
            mapper.requestDeletion(methodId, now);
            return Optional.empty();
        }
        mapper.attachBillingMethod(intent.subscriptionId(), methodId, now);
        String orderNo = SubscriptionCycle.orderNo(intent.subscriptionId(), 1, 1, now);
        int amount = properties.plan().amount();
        mapper.insertPayment(intent.subscriptionId(), 1, 1, orderNo, amount, now);
        return Optional.of(new Charge(
                issued.billingKey(),
                intent.customerKey(),
                orderNo,
                properties.plan().name(),
                amount,
                orderNo));
    }

    private void charge(long memberId, long subscriptionId, Charge charge) {
        String orderNo = charge.orderId();
        switch (gateway.approve(charge)) {
            case GatewayResult.Success<ApprovedPayment> success ->
                ledger.approved(memberId, subscriptionId, orderNo, 1, success.value());
            case GatewayResult.Declined<ApprovedPayment> declined -> {
                ledger.declined(
                        memberId,
                        subscriptionId,
                        orderNo,
                        declined.code(),
                        declined.providerFault() ? FailureKind.MERCHANT : FailureKind.CARD);
                throw new BusinessException(declinedError(declined.providerFault()));
            }
            case GatewayResult.Unknown<ApprovedPayment> unknown ->
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    mapper.unknown(orderNo, SubscriptionTimes.now(clock));
                });
        }
    }

    // ---------------------------------------------------------------- 해지·해지 취소

    /** ACTIVE는 낸 기간 끝까지 쓰는 해지 예약(이미 예약이면 그대로), PAST_DUE는 재시도를 멈추고 바로 끝낸다. */
    public MySubscription cancel(long memberId) {
        return tx.execute(status -> {
            SubscriptionRow live = lockLive(memberId);
            LocalDateTime now = SubscriptionTimes.now(clock);
            if (live.state() == SubscriptionStatus.PAST_DUE) {
                ledger.end(live, EndReason.CANCELED, now);
            } else if (live.state() != SubscriptionStatus.ACTIVE) {
                throw new BusinessException(ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
            } else if (!live.cancelScheduled()) {
                mapper.scheduleCancel(live.id(), now);
            }
            return read(memberId);
        });
    }

    /** 기간 끝 전의 해지 예약을 되돌린다. 예약이 없으면 그대로 성공이다. */
    public MySubscription resume(long memberId) {
        return tx.execute(status -> {
            SubscriptionRow live = lockActive(memberId);
            LocalDateTime now = SubscriptionTimes.now(clock);
            if (!now.isBefore(live.currentPeriodEnd())) {
                throw new BusinessException(ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
            }
            if (live.cancelScheduled()) {
                mapper.resume(live.id(), now);
            }
            return read(memberId);
        });
    }

    // ---------------------------------------------------------------- 카드 변경·결제 내역

    /** 새 빌링키를 발급해 결제 수단을 바꾼다. 이 자리에서 결제하지 않는다. 실패하면 기존 카드가 남는다. */
    public MySubscription changeCard(long memberId, String authKey) {
        rateLimiter.checkSubscriptionCard(memberId);
        String customerKey = tx.execute(status -> {
            if (!cardChangeable(lockLive(memberId))) {
                throw new BusinessException(ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
            }
            return billingMethod(memberId, SubscriptionTimes.now(clock)).customerKey();
        });
        IssuedBillingKey issued = switch (gateway.issueBillingKey(authKey, customerKey)) {
            case GatewayResult.Success<IssuedBillingKey> success -> success.value();
            case GatewayResult.Declined<IssuedBillingKey> declined -> {
                log.warn("billing key issue declined. memberId={} code={}", memberId, declined.code());
                throw new BusinessException(declinedError(declined.providerFault()));
            }
            case GatewayResult.Unknown<IssuedBillingKey> unknown ->
                throw new BusinessException(ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        };
        if (!commitReplacement(memberId, customerKey, issued)) {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        }
        return view(memberId);
    }

    /**
     * {@link #replaceCard}를 커밋한다. 본문이 끝나기 전의 실패면 저장하지 못한 새 빌링키를 결제사에서 지운다. 본문이 끝난 뒤(커밋 단계)의 실패는 커밋됐는지 알 수 없어 다시 읽고
     * 정한다({@link #settleUnknownCommit}). 어느 쪽이든 원래 예외를 그대로 던진다.
     */
    private boolean commitReplacement(long memberId, String customerKey, IssuedBillingKey issued) {
        AtomicReference<Replacement> completed = new AtomicReference<>();
        try {
            return tx.execute(status -> {
                completed.set(replaceCard(memberId, customerKey, issued));
                return completed.get().replaced();
            });
        } catch (RuntimeException | Error e) {
            if (completed.get() == null) {
                deleteNewKey(memberId, customerKey, issued);
            } else {
                settleUnknownCommit(
                        memberId, customerKey, issued, completed.get().key());
            }
            throw e;
        }
    }

    /**
     * 커밋 결과를 모를 때 새 트랜잭션에서 다시 읽는다. 저장돼 있으면 키를 둔다. 저장되지 않았으면(롤백) 결제사에서 지운다. 확인하지 못하면 저장된 결제 수단의 키를 없앨 수 있어 남기고
     * 사람이 확인하게 한다. 던지지 않는다.
     */
    private void settleUnknownCommit(long memberId, String customerKey, IssuedBillingKey issued, StoredKey written) {
        boolean committed;
        try {
            committed = tx.execute(status -> {
                // 앞선 트랜잭션은 회원 행을 잠근 채다. 잠금을 얻은 뒤에 읽어야 그 커밋·롤백이 끝난 상태를 본다.
                members.lockForUpdate(memberId);
                return mapper.findBillingMethod(written.methodId())
                        .filter(row -> written.isIn(memberId, row))
                        .isPresent();
            });
        } catch (RuntimeException e) {
            log.error(
                    "card change commit outcome unconfirmed; new billing key kept. 수동 확인 필요(check manually). memberId={} cause={}",
                    memberId,
                    e.getClass().getSimpleName());
            return;
        }
        if (committed) {
            log.warn("card change committed despite commit error; new billing key kept. memberId={}", memberId);
        } else {
            log.warn("card change not committed; deleting new billing key. memberId={}", memberId);
            deleteNewKey(memberId, customerKey, issued);
        }
    }

    /** 저장한 결제 수단 행과 그 암호문. 암호문은 암호화할 때마다 달라 이번에 쓴 값인지 가릴 수 있다. */
    private record StoredKey(long methodId, String cipherText) {

        /** 그 뒤 주기 처리가 키를 지웠으면 암호문이 없고 삭제 시각이 있다. */
        boolean isIn(long memberId, BillingMethodRow row) {
            return row.memberId() == memberId && (row.deletedAt() != null || cipherText.equals(row.billingKeyCipher()));
        }

        @Override
        public String toString() {
            return "StoredKey[methodId=" + methodId + "]";
        }
    }

    private record Replacement(boolean replaced, StoredKey key) {}

    /** 그 사이 구독이 끝났으면 새 빌링키에 삭제 필요 표시만 하고 {@code replaced=false}. */
    private Replacement replaceCard(long memberId, String customerKey, IssuedBillingKey issued) {
        boolean active =
                members.lockForUpdate(memberId).filter(MemberLock::active).isPresent();
        Optional<SubscriptionRow> live = mapper.findLive(memberId)
                .flatMap(row -> mapper.lockById(row.id()))
                .filter(row -> active && cardChangeable(row));
        LocalDateTime now = SubscriptionTimes.now(clock);
        StoredKey key = insertNewKey(memberId, customerKey, issued, now);
        if (live.isEmpty()) {
            mapper.requestDeletion(key.methodId(), now);
            return new Replacement(false, key);
        }
        mapper.attachBillingMethod(live.get().id(), key.methodId(), now);
        mapper.requestDeletion(live.get().billingMethodId(), now);
        return new Replacement(true, key);
    }

    /** 새 빌링키를 담은 결제 수단 행을 만든다. 회원 행을 잠근 트랜잭션에서 부른다. */
    private StoredKey insertNewKey(long memberId, String customerKey, IssuedBillingKey issued, LocalDateTime now) {
        long methodId = mapper.insertBillingMethod(memberId, customerKey, now);
        String cipherText = cipher.encrypt(memberId, issued.billingKey());
        mapper.storeBillingKey(
                methodId, cipherText, truncate(issued.cardIssuerCode(), 10), truncate(issued.cardLast4(), 4), now);
        return new StoredKey(methodId, cipherText);
    }

    /** 저장되지 않은 새 빌링키를 결제사에서 지운다({@link #deleteNewKey(long, String, IssuedBillingKey, StoredKey)}). */
    private void deleteNewKey(long memberId, String customerKey, IssuedBillingKey issued) {
        deleteNewKey(memberId, customerKey, issued, null);
    }

    /**
     * 쓰지 않을 새 빌링키를 결제사에서 지운다. 지우지 못하면 삭제 필요 표시를 한 결제 수단 행을 남겨 주기 처리가 다시 지운다. 그 키가 이미 저장돼 있으면 그 행에 표시하고, 아니면 행을
     * 새로 만든다. 표시를 남기지 못하면 사람이 지워야 한다. {@link PaymentGateway}는 던지지 않고 결과로 답한다.
     *
     * @param written 이 키를 썼지만 커밋됐는지 모르는 결제 수단. 저장되지 않은 것이 확실하면 {@code null}
     */
    private void deleteNewKey(long memberId, String customerKey, IssuedBillingKey issued, StoredKey written) {
        String failure = switch (gateway.deleteBillingKey(issued.billingKey())) {
            case GatewayResult.Success<Void> success -> null;
            case GatewayResult.Declined<Void> declined -> "DECLINED:" + declined.code();
            case GatewayResult.Unknown<Void> unknown -> "UNKNOWN:" + unknown.reason();
        };
        if (failure == null) {
            return;
        }
        log.error("new billing key not deleted. memberId={} result={}", memberId, failure);
        try {
            tx.executeWithoutResult(status -> {
                members.lockForUpdate(memberId);
                LocalDateTime now = SubscriptionTimes.now(clock);
                StoredKey key = Optional.ofNullable(written)
                        .filter(candidate -> mapper.findBillingMethod(candidate.methodId())
                                .filter(row -> candidate.isIn(memberId, row))
                                .isPresent())
                        .orElseGet(() -> insertNewKey(memberId, customerKey, issued, now));
                mapper.requestDeletion(key.methodId(), now);
            });
        } catch (RuntimeException e) {
            // 예외 메시지에는 저장하려던 값이 섞일 수 있어 종류만 남긴다.
            log.error(
                    "new billing key deletion not scheduled; 수동 삭제 필요(delete manually). memberId={} cause={}",
                    memberId,
                    e.getClass().getSimpleName());
        }
    }

    /** 회원의 모든 구독의 결제를 최신순으로. */
    public Payments payments(long memberId) {
        return tx.execute(status -> new Payments(mapper.history(memberId, HISTORY_LIMIT).stream()
                .map(row -> new Payment(
                        row.sequenceNo(),
                        row.amount(),
                        switch (PaymentStatus.valueOf(row.status())) {
                            case REQUESTED, UNKNOWN -> "PROCESSING";
                            case SUCCEEDED, FAILED, REFUNDED -> row.status();
                        },
                        SubscriptionTimes.format(row.requestedAt()),
                        SubscriptionTimes.format(row.approvedAt()),
                        SubscriptionTimes.format(row.refundedAt())))
                .toList()));
    }

    // ---------------------------------------------------------------- 환불

    private record RefundIntent(long subscriptionId, PaymentRow payment, LocalDateTime at) {}

    public MySubscription refund(long memberId) {
        RefundIntent intent = tx.execute(status -> reserveRefund(memberId));
        // 거절 뒤 다시 요청하면 새 멱등키여야 결제사가 이전 거절을 되풀이하지 않는다. 요청 시각은 결제 행에 남아 있다.
        String idempotencyKey = "cancel-" + intent.payment().orderNo() + "-"
                + intent.at().toEpochSecond(ZoneOffset.UTC) + "-" + intent.at().getNano();
        switch (gateway.cancel(intent.payment().paymentKey(), REFUND_REASON, idempotencyKey)) {
            case GatewayResult.Success<Void> success ->
                ledger.refundCompleted(
                        memberId, intent.subscriptionId(), intent.payment().id());
            case GatewayResult.Declined<Void> declined -> {
                log.warn("refund declined. memberId={} code={}", memberId, declined.code());
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    LocalDateTime now = SubscriptionTimes.now(clock);
                    mapper.restoreAfterRefund(intent.subscriptionId(), now);
                    mapper.declineRefund(intent.payment().id(), declined.code(), now);
                });
                throw new BusinessException(
                        declined.providerFault()
                                ? ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE
                                : ErrorCode.SUBSCRIPTION_REFUND_DECLINED);
            }
            case GatewayResult.Unknown<Void> unknown ->
                log.warn("refund result unknown. memberId={} subscriptionId={}", memberId, intent.subscriptionId());
        }
        return view(memberId);
    }

    /** 조건을 확인하고 REFUNDING으로 바꾼다. 유료분 사용 시작과 같은 구독 행 잠금이라 둘 중 하나만 성립한다. */
    private RefundIntent reserveRefund(long memberId) {
        SubscriptionRow live = lockActive(memberId);
        PaymentRow payment = mapper.lockLatestSucceeded(live.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.SUBSCRIPTION_NOT_FOUND));
        LocalDateTime now = SubscriptionTimes.now(clock);
        RefundPolicy.Eligibility eligibility = eligibility(payment, now);
        if (!eligibility.available()) {
            throw new BusinessException(
                    eligibility.reason() == RefundPolicy.Reason.PAID_USAGE
                            ? ErrorCode.SUBSCRIPTION_REFUND_PAID_USAGE
                            : ErrorCode.SUBSCRIPTION_REFUND_PERIOD_EXPIRED);
        }
        mapper.startRefund(live.id(), now);
        mapper.requestRefund(payment.id(), now);
        return new RefundIntent(live.id(), payment, now);
    }

    // ---------------------------------------------------------------- 공통

    /** 회원 행과 살아 있는 구독 행을 잠근다. 구독이 없으면 404. */
    private SubscriptionRow lockLive(long memberId) {
        requireActiveMember(memberId);
        return mapper.findLive(memberId)
                .flatMap(row -> mapper.lockById(row.id()))
                .orElseThrow(() -> new BusinessException(ErrorCode.SUBSCRIPTION_NOT_FOUND));
    }

    private static boolean cardChangeable(SubscriptionRow row) {
        return row.state() == SubscriptionStatus.ACTIVE || row.state() == SubscriptionStatus.PAST_DUE;
    }

    private static ErrorCode declinedError(boolean providerFault) {
        return providerFault ? ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE : ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED;
    }

    /** {@link #lockLive}에 더해 ACTIVE가 아니면 409. */
    private SubscriptionRow lockActive(long memberId) {
        SubscriptionRow live = lockLive(memberId);
        if (live.state() != SubscriptionStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        }
        return live;
    }

    private void requireActiveMember(long memberId) {
        members.lockForUpdate(memberId)
                .filter(MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
    }

    /** 회원의 현재 결제 수단 행. 없으면 새 customerKey로 만든다. 회원 행을 잠근 트랜잭션에서 부른다. */
    private BillingMethodRow billingMethod(long memberId, LocalDateTime now) {
        Supplier<BillingMethodRow> created = () -> {
            String customerKey = "agm_" + UUID.randomUUID().toString().replace("-", "");
            long id = mapper.insertBillingMethod(memberId, customerKey, now);
            return mapper.findBillingMethod(id).orElseThrow();
        };
        return mapper.findLatestBillingMethod(memberId).orElseGet(created);
    }

    private MySubscription read(long memberId) {
        Optional<SubscriptionRow> found = mapper.findLatestVisible(memberId);
        if (found.isEmpty()) {
            return new MySubscription(
                    MembershipTier.FREE.name(),
                    NO_SUBSCRIPTION,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    new Refund(false, null, RefundPolicy.Reason.NO_PAYMENT.name()));
        }
        SubscriptionRow row = found.get();
        LocalDateTime now = SubscriptionTimes.now(clock);
        SubscriptionStatus state = row.state();
        Card card = state == SubscriptionStatus.EXPIRED || row.billingMethodId() == null
                ? null
                : mapper.findBillingMethod(row.billingMethodId())
                        .map(method -> new Card(method.cardIssuerCode(), method.cardLast4()))
                        .orElse(null);
        RefundPolicy.Eligibility eligibility = state == SubscriptionStatus.ACTIVE
                ? mapper.findLatestSucceeded(row.id())
                        .map(payment -> eligibility(payment, now))
                        .orElseGet(() -> RefundPolicy.Eligibility.denied(RefundPolicy.Reason.NO_PAYMENT, null))
                : RefundPolicy.Eligibility.denied(RefundPolicy.Reason.NOT_ACTIVE, null);
        return new MySubscription(
                (state.entitled(row.benefitUntil(), now) ? MembershipTier.PLUS : MembershipTier.FREE).name(),
                state.name(),
                row.cancelScheduled(),
                SubscriptionTimes.format(row.currentPeriodStart()),
                SubscriptionTimes.format(row.currentPeriodEnd()),
                SubscriptionTimes.format(row.benefitUntil()),
                SubscriptionTimes.format(row.nextBillingAt()),
                row.nextBillingAt() == null
                        ? null
                        : mapper.renewalAmount(row.id(), properties.plan().amount()),
                card,
                new Refund(
                        eligibility.available(),
                        SubscriptionTimes.format(eligibility.deadline()),
                        eligibility.reason() == null
                                ? null
                                : eligibility.reason().name()));
    }

    private RefundPolicy.Eligibility eligibility(PaymentRow payment, LocalDateTime now) {
        return RefundPolicy.evaluate(
                payment.approvedAt(),
                payment.paidUsedAt(),
                payment.paidHoldUntil(),
                now,
                properties.plan().refundWindow());
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
