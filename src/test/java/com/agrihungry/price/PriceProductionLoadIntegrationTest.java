package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.load.PriceLoadGate;
import com.agrihungry.price.load.SyntheticFourItemSnapshot;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * {@code prod} 게이트를 갖춘 설정으로 전체 앱을 기동해 <b>기동 시 일회성 실측 적재</b>가 일어나고, 같은 앱의 {@code service-list} 조회 API(I-0~I-3)가 그 행을 읽는지
 * 실제 MySQL에서 본다. 카탈로그는 마이그레이션의 초기 행 그대로이고 제공 목록은 저장소의 승인된 파일이다. {@code test} 프로필은 접속 정보·시험용 비밀 값을 주려고
 * 함께 켠다. 표본은 <b>지어낸 값</b>({@link SyntheticFourItemSnapshot})이며 {@code data-origin=kamis}는 운영 게이트 조건을 통과시키려는 선언일 뿐이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles({"test", "prod"})
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list",
            PriceLoadGate.ENABLED_PROPERTY + "=true",
            PriceLoadGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=service-list",
            PriceLoadGate.PRODUCTION_APPROVAL_PROPERTY + "=TEST-APPROVAL-1",
            "app.price.load.actuals.calc-rule-version=SYNTHETIC_RULE_FOR_TEST"
        })
class PriceProductionLoadIntegrationTest {

    private static final Path WORK = temporaryDirectory();

    @DynamicPropertySource
    static void inputs(DynamicPropertyRegistry registry) {
        Path snapshot = SyntheticFourItemSnapshot.write(WORK.resolve("snapshot"));
        registry.add("app.price.load.actuals.snapshot-dir", snapshot::toString);
        registry.add("app.price.load.report-dir", () -> WORK.resolve("reports").toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    @Qualifier("priceLoadRunner")
    private ApplicationRunner loadRunner;

    @Test
    @DisplayName("기동 때 표본에 있는 목록 품목(양파·사과)만 적재되고 승인 값이 기록되며, 같은 입력의 재실행은 아무 행도 바꾸지 않는다")
    void loadedAtStartupAndRerunChangesNothing() throws Exception {
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', region_id, item_id, COUNT(*)) FROM price_daily_actual"
                                + " GROUP BY region_id, item_id ORDER BY region_id, item_id",
                        String.class))
                .containsExactly("101|101|2", "101|102|2", "102|101|2", "102|102|2");
        assertThat(jdbc.queryForList("SELECT source_market_name FROM price_source_market", String.class))
                .hasSize(3)
                .doesNotContain(SyntheticFourItemSnapshot.SKIPPED_ONLY_MARKET);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_item", Long.class))
                .isEqualTo((long) ServiceCatalogFixture.ITEMS.size());
        assertThat(reports())
                .isNotEmpty()
                .allSatisfy(r -> assertThat(r).contains("TEST-APPROVAL-1", "KAMIS", "service-list"));
        List<String> before = dump();

        loadRunner.run(new DefaultApplicationArguments());

        assertThat(dump()).isEqualTo(before);
        assertThat(reports()).anySatisfy(r -> assertThat(r.replace(" ", "")).contains("\"unchanged\":8"));
    }

    @Test
    @DisplayName("적재한 실측을 service-list 조회 API(I-0~I-3)로 읽는다")
    void readableThroughServiceList() throws Exception {
        mockMvc.perform(get("/api/v1/price-regions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$[*].regionCode", contains(ServiceCatalogFixture.REGION_CODES_IN_API_ORDER.toArray())));
        mockMvc.perform(get("/api/v1/items").param("region", "3214"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemId", contains(ServiceCatalogFixture.offeredIds("3214"))));
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "3214"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("KAMIS"))
                .andExpect(jsonPath("$.baseDate").value("2026-11-03"))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()))
                .andExpect(jsonPath("$.items[*].item.itemId", contains(101, 102)))
                .andExpect(jsonPath("$.items[0].price").value(1500))
                .andExpect(jsonPath("$.items[0].comparisonDate").value("2026-11-02"))
                .andExpect(jsonPath("$.items[0].changeAmount").value(400));
        mockMvc.perform(get("/api/v1/prices")
                        .param("region", "3214")
                        .param("itemId", "101")
                        .param("from", "2026-11-01")
                        .param("to", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unit").value("1kg"))
                .andExpect(jsonPath("$.prices[*].date", contains("2026-11-03", "2026-11-02")))
                .andExpect(jsonPath("$.prices[*].price", contains(1500, 1100)));
        // 표본에 없는 목록 안 지역은 행이 없다.
        mockMvc.perform(get("/api/v1/prices/latest").param("region", "3711"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value(nullValue()));
    }

    private List<String> dump() {
        List<String> lines = new ArrayList<>();
        for (String table : List.of(
                "price_daily_actual_market",
                "price_daily_actual",
                "price_source_market",
                "price_item",
                "price_region")) {
            jdbc.queryForList("SELECT * FROM " + table).stream()
                    .map(row -> table + row)
                    .sorted()
                    .forEach(lines::add);
        }
        return lines;
    }

    private static List<String> reports() {
        try (Stream<Path> files = Files.list(WORK.resolve("reports"))) {
            return files.filter(f -> f.getFileName().toString().endsWith("result.json"))
                    .map(f -> {
                        try {
                            return Files.readString(f, StandardCharsets.UTF_8);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("price-production-load");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
