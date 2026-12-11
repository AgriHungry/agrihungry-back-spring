package com.agrihungry.subscription.service;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.domain.MembershipTier;
import com.agrihungry.subscription.domain.RefundPolicy;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.dto.SubscriptionResponses.BillingAuth;
import com.agrihungry.subscription.dto.SubscriptionResponses.Card;
import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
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
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 구독 시작·조회·해지·해지 취소·환불.
 *
 * <p><b>결제사 호출은 DB 트랜잭션 밖에서 한다.</b> 의도를 먼저 커밋하고(구독 PENDING·결제 REQUESTED, 또는 구독 REFUNDING) → 호출 → 결과를 적는다. 중간에 멈춰도 남은 행으로
 * 나중에 맞출 수 있다(BE-2). 승인·취소를 다시 보내지 않는다.
 *
 * <p>상태를 바꾸는 트랜잭션은 회원 행을 먼저 잠근다. 같은 회원의 동시 요청은 여기서 직렬화되고 살아 있는 구독은 하나뿐이라 두 번 청구되지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionService {

    static final String REFUND_REASON = "구독 환불 요청";
    private static final String NO_SUBSCRIPTION = "NONE";

    private final SubscriptionProperties properties;
    private final AiProperties ai;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final BillingKeyCipher cipher;
    private final PaymentGateway gateway;
    private final BillingKeyDeletion deletion;
    private final TransactionTemplate tx;
    private final Clock clock;

    public Plan plan() {
        Map<String, Integer> free = new TreeMap<>();
        ai.profiles().forEach((name, profile) -> free.put(name, profile.dailyLimit()));
        Map<String, Integer> plus = new LinkedHashMap<>();
        free.forEach(
                (name, limit) -> plus.put(name, properties.plan().dailyLimits().getOrDefault(name, limit)));
        SubscriptionProperties.Plan plan = properties.plan();
        // 실험 구현은 테스트 결제만 한다(실제 키는 기동에서 거부).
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

    private record Intent(long subscriptionId, String customerKey, LocalDateTime createdAt) {}

    private record Pending(long billingMethodId, Charge charge) {}

    public MySubscription start(long memberId, String authKey, String termsVersion) {
        if (!properties.plan().termsVersion().equals(termsVersion)) {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_TERMS_VERSION_MISMATCH);
        }
        Intent intent = tx.execute(status -> reserve(memberId, termsVersion));

        IssuedBillingKey issued = switch (gateway.issueBillingKey(authKey, intent.customerKey())) {
            case GatewayResult.Success<IssuedBillingKey> success -> success.value();
            case GatewayResult.Declined<IssuedBillingKey> declined -> {
                log.warn("billing key issue declined. memberId={} code={}", memberId, declined.code());
                throw abandon(memberId, intent, ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
            }
            case GatewayResult.Unknown<IssuedBillingKey> unknown -> {
                // 청구 전이다. 발급됐더라도 빌링키를 모르므로 이 시도는 버린다.
                throw abandon(memberId, intent, ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
            }
        };

        Optional<Pending> pending = tx.execute(status -> prepareCharge(memberId, intent, issued));
        if (pending.isEmpty()) {
            // 그 사이 탈퇴했다. 청구하지 않는다.
            deletion.deleteNow(memberId);
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        charge(memberId, intent.subscriptionId(), pending.get());
        return view(memberId);
    }

    /** 동의를 기록하고 PENDING 구독으로 자리를 잡는다. */
    private Intent reserve(long memberId, String termsVersion) {
        requireActiveMember(memberId);
        if (mapper.findLive(memberId).isPresent()) {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_ALREADY_EXISTS);
        }
        LocalDateTime now = SubscriptionTimes.now(clock);
        mapper.insertConsent(memberId, termsVersion, now);
        String customerKey = billingMethod(memberId, now).customerKey();
        long id = mapper.insertPending(memberId, properties.plan().code(), now);
        return new Intent(id, customerKey, now);
    }

    private BusinessException abandon(long memberId, Intent intent, ErrorCode code) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            mapper.markFailed(intent.subscriptionId(), SubscriptionTimes.now(clock));
        });
        return new BusinessException(code);
    }

    /** 빌링키를 저장하고 결제 의도를 남긴다. 그 사이 탈퇴했으면 빌링키에 삭제 표시만 하고 빈 값이다. */
    private Optional<Pending> prepareCharge(long memberId, Intent intent, IssuedBillingKey issued) {
        boolean active =
                members.lockForUpdate(memberId).filter(MemberLock::active).isPresent();
        LocalDateTime now = SubscriptionTimes.now(clock);
        BillingMethodRow latest = billingMethod(memberId, now);
        long methodId = latest.unused() ? latest.id() : mapper.insertBillingMethod(memberId, intent.customerKey(), now);
        mapper.storeBillingKey(
                methodId,
                cipher.encrypt(memberId, issued.billingKey()),
                truncate(issued.cardIssuerCode(), 10),
                truncate(issued.cardLast4(), 4),
                now);
        boolean stillPending = mapper.lockById(intent.subscriptionId())
                .filter(row -> row.state() == SubscriptionStatus.PENDING)
                .isPresent();
        if (!active || !stillPending) {
            mapper.requestDeletion(methodId, now);
            return Optional.empty();
        }
        mapper.attachBillingMethod(intent.subscriptionId(), methodId, now);
        // 주문 번호는 구독·회차로 정한다. 생성 시각을 붙여 DB를 새로 만든 환경에서도 결제사의 이전 주문과 겹치지 않게 한다.
        String orderNo =
                "sub-" + intent.subscriptionId() + "-1-" + intent.createdAt().toEpochSecond(ZoneOffset.UTC);
        int amount = properties.plan().amount();
        mapper.insertPayment(intent.subscriptionId(), 1, orderNo, amount, now);
        return Optional.of(new Pending(
                methodId,
                new Charge(
                        issued.billingKey(),
                        intent.customerKey(),
                        orderNo,
                        properties.plan().name(),
                        amount,
                        orderNo)));
    }

    private void charge(long memberId, long subscriptionId, Pending pending) {
        String orderNo = pending.charge().orderId();
        switch (gateway.approve(pending.charge())) {
            case GatewayResult.Success<ApprovedPayment> success ->
                tx.executeWithoutResult(status -> approved(memberId, subscriptionId, orderNo, success.value()));
            case GatewayResult.Declined<ApprovedPayment> declined -> {
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    LocalDateTime now = SubscriptionTimes.now(clock);
                    mapper.markFailed(subscriptionId, now);
                    mapper.fail(orderNo, declined.code(), now);
                    mapper.requestDeletion(pending.billingMethodId(), now);
                });
                deletion.deleteNow(memberId);
                throw new BusinessException(ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
            }
            case GatewayResult.Unknown<ApprovedPayment> unknown ->
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    mapper.unknown(orderNo, SubscriptionTimes.now(clock));
                });
        }
    }

    private void approved(long memberId, long subscriptionId, String orderNo, ApprovedPayment payment) {
        members.lockForUpdate(memberId);
        LocalDateTime now = SubscriptionTimes.now(clock);
        LocalDateTime approvedAt = payment.approvedAt() == null ? now : SubscriptionTimes.at(payment.approvedAt());
        boolean stillPending = mapper.lockById(subscriptionId)
                .filter(row -> row.state() == SubscriptionStatus.PENDING)
                .isPresent();
        mapper.succeed(orderNo, payment.paymentKey(), approvedAt, now);
        if (stillPending) {
            mapper.activate(subscriptionId, approvedAt, BillingPeriod.endOf(approvedAt), now);
        } else {
            // 결제 중에 탈퇴했다. 자동 환불은 하지 않으므로 사람이 확인해야 한다.
            log.error(
                    "payment approved for an ended subscription. subscriptionId={} orderNo={}",
                    subscriptionId,
                    orderNo);
        }
    }

    // ---------------------------------------------------------------- 해지·해지 취소

    /** 낸 기간 끝까지 쓰는 해지 예약. 이미 예약이면 그대로 성공이다. */
    public MySubscription cancel(long memberId) {
        return tx.execute(status -> {
            SubscriptionRow live = lockActive(memberId);
            if (!live.cancelScheduled()) {
                mapper.scheduleCancel(live.id(), SubscriptionTimes.now(clock));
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

    // ---------------------------------------------------------------- 환불

    private record RefundIntent(long subscriptionId, Long billingMethodId, PaymentRow payment, LocalDateTime at) {}

    public MySubscription refund(long memberId) {
        RefundIntent intent = tx.execute(status -> reserveRefund(memberId));
        // 거절 뒤 다시 요청하면 새 멱등키여야 결제사가 이전 거절을 되풀이하지 않는다. 요청 시각은 결제 행에 남아 있다.
        String idempotencyKey = "cancel-" + intent.payment().orderNo() + "-"
                + intent.at().toEpochSecond(ZoneOffset.UTC) + "-" + intent.at().getNano();
        switch (gateway.cancel(intent.payment().paymentKey(), REFUND_REASON, idempotencyKey)) {
            case GatewayResult.Success<Void> success -> {
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    LocalDateTime now = SubscriptionTimes.now(clock);
                    mapper.lockById(intent.subscriptionId())
                            .filter(row -> row.state() == SubscriptionStatus.REFUNDING)
                            .ifPresent(row -> mapper.end(row.id(), EndReason.REFUNDED.name(), now));
                    mapper.refunded(intent.payment().id(), now);
                    if (intent.billingMethodId() != null) {
                        mapper.requestDeletion(intent.billingMethodId(), now);
                    }
                });
                deletion.deleteNow(memberId);
            }
            case GatewayResult.Declined<Void> declined -> {
                log.warn("refund declined. memberId={} code={}", memberId, declined.code());
                tx.executeWithoutResult(status -> {
                    members.lockForUpdate(memberId);
                    LocalDateTime now = SubscriptionTimes.now(clock);
                    mapper.restoreAfterRefund(intent.subscriptionId(), now);
                    mapper.declineRefund(intent.payment().id(), declined.code(), now);
                });
                throw new BusinessException(ErrorCode.SUBSCRIPTION_REFUND_DECLINED);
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
        return new RefundIntent(live.id(), live.billingMethodId(), payment, now);
    }

    // ---------------------------------------------------------------- 공통

    /** 회원 행과 살아 있는 구독 행을 잠근다. 구독이 없으면 404, ACTIVE가 아니면 409. */
    private SubscriptionRow lockActive(long memberId) {
        requireActiveMember(memberId);
        SubscriptionRow live = mapper.findLive(memberId)
                .flatMap(row -> mapper.lockById(row.id()))
                .orElseThrow(() -> new BusinessException(ErrorCode.SUBSCRIPTION_NOT_FOUND));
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
