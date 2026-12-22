package com.agrihungry.price.load.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 적재기의 SQL({@code mapper/price/PriceWriteMapper.xml}). {@code docs/db/price.md} §7의 ML 최소 권한 범위 안에서만 쓴다: 카탈로그는 SELECT만(W1), 시장은
 * INSERT만(관측일은 {@code -} 행 포함 여부가 미결이라 채우지 않는다), 실측은 INSERT·UPDATE, 예측 결과는 INSERT만. DELETE는 하지 않는다(승인된 정정 경로 미구현).
 *
 * <p><b>{@code com.agrihungry.price.load} 전용이다.</b> 매퍼 스캔 때문에 공개 인터페이스이고 빈은 적재 스위치와 무관하게 만들어지지만, 다른 패키지에서 쓰지
 * 않는다({@code PriceWriteMapperUsageTest}).
 */
@Mapper
public interface PriceWriteMapper {

    /** 품목의 원천 식별 다섯 값. */
    interface ItemKey {
        String category();

        String product();

        String variety();

        String grade();

        String unit();
    }

    /** 지역·품목·날짜의 대표값. {@code markets}는 그 수만 저장한다. */
    interface DailyValue {
        LocalDate date();

        String status();

        BigDecimal price();

        List<?> markets();

        int dashCount();
    }

    record CatalogRow(long id, boolean active) {}

    record MarketRow(long id, String sourceName) {}

    record ActualRow(
            long id, String status, BigDecimal price, int validCount, int missingCount, String calcRuleVersion) {}

    record BatchRow(long id, String status, LocalDate baseDate, String modelVersion, LocalDateTime generatedAt) {}

    /** 구간은 검증 전이라 항상 NULL로 쓴다. 금액은 소수 넷째 자리로 맞춘 값이어야 {@code equals}가 저장값과 같다. */
    record ResultRow(
            long itemId,
            long regionId,
            LocalDate targetDate,
            String interval,
            BigDecimal price,
            BigDecimal lower,
            BigDecimal upper) {}

    @Getter
    @RequiredArgsConstructor
    final class NewMarket {
        private final long regionId;
        private final String code;
        private final String status;
        private final String name;
        private final LocalDateTime now;

        @Setter
        private Long id;
    }

    @Getter
    @RequiredArgsConstructor
    final class NewActual {
        private final long regionId;
        private final long itemId;
        private final LocalDate date;
        private final String status;
        private final BigDecimal price;
        private final int validCount;
        private final int missingCount;
        private final String calcRuleVersion;
        private final LocalDateTime now;

        @Setter
        private Long id;
    }

    @Getter
    @RequiredArgsConstructor
    final class NewBatch {
        private final String batchKey;
        private final LocalDate baseDate;
        private final String modelVersion;
        private final LocalDateTime now;

        @Setter
        private Long id;
    }

    Optional<CatalogRow> findRegion(@Param("regionCode") String regionCode);

    default Optional<CatalogRow> findItem(ItemKey series) {
        return selectItem(series.category(), series.product(), series.variety(), series.grade(), series.unit());
    }

    /** {@link #findItem} 전용. 직접 부르지 않는다. */
    Optional<CatalogRow> selectItem(
            @Param("category") String category,
            @Param("product") String product,
            @Param("variety") String variety,
            @Param("grade") String grade,
            @Param("unit") String unit);

    /** 공식 코드가 있으면 지역 + 코드, 없으면 지역 + 원천 시장명(UNKNOWN). 두 식별은 합치지 않는다(D17). */
    Optional<MarketRow> findMarket(
            @Param("regionId") long regionId, @Param("code") String code, @Param("name") String name);

    default long insertMarket(long regionId, String code, String name, LocalDateTime now) {
        NewMarket market = new NewMarket(regionId, code, code != null ? "CONFIRMED" : "UNKNOWN", name, now);
        insertMarketRow(market);
        return Objects.requireNonNull(market.getId());
    }

    /** {@link #insertMarket} 전용. 직접 부르지 않는다. */
    void insertMarketRow(@Param("market") NewMarket market);

    Optional<ActualRow> lockActual(
            @Param("regionId") long regionId, @Param("itemId") long itemId, @Param("date") LocalDate date);

    default Set<Long> linkedMarkets(long actualId) {
        return new HashSet<>(selectLinkedMarketIds(actualId));
    }

    /** {@link #linkedMarkets} 전용. 직접 부르지 않는다. */
    List<Long> selectLinkedMarketIds(@Param("actualId") long actualId);

    default long insertActual(long regionId, long itemId, DailyValue day, String calcRuleVersion, LocalDateTime now) {
        NewActual actual = new NewActual(
                regionId,
                itemId,
                day.date(),
                day.status(),
                day.price(),
                day.markets().size(),
                day.dashCount(),
                calcRuleVersion,
                now);
        insertActualRow(actual);
        return Objects.requireNonNull(actual.getId());
    }

    /** {@link #insertActual} 전용. 직접 부르지 않는다. */
    void insertActualRow(@Param("actual") NewActual actual);

    /** {@code COLLECTION_FAILED} 행의 갱신(W2). {@code collection_ref}에 저장할 값은 미결(price.md §8 #5·#20)이라 건드리지 않는다. */
    default int recoverActual(long actualId, DailyValue day, String calcRuleVersion, LocalDateTime now) {
        return updateFailedActual(
                actualId, day.status(), day.price(), day.markets().size(), day.dashCount(), calcRuleVersion, now);
    }

    /** {@link #recoverActual} 전용. 직접 부르지 않는다. */
    int updateFailedActual(
            @Param("actualId") long actualId,
            @Param("status") String status,
            @Param("price") BigDecimal price,
            @Param("validCount") int validCount,
            @Param("missingCount") int missingCount,
            @Param("calcRuleVersion") String calcRuleVersion,
            @Param("now") LocalDateTime now);

    void insertLink(
            @Param("actualId") long actualId,
            @Param("marketId") long marketId,
            @Param("regionId") long regionId,
            @Param("now") LocalDateTime now);

    Optional<BatchRow> findBatch(@Param("batchKey") String batchKey);

    default long insertRunningBatch(String batchKey, LocalDate baseDate, String modelVersion, LocalDateTime now) {
        NewBatch batch = new NewBatch(batchKey, baseDate, modelVersion, now);
        insertRunningBatchRow(batch);
        return Objects.requireNonNull(batch.getId());
    }

    /** {@link #insertRunningBatch} 전용. 직접 부르지 않는다. */
    void insertRunningBatchRow(@Param("batch") NewBatch batch);

    /** {@code RUNNING}에서만 바꾼다. {@code SUCCEEDED}·{@code FAILED}는 되돌리지 않는다. */
    int finishBatch(
            @Param("batchId") long batchId,
            @Param("status") String status,
            @Param("generatedAt") LocalDateTime generatedAt,
            @Param("now") LocalDateTime now);

    default void insertResult(long batchId, ResultRow result, LocalDateTime now) {
        Objects.requireNonNull(result.targetDate());
        insertResultRow(
                batchId,
                result.itemId(),
                result.regionId(),
                result.targetDate(),
                result.interval(),
                result.price(),
                result.lower(),
                result.upper(),
                now);
    }

    /** {@link #insertResult} 전용. 직접 부르지 않는다. */
    void insertResultRow(
            @Param("batchId") long batchId,
            @Param("itemId") long itemId,
            @Param("regionId") long regionId,
            @Param("targetDate") LocalDate targetDate,
            @Param("interval") String interval,
            @Param("price") BigDecimal price,
            @Param("lower") BigDecimal lower,
            @Param("upper") BigDecimal upper,
            @Param("now") LocalDateTime now);

    /** 순서는 정하지 않는다(호출자는 집합으로 비교한다). */
    List<ResultRow> results(@Param("batchId") long batchId);
}
