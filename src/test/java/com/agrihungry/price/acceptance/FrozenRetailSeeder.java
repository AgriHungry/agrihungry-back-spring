package com.agrihungry.price.acceptance;

import com.agrihungry.price.acceptance.FrozenRetailSample.Day;
import com.agrihungry.price.acceptance.FrozenRetailSample.Item;
import com.agrihungry.price.acceptance.FrozenRetailSample.Market;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 검증된 표본을 <b>일회용</b> MySQL(Flyway 가격 스키마)에 넣는다. 인수 테스트와 {@link PriceDemoServer}가 같이 쓰는 테스트 코드이며 서비스 적재기가 아니다.
 *
 * <p>넣는 {@code price_item.id}는 run 카탈로그 순서의 1, 2, …로 이 일회용 DB에서만 뜻이 있다(팀 공통 itemId 아님). 수집 시각은 넣지 않고 {@code collection_ref}는
 * NULL이다. {@code created_at}·{@code updated_at}은 이 적재 시각이다. 시장 관측일은 {@code -} 행 포함 여부가 미결(적재 매핑 A2)이라 NULL로 둔다.
 */
final class FrozenRetailSeeder {

    private static final List<String> TABLES = List.of(
            "price_daily_actual_market", "price_daily_actual", "price_source_market", "price_item", "price_region");

    private FrozenRetailSeeder() {}

    /** 가격 테이블이 모두 비어 있지 않으면 넣지 않고 멈춘다. */
    static void requireEmpty(JdbcTemplate jdbc) {
        for (String table : TABLES) {
            FrozenRetailSample.require(
                    jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class) == 0L,
                    "PRICE_TABLE_NOT_EMPTY:" + table);
        }
    }

    static void deleteAll(JdbcTemplate jdbc) {
        TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
    }

    static void seed(JdbcTemplate jdbc, FrozenRetailSample sample) {
        requireEmpty(jdbc);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Asia/Seoul")));

        Map<String, Long> regionIds = new HashMap<>();
        sample.regions.forEach((code, name) -> {
            long id = regionIds.size() + 1L;
            jdbc.update(
                    "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                            + " VALUES (?, ?, ?, TRUE, ?, ?)",
                    id,
                    code,
                    name,
                    now,
                    now);
            regionIds.put(code, id);
        });
        Map<Item, Long> itemIds = itemIds(sample);
        itemIds.forEach((item, id) -> jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?)",
                id,
                item.categoryCode(),
                item.productCode(),
                item.varietyCode(),
                item.gradeCode(),
                item.unit(),
                item.productName(),
                item.varietyName(),
                item.gradeName(),
                now,
                now));

        Map<Market, Long> marketIds = new LinkedHashMap<>();
        for (Market market : sample.markets) {
            long id = marketIds.size() + 1L;
            jdbc.update(
                    "INSERT INTO price_source_market (id, region_id, market_code, market_code_status,"
                            + " source_market_name, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    id,
                    regionIds.get(market.regionCode()),
                    market.code(),
                    market.code() != null ? "CONFIRMED" : "UNKNOWN",
                    market.name(),
                    now,
                    now);
            marketIds.put(market, id);
        }

        List<Object[]> actuals = new ArrayList<>();
        List<Object[]> links = new ArrayList<>();
        for (Day day : sample.days) {
            long id = actuals.size() + 1L;
            long regionId = regionIds.get(day.regionCode());
            actuals.add(new Object[] {
                id,
                regionId,
                itemIds.get(day.item()),
                Date.valueOf(day.date()),
                day.status(),
                day.price(),
                day.markets().size(),
                day.dashCount(),
                FrozenRetailSample.RULE_VERSION,
                now,
                now
            });
            day.markets().forEach(m -> links.add(new Object[] {id, marketIds.get(m), regionId, now}));
        }
        jdbc.batchUpdate(
                "INSERT INTO price_daily_actual (id, region_id, item_id, price_date, status, price,"
                        + " valid_market_count, missing_market_count, calc_rule_version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                actuals);
        jdbc.batchUpdate(
                "INSERT INTO price_daily_actual_market (daily_actual_id, source_market_id, region_id, created_at)"
                        + " VALUES (?, ?, ?, ?)",
                links);
    }

    static Map<Item, Long> itemIds(FrozenRetailSample sample) {
        Map<Item, Long> ids = new LinkedHashMap<>();
        sample.items.forEach(item -> ids.put(item, ids.size() + 1L));
        return ids;
    }

    /** DB에 저장된 대표값을 {@link FrozenRetailSample#aggregateLines()}와 같은 줄로 읽는다. */
    static List<String> storedAggregateLines(JdbcTemplate jdbc) {
        Map<Long, TreeSet<String>> markets = new HashMap<>();
        jdbc.query(
                "SELECT l.daily_actual_id, COALESCE(m.market_code, CONCAT('UNKNOWN:', m.source_market_name))"
                        + " FROM price_daily_actual_market l JOIN price_source_market m ON m.id = l.source_market_id",
                rs -> {
                    markets.computeIfAbsent(rs.getLong(1), k -> new TreeSet<>()).add(rs.getString(2));
                });
        return jdbc.query(
                "SELECT a.id, r.source_region_code, i.category_code, i.product_code, i.variety_code, i.grade_code,"
                        + " i.unit, a.price_date, a.status, a.price, a.valid_market_count, a.missing_market_count"
                        + " FROM price_daily_actual a JOIN price_region r ON r.id = a.region_id"
                        + " JOIN price_item i ON i.id = a.item_id",
                (rs, n) -> String.join(
                        "|",
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        rs.getString(8),
                        rs.getString(9),
                        rs.getBigDecimal(10) == null ? "" : rs.getBigDecimal(10).toPlainString(),
                        rs.getString(11),
                        rs.getString(12),
                        String.join(";", markets.getOrDefault(rs.getLong(1), new TreeSet<>()))));
    }

    /** 지역 → 표본에 행이 있는 품목. 일회용 허용 목록과 I-1 기대값의 근거이며 운영 제공 목록이 아니다. */
    static List<Item> offeredItems(FrozenRetailSample sample, String regionCode) {
        return sample.items.stream()
                .filter(i -> sample.days.stream()
                        .anyMatch(d ->
                                d.regionCode().equals(regionCode) && d.item().equals(i)))
                .toList();
    }
}
