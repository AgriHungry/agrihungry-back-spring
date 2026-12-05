package com.agrihungry.price.dto;

import com.agrihungry.price.domain.PriceDisplay.Comparison;
import com.agrihungry.price.domain.PriceStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * I-0~I-4 응답(35 API 명세 v2 §5). 필드 이름·순서는 명세 예시를 따른다. nullable 필드는 생략하지 않고 {@code null}로 내린다(§0 응답 기본값).
 *
 * <p>{@code priceType}·{@code currency}는 고정값이다. 스키마에 원천·가격 유형 컬럼이 없고 카탈로그가 KAMIS 소매(정보조사 단위)만 전제하므로
 * (docs/db/price.md §3.2) 그 전제를 그대로 적는다. {@code source}는 고정값이 아니라 API를 켠 쪽의 자료 출처 선언
 * ({@link com.agrihungry.price.domain.PriceDataOrigin})이다. 합성 자료는 {@code SYNTHETIC}이며 이때의 {@code priceType=RETAIL}은 응답 모양일 뿐 실제 소매가가
 * 아니다.
 */
public final class PriceResponses {

    public static final String PRICE_TYPE = "RETAIL";
    public static final String CURRENCY = "KRW";

    private PriceResponses() {}

    /** I-0 항목. */
    public record PriceRegion(String regionCode, String name) {}

    /** I-1 항목. {@code name}=품목명, {@code kind}=품종명, {@code grade}=등급명, {@code unit}=원천 정보조사 단위. */
    public record Item(long itemId, String name, String kind, String grade, String unit) {}

    /** I-2·I-3의 {@code item}. */
    public record ItemRef(long itemId, String name) {}

    /** I-2. 수집 이력이 없으면 {@code baseDate:null, collectedAt:null, items:[]}. */
    public record LatestPriceOverview(
            String region,
            LocalDate baseDate,
            String source,
            String priceType,
            String currency,
            OffsetDateTime collectedAt,
            List<LatestItem> items) {}

    public record LatestItem(
            ItemRef item,
            String unit,
            Long price,
            PriceStatus status,
            LocalDate comparisonDate,
            Long changeAmount,
            BigDecimal changeRate) {

        public static LatestItem of(ItemRef item, String unit, Long price, PriceStatus status, Comparison c) {
            return new LatestItem(item, unit, price, status, c.comparisonDate(), c.changeAmount(), c.changeRate());
        }
    }

    /** I-3. 자료가 없는 유효 조합은 {@code latest:null, prices:[]}. */
    public record PriceSeries(
            ItemRef item,
            String region,
            String unit,
            String source,
            String priceType,
            String currency,
            OffsetDateTime collectedAt,
            Latest latest,
            List<DailyPrice> prices) {}

    public record Latest(
            LocalDate date,
            Long price,
            PriceStatus status,
            LocalDate comparisonDate,
            Long changeAmount,
            BigDecimal changeRate) {

        public static Latest of(LocalDate date, Long price, PriceStatus status, Comparison c) {
            return new Latest(date, price, status, c.comparisonDate(), c.changeAmount(), c.changeRate());
        }
    }

    public record DailyPrice(LocalDate date, Long price, PriceStatus status) {}

    /** I-4. 선택된 배치가 없거나 표시 기한이 지났으면 {@code baseDate·generatedAt·modelVersion·interval}이 {@code null}. */
    public record PredictionSeries(
            ItemRef item,
            String region,
            String unit,
            String source,
            String priceType,
            String currency,
            boolean available,
            LocalDate baseDate,
            OffsetDateTime generatedAt,
            String modelVersion,
            String interval,
            List<Prediction> predictions) {}

    /** {@code date}=예측 대상일. {@code price}는 표시용 정수 원(D18). */
    public record Prediction(LocalDate date, Long price, Long lowerBound, Long upperBound) {}
}
