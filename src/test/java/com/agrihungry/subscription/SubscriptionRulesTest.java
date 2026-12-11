package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.RefundPolicy;
import com.agrihungry.subscription.domain.RefundPolicy.Reason;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 기간 계산, 혜택 판정, 환불 가능 판정. */
class SubscriptionRulesTest {

    private static final LocalDateTime APPROVED = LocalDateTime.parse("2026-12-11T10:00:00");
    private static final Duration WEEK = Duration.ofDays(7);

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
        "2026-12-11T10:30:00, 2027-01-11T10:30:00",
        "2026-12-31T23:59:59, 2027-01-31T23:59:59",
        "2027-01-31T09:00:00, 2027-02-28T09:00:00",
        // 윤년
        "2028-01-31T09:00:00, 2028-02-29T09:00:00",
        "2028-01-29T09:00:00, 2028-02-29T09:00:00",
        "2027-01-29T09:00:00, 2027-02-28T09:00:00",
        "2027-03-31T00:00:00, 2027-04-30T00:00:00",
        "2028-02-29T00:00:00, 2028-03-29T00:00:00"
    })
    void periodIsOneMonthClampedToMonthEnd(LocalDateTime start, LocalDateTime end) {
        assertThat(BillingPeriod.endOf(start, 1)).isEqualTo(end);
    }

    @ParameterizedTest
    @EnumSource(SubscriptionStatus.class)
    @DisplayName("ACTIVE·PAST_DUE이고 혜택 종료 시각 전일 때만 혜택이다(같은 시각은 아님)")
    void entitlement(SubscriptionStatus status) {
        boolean eligibleStatus = status == SubscriptionStatus.ACTIVE || status == SubscriptionStatus.PAST_DUE;
        assertThat(status.entitled(APPROVED, APPROVED.minusNanos(1000))).isEqualTo(eligibleStatus);
        assertThat(status.entitled(APPROVED, APPROVED)).isFalse();
        assertThat(status.entitled(APPROVED, APPROVED.plusSeconds(1))).isFalse();
        assertThat(status.entitled(null, APPROVED)).isFalse();
    }

    @Test
    @DisplayName("승인 시각부터 168시간까지(포함) 환불할 수 있고 그 뒤는 PERIOD_EXPIRED")
    void refundWindowBoundary() {
        LocalDateTime deadline = APPROVED.plusHours(168);
        assertThat(RefundPolicy.evaluate(APPROVED, null, null, deadline, WEEK))
                .isEqualTo(new RefundPolicy.Eligibility(true, deadline, null));
        assertThat(RefundPolicy.evaluate(APPROVED, null, null, deadline.plusNanos(1000), WEEK))
                .isEqualTo(new RefundPolicy.Eligibility(false, deadline, Reason.PERIOD_EXPIRED));
    }

    @Test
    @DisplayName("유료분을 썼거나 진행 중 표시가 남아 있으면 PAID_USAGE, 표시가 만료되면 다시 가능")
    void refundPaidUsage() {
        LocalDateTime now = APPROVED.plusDays(1);
        assertThat(RefundPolicy.evaluate(APPROVED, now.minusHours(1), null, now, WEEK)
                        .reason())
                .isEqualTo(Reason.PAID_USAGE);
        assertThat(RefundPolicy.evaluate(APPROVED, null, now.plusSeconds(1), now, WEEK)
                        .reason())
                .isEqualTo(Reason.PAID_USAGE);
        assertThat(RefundPolicy.evaluate(APPROVED, null, now, now, WEEK).available())
                .isTrue();
    }

    @Test
    @DisplayName("성공 결제가 없으면 NO_PAYMENT")
    void refundWithoutPayment() {
        assertThat(RefundPolicy.evaluate(null, null, null, APPROVED, WEEK))
                .isEqualTo(new RefundPolicy.Eligibility(false, null, Reason.NO_PAYMENT));
    }
}
