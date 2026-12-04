package com.agrihungry.price.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 예측 배치·결과({@code price_prediction_batch}, {@code price_prediction_result}) 읽기. BE는 읽기만 한다.
 *
 * <p>구간 열({@code lower_bound}·{@code upper_bound})은 검증된 예측구간이 아직 없어 읽지 않는다(price.md §6.2).
 */
@Repository
@RequiredArgsConstructor
public class PricePredictionJdbcRepository {

    /**
     * 최신 정상 배치 선택(price.md §6.3, W7). {@code SUCCEEDED}만 대상이며 요청한 item·지역·간격의 결과가 있는 배치 중에서 고른다. 요청 기간은 선택에 쓰지 않는다.
     */
    public static final String LATEST_BATCH_SQL =
            "SELECT b.id, b.base_date, b.generated_at, b.model_version FROM price_prediction_batch b"
                    + " WHERE b.status = 'SUCCEEDED'"
                    + " AND EXISTS (SELECT 1 FROM price_prediction_result r WHERE r.batch_id = b.id"
                    + " AND r.item_id = :item AND r.region_id = :region AND r.prediction_interval = :interval)"
                    + " ORDER BY b.base_date DESC, b.generated_at DESC, b.id DESC LIMIT 1";

    private static final String POINTS_SELECT = "SELECT target_date, predicted_price FROM price_prediction_result"
            + " WHERE batch_id = :batch AND item_id = :item AND region_id = :region"
            + " AND prediction_interval = :interval";

    private static final String POINTS_ORDER = " ORDER BY target_date";

    public static final String POINTS_SQL = POINTS_SELECT + POINTS_ORDER;

    public static final String POINTS_IN_RANGE_SQL =
            POINTS_SELECT + " AND target_date BETWEEN :from AND :to" + POINTS_ORDER;

    private final NamedParameterJdbcTemplate jdbc;

    /** @param generatedAt KST 벽시계 시각. {@code SUCCEEDED}는 NOT NULL(CHECK) */
    public record BatchRow(long id, LocalDate baseDate, LocalDateTime generatedAt, String modelVersion) {}

    public record PointRow(LocalDate targetDate, BigDecimal price) {}

    public Optional<BatchRow> latestSucceededBatch(long regionId, long itemId, String interval) {
        return jdbc
                .query(
                        LATEST_BATCH_SQL,
                        key(regionId, itemId, interval),
                        (rs, n) -> new BatchRow(
                                rs.getLong("id"),
                                rs.getObject("base_date", LocalDate.class),
                                rs.getObject("generated_at", LocalDateTime.class),
                                rs.getString("model_version")))
                .stream()
                .findFirst();
    }

    /** 배치의 예측점. 대상일 오름차순. {@code from}·{@code to}는 둘 다 있거나(양끝 포함) 둘 다 {@code null}(전부). */
    public List<PointRow> points(
            long batchId, long regionId, long itemId, String interval, LocalDate from, LocalDate to) {
        MapSqlParameterSource params = key(regionId, itemId, interval)
                .addValue("batch", batchId)
                .addValue("from", from)
                .addValue("to", to);
        return jdbc.query(
                from == null ? POINTS_SQL : POINTS_IN_RANGE_SQL,
                params,
                (rs, n) -> new PointRow(
                        rs.getObject("target_date", LocalDate.class), rs.getBigDecimal("predicted_price")));
    }

    private static MapSqlParameterSource key(long regionId, long itemId, String interval) {
        return new MapSqlParameterSource()
                .addValue("region", regionId)
                .addValue("item", itemId)
                .addValue("interval", interval);
    }
}
