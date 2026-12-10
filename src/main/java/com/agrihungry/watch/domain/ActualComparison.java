package com.agrihungry.watch.domain;

import com.agrihungry.price.domain.PriceDisplay;
import com.agrihungry.price.domain.PriceDisplay.Comparison;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 계약 6장의 실측 비교. 저장값(기준가, 최신 {@code TRADED} 실측)을 받아 상태·표시가·변화량·변화율을 정한다. 반올림·변화율은 {@link PriceDisplay}(D18·D33)를 그대로 쓴다:
 * 원 단위 정수로 반올림한 두 표시가의 차이, 변화율은 소수 첫째 자리 HALF_UP, 기준 표시가가 0이면 변화율 {@code null}.
 *
 * <ul>
 *   <li>최신 실측이 없으면 {@code NO_PRICE}(기준가가 저장돼 있어도 계약 표대로 {@code base}는 {@code null}이다. 기준 행이 지워진 경우뿐이다).
 *   <li>기준가가 없으면 {@code NO_BASELINE}, {@code latest}만 채운다.
 *   <li>최신 관측일이 기준 관측일보다 뒤가 아니면 {@code NO_NEW_OBSERVATION}. 같은 날이 계약의 경우이고, 앞선 날(기준 행이 나중에 지워짐)도 새 관측이 없는 것으로 본다.
 *   <li>뒤면 표시가를 비교해 {@code UP}·{@code DOWN}·{@code UNCHANGED}.
 * </ul>
 */
public record ActualComparison(
        ActualStatus status,
        LocalDate baseDate,
        Long basePrice,
        LocalDate latestDate,
        Long latestPrice,
        Long changeAmount,
        BigDecimal changeRate) {

    public static final ActualComparison UNAVAILABLE =
            new ActualComparison(ActualStatus.UNAVAILABLE, null, null, null, null, null, null);

    /**
     * @param basePrice 저장 기준가({@code null}이면 기준 없음)
     * @param baseDate 기준 관측일({@code basePrice}와 함께 {@code null} 또는 값)
     * @param latestPrice 최신 {@code TRADED} 저장 가격({@code null}이면 실측 없음)
     * @param latestDate 최신 관측일
     */
    public static ActualComparison judge(
            BigDecimal basePrice, LocalDate baseDate, BigDecimal latestPrice, LocalDate latestDate) {
        if (latestPrice == null || latestDate == null) {
            return new ActualComparison(ActualStatus.NO_PRICE, null, null, null, null, null, null);
        }
        Long latest = PriceDisplay.price(latestPrice);
        if (basePrice == null || baseDate == null) {
            return new ActualComparison(ActualStatus.NO_BASELINE, null, null, latestDate, latest, null, null);
        }
        Long base = PriceDisplay.price(basePrice);
        if (!latestDate.isAfter(baseDate)) {
            return new ActualComparison(
                    ActualStatus.NO_NEW_OBSERVATION, baseDate, base, latestDate, latest, null, null);
        }
        Comparison compared = PriceDisplay.compare(latestPrice, baseDate, basePrice);
        long amount = compared.changeAmount();
        ActualStatus status = amount > 0 ? ActualStatus.UP : amount < 0 ? ActualStatus.DOWN : ActualStatus.UNCHANGED;
        return new ActualComparison(status, baseDate, base, latestDate, latest, amount, compared.changeRate());
    }
}
