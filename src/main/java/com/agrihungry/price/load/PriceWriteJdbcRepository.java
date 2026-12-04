package com.agrihungry.price.load;

import com.agrihungry.price.load.ActualSnapshotReader.Day;
import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;

/**
 * 적재기의 SQL. {@code docs/db/price.md} §7의 ML 최소 권한 범위 안에서만 쓴다: 카탈로그는 SELECT만(W1), 시장은 INSERT만(관측일은 {@code -} 행 포함 여부가 미결이라
 * 채우지 않는다), 실측은 INSERT·UPDATE, 예측 결과는 INSERT만. DELETE는 하지 않는다(승인된 정정 경로 미구현).
 */
class PriceWriteJdbcRepository {

    private final NamedParameterJdbcTemplate jdbc;

    PriceWriteJdbcRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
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

    Optional<CatalogRow> findRegion(String regionCode) {
        return catalog(
                "SELECT id, active FROM price_region WHERE source_region_code = :code",
                new MapSqlParameterSource("code", regionCode));
    }

    Optional<CatalogRow> findItem(SeriesId series) {
        return catalog(
                "SELECT id, active FROM price_item WHERE category_code = :category AND product_code = :product"
                        + " AND variety_code = :variety AND grade_code = :grade AND unit = :unit",
                new MapSqlParameterSource()
                        .addValue("category", series.category())
                        .addValue("product", series.product())
                        .addValue("variety", series.variety())
                        .addValue("grade", series.grade())
                        .addValue("unit", series.unit()));
    }

    private Optional<CatalogRow> catalog(String sql, MapSqlParameterSource params) {
        return jdbc.query(sql, params, (rs, n) -> new CatalogRow(rs.getLong("id"), rs.getBoolean("active"))).stream()
                .findFirst();
    }

    /** 공식 코드가 있으면 지역 + 코드, 없으면 지역 + 원천 시장명(UNKNOWN). 두 식별은 합치지 않는다(D17). */
    Optional<MarketRow> findMarket(long regionId, String code, String name) {
        String key = code != null ? "market_code = :code" : "unknown_market_name = :name";
        return jdbc
                .query(
                        "SELECT id, source_market_name FROM price_source_market WHERE region_id = :region AND " + key,
                        new MapSqlParameterSource()
                                .addValue("region", regionId)
                                .addValue("code", code)
                                .addValue("name", name),
                        (rs, n) -> new MarketRow(rs.getLong("id"), rs.getString("source_market_name")))
                .stream()
                .findFirst();
    }

    long insertMarket(long regionId, String code, String name, LocalDateTime now) {
        return insert(
                "INSERT INTO price_source_market (region_id, market_code, market_code_status, source_market_name,"
                        + " created_at, updated_at) VALUES (:region, :code, :status, :name, :now, :now)",
                new MapSqlParameterSource()
                        .addValue("region", regionId)
                        .addValue("code", code)
                        .addValue("status", code != null ? "CONFIRMED" : "UNKNOWN")
                        .addValue("name", name)
                        .addValue("now", now));
    }

    Optional<ActualRow> lockActual(long regionId, long itemId, LocalDate date) {
        return jdbc
                .query(
                        "SELECT id, status, price, valid_market_count, missing_market_count, calc_rule_version"
                                + " FROM price_daily_actual"
                                + " WHERE region_id = :region AND item_id = :item AND price_date = :date FOR UPDATE",
                        new MapSqlParameterSource()
                                .addValue("region", regionId)
                                .addValue("item", itemId)
                                .addValue("date", date),
                        (rs, n) -> new ActualRow(
                                rs.getLong("id"),
                                rs.getString("status"),
                                rs.getBigDecimal("price"),
                                rs.getInt("valid_market_count"),
                                rs.getInt("missing_market_count"),
                                rs.getString("calc_rule_version")))
                .stream()
                .findFirst();
    }

    Set<Long> linkedMarkets(long actualId) {
        return new HashSet<>(jdbc.queryForList(
                "SELECT source_market_id FROM price_daily_actual_market WHERE daily_actual_id = :id",
                new MapSqlParameterSource("id", actualId),
                Long.class));
    }

    long insertActual(long regionId, long itemId, Day day, String calcRuleVersion, LocalDateTime now) {
        return insert(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,"
                        + " missing_market_count, calc_rule_version, created_at, updated_at)"
                        + " VALUES (:region, :item, :date, :status, :price, :valid, :missing, :rule, :now, :now)",
                actual(day, calcRuleVersion, now).addValue("region", regionId).addValue("item", itemId));
    }

    /** {@code COLLECTION_FAILED} 행의 갱신(W2). {@code collection_ref}에 저장할 값은 미결(price.md §8 #5·#20)이라 건드리지 않는다. */
    int recoverActual(long actualId, Day day, String calcRuleVersion, LocalDateTime now) {
        return jdbc.update(
                "UPDATE price_daily_actual SET status = :status, price = :price, valid_market_count = :valid,"
                        + " missing_market_count = :missing, calc_rule_version = :rule, updated_at = :now"
                        + " WHERE id = :id AND status = 'COLLECTION_FAILED'",
                actual(day, calcRuleVersion, now).addValue("id", actualId));
    }

    private static MapSqlParameterSource actual(Day day, String calcRuleVersion, LocalDateTime now) {
        return new MapSqlParameterSource()
                .addValue("date", day.date())
                .addValue("status", day.status())
                .addValue("price", day.price())
                .addValue("valid", day.markets().size())
                .addValue("missing", day.dashCount())
                .addValue("rule", calcRuleVersion)
                .addValue("now", now);
    }

    void insertLink(long actualId, long marketId, long regionId, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO price_daily_actual_market (daily_actual_id, source_market_id, region_id, created_at)"
                        + " VALUES (:actual, :market, :region, :now)",
                new MapSqlParameterSource()
                        .addValue("actual", actualId)
                        .addValue("market", marketId)
                        .addValue("region", regionId)
                        .addValue("now", now));
    }

    Optional<BatchRow> findBatch(String batchKey) {
        return jdbc
                .query(
                        "SELECT id, status, base_date, model_version, generated_at FROM price_prediction_batch"
                                + " WHERE batch_key = :key",
                        new MapSqlParameterSource("key", batchKey),
                        (rs, n) -> new BatchRow(
                                rs.getLong("id"),
                                rs.getString("status"),
                                rs.getObject("base_date", LocalDate.class),
                                rs.getString("model_version"),
                                rs.getObject("generated_at", LocalDateTime.class)))
                .stream()
                .findFirst();
    }

    long insertRunningBatch(String batchKey, LocalDate baseDate, String modelVersion, LocalDateTime now) {
        return insert(
                "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, created_at,"
                        + " updated_at) VALUES (:key, :base, :model, 'RUNNING', :now, :now)",
                new MapSqlParameterSource()
                        .addValue("key", batchKey)
                        .addValue("base", baseDate)
                        .addValue("model", modelVersion)
                        .addValue("now", now));
    }

    /** {@code RUNNING}에서만 바꾼다. {@code SUCCEEDED}·{@code FAILED}는 되돌리지 않는다. */
    int finishBatch(long batchId, String status, LocalDateTime generatedAt, LocalDateTime now) {
        return jdbc.update(
                "UPDATE price_prediction_batch SET status = :status, generated_at = :generated, updated_at = :now"
                        + " WHERE id = :id AND status = 'RUNNING'",
                new MapSqlParameterSource()
                        .addValue("id", batchId)
                        .addValue("status", status)
                        .addValue("generated", generatedAt)
                        .addValue("now", now));
    }

    void insertResult(long batchId, ResultRow result, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date, prediction_interval,"
                        + " predicted_price, lower_bound, upper_bound, created_at)"
                        + " VALUES (:batch, :item, :region, :target, :interval, :price, :lower, :upper, :now)",
                new MapSqlParameterSource()
                        .addValue("batch", batchId)
                        .addValue("item", result.itemId())
                        .addValue("region", result.regionId())
                        .addValue("target", Objects.requireNonNull(result.targetDate()))
                        .addValue("interval", result.interval())
                        .addValue("price", result.price())
                        .addValue("lower", result.lower())
                        .addValue("upper", result.upper())
                        .addValue("now", now));
    }

    List<ResultRow> results(long batchId) {
        return jdbc.query(
                "SELECT item_id, region_id, target_date, prediction_interval, predicted_price, lower_bound,"
                        + " upper_bound FROM price_prediction_result WHERE batch_id = :batch",
                new MapSqlParameterSource("batch", batchId),
                (rs, n) -> new ResultRow(
                        rs.getLong("item_id"),
                        rs.getLong("region_id"),
                        rs.getObject("target_date", LocalDate.class),
                        rs.getString("prediction_interval"),
                        rs.getBigDecimal("predicted_price"),
                        rs.getBigDecimal("lower_bound"),
                        rs.getBigDecimal("upper_bound")));
    }

    private long insert(String sql, MapSqlParameterSource params) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(sql, params, keys, new String[] {"id"});
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
}
