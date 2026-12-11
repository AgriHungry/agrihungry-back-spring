package com.agrihungry.subscription.service;

import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.EndReason;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.PaymentRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.SubscriptionRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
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

    private final SubscriptionProperties properties;
    private final SubscriptionMapper mapper;
    private final ProfileMapper members;
    private final TransactionTemplate tx;
    private final Clock clock;

    /**
     * 승인 반영. 첫 결제면 PENDING → ACTIVE, 갱신이면 직전 기간 끝에서 이어지는 다음 기간으로 넘긴다. 환불 중이거나 이미 끝난 구독이면 결제를 {@code UNKNOWN}으로 남긴다: 주기 처리가
     * 환불 결과를 기다렸다가 반영하거나, 끝난 구독이면 자동 환불한다.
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
                    if (mapper.succeed(orderNo, payment.paymentKey(), approvedAt, now) > 0) {
                        mapper.renew(
                                subscriptionId,
                                row.currentPeriodEnd(),
                                BillingPeriod.endOf(row.billingAnchorAt(), cycle),
                                now);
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
     * 청구되지 않았음이 확실한 결과. 첫 결제면 FAILED, 갱신이면 PAST_DUE와 재시도 일정, 재시도를 다 썼으면 EXPIRED.
     *
     * @param providerFault 결제사 설정 문제면 갱신 구독의 상태를 바꾸지 않고 다음 시도만 미룬다(첫 결제는 FAILED)
     */
    public void declined(long memberId, long subscriptionId, String orderNo, String code, boolean providerFault) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            SubscriptionRow row = mapper.lockById(subscriptionId).orElseThrow();
            LocalDateTime now = SubscriptionTimes.now(clock);
            if (mapper.fail(orderNo, code, now) == 0) {
                return;
            }
            if (row.state() == SubscriptionStatus.PENDING) {
                mapper.markFailed(subscriptionId, now);
                requestKeyDeletion(memberId, now);
                return;
            }
            if (row.state() != SubscriptionStatus.ACTIVE && row.state() != SubscriptionStatus.PAST_DUE) {
                return;
            }
            SubscriptionProperties.Renewal renewal = properties.renewal();
            List<Duration> delays = renewal.retryDelays();
            if (providerFault) {
                mapper.postponeBilling(subscriptionId, now.plus(renewal.providerErrorDelay()), now);
            } else if (row.cancelScheduled()) {
                end(row, EndReason.CANCELED, now);
            } else if (row.state() == SubscriptionStatus.ACTIVE) {
                mapper.markPastDue(subscriptionId, now.plus(renewal.grace()), now.plus(delays.getFirst()), now);
            } else if (row.retryCount() + 1 < delays.size()) {
                int retried = row.retryCount() + 1;
                mapper.scheduleRetry(subscriptionId, retried, row.pastDueSince().plus(delays.get(retried)), now);
            } else {
                end(row, EndReason.PAYMENT_FAILED, now);
            }
        });
    }

    /** 결과를 몰랐던 결제가 결제사에서 취소돼 있다. 환불 완료로 적고 살아 있는 구독은 끝낸다. */
    public void canceled(long memberId, PaymentRow payment, ApprovedPayment snapshot) {
        tx.executeWithoutResult(status -> {
            members.lockForUpdate(memberId);
            SubscriptionRow row = mapper.lockById(payment.subscriptionId()).orElseThrow();
            LocalDateTime now = SubscriptionTimes.now(clock);
            LocalDateTime approvedAt =
                    snapshot.approvedAt() == null ? now : SubscriptionTimes.at(snapshot.approvedAt());
            if (mapper.succeed(payment.orderNo(), snapshot.paymentKey(), approvedAt, now) == 0) {
                return;
            }
            mapper.refunded(payment.id(), now);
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
