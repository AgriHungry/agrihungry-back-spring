package com.agrihungry.price;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.service.ConfiguredRegionItemAvailability;
import com.agrihungry.price.service.RegionItemAvailability;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * I-0~I-3을 실제 MySQL(Flyway 가격 스키마)·보안 체인으로 끝까지 검증한다. 카탈로그·실측은 모두 <b>합성 값</b>이며(실제 KAMIS 값 아님) 테스트가 넣고 비운다.
 *
 * <p>지역 A(9001, 활성)의 배추(1포기) 시계열: 11-15 TRADED 3700 · 11-16 행 없음 · 11-17 MISSING · 11-18 COLLECTION_FAILED · 11-19 행 없음 · 11-20
 * TRADED 3800.5. 같은 지역 배추(10개)는 11-19 TRADED 9000 한 건뿐. 지역 C(9003, 활성)는 실측 없음. 지역 B(9002)와 품목 무는 비활성.
 *
 * <p>API는 기본 꺼짐이라 test 프로필에서 스위치를 <b>명시적으로 켠다</b>. 조합 제공 여부는 테스트가 setUp에서 주입하는 <b>합성 허용 목록</b>이다(운영 목록 아님, 팀 승인 조합 아님).
 * 지역 9001은 배추 1포기·10개(+비활성 무), 지역 9003은 배추 1포기만 제공한다. 켜진 상태의 결과는 계약 확정을 뜻하지 않는다. 꺼진 기본 동작은 PriceApiDefaultOffIntegrationTest가 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {PriceReadApiGate.ENABLED_PROPERTY + "=true", PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic"
        })
class PriceApiIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final List<String> TABLES = List.of(
            "price_prediction_result",
            "price_prediction_batch",
            "price_daily_actual_market",
            "price_daily_actual",
            "price_source_market",
            "price_item",
            "price_region");

    /** 합성 허용 목록을 setUp에서 바꿔 끼우는 대역. itemId는 적재 때 생성되므로 정적 설정으로는 줄 수 없다. */
    private static final AtomicReference<RegionItemAvailability> ALLOWED = new AtomicReference<>();

    @TestConfiguration
    static class SyntheticAvailabilityConfig {
        @Bean
        @Primary
        RegionItemAvailability syntheticAvailability() {
            return new RegionItemAvailability() {
                @Override
                public List<ItemRow> itemsIn(RegionRow region) {
                    return ALLOWED.get().itemsIn(region);
                }

                @Override
                public boolean isAvailable(RegionRow region, ItemRow item) {
                    return ALLOWED.get().isAvailable(region, item);
                }
            };
        }
    }

    @Autowired
    private PriceCatalogJdbcRepository catalog;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    private long regionA;
    private long cabbage;
    private long cabbage10;
    private long radish;

    @BeforeEach
    void setUp() {
        clean();
        regionA = region("9001", "합성지역A", true);
        region("9002", "합성지역B", false);
        region("9003", "합성지역C", true);
        cabbage = item("211", "1포기", "배추", true);
        cabbage10 = item("211", "10개", "배추", true);
        radish = item("231", "1개", "무", false);
        // 합성 허용 목록: 9001={배추1포기, 배추10개, 무(비활성)}, 9003={배추1포기}. 9002(비활성 지역)도 목록에 넣어 무시됨을 본다.
        ALLOWED.set(new ConfiguredRegionItemAvailability(
                catalog,
                Map.of(
                        "9001", Set.of(cabbage, cabbage10, radish),
                        "9002", Set.of(cabbage),
                        "9003", Set.of(cabbage))));

        actual(regionA, cabbage, "2026-11-15", "TRADED", "3700.0000", 2, 0, null);
        actual(regionA, cabbage, "2026-11-17", "MISSING", null, 0, 2, null);
        actual(regionA, cabbage, "2026-11-18", "COLLECTION_FAILED", null, 0, 0, "synthetic-run-1");
        actual(regionA, cabbage, "2026-11-20", "TRADED", "3800.5000", 2, 0, null);
        actual(regionA, cabbage10, "2026-11-19", "TRADED", "9000.0000", 1, 0, null);
        // 비활성 품목의 행은 어디에도 나오면 안 된다(기준일도 바꾸지 않아야 함).
        actual(regionA, radish, "2026-11-25", "TRADED", "1500.0000", 1, 0, null);
    }

    @AfterEach
    void clean() {
        TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
    }

    // ------------------------------------------------------------------ I-0

    @Test
    @DisplayName("I-0: 활성 지역만 지역코드 오름차순, 코드는 문자열")
    void regions_activeOnly() throws Exception {
        mockMvc.perform(get("/api/v1/price-regions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].regionCode", contains("9001", "9003")))
                .andExpect(jsonPath("$[0].name").value("합성지역A"));
    }

    @Test
    @DisplayName("I-0: 카탈로그가 비어 있으면 []")
    void regions_empty() throws Exception {
        clean();
        mockMvc.perform(get("/api/v1/price-regions")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    // ------------------------------------------------------------------ I-1

    @Test
    @DisplayName("I-1: 활성 지역의 활성 품목만 itemId 오름차순, 단위가 다르면 다른 itemId")
    void items_byRegion() throws Exception {
        mockMvc.perform(get("/api/v1/items").param("region", "9001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemId", contains((int) cabbage, (int) cabbage10)))
                .andExpect(jsonPath("$[0].name").value("배추"))
                .andExpect(jsonPath("$[0].kind").value("가을"))
                .andExpect(jsonPath("$[0].grade").value("상품"))
                .andExpect(jsonPath("$[0].unit").value("1포기"))
                .andExpect(jsonPath("$[1].unit").value("10개"));
    }

    @Test
    @DisplayName("I-1: region 생략은 활성 제공 지역들의 합집합(중복 없이 itemId 오름차순, 비활성 품목 제외)")
    void items_union() throws Exception {
        mockMvc.perform(get("/api/v1/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemId", contains((int) cabbage, (int) cabbage10)));
    }

    @Test
    @DisplayName("I-1: 지역마다 다른 제공 목록(9003은 배추 1포기만)")
    void items_differentPerRegion() throws Exception {
        mockMvc.perform(get("/api/v1/items").param("region", "9003"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemId", contains((int) cabbage)));
    }

    @Test
    @DisplayName("I-1: 미존재·비활성 지역은 404 REGION_NOT_FOUND")
    void items_unknownRegion() throws Exception {
        mockMvc.perform(get("/api/v1/items").param("region", "9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REGION_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/items").param("region", "9002"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REGION_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ I-2

    @Test
    @DisplayName("I-2: 기준일은 제공 품목의 최신 행 날짜, 그날 행이 있는 품목만 담고 D33 비교는 MISSING·실패·행 없음을 건너뛴다")
    void latest_overview() throws Exception {
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "9001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.region").value("9001"))
                .andExpect(jsonPath("$.baseDate").value("2026-11-20"))
                .andExpect(jsonPath("$.source").value("SYNTHETIC"))
                .andExpect(jsonPath("$.priceType").value("RETAIL"))
                .andExpect(jsonPath("$.currency").value("KRW"))
                .andExpect(jsonPath("$", hasKey("collectedAt")))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].item.itemId").value(cabbage))
                .andExpect(jsonPath("$.items[0].item.name").value("배추"))
                .andExpect(jsonPath("$.items[0].unit").value("1포기"))
                .andExpect(jsonPath("$.items[0].price").value(3801))
                .andExpect(jsonPath("$.items[0].status").value("TRADED"))
                .andExpect(jsonPath("$.items[0].comparisonDate").value("2026-11-15"))
                .andExpect(jsonPath("$.items[0].changeAmount").value(101))
                .andExpect(jsonPath("$.items[0].changeRate").value(2.7));
    }

    @Test
    @DisplayName("I-2: 실측이 없는 활성 지역은 baseDate·collectedAt null, items []")
    void latest_noHistory() throws Exception {
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "9003"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasKey("baseDate")))
                .andExpect(jsonPath("$.baseDate").value(nullValue()))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("I-2: 비활성 지역은 404")
    void latest_inactiveRegion() throws Exception {
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "9002"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REGION_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ I-3

    @Test
    @DisplayName("I-3: 기간 안의 행만 날짜 내림차순, 행 없는 날은 채우지 않고 latest는 기간과 무관")
    void series_rangeAndLatest() throws Exception {
        mockMvc.perform(series(cabbage, "9001", "2026-11-16", "2026-11-19"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.itemId").value(cabbage))
                .andExpect(jsonPath("$.unit").value("1포기"))
                .andExpect(jsonPath("$.prices[*].date", contains("2026-11-18", "2026-11-17")))
                .andExpect(jsonPath("$.prices[0].status").value("COLLECTION_FAILED"))
                .andExpect(jsonPath("$.prices[0].price").value(nullValue()))
                .andExpect(jsonPath("$.prices[1].status").value("MISSING"))
                .andExpect(jsonPath("$.prices[1].price").value(nullValue()))
                .andExpect(jsonPath("$.latest.date").value("2026-11-20"))
                .andExpect(jsonPath("$.latest.price").value(3801))
                .andExpect(jsonPath("$.latest.comparisonDate").value("2026-11-15"))
                .andExpect(jsonPath("$.latest.changeAmount").value(101));
    }

    @Test
    @DisplayName("I-3: 기간 양끝 포함")
    void series_inclusiveBounds() throws Exception {
        mockMvc.perform(series(cabbage, "9001", "2026-11-15", "2026-11-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prices[*].date", contains("2026-11-15")))
                .andExpect(jsonPath("$.prices[0].price").value(3700));
        mockMvc.perform(series(cabbage, "9001", "2026-11-15", "2026-11-20"))
                .andExpect(
                        jsonPath("$.prices[*].date", contains("2026-11-20", "2026-11-18", "2026-11-17", "2026-11-15")));
    }

    @Test
    @DisplayName("I-3: 단위가 다른 item끼리는 비교하지 않는다(직전 유효가 없으면 비교 3필드 null)")
    void series_otherUnitNotCompared() throws Exception {
        mockMvc.perform(series(cabbage10, "9001", "2026-11-01", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latest.price").value(9000))
                .andExpect(jsonPath("$.latest.comparisonDate").value(nullValue()))
                .andExpect(jsonPath("$.latest.changeAmount").value(nullValue()))
                .andExpect(jsonPath("$.latest.changeRate").value(nullValue()));
    }

    @Test
    @DisplayName("I-3: 자료가 없는 유효 조합은 latest null, prices []")
    void series_noData() throws Exception {
        mockMvc.perform(series(cabbage, "9003", "2026-11-01", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasKey("latest")))
                .andExpect(jsonPath("$.latest").value(nullValue()))
                .andExpect(jsonPath("$.prices", hasSize(0)))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()));
    }

    @Test
    @DisplayName("I-3: 존재하고 활성이지만 그 지역이 제공하지 않는 조합은 404 ITEM_NOT_AVAILABLE_IN_REGION")
    void series_unsupportedCombination() throws Exception {
        mockMvc.perform(series(cabbage10, "9003", "2026-11-01", "2026-11-30"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_AVAILABLE_IN_REGION"));
    }

    @Test
    @DisplayName("I-3: 지역 → 품목 순 오류. 비활성·미존재 품목은 ITEM_NOT_FOUND")
    void series_errors() throws Exception {
        mockMvc.perform(series(99_999, "9999", "2026-11-01", "2026-11-02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REGION_NOT_FOUND"));
        mockMvc.perform(series(99_999, "9001", "2026-11-01", "2026-11-02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        mockMvc.perform(series(radish, "9001", "2026-11-01", "2026-11-02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        mockMvc.perform(series(cabbage, "9001", "2026-11-02", "2026-11-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[0].field").value("from"));
    }

    @Test
    @DisplayName("공개 API: 잘못된 Bearer가 있어도 200(공개 경로는 인증 실패를 기록만 한다)")
    void publicRoute_invalidBearer_ok() throws Exception {
        mockMvc.perform(get("/api/v1/price-regions").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isOk());
        mockMvc.perform(series(cabbage, "9001", "2026-11-15", "2026-11-15")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ helpers

    private static MockHttpServletRequestBuilder series(long itemId, String region, String from, String to) {
        return get("/api/v1/prices")
                .param("itemId", String.valueOf(itemId))
                .param("region", region)
                .param("from", from)
                .param("to", to);
    }

    private long region(String code, String name, boolean active) {
        return insert(
                "price_region",
                Map.of(
                        "source_region_code", code,
                        "name", name,
                        "active", active,
                        "created_at", NOW,
                        "updated_at", NOW));
    }

    private long item(String productCode, String unit, String productName, boolean active) {
        return insert(
                "price_item",
                Map.ofEntries(
                        Map.entry("category_code", "200"),
                        Map.entry("product_code", productCode),
                        Map.entry("variety_code", "01"),
                        Map.entry("grade_code", "04"),
                        Map.entry("unit", unit),
                        Map.entry("product_name", productName),
                        Map.entry("variety_name", "가을"),
                        Map.entry("grade_name", "상품"),
                        Map.entry("active", active),
                        Map.entry("created_at", NOW),
                        Map.entry("updated_at", NOW)));
    }

    private void actual(
            long region,
            long item,
            String date,
            String status,
            String price,
            int valid,
            int missing,
            String collectionRef) {
        jdbc.update(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,"
                        + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'SYNTHETIC_TEST_V0', ?, ?, ?)",
                region,
                item,
                LocalDate.parse(date),
                status,
                price == null ? null : new BigDecimal(price),
                valid,
                missing,
                collectionRef,
                NOW,
                NOW);
    }

    private long insert(String table, Map<String, Object> values) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(values)
                .longValue();
    }
}
