package com.agrihungry.subscription.service;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.quota.AiDailyLimits;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.domain.MembershipTier;
import com.agrihungry.subscription.domain.PaymentStatus;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회원의 등급(FREE·PLUS)과 용도별 하루 한도를 정하는 <b>유일한 지점</b>. 구독이 꺼져 있으면(기본) DB를 읽지 않고 모두 FREE이며 한도는 {@code app.ai}의 값이다.
 *
 * <p>PLUS는 상태가 혜택 대상이고 현재 시각이 혜택 종료 시각 전일 때만이다. 조회 오류는 삼키지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubscriptionBenefits implements AiDailyLimits {

    /** 진행 중 표시를 질문의 전체 시간 예산보다 더 길게 두는 여유(실행 중인 도구는 끊지 않는다). */
    static final Duration HOLD_MARGIN = Duration.ofMinutes(2);

    private final SubscriptionProperties properties;
    private final AiProperties ai;
    private final SubscriptionMapper mapper;
    private final TransactionTemplate tx;
    private final Clock clock;

    public MembershipTier tierOf(long memberId) {
        if (!properties.enabled()) {
            return MembershipTier.FREE;
        }
        LocalDateTime now = SubscriptionTimes.now(clock);
        return mapper.findLive(memberId).filter(row -> entitled(row, now)).isPresent()
                ? MembershipTier.PLUS
                : MembershipTier.FREE;
    }

    @Override
    public int dailyLimit(String profile, long memberId) {
        int free = ai.profile(profile).dailyLimit();
        if (!properties.enabled()) {
            return free;
        }
        Integer plus = properties.plan().dailyLimits().get(profile);
        return plus != null && tierOf(memberId) == MembershipTier.PLUS ? plus : free;
    }

    /**
     * 환불과 같은 구독 행 잠금 안에서 혜택을 다시 확인하고 현재 기간 결제에 진행 중 표시를 남긴다. 환불이 먼저 커밋했으면 빈 값이다.
     */
    @Override
    public Optional<PaidUsage> beginPaidUsage(long memberId) {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        return tx.execute(status -> {
            Optional<SubscriptionRow> live = mapper.findLive(memberId).flatMap(row -> mapper.lockById(row.id()));
            LocalDateTime now = SubscriptionTimes.now(clock);
            return live.filter(row -> entitled(row, now))
                    .flatMap(row -> mapper.lockLatestSucceeded(row.id()))
                    .map(payment -> {
                        long paymentId = payment.id();
                        mapper.holdPaidUsage(
                                paymentId, now.plus(ai.maxConversationTime()).plus(HOLD_MARGIN), now);
                        return (PaidUsage) () -> confirmPaidUsage(paymentId);
                    });
        });
    }

    /** 진행 중 표시가 끝난 뒤에 마친 호출은 그 사이 환불됐을 수 있다. 되돌리지 않고 남긴다. */
    private void confirmPaidUsage(long paymentId) {
        tx.executeWithoutResult(status -> {
            mapper.markPaidUsed(paymentId, SubscriptionTimes.now(clock));
            mapper.findPayment(paymentId)
                    .filter(payment -> payment.state() == PaymentStatus.REFUNDED || payment.refundRequestedAt() != null)
                    .ifPresent(payment -> log.error(
                            "paid usage finished after refund was requested. paymentId={} status={}",
                            paymentId,
                            payment.status()));
        });
    }

    private static boolean entitled(SubscriptionRow row, LocalDateTime now) {
        return row.state().entitled(row.benefitUntil(), now);
    }
}
