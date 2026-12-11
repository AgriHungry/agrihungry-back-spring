package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.load.MlServiceOutputs;
import com.agrihungry.price.load.PredictionLoadService;
import com.agrihungry.price.load.PriceLoadGate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
 * SCRUM-122: {@code prod} 게이트를 갖춘 설정으로 기동해 <b>예측만</b> 적재하고(적재 범위 설정 + 머리) 같은 앱의 I-4로 구간과 함께 읽는다. 카탈로그는 마이그레이션의
 * 초기 행, 산출물은 ML 코드가 만든 합성 값({@link MlServiceOutputs})이며 {@code data-origin=kamis}는 운영 게이트를 통과시키려는 선언일 뿐이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles({"test", "prod"})
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list",
            PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=D1_D7_D14_D28",
            PriceLoadGate.ENABLED_PROPERTY + "=true",
            PriceLoadGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=service-list",
            PriceLoadGate.PRODUCTION_APPROVAL_PROPERTY + "=TEST-APPROVAL-1"
        })
class ServiceForecastProductionIntegrationTest {

    private static final Path REPORTS = temporaryDirectory();

    @DynamicPropertySource
    static void inputs(DynamicPropertyRegistry registry) {
        registry.add(
                PriceLoadGate.MANIFEST_PROPERTY,
                () -> MlServiceOutputs.manifest().toString());
        registry.add("app.price.load.report-dir", REPORTS::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PredictionLoadService loader;

    @Autowired
    private MutableClock clock;

    @Test
    @DisplayName("기동 때 예측만 적재되고, I-4가 구간을 정수 원으로 내며, 같은 머리의 재실행은 무변경, 8일째에는 내지 않는다")
    void loadedAndServedWithInterval() throws Exception {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_prediction_result", Long.class))
                .isEqualTo(104);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                .isZero();
        assertThat(loader.loadManifest(MlServiceOutputs.manifest()).outcome())
                .isEqualTo(PredictionLoadService.Outcome.UNCHANGED);

        todayIs(LocalDate.of(2026, 11, 14));
        mockMvc.perform(get("/api/v1/price-predictions").param("region", "3111").param("itemId", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("KAMIS"))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.baseDate").value("2026-11-07"))
                .andExpect(jsonPath("$.generatedAt").value("2026-11-07T09:30:00+09:00"))
                .andExpect(jsonPath("$.modelVersion").value("synthetic-model-v1"))
                .andExpect(jsonPath("$.interval").value("D1_D7_D14_D28"))
                .andExpect(jsonPath(
                        "$.predictions[*].date", contains("2026-11-08", "2026-11-14", "2026-11-21", "2026-12-05")))
                .andExpect(jsonPath("$.predictions[0].price").value(2002))
                .andExpect(jsonPath("$.predictions[0].lowerBound").value(1901))
                .andExpect(jsonPath("$.predictions[0].upperBound").value(2202));
        // 점 없이 사유만 있는 시리즈는 결과가 없다.
        mockMvc.perform(get("/api/v1/price-predictions").param("region", "3911").param("itemId", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.predictions", hasSize(0)));

        todayIs(LocalDate.of(2026, 11, 15));
        mockMvc.perform(get("/api/v1/price-predictions").param("region", "3111").param("itemId", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.baseDate").value(nullValue()));
    }

    private void todayIs(LocalDate date) {
        clock.setTo(date.atTime(12, 0).atZone(ClockConfig.KST).toInstant());
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("service-forecast-production");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
