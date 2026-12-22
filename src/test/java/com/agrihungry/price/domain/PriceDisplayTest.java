package com.agrihungry.price.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.price.domain.PriceDisplay.Comparison;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** D18 표시 반올림과 D33 증감 계산(순수 함수). 값은 합성이다. */
class PriceDisplayTest {

    private static final LocalDate PREV = LocalDate.of(2026, 11, 19);

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"3800.0000, 3800", "2985.5000, 2986", "2985.4999, 2985", "3250.5, 3251", "0.5000, 1", "0.0001, 0"})
    @DisplayName("저장 가격은 소수 첫째 자리에서 HALF_UP으로 정수 원이 된다")
    void price_halfUp(String stored, long expected) {
        assertThat(PriceDisplay.price(new BigDecimal(stored))).isEqualTo(expected);
    }

    @Test
    @DisplayName("가격이 없으면 표시 가격도 null이다")
    void price_null() {
        assertThat(PriceDisplay.price(null)).isNull();
    }

    @Test
    @DisplayName("API v2 예시: 3800 vs 3700 → +100, 2.7%")
    void compare_specExample() {
        Comparison c = PriceDisplay.compare(new BigDecimal("3800"), PREV, new BigDecimal("3700"));
        assertThat(c.comparisonDate()).isEqualTo(PREV);
        assertThat(c.changeAmount()).isEqualTo(100L);
        assertThat(c.changeRate()).isEqualByComparingTo("2.7");
    }

    @Test
    @DisplayName("변동 없음은 null이 아니라 0과 0.0이다")
    void compare_noChange_isZero() {
        Comparison c = PriceDisplay.compare(new BigDecimal("3700"), PREV, new BigDecimal("3700"));
        assertThat(c.changeAmount()).isZero();
        assertThat(c.changeRate()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("하락은 음수, 증감률은 0에서 먼 쪽으로 HALF_UP(-0.25 → -0.3)")
    void compare_decrease_halfUpAwayFromZero() {
        Comparison down = PriceDisplay.compare(new BigDecimal("3800"), PREV, new BigDecimal("4000"));
        assertThat(down.changeAmount()).isEqualTo(-200L);
        assertThat(down.changeRate()).isEqualByComparingTo("-5.0");

        Comparison tiny = PriceDisplay.compare(new BigDecimal("399"), PREV, new BigDecimal("400"));
        assertThat(tiny.changeRate()).isEqualByComparingTo("-0.3");
    }

    @Test
    @DisplayName("증감액은 표시된 두 정수의 차이다(소수 차이 반올림과 다를 수 있는 x.5 경계)")
    void compare_usesDisplayedValues() {
        // 저장 차이 0.5 → 반올림하면 1이지만, 표시값은 3250 vs 3250이므로 0.
        Comparison c = PriceDisplay.compare(new BigDecimal("3250.0"), PREV, new BigDecimal("3249.5"));
        assertThat(c.changeAmount()).isZero();
    }

    @Test
    @DisplayName("현재가 또는 비교가가 없으면 세 필드 모두 null(D33)")
    void compare_missingSide_allNull() {
        assertThat(PriceDisplay.compare(null, PREV, new BigDecimal("3700"))).isEqualTo(Comparison.NONE);
        assertThat(PriceDisplay.compare(new BigDecimal("3700"), null, null)).isEqualTo(Comparison.NONE);
    }

    @Test
    @DisplayName("표시 비교가가 0원이면 0으로 나누지 않고 증감률만 null")
    void compare_previousDisplaysZero_rateNull() {
        Comparison c = PriceDisplay.compare(new BigDecimal("10"), PREV, new BigDecimal("0.0001"));
        assertThat(c.changeAmount()).isEqualTo(10L);
        assertThat(c.changeRate()).isNull();
    }

    @Test
    @DisplayName("상태 문자열은 대소문자까지 정확히 매핑하고, 모르는 값은 실패한다")
    void status_fromDatabase() {
        assertThat(PriceStatus.fromDatabase("TRADED")).isEqualTo(PriceStatus.TRADED);
        assertThatThrownBy(() -> PriceStatus.fromDatabase("traded")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PriceStatus.fromDatabase("CLOSED")).isInstanceOf(IllegalStateException.class);
    }
}
