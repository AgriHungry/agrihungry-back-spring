package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.price.acceptance.PriceDemoServer.DemoData;
import com.agrihungry.price.domain.PriceDataOrigin;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 시연 서버가 어떤 자료를 어떤 출처로 선언하는지. Docker 없이 돈다. */
class PriceDemoServerDataTest {

    @Test
    @DisplayName("표본 경로가 없으면 합성 자료이고 SYNTHETIC으로만 선언한다")
    void noPaths_synthetic() throws IOException {
        DemoData data = PriceDemoServer.load(Map.of());

        assertThat(data.origin()).isEqualTo(PriceDataOrigin.SYNTHETIC);
        assertThat(data.sample().regions.values()).allMatch(name -> name.startsWith("합성"));
        assertThat(data.sample().items).allMatch(item -> item.productName().startsWith("합성"));
    }

    @Test
    @DisplayName("표본 경로를 하나만 주면 합성으로 넘어가지 않고 실패한다")
    void onePath_fails(@TempDir Path dir) {
        assertThatThrownBy(() -> PriceDemoServer.load(Map.of(PriceDemoServer.SNAPSHOT_DIR, dir.toString())))
                .hasMessage("SET_BOTH_SAMPLE_PATHS_OR_NEITHER");
        assertThatThrownBy(() -> PriceDemoServer.load(Map.of(PriceDemoServer.RUN_DIR, dir.toString())))
                .hasMessage("SET_BOTH_SAMPLE_PATHS_OR_NEITHER");
    }

    @Test
    @DisplayName("고정 해시와 다른 파일(KAMIS 형식의 합성 표본 포함)은 실제 표본으로 받지 않는다")
    void pathsWithOtherBytes_rejected(@TempDir Path dir) {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(dir);

        assertThatThrownBy(() -> PriceDemoServer.load(Map.of(
                        PriceDemoServer.SNAPSHOT_DIR,
                        synthetic.snapshotDir.toString(),
                        PriceDemoServer.RUN_DIR,
                        synthetic.runDir.toString())))
                .hasMessage("SHA256_MISMATCH:manifest.json");
    }

    @Test
    @DisplayName("없는 경로를 주면 실패한다")
    void missingFiles_fail(@TempDir Path dir) {
        assertThatThrownBy(() -> PriceDemoServer.load(Map.of(
                        PriceDemoServer.SNAPSHOT_DIR,
                        dir.resolve("none").toString(),
                        PriceDemoServer.RUN_DIR,
                        dir.resolve("none").toString())))
                .hasCauseInstanceOf(NoSuchFileException.class);
    }

    @Test
    @DisplayName("합성 자료의 안내는 FE 합성 모드를 켜게 하고 CORS 대체 설정 이름을 알린다")
    void banner_synthetic() throws IOException {
        String banner = banner(PriceDemoServer.load(Map.of()));

        assertThat(banner)
                .contains("source=SYNTHETIC", "NOT KAMIS prices")
                .contains("AGRIHUNGRY_DEV_SYNTHETIC_PRICE=true")
                .contains("set APP_CORS_ALLOWED_ORIGINS before start")
                .doesNotContain("source=KAMIS", "AGRIHUNGRY_DEV_SYNTHETIC_PRICE=false");
    }

    @Test
    @DisplayName("KAMIS 선언의 안내는 FE 합성 모드를 끄게 하고 이용 조건 미확인 경고를 유지한다")
    void banner_kamis() throws IOException {
        // 안내 문구만 본다. 자료는 합성이고 실제 표본은 읽지 않는다.
        DemoData synthetic = PriceDemoServer.load(Map.of());
        String banner = banner(new DemoData(synthetic.sample(), synthetic.pins(), PriceDataOrigin.KAMIS));

        assertThat(banner)
                .contains("source=KAMIS", "NOT current prices")
                .contains("terms are unverified. Do not deploy, expose, record or share.")
                .contains("AGRIHUNGRY_DEV_SYNTHETIC_PRICE=false", "never --host")
                .doesNotContain("AGRIHUNGRY_DEV_SYNTHETIC_PRICE=true", "source=SYNTHETIC");
    }

    private static String banner(DemoData data) {
        return PriceDemoServer.banner(data, "http://127.0.0.1:18080", "run", "http://localhost:5173");
    }

    @Test
    @DisplayName("포트는 지정이 없으면 18080")
    void port() {
        assertThat(PriceDemoServer.port(Map.of())).isEqualTo(18080);
        assertThat(PriceDemoServer.port(Map.of(PriceDemoServer.PORT, "19001"))).isEqualTo(19001);
    }
}
