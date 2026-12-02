package com.agrihungry.price.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * API 표시 규칙(D18, 결정완료(변경 가능)). 저장값({@code DECIMAL(14,4)}, 반올림하지 않은 중앙값)은 그대로 두고 응답에서만 정수 원으로 바꾼다.
 *
 * <ul>
 *   <li>가격: 소수 첫째 자리에서 {@link RoundingMode#HALF_UP}. 예: {@code 2985.5 → 2986}. KAMIS 공식 반올림을 재현한다고 주장하지 않는다.
 *   <li>증감(D33): <b>표시된 두 정수 가격의 차이</b>를 {@code changeAmount}로 쓴다(화면의 두 숫자와 차이가 항상 맞도록). 소수 저장값의 차이를
 *       반올림하는 방식과는 x.5 경계에서 1원 다를 수 있다 — 명세에 정해지지 않은 BE 제안이다.
 *   <li>증감률: {@code changeAmount / 표시 비교가 × 100}, 소수 첫째 자리 HALF_UP(0에서 먼 쪽). 예: {@code 100/3700 → 2.7}. 자릿수는 API v2 예시에 맞춘 BE
 *       제안이다.
 * </ul>
 *
 * 규칙을 바꾸면 {@link #RULE_VERSION}을 올린다. 버전을 응답이나 DB에 남기는 위치는 미결(docs/db/price.md §8 #4)이라 코드 상수로만 둔다.
 */
public final class PriceDisplay {

    public static final String RULE_VERSION = "KRW_INT_HALF_UP_V1";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PriceDisplay() {}

    /** 저장 가격을 표시용 정수 원으로. {@code null}은 {@code null}. */
    public static Long price(BigDecimal stored) {
        return stored == null ? null : stored.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * D33 비교. 현재가 또는 직전 유효 거래가가 없으면 세 필드 모두 {@code null}이다.
     *
     * @param currentPrice 현재 행의 저장 가격({@code TRADED}가 아니면 {@code null})
     * @param previousDate 직전 유효 거래일(없으면 {@code null})
     * @param previousPrice 직전 유효 거래가(없으면 {@code null})
     */
    public static Comparison compare(BigDecimal currentPrice, LocalDate previousDate, BigDecimal previousPrice) {
        if (currentPrice == null || previousDate == null || previousPrice == null) {
            return Comparison.NONE;
        }
        long current = price(currentPrice);
        long previous = price(previousPrice);
        long amount = current - previous;
        // 저장 가격은 양수(CHECK)지만 0.5 미만이면 표시가가 0이 될 수 있다. 0으로 나누지 않고 증감률만 비운다.
        BigDecimal rate = previous == 0
                ? null
                : BigDecimal.valueOf(amount)
                        .multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(previous), 1, RoundingMode.HALF_UP);
        return new Comparison(previousDate, amount, rate);
    }

    /** {@code comparisonDate}·{@code changeAmount}·{@code changeRate}. */
    public record Comparison(LocalDate comparisonDate, Long changeAmount, BigDecimal changeRate) {
        public static final Comparison NONE = new Comparison(null, null, null);
    }
}
