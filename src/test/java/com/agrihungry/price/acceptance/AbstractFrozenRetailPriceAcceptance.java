package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.agrihungry.price.acceptance.FrozenRetailSample.Day;
import com.agrihungry.price.acceptance.FrozenRetailSample.Item;
import com.agrihungry.price.acceptance.FrozenRetailSample.Market;
import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검증된 표본을 <b>일회용</b> MySQL(Flyway 가격 스키마)에 넣고 I-0~I-3 응답을 대조하는 공통 절차. 하위 클래스가 DB와 지역별 허용 목록(설정)을 준다.
 *
 * <p>넣는 {@code price_item.id}는 run 카탈로그 순서의 1, 2, …로 이 일회용 DB에서만 뜻이 있다(팀 공통 itemId 아님). 수집 시각은 넣지 않고 {@code collection_ref}는
 * NULL이다. {@code created_at}·{@code updated_at}은 이 적재 시각이다. 시장 관측일은 {@code -} 행 포함 여부가 미결(적재 매핑 A2)이라 NULL로 둔다.
 */
abstract class AbstractFrozenRetailPriceAcceptance {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> TABLES = List.of(
            "price_daily_actual_market", "price_daily_actual", "price_source_market", "price_item", "price_region");

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbc;

    private boolean seeded;

    @AfterEach
    void removeSeededRows() {
        if (seeded) {
            TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
        }
    }

    /** 적재 → DB 대조 → API 대조. */
    protected void accept(FrozenRetailSample sample, Pins pins) throws Exception {
        assertThat(sample.marketRows).isEqualTo(pins.marketRows());
        assertThat(sample.dashRows).isEqualTo(pins.dashRows());
        assertThat(sample.days.stream().filter(d -> d.price() != null)).hasSize(pins.tradedDays());
        assertThat(sample.days.stream().filter(d -> d.price() == null)).hasSize(pins.missingDays());
        assertThat(FrozenRetailSample.digest(sample.aggregateLines())).isEqualTo(pins.aggregateSha256());

        seed(sample);
        assertThat(FrozenRetailSample.digest(storedAggregateLines()))
                .as("DB에 저장된 대표값이 표본의 대표값과 같다")
                .isEqualTo(pins.aggregateSha256());
        assertThat(FrozenRetailSample.digest(apiLines(sample, pins)))
                .as("I-2·I-3 응답이 따로 계산한 기대값과 같다")
                .isEqualTo(pins.apiSha256());
    }

    private void seed(FrozenRetailSample sample) {
        for (String table : TABLES) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class))
                    .as("빈 일회용 DB에만 적재한다: %s", table)
                    .isZero();
        }
        seeded = true;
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

    private static Map<Item, Long> itemIds(FrozenRetailSample sample) {
        Map<Item, Long> ids = new LinkedHashMap<>();
        sample.items.forEach(item -> ids.put(item, ids.size() + 1L));
        return ids;
    }

    private List<String> storedAggregateLines() {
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

    /** I-0·I-1은 바로 대조하고, I-2·I-3의 값은 {@code S|L|O|OI} 줄로 모은다. */
    private List<String> apiLines(FrozenRetailSample sample, Pins pins) throws Exception {
        Map<Item, Long> itemIds = itemIds(sample);
        Map<Long, Item> byId = new HashMap<>();
        itemIds.forEach((item, id) -> byId.put(id, item));
        List<String> lines = new ArrayList<>();

        List<String> regions = new ArrayList<>();
        json(get("/api/v1/price-regions"))
                .forEach(r -> regions.add(
                        r.get("regionCode").asString() + "=" + r.get("name").asString()));
        assertThat(regions)
                .containsExactlyElementsOf(sample.regions.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .toList());

        for (String region : sample.regions.keySet()) {
            List<Item> offered = sample.items.stream()
                    .filter(i -> sample.days.stream()
                            .anyMatch(d ->
                                    d.regionCode().equals(region) && d.item().equals(i)))
                    .toList();
            List<String> listed = new ArrayList<>();
            json(get("/api/v1/items").param("region", region))
                    .forEach(i -> listed.add(String.join(
                            "|",
                            i.get("itemId").asString(),
                            i.get("name").asString(),
                            i.get("kind").asString(),
                            i.get("grade").asString(),
                            i.get("unit").asString())));
            assertThat(listed)
                    .containsExactlyElementsOf(offered.stream()
                            .map(i -> String.join(
                                    "|",
                                    itemIds.get(i).toString(),
                                    i.productName(),
                                    i.varietyName(),
                                    i.gradeName(),
                                    i.unit()))
                            .toList());

            JsonNode overview = json(get("/api/v1/prices/latest").param("region", region));
            assertProvenanceFields(overview);
            lines.add("O|" + region + "|" + value(overview, "baseDate"));
            for (JsonNode row : overview.get("items")) {
                Item item = byId.get(row.get("item").get("itemId").asLong());
                assertThat(value(row, "unit")).isEqualTo(item.unit());
                lines.add("OI|" + region + "|" + item.codes() + "|" + priced(row) + "|" + compared(row));
            }

            for (Item item : offered) {
                JsonNode series = json(get("/api/v1/prices")
                        .param("region", region)
                        .param("itemId", itemIds.get(item).toString())
                        .param("from", pins.from().toString())
                        .param("to", pins.to().toString()));
                assertProvenanceFields(series);
                assertThat(value(series, "unit")).isEqualTo(item.unit());
                String prefix = "|" + region + "|" + item.codes() + "|";
                for (JsonNode row : series.get("prices")) {
                    lines.add("S" + prefix + value(row, "date") + "|" + priced(row));
                }
                JsonNode latest = series.get("latest");
                lines.add("L" + prefix + value(latest, "date") + "|" + priced(latest) + "|" + compared(latest));
            }
        }
        return lines;
    }

    /** {@code source}·{@code priceType}은 코드의 고정 상수라 원천 증거가 아니다(증거는 표본 검증 사슬). 수집 시각은 저장 위치가 없어 null이어야 한다. */
    private static void assertProvenanceFields(JsonNode body) {
        assertThat(value(body, "source")).isEqualTo("KAMIS");
        assertThat(value(body, "priceType")).isEqualTo("RETAIL");
        assertThat(value(body, "currency")).isEqualTo("KRW");
        assertThat(body.has("collectedAt")).isTrue();
        assertThat(body.get("collectedAt").isNull()).isTrue();
    }

    private static String priced(JsonNode row) {
        return value(row, "status") + "|" + value(row, "price");
    }

    private static String compared(JsonNode row) {
        JsonNode rate = row.get("changeRate");
        return value(row, "comparisonDate")
                + "|"
                + value(row, "changeAmount")
                + "|"
                + (rate.isNull() ? "" : rate.decimalValue().setScale(1).toPlainString());
    }

    /** 키는 있어야 하고, null은 빈 문자열. */
    private static String value(JsonNode node, String field) {
        JsonNode value = node.get(field);
        assertThat(value).as(field).isNotNull();
        return value.isNull() ? "" : value.asString();
    }

    protected JsonNode json(MockHttpServletRequestBuilder request) throws Exception {
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
