package com.agrihungry.subscription.dto;

import java.util.List;
import java.util.Map;

/** 구독 API 응답. 시각은 오프셋을 붙인 ISO-8601이다. 계약은 {@code docs/subscription/subscription-contract.md}. */
public final class SubscriptionResponses {

    private SubscriptionResponses() {}

    public record Plan(
            String code,
            String name,
            int amount,
            String currency,
            String interval,
            Map<String, Integer> freeDailyLimits,
            Map<String, Integer> plusDailyLimits,
            String refundWindow,
            String termsVersion,
            boolean testPayment) {}

    /** @param status {@code NONE}·{@code PENDING}·{@code ACTIVE}·{@code PAST_DUE}·{@code REFUNDING}·{@code EXPIRED} */
    public record MySubscription(
            String tier,
            String status,
            boolean cancelScheduled,
            String currentPeriodStart,
            String currentPeriodEnd,
            String benefitUntil,
            String nextBillingAt,
            Card card,
            Refund refund) {}

    public record Card(String issuerCode, String last4) {}

    public record Payments(List<Payment> payments) {}

    /** @param status {@code SUCCEEDED}·{@code FAILED}·{@code REFUNDED}·{@code PROCESSING} */
    public record Payment(
            int sequence, int amount, String status, String requestedAt, String approvedAt, String refundedAt) {}

    public record Refund(boolean available, String deadline, String reason) {}

    public record BillingAuth(String customerKey) {
        @Override
        public String toString() {
            return "BillingAuth[]";
        }
    }
}
