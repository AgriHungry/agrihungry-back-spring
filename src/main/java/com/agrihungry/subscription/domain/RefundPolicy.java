package com.agrihungry.subscription.domain;

import java.time.Duration;
import java.time.LocalDateTime;

/** 환불 가능 판정: 승인 시각부터 환불 기간(기본 168시간) 이내이고, 유료분을 쓴 적도 쓰는 중도 아니다. */
public final class RefundPolicy {

    private RefundPolicy() {}

    public enum Reason {
        /** 환불할 성공 결제가 없다. */
        NO_PAYMENT,
        PERIOD_EXPIRED,
        /** 유료분을 썼거나 지금 쓰는 중이다. */
        PAID_USAGE,
        /** 구독이 {@code ACTIVE}가 아니다. */
        NOT_ACTIVE
    }

    /**
     * @param deadline 환불 기한(이 시각 포함). 성공 결제가 없으면 {@code null}
     * @param reason 불가 사유. 가능하면 {@code null}
     */
    public record Eligibility(boolean available, LocalDateTime deadline, Reason reason) {

        public static Eligibility denied(Reason reason, LocalDateTime deadline) {
            return new Eligibility(false, deadline, reason);
        }
    }

    public static Eligibility evaluate(
            LocalDateTime approvedAt,
            LocalDateTime paidUsedAt,
            LocalDateTime paidHoldUntil,
            LocalDateTime now,
            Duration window) {
        if (approvedAt == null) {
            return Eligibility.denied(Reason.NO_PAYMENT, null);
        }
        LocalDateTime deadline = approvedAt.plus(window);
        if (now.isAfter(deadline)) {
            return Eligibility.denied(Reason.PERIOD_EXPIRED, deadline);
        }
        if (paidUsedAt != null || (paidHoldUntil != null && now.isBefore(paidHoldUntil))) {
            return Eligibility.denied(Reason.PAID_USAGE, deadline);
        }
        return new Eligibility(true, deadline, null);
    }
}
