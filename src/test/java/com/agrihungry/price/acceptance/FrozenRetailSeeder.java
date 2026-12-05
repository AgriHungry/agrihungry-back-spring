package com.agrihungry.price.acceptance;

import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.acceptance.FrozenRetailSample.Day;
import com.agrihungry.price.acceptance.FrozenRetailSample.Item;
import com.agrihungry.price.acceptance.FrozenRetailSample.Market;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 검증된 표본을 <b>일회용</b> MySQL(Flyway 가격 스키마)에 넣는다. 인수 테스트와 {@link PriceDemoServer}가 같이 쓰는 테스트 코드이며 서비스 적재기가 아니다.
 *
 * <p>마이그레이션이 넣은 초기 카탈로그({@link ServiceCatalogFixture})는 그대로 쓴다. 표본의 지역코드나 품목 코드·단위가 초기 행과 같으면 그 ID를 쓰고(이름도 같아야
 * 한다), 나머지만 1부터 새 ID로 넣는다. 새로 넣은 ID는 이 일회용 DB에서만 뜻이 있다. 수집 시각은 넣지 않고 {@code collection_ref}는 NULL이다.
 * {@code created_at}·{@code updated_at}은 이 적재 시각이다. 시장 관측일은 {@code -} 행 포함 여부가 미결(적재 매핑 A2)이라 NULL로 둔다.
 */
final class FrozenRetailSeeder {

    private static final List<String> DATA_TABLES = List.of(
            "price_prediction_result",
            "price_prediction_batch",
            "price_daily_actual_market",
            "price_daily_actual",
            "price_source_market");

    private FrozenRetailSeeder() {}

    /** 가격 자료 테이블이 비어 있고 카탈로그가 초기 행 그대로가 아니면 멈춘다. */
    static void requireInitialState(JdbcTemplate jdbc) {
        for (String table : DATA_TABLES) {
            FrozenRetailSample.require(
                    jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class) == 0L,
                    "PRICE_TABLE_NOT_EMPTY:" + table);
        }
        List<String> regions = jdbc.queryForList(
                "SELECT CONCAT_WS('|', id, source_region_code, name, active) FROM price_region ORDER BY id",
                String.class);
        FrozenRetailSample.require(
                regions.equals(ServiceCatalogFixture.REGIONS.stream()
                        .map(r -> r.id() + "|" + r.code() + "|" + r.name() + "|1")
                        .toList()),
                "PRICE_CATALOG_NOT_INITIAL:price_region");
        List<String> items = jdbc.queryForList(
                "SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active) FROM price_item ORDER BY id",
                String.class);
        FrozenRetailSample.require(
                items.equals(ServiceCatalogFixture.ITEMS.stream()
                        .map(i -> String.join(
                                "|",
                                Long.toString(i.id()),
                                i.categoryCode(),
                                i.productCode(),
                                i.varietyCode(),
                                i.gradeCode(),
                                i.unit(),
                                i.productName(),
                                i.varietyName(),
                                i.gradeName(),
                                "1"))
                        .toList()),
                "PRICE_CATALOG_NOT_INITIAL:price_item");
    }

    /** {@link #seed}가 넣은 행만 지워 초기 상태로 되돌린다. */
    static void deleteSeeded(JdbcTemplate jdbc) {
        DATA_TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
        // 새로 넣은 ID는 1부터라 초기 ID(101~)보다 작다.
        jdbc.update("DELETE FROM price_item WHERE id < ?", ServiceCatalogFixture.ONION.id());
        jdbc.update(
                "DELETE FROM price_region WHERE id < ?",
                ServiceCatalogFixture.REGIONS.getFirst().id());
    }

    static void seed(JdbcTemplate jdbc, FrozenRetailSample sample) {
        requireInitialState(jdbc);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Asia/Seoul")));

        Map<String, Long> regionIds = new HashMap<>();
        long nextRegion = 1;
        for (var region : sample.regions.entrySet()) {
            var initial = ServiceCatalogFixture.REGIONS.stream()
                    .filter(r -> r.code().equals(region.getKey()))
                    .findFirst();
            if (initial.isPresent()) {
                FrozenRetailSample.require(
                        initial.get().name().equals(region.getValue()), "INITIAL_REGION_NAME_MISMATCH");
                regionIds.put(region.getKey(), initial.get().id());
                continue;
            }
            long id = nextRegion++;
            jdbc.update(
                    "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                            + " VALUES (?, ?, ?, TRUE, ?, ?)",
                    id,
                    region.getKey(),
                    region.getValue(),
                    now,
                    now);
            regionIds.put(region.getKey(), id);
        }
        Map<Item, Long> itemIds = itemIds(sample);
        itemIds.forEach((item, id) -> {
            var initial = initialItem(item);
            if (initial.isPresent()) {
                FrozenRetailSample.require(
                        initial.get().productName().equals(item.productName())
                                && initial.get().varietyName().equals(item.varietyName())
                                && initial.get().gradeName().equals(item.gradeName()),
                        "INITIAL_ITEM_NAME_MISMATCH");
                return;
            }
            jdbc.update(
                    "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit,"
                            + " product_name, variety_name, grade_name, active, created_at, updated_at)"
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
                    now);
        });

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

    /** 초기 카탈로그에 있는 품목은 그 ID, 나머지는 run 카탈로그 순서로 1부터. */
    static Map<Item, Long> itemIds(FrozenRetailSample sample) {
        Map<Item, Long> ids = new LinkedHashMap<>();
        long next = 1;
        for (Item item : sample.items) {
            var initial = initialItem(item);
            ids.put(item, initial.isPresent() ? initial.get().id() : next++);
        }
        return ids;
    }

    private static Optional<ServiceCatalogFixture.Item> initialItem(Item item) {
        return ServiceCatalogFixture.ITEMS.stream()
                .filter(i -> i.categoryCode().equals(item.categoryCode())
                        && i.productCode().equals(item.productCode())
                        && i.varietyCode().equals(item.varietyCode())
                        && i.gradeCode().equals(item.gradeCode())
                        && i.unit().equals(item.unit()))
                .findFirst();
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
        Map<Item, Long> ids = itemIds(sample);
        return sample.items.stream()
                .filter(i -> sample.days.stream()
                        .anyMatch(d ->
                                d.regionCode().equals(regionCode) && d.item().equals(i)))
                .sorted(Comparator.comparing(ids::get))
                .toList();
    }
}
