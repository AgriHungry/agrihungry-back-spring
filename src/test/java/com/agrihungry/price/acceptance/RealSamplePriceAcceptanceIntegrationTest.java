package com.agrihungry.price.acceptance;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 실제 고정 표본({@link Pins#REAL_SAMPLES}: {@code scrum39_20261130_market_v1}, {@code scrum77_20261204_market_v1})의 인수 재현(opt-in).
 * 표본은 {@code manifest.json} 해시로 고른다. 표본을 가진 사람이 자기 PC의 일회용 컨테이너에서만 돌린다. 표본은 git에 없고 재배포
 * 조건이 확인되지 않아 저장소·CI에 올리지 않으므로 CI에서는 <b>건너뛴다</b>. 표본 경로를 줬는데 Docker가 없으면 건너뛰지 않고 실패한다.
 *
 * <p>절차: {@code docs/verification/SCRUM-77-frozen-retail-price-acceptance.md}.
 */
@EnabledIfEnvironmentVariable(named = RealSamplePriceAcceptanceIntegrationTest.SNAPSHOT_DIR, matches = ".+")
@Testcontainers
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            // 일회용 DB 전용 허용 목록: 표본의 5개 지역 × 4개 품목. 양파·사과는 초기 카탈로그의 101·102, 1·2는 표본의 나머지 두 품목(이 DB에서만 뜻이 있음).
            // 운영·팀 승인 목록이 아니다.
            "app.price.read-api.availability.regions.3211=1,2,101,102",
            "app.price.read-api.availability.regions.3214=1,2,101,102",
            "app.price.read-api.availability.regions.3311=1,2,101,102",
            "app.price.read-api.availability.regions.3511=1,2,101,102",
            "app.price.read-api.availability.regions.3711=1,2,101,102"
        })
class RealSamplePriceAcceptanceIntegrationTest extends AbstractFrozenRetailPriceAcceptance {

    static final String SNAPSHOT_DIR = "PRICE_ACCEPTANCE_SNAPSHOT_DIR";
    static final String RUN_DIR = "PRICE_ACCEPTANCE_RUN_DIR";

    @Override
    protected PriceDataOrigin declaredOrigin() {
        return PriceDataOrigin.KAMIS;
    }

    @Test
    @DisplayName("실제 소매 고정 표본: 적재한 대표값과 I-0~I-3 응답이 ML 집계로 따로 계산한 기대값과 같다")
    void frozenRetailSampleRoundTrip() throws Exception {
        String runDir = System.getenv(RUN_DIR);
        FrozenRetailSample.require(runDir != null && !runDir.isBlank(), RUN_DIR + "_REQUIRED");

        Path snapshotDir = Path.of(System.getenv(SNAPSHOT_DIR));
        Pins pins = Pins.realSampleFor(snapshotDir);
        accept(FrozenRetailSample.load(snapshotDir, Path.of(runDir), pins), pins);
    }
}
