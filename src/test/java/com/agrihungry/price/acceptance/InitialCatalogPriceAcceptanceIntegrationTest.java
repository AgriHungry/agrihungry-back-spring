package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.ServiceCatalogFixture;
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
 * 실제 표본 인수 테스트는 표본이 없는 환경에서 건너뛰므로, 표본의 지역·품목이 마이그레이션 초기 행과 겹치는 경로를 <b>합성</b> 가격으로 CI에서 본다. 지역코드와
 * 품목 식별 값만 초기 카탈로그와 같고 가격은 지어낸 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            "app.price.read-api.availability.regions.3211=101,102",
            "app.price.read-api.availability.regions.3214=101"
        })
class InitialCatalogPriceAcceptanceIntegrationTest extends AbstractFrozenRetailPriceAcceptance {

    @TempDir
    Path dir;

    @Override
    protected PriceDataOrigin declaredOrigin() {
        return PriceDataOrigin.SYNTHETIC;
    }

    @Test
    @DisplayName("초기 행과 같은 지역·품목의 표본은 101·102를 다시 쓰고 I-0~I-3이 기대값과 같다")
    void sampleOnInitialCatalog() throws Exception {
        SyntheticSnapshot synthetic = SyntheticSnapshot.writeOnInitialCatalog(dir);
        FrozenRetailSample sample = FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, synthetic.pins);
        assertThat(FrozenRetailSeeder.itemIds(sample).values())
                .containsExactly(ServiceCatalogFixture.ONION.id(), ServiceCatalogFixture.APPLE.id());

        accept(sample, synthetic.pins);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_item", Long.class))
                .isEqualTo((long) ServiceCatalogFixture.ITEMS.size());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_region", Long.class))
                .isEqualTo((long) ServiceCatalogFixture.REGIONS.size());
    }
}
