package com.agrihungry.subscription.service;

import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.domain.NoticeKind;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.PaymentRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제 결과를 구독·결제 행에 적는다. 요청 처리와 주기 처리가 같은 전이를 쓴다. 회원 행 → 구독 행 순서로 잠그며, 결제 행이 이미 결과를 가졌으면 아무것도 바꾸지 않는다(두 번 반영하지
 * 않는다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionLedger {

    private static final int UNCONFIRMED_STREAK = 3;

    private final SubscriptionProperties properties;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final TransactionTemplate tx;
    private final Clock clock;

    /**
     * 승인 반영. 첫 결제면 PENDING → ACTIVE, 갱신이면 다음 기간으로 넘긴다({@link #renew}). 환불 중이거나 이미 끝났거나 해지 예약한 구독이면 결제를 {@code UNKNOWN}으로
     * 남긴다: 주기 처리가 환불 결과를 기다렸다가 반영하거나, 끝났거나 해지한 구독이면 자동 환불한다.
     *
     * @param cycle 이 결제의 회차
     */
    public void approved(long memberId, long subscriptionId, String orderNo, int cycle, ApprovedPayment payment) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            SubscriptionRow row = mapper.lockById(subscriptionId).orElseThrow();
            LocalDateTime now = SubscriptionTimes.now(clock);
            LocalDateTime approvedAt = payment.approvedAt() == null ? now : SubscriptionTimes.at(payment.approvedAt());
            switch (row.state()) {
                case PENDING -> {
                    if (mapper.succeed(orderNo, payment.paymentKey(), approvedAt, now) > 0) {
                        mapper.activate(subscriptionId, approvedAt, BillingPeriod.endOf(approvedAt, 1), now);
                    }
                }
                case ACTIVE, PAST_DUE -> {
                    if (row.cancelScheduled()) {
                        // 결제가 진행 중일 때 해지했다. 연장하지 않고 주기 처리가 돌려준다.
                        mapper.unknown(orderNo, now);
                        log.warn("payment approved after cancellation; will refund. subscriptionId={}", subscriptionId);
                    } else {
                        // 새 결제를 성공으로 적기 전에 읽어야 직전 회차의 결제다.
                        Optional<PaymentRow> previous = mapper.lockLatestSucceeded(subscriptionId);
                        if (mapper.succeed(orderNo, payment.paymentKey(), approvedAt, now) > 0) {
                            LocalDateTime start = renew(row, cycle, approvedAt, now);
                            previous.ifPresent(paid -> carryPaidUsage(subscriptionId, paid, start, now));
                        }
                    }
                }
                case REFUNDING, EXPIRED, FAILED -> {
                    mapper.unknown(orderNo, now);
                    log.warn(
                            "payment approved while subscription cannot take it. subscriptionId={} status={}",
                            subscriptionId,
                            row.status());
                }
            }
        });
    }

    /**
     * 다음 기간으로 넘긴다. 새 기간은 직전 기간 끝에서 시작한다. 쓰지 못한 날은 청구하지 않는다: 아래 둘 중 하나면 승인 시각부터 한 달이고 기준일도 그때로 바뀐다.
     *
     * <ul>
     *   <li>혜택이 끊긴 시간이 {@code renewal.late-start-after}보다 길다. 기간 끝부터 혜택이 다시 이어진 시각({@code PAST_DUE}면 {@code past_due_since}, {@code
     *       ACTIVE}면 승인 시각)까지다. 첫 거절이 늦어 유예를 새로 준 구독도 여기에 든다.
     *   <li>승인이 혜택이 끝난 시각({@code benefit_until})보다 그 시간 넘게 늦다.
     * </ul>
     *
     * @return 새 기간의 시작
     */
    private LocalDateTime renew(SubscriptionRow row, int cycle, LocalDateTime approvedAt, LocalDateTime now) {
        LocalDateTime start = row.currentPeriodEnd();
        LocalDateTime end = row.periodEndOf(cycle);
        Duration allowed = properties.renewal().lateStartAfter();
        LocalDateTime resumedAt = row.state() == SubscriptionStatus.PAST_DUE ? row.pastDueSince() : approvedAt;
        if (resumedAt.isAfter(start.plus(allowed))
                || approvedAt.isAfter(row.benefitUntil().plus(allowed))) {
            mapper.rebaseAnchor(row.id(), approvedAt, cycle - 1, now);
            start = approvedAt;
            end = BillingPeriod.endOf(approvedAt, 1);
            log.warn("renewal approved late; period restarts at approval. subscriptionId={} cycle={}", row.id(), cycle);
        }
        mapper.renew(row.id(), start, end, now);
        return start;
    }

    /**
     * 직전 결제에 적힌 유료분 사용 가운데 새 기간에 속하는 것을 방금 성공한 결제로 옮긴다(유예 동안의 사용은 직전 결제에 적힌다). 새 기간의 시작 이후에 쓴 적이 있으면 그 시각을, 진행 중
     * 표시가 남아 있으면 지금을 적는다. 뒤의 경우는 드문 경합에서 환불이 막히는 쪽을 고른 것이다.
     */
    private void carryPaidUsage(long subscriptionId, PaymentRow previous, LocalDateTime start, LocalDateTime now) {
        LocalDateTime usedAt = previous.paidUsedAt();
        if (usedAt == null || usedAt.isBefore(start)) {
            if (previous.paidHoldUntil() == null || !previous.paidHoldUntil().isAfter(now)) {
                return;
            }
            usedAt = now;
        }
        long currentId =
                mapper.lockLatestSucceeded(subscriptionId).orElseThrow().id();
        mapper.markPaidUsed(currentId, usedAt);
    }

    /**
     * 청구되지 않았음이 확실한 결과. 첫 결제면 FAILED. 갱신이면 카드 거절은 PAST_DUE와 재시도 일정(재시도를 다 썼으면 EXPIRED)이고, 회원 탓이 아닌 실패는 상태를 두고 다음 시도만
     * 미룬다. PAST_DUE가 될 때와 재시도를 다 써서 끝날 때는 같은 트랜잭션에서 결제 실패 안내 행을 남긴다(메일은 주기 처리가 보낸다).
     */
    public void declined(long memberId, long subscriptionId, String orderNo, String code, FailureKind kind) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            SubscriptionRow row = mapper.lockById(subscriptionId).orElseThrow();
            LocalDateTime now = SubscriptionTimes.now(clock);
            if (mapper.fail(orderNo, code, kind, now) == 0) {
                return;
            }
            if (kind == FailureKind.MERCHANT) {
                log.error(
                        "payment not charged for a reason other than the card; check keys and contract. subscriptionId={} code={}",
                        subscriptionId,
                        code);
            }
            if (row.state() == SubscriptionStatus.PENDING) {
                mapper.markFailed(subscriptionId, now);
                requestKeyDeletion(memberId, now);
                return;
            }
            if (row.state() != SubscriptionStatus.ACTIVE && row.state() != SubscriptionStatus.PAST_DUE) {
                return;
            }
            if (kind != FailureKind.CARD) {
                postpone(row, kind, now);
                return;
            }
            SubscriptionProperties.Renewal renewal = properties.renewal();
            List<Duration> delays = renewal.retryDelays();
            if (row.cancelScheduled()) {
                end(row, EndReason.CANCELED, now);
            } else if (row.state() == SubscriptionStatus.ACTIVE) {
                mapper.markPastDue(subscriptionId, now.plus(renewal.grace()), now.plus(delays.getFirst()), now);
                mapper.insertNotice(subscriptionId, row.nextCycle(), NoticeKind.PAYMENT_FAILED, now);
            } else if (row.retryCount() + 1 < delays.size()) {
                int retried = row.retryCount() + 1;
                mapper.scheduleRetry(subscriptionId, retried, row.pastDueSince().plus(delays.get(retried)), now);
            } else {
                end(row, EndReason.PAYMENT_FAILED, now);
                mapper.insertNotice(subscriptionId, row.nextCycle(), NoticeKind.ENDED_PAYMENT_FAILED, now);
            }
        });
    }

    /**
     * 회원 탓이 아닌 실패의 다음 시도. 원인 모름이 {@value #UNCONFIRMED_STREAK}번 이어지기 전까지는 다음 실행에서 바로 다시 한다. 그 밖에는 그 회차의 처음 실패부터 하루 동안은
     * 1시간, 그 뒤는 하루 간격이다(설정값).
     */
    private void postpone(SubscriptionRow row, FailureKind kind, LocalDateTime now) {
        SubscriptionProperties.Renewal renewal = properties.renewal();
        List<PaymentRow> attempts = mapper.attempts(row.id(), row.nextCycle());
        Duration delay;
        if (kind == FailureKind.UNCONFIRMED && unconfirmedStreak(attempts) < UNCONFIRMED_STREAK) {
            delay = properties.scheduler().interval();
        } else {
            LocalDateTime first = attempts.stream()
                    .filter(attempt -> attempt.failureKind() != null)
                    .map(PaymentRow::requestedAt)
                    .findFirst()
                    .orElse(now);
            delay = now.isBefore(first.plus(renewal.providerErrorWindow()))
                    ? renewal.providerErrorDelay()
                    : renewal.providerErrorSlowDelay();
            if (kind == FailureKind.UNCONFIRMED) {
                log.error("payment keeps going unconfirmed. subscriptionId={}", row.id());
            }
        }
        mapper.postponeBilling(row.id(), now.plus(delay), now);
    }

    private static int unconfirmedStreak(List<PaymentRow> attempts) {
        int streak = 0;
        for (PaymentRow attempt : attempts.reversed()) {
            if (!FailureKind.UNCONFIRMED.name().equals(attempt.failureKind())) {
                break;
            }
            streak++;
        }
        return streak;
    }

    /**
     * 결과를 몰랐던 결제가 결제사에서 취소돼 있다. 환불 완료로 적는다. 우리가 보낸 자동 환불이면 구독은 해지 예약한 기간 끝 기준으로만 끝내고, 아니면 살아 있는 구독을 REFUNDED로
     * 끝낸다.
     */
    public void canceled(long memberId, PaymentRow payment, ApprovedPayment snapshot) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            SubscriptionRow row = mapper.lockById(payment.subscriptionId()).orElseThrow();
            LocalDateTime now = SubscriptionTimes.now(clock);
            LocalDateTime approvedAt =
                    snapshot.approvedAt() == null ? now : SubscriptionTimes.at(snapshot.approvedAt());
            boolean autoRefund = mapper.findPayment(payment.id()).orElseThrow().refundRequestedAt() != null;
            if (mapper.succeed(payment.orderNo(), snapshot.paymentKey(), approvedAt, now) == 0) {
                return;
            }
            mapper.refunded(payment.id(), now);
            if (autoRefund) {
                expireIfCancelDue(row, now);
                return;
            }
            switch (row.state()) {
                case PENDING, ACTIVE, PAST_DUE -> end(row, EndReason.REFUNDED, now);
                case REFUNDING, EXPIRED, FAILED -> {}
            }
        });
    }

    /** 환불 완료: 결제 REFUNDED, 환불 중이던 구독은 EXPIRED, 빌링키 삭제 필요 표시. */
    public void refundCompleted(long memberId, long subscriptionId, long paymentId) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            LocalDateTime now = SubscriptionTimes.now(clock);
            mapper.lockById(subscriptionId)
                    .filter(row -> row.state() == SubscriptionStatus.REFUNDING)
                    .ifPresent(row -> end(row, EndReason.REFUNDED, now));
            mapper.refunded(paymentId, now);
        });
    }

    /** 살아 있는 구독을 끝내고 빌링키에 삭제 필요 표시를 한다. 회원 행을 잠근 트랜잭션 안에서 부른다. */
    void end(SubscriptionRow row, EndReason reason, LocalDateTime now) {
        mapper.end(row.id(), reason.name(), now);
        requestKeyDeletion(row.memberId(), now);
    }

    /** 이 회원이 가진 빌링키에 삭제 필요 표시를 한다(지우는 것은 주기 처리). 회원 행을 잠근 트랜잭션 안에서 부른다. */
    void requestKeyDeletion(long memberId, LocalDateTime now) {
        mapper.billingMethodsInUse(memberId).forEach(id -> mapper.requestDeletion(id, now));
    }

    /**
     * 해지 예약한 기간이 지났으면 끝낸다. 결과를 모르는 결제가 있으면 두고 본다. 회원 행과 구독 행을 잠근 트랜잭션 안에서 부른다.
     *
     * @return 끝냈으면 {@code true}
     */
    boolean expireIfCancelDue(SubscriptionRow row, LocalDateTime now) {
        if (row.state() != SubscriptionStatus.ACTIVE
                || !row.cancelScheduled()
                || now.isBefore(row.currentPeriodEnd())
                || mapper.countInFlight(row.id()) > 0) {
            return false;
        }
        end(row, EndReason.CANCELED, now);
        return true;
    }
}
