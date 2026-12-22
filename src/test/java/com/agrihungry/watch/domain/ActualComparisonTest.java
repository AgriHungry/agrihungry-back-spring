package com.agrihungry.watch.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 계약 6장 실측 비교 규칙(DB 없음). */
class ActualComparisonTest {

    private static final LocalDate BASE_DATE = LocalDate.of(2026, 12, 9);
    private static final LocalDate NEXT = LocalDate.of(2026, 12, 11);

    @Test
    @DisplayName("최신 실측이 없으면 NO_PRICE이고 저장된 기준가가 있어도 base는 null이다")
    void noPrice() {
        assertThat(ActualComparison.judge(null, null, null, null))
                .isEqualTo(new ActualComparison(ActualStatus.NO_PRICE, null, null, null, null, null, null));
        assertThat(ActualComparison.judge(new BigDecimal("2100"), BASE_DATE, null, null)
                        .status())
                .isEqualTo(ActualStatus.NO_PRICE);
        assertThat(ActualComparison.judge(new BigDecimal("2100"), BASE_DATE, null, null)
                        .baseDate())
                .isNull();
    }

    @Test
    @DisplayName("기준가가 없으면 NO_BASELINE이고 latest만 표시가로 채운다")
    void noBaseline() {
        assertThat(ActualComparison.judge(null, null, new BigDecimal("2985.5"), NEXT))
                .isEqualTo(new ActualComparison(ActualStatus.NO_BASELINE, null, null, NEXT, 2986L, null, null));
    }

    @Test
    @DisplayName("최신 관측일이 기준 관측일과 같거나 앞서면 NO_NEW_OBSERVATION이며 변화량은 null이다")
    void noNewObservation() {
        assertThat(ActualComparison.judge(new BigDecimal("2100"), BASE_DATE, new BigDecimal("2100"), BASE_DATE))
                .isEqualTo(new ActualComparison(
                        ActualStatus.NO_NEW_OBSERVATION, BASE_DATE, 2100L, BASE_DATE, 2100L, null, null));
        assertThat(ActualComparison.judge(
                                new BigDecimal("2100"), BASE_DATE, new BigDecimal("1900"), BASE_DATE.minusDays(1))
                        .status())
                .isEqualTo(ActualStatus.NO_NEW_OBSERVATION);
    }

    @Test
    @DisplayName("새 관측일: 표시가 차이와 변화율(소수 첫째 자리 HALF_UP)로 UP·DOWN·UNCHANGED")
    void compare() {
        assertThat(ActualComparison.judge(new BigDecimal("2100"), BASE_DATE, new BigDecimal("2310"), NEXT))
                .isEqualTo(new ActualComparison(
                        ActualStatus.UP, BASE_DATE, 2100L, NEXT, 2310L, 210L, new BigDecimal("10.0")));
        assertThat(ActualComparison.judge(new BigDecimal("3700"), BASE_DATE, new BigDecimal("3600"), NEXT))
                .isEqualTo(new ActualComparison(
                        ActualStatus.DOWN, BASE_DATE, 3700L, NEXT, 3600L, -100L, new BigDecimal("-2.7")));
        // 저장값은 다르지만 표시가가 같으면 UNCHANGED, 0과 0.0
        assertThat(ActualComparison.judge(new BigDecimal("2100.4"), BASE_DATE, new BigDecimal("2099.5"), NEXT))
                .isEqualTo(new ActualComparison(
                        ActualStatus.UNCHANGED, BASE_DATE, 2100L, NEXT, 2100L, 0L, new BigDecimal("0.0")));
    }

    @Test
    @DisplayName("기준 표시가가 0이면 변화율만 null이다(PriceDisplay.compare와 같다)")
    void zeroBase() {
        ActualComparison c = ActualComparison.judge(new BigDecimal("0.4"), BASE_DATE, new BigDecimal("10"), NEXT);
        assertThat(c.status()).isEqualTo(ActualStatus.UP);
        assertThat(c.changeAmount()).isEqualTo(10L);
        assertThat(c.changeRate()).isNull();
    }
}
