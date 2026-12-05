package com.agrihungry.price;

import static com.agrihungry.price.ServiceCatalogFixture.APPLE;
import static com.agrihungry.price.ServiceCatalogFixture.ONION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.post.catalog.ConfigItemCatalog;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.service.RegionItemAvailability;
import com.agrihungry.price.service.ServiceItemList;
import com.agrihungry.price.service.ServiceListRegionItemAvailability;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 마이그레이션 초기 카탈로그와 서비스 제공 목록으로 {@code prod} 게이트를 켠 전체 앱의 I-0~I-3을 실제 MySQL에서 본다. {@code test} 프로필은 접속 정보·시험용
 * 비밀 값을 주려고 함께 켠다. 실측 값은 모두 <b>지어낸 값</b>이며 KAMIS 값이 아니다. {@code data-origin=kamis}는 운영 게이트 조건을 통과시키려는 선언일 뿐
 * 자료의 근거가 아니다. 저장소의 목록은 {@code pending}이라 {@code prod}가 거부하므로 승인 상태만 바꾼 테스트용 목록을 빈으로 넣는다. 초기 카탈로그 행은 지우지
 * 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles({"test", "prod"})
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list"
        })
class PriceServiceListIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class ApprovedList {

        @Bean
        ServiceItemList approvedServiceList() {
            return ServiceCatalogFixture.approvedList();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PriceCatalogJdbcRepository catalog;

    @Autowired
    private RegionItemAvailability availability;

    @Autowired
    private ItemCatalog postCatalog;

    @BeforeEach
    @AfterEach
    void removeSyntheticRows() {
        jdbc.update("DELETE FROM price_daily_actual");
        jdbc.update("DELETE FROM price_item WHERE category_code = '900'");
        jdbc.update("DELETE FROM price_region WHERE source_region_code = '9001'");
    }

    @Test
    @DisplayName("마이그레이션 뒤의 카탈로그는 정해진 ID·원천 값·이름과 정확히 같고 모두 활성이며 시각은 KST 벽시계다")
    void seededCatalog() {
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', id, source_region_code, name, active) FROM price_region ORDER BY id",
                        String.class))
                .containsExactlyElementsOf(ServiceCatalogFixture.REGIONS.stream()
                        .map(r -> r.id() + "|" + r.code() + "|" + r.name() + "|1")
                        .toList());
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, grade_code, unit,"
                                + " product_name, variety_name, grade_name, active) FROM price_item ORDER BY id",
                        String.class))
                .containsExactly("101|200|245|00|04|1kg|양파|양파|상품|1", "102|400|411|05|04|10개|사과|후지|상품|1");
        assertThat(jdbc.queryForObject(
                        "SELECT description FROM flyway_schema_history WHERE version = '202612051000' AND success = 1",
                        String.class))
                .isEqualTo("seed service price catalog");
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        assertThat(jdbc.queryForList(
                        "SELECT created_at FROM price_region UNION ALL SELECT updated_at FROM price_region"
                                + " UNION ALL SELECT created_at FROM price_item"
                                + " UNION ALL SELECT updated_at FROM price_item",
                        LocalDateTime.class))
                .hasSize(14)
                .allSatisfy(at -> assertThat(at).isBetween(now.minus(1, ChronoUnit.HOURS), now.plusMinutes(5)));
    }

    @Test
    @DisplayName("I-0·I-1: 다섯 지역, 지역마다 101·102, 지역 미지정은 합집합. 목록 밖의 활성 지역·품목은 제공하지 않는다")
    void regionsAndItems() throws Exception {
        assertThat(availability).isInstanceOf(ServiceListRegionItemAvailability.class);
        mockMvc.perform(get("/api/v1/price-regions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].regionCode", contains("3211", "3214", "3311", "3511", "3711")))
                .andExpect(jsonPath("$[*].name", contains("춘천", "강릉", "청주", "전주", "포항")));
        syntheticItem();
        syntheticRegion();
        for (var region : ServiceCatalogFixture.REGIONS) {
            mockMvc.perform(get("/api/v1/items").param("region", region.code()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].itemId", contains(101, 102)))
                    .andExpect(jsonPath("$[*].name", contains("양파", "사과")))
                    .andExpect(jsonPath("$[*].kind", contains("양파", "후지")))
                    .andExpect(jsonPath("$[*].grade", contains("상품", "상품")))
                    .andExpect(jsonPath("$[*].unit", contains("1kg", "10개")));
        }
        mockMvc.perform(get("/api/v1/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemId", contains(101, 102)));
        mockMvc.perform(get("/api/v1/items").param("region", "9001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("I-2·I-3: 101·102의 합성 실측을 읽고, 저장 행이 없는 목록 안 조합은 200 latest null, prices []")
    void latestAndSeries() throws Exception {
        actual("3211", ONION.id(), "2026-11-02", "1000.0000");
        actual("3211", ONION.id(), "2026-11-04", "1100.0000");
        actual("3211", APPLE.id(), "2026-11-04", "5000.0000");

        mockMvc.perform(get("/api/v1/prices/latest").param("region", "3211"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("KAMIS"))
                .andExpect(jsonPath("$.baseDate").value("2026-11-04"))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()))
                .andExpect(jsonPath("$.items[*].item.itemId", contains(101, 102)))
                .andExpect(jsonPath("$.items[0].price").value(1100))
                .andExpect(jsonPath("$.items[0].comparisonDate").value("2026-11-02"))
                .andExpect(jsonPath("$.items[0].changeAmount").value(100))
                .andExpect(jsonPath("$.items[1].price").value(5000));
        mockMvc.perform(series("3211", ONION.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.name").value("양파"))
                .andExpect(jsonPath("$.unit").value("1kg"))
                .andExpect(jsonPath("$.latest.price").value(1100))
                .andExpect(jsonPath("$.prices[*].date", contains("2026-11-04", "2026-11-02")));
        mockMvc.perform(series("3711", APPLE.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latest").value(nullValue()))
                .andExpect(jsonPath("$.prices", hasSize(0)));
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "3711"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value(nullValue()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("목록 밖 조합은 404, 없는 지역·품목은 각 코드, 라벨 없는 I-4는 503, 게시글 품목은 설정 카탈로그 그대로")
    void outsideTheList() throws Exception {
        syntheticItem();
        syntheticRegion();

        expect(series("3211", 900), 404, "ITEM_NOT_AVAILABLE_IN_REGION");
        expect(series("9001", ONION.id()), 404, "ITEM_NOT_AVAILABLE_IN_REGION");
        expect(series("9999", ONION.id()), 404, "REGION_NOT_FOUND");
        expect(series("3211", 103), 404, "ITEM_NOT_FOUND");
        expect(
                get("/api/v1/price-predictions").param("region", "3211").param("itemId", "101"),
                503,
                "PRICE_API_UNAVAILABLE");
        assertThat(postCatalog).isInstanceOf(ConfigItemCatalog.class);
    }

    @Test
    @DisplayName("실제 DB 카탈로그가 목록과 달라지면 서비스 목록 구현은 만들어지지 않는다")
    void startupVerificationAgainstDatabase() {
        ServiceItemList list = ServiceItemList.bundled();
        new ServiceListRegionItemAvailability(catalog, list);
        jdbc.update("UPDATE price_item SET unit = '1KG' WHERE id = 101");
        try {
            assertThatThrownBy(() -> new ServiceListRegionItemAvailability(catalog, list))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("일치하지 않습니다");
        } finally {
            jdbc.update("UPDATE price_item SET unit = '1kg' WHERE id = 101");
        }
        jdbc.update("UPDATE price_region SET source_region_code = '3712' WHERE id = 105");
        try {
            assertThatThrownBy(() -> new ServiceListRegionItemAvailability(catalog, list))
                    .hasMessageContaining("'3711'");
        } finally {
            jdbc.update("UPDATE price_region SET source_region_code = '3711' WHERE id = 105");
        }
    }

    private void expect(MockHttpServletRequestBuilder request, int expected, String code) throws Exception {
        mockMvc.perform(request)
                .andExpect(status().is(expected))
                .andExpect(jsonPath("$.code").value(code));
    }

    private static MockHttpServletRequestBuilder series(String region, long itemId) {
        return get("/api/v1/prices")
                .param("region", region)
                .param("itemId", String.valueOf(itemId))
                .param("from", "2026-11-01")
                .param("to", "2026-11-30");
    }

    /** 목록 밖의 활성 지역. */
    private void syntheticRegion() {
        jdbc.update("INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                + " VALUES (9001, '9001', '합성지역', TRUE, NOW(6), NOW(6))");
    }

    /** 목록 밖의 활성 품목. */
    private void syntheticItem() {
        jdbc.update("INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit,"
                + " product_name, variety_name, grade_name, active, created_at, updated_at)"
                + " VALUES (900, '900', '901', '01', '04', '1개', '합성품목', '합성품종', '합성등급', TRUE, NOW(6), NOW(6))");
    }

    private void actual(String region, long item, String date, String price) {
        assertThat(jdbc.update(
                        "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price,"
                                + " valid_market_count, missing_market_count, calc_rule_version, created_at, updated_at)"
                                + " SELECT id, ?, ?, 'TRADED', ?, 1, 0, 'SYNTHETIC_TEST_V0', NOW(6), NOW(6)"
                                + " FROM price_region WHERE source_region_code = ?",
                        item,
                        LocalDate.parse(date),
                        new BigDecimal(price),
                        region))
                .isEqualTo(1);
    }
}
