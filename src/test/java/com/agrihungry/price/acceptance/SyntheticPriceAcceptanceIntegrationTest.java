package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * CI에서 도는 격리 검증: <b>합성</b> 표본을 인수 절차(검증 → 일회용 MySQL 적재 → I-0~I-3 대조)에 그대로 통과시킨다. 통과는 절차와 API 경로의 근거일 뿐 실제
 * 소매가의 근거가 아니다. 실제 표본은 {@link RealSamplePriceAcceptanceIntegrationTest}.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            // 합성 허용 목록(운영 목록 아님). 지역 9102는 품목 1만 제공한다.
            "app.price.read-api.availability.regions.9101=1,2",
            "app.price.read-api.availability.regions.9102=1"
        })
class SyntheticPriceAcceptanceIntegrationTest extends AbstractFrozenRetailPriceAcceptance {

    @TempDir
    Path dir;

    @Override
    protected PriceDataOrigin declaredOrigin() {
        return PriceDataOrigin.SYNTHETIC;
    }

    @Test
    @DisplayName("합성 표본: 적재한 대표값과 I-0~I-3 응답이 손으로 계산한 기대값과 같다")
    void syntheticSampleRoundTrip() throws Exception {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(dir);

        accept(FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, synthetic.pins), synthetic.pins);

        mockMvc.perform(get("/api/v1/prices")
                        .param("region", "9102")
                        .param("itemId", "2")
                        .param("from", "2026-11-01")
                        .param("to", "2026-11-30"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_AVAILABLE_IN_REGION"));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM price_daily_actual WHERE collection_ref IS NOT NULL", Long.class))
                .isZero();
    }
}
