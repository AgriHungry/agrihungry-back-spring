package com.agrihungry.price.repository;

import com.agrihungry.price.domain.PriceStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 지역 대표 실측({@code price_daily_actual}) 읽기. 모든 조회는 유일 키 {@code (region_id, item_id, price_date)}의 범위 스캔이다.
 *
 * <p>행이 없는 날짜는 원천 행이 없는 날(D19)이므로 어떤 상태로도 채우지 않는다. 사용 시장 이력({@code price_daily_actual_market})은 공개하지 않으므로 읽지
 * 않는다. 수집 시각으로 쓸 수 있는 값이 스키마에 없어 {@code created_at}·{@code updated_at}도 읽지 않는다(정정 때 바뀌는 행 시각은 수집 시각이 아니다).
 */
@Repository
@RequiredArgsConstructor
public class PriceActualJdbcRepository {

    private static final String COLUMNS = "item_id, price_date, status, price";

    private final NamedParameterJdbcTemplate jdbc;

    public record ActualRow(long itemId, LocalDate date, PriceStatus status, BigDecimal price) {}

    public record TradedPoint(LocalDate date, BigDecimal price) {}

    /** 지역에서 주어진 품목들의 행이 있는 가장 최근 날짜(상태 무관). 품목이 없거나 행이 없으면 빈 값. */
    public Optional<LocalDate> latestDate(long regionId, Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return Optional.empty();
        }
        LocalDate date = jdbc.queryForObject(
                "SELECT MAX(price_date) FROM price_daily_actual WHERE region_id = :region AND item_id IN (:items)",
                new MapSqlParameterSource().addValue("region", regionId).addValue("items", itemIds),
                LocalDate.class);
        return Optional.ofNullable(date);
    }

    /** 지역·날짜의 행(주어진 품목만). itemId 오름차순. */
    public List<ActualRow> rowsOn(long regionId, LocalDate date, Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM price_daily_actual"
                        + " WHERE region_id = :region AND price_date = :date AND item_id IN (:items) ORDER BY item_id",
                new MapSqlParameterSource()
                        .addValue("region", regionId)
                        .addValue("date", date)
                        .addValue("items", itemIds),
                PriceActualJdbcRepository::actual);
    }

    /** 기간(양끝 포함)의 행. 날짜 내림차순. */
    public List<ActualRow> series(long regionId, long itemId, LocalDate from, LocalDate to) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM price_daily_actual"
                        + " WHERE region_id = :region AND item_id = :item AND price_date BETWEEN :from AND :to"
                        + " ORDER BY price_date DESC",
                new MapSqlParameterSource()
                        .addValue("region", regionId)
                        .addValue("item", itemId)
                        .addValue("from", from)
                        .addValue("to", to),
                PriceActualJdbcRepository::actual);
    }

    /** 요청 기간과 무관한 최신 행(상태 무관). */
    public Optional<ActualRow> latest(long regionId, long itemId) {
        return jdbc
                .query(
                        "SELECT " + COLUMNS + " FROM price_daily_actual WHERE region_id = :region AND item_id = :item"
                                + " ORDER BY price_date DESC LIMIT 1",
                        new MapSqlParameterSource().addValue("region", regionId).addValue("item", itemId),
                        PriceActualJdbcRepository::actual)
                .stream()
                .findFirst();
    }

    /**
     * D33 직전 유효 거래가: 같은 지역·item(=품목·품종·등급·단위)에서 {@code before} 이전의 가장 최근 {@code TRADED} 행. MISSING·수집 실패·행 없는 날은
     * 건너뛴다. 탐색 기간 한도는 D33에 없어 두지 않는다.
     */
    public Optional<TradedPoint> previousTraded(long regionId, long itemId, LocalDate before) {
        return jdbc
                .query(
                        "SELECT price_date, price FROM price_daily_actual"
                                + " WHERE region_id = :region AND item_id = :item AND price_date < :before"
                                + " AND status = 'TRADED' ORDER BY price_date DESC LIMIT 1",
                        new MapSqlParameterSource()
                                .addValue("region", regionId)
                                .addValue("item", itemId)
                                .addValue("before", before),
                        (rs, rowNum) ->
                                new TradedPoint(rs.getObject("price_date", LocalDate.class), rs.getBigDecimal("price")))
                .stream()
                .findFirst();
    }

    private static ActualRow actual(ResultSet rs, int rowNum) throws SQLException {
        return new ActualRow(
                rs.getLong("item_id"),
                rs.getObject("price_date", LocalDate.class),
                PriceStatus.fromDatabase(rs.getString("status")),
                rs.getBigDecimal("price"));
    }
}
