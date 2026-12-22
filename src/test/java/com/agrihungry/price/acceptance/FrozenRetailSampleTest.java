package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 표본 검증·집계(Docker 불필요). 입력은 모두 합성이다({@link SyntheticSnapshot}). */
class FrozenRetailSampleTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("중앙값·MISSING·행 없음·UNKNOWN 시장을 그대로 모은다")
    void aggregatesWithoutFillingOrMerging() {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(dir);

        FrozenRetailSample sample = load(synthetic);

        assertThat(sample.marketRows).isEqualTo(synthetic.pins.marketRows());
        assertThat(sample.dashRows).isEqualTo(synthetic.pins.dashRows());
        assertThat(sample.days).hasSize(6);
        assertThat(FrozenRetailSample.digest(sample.aggregateLines())).isEqualTo(synthetic.pins.aggregateSha256());
        assertThat(sample.markets)
                .filteredOn(m -> m.code() == null)
                .singleElement()
                .satisfies(m -> assertThat(m.name()).isEqualTo(SyntheticSnapshot.UNKNOWN_MARKET));
    }

    @Test
    @DisplayName("고정한 해시와 다른 파일은 거부한다: 수정한 CSV, 실제 표본 핀에 넣은 합성 표본")
    void refusesUnpinnedBytes() throws IOException {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(dir);

        assertThatThrownBy(() -> FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, Pins.SCRUM39))
                .hasMessage("SHA256_MISMATCH:manifest.json");

        Files.writeString(synthetic.snapshotDir.resolve("market_rows.csv"), "\r\n", StandardOpenOption.APPEND);
        assertThatThrownBy(() -> load(synthetic)).hasMessage("SHA256_MISMATCH:market_rows.csv");
    }

    @Test
    @DisplayName("실제 표본 고정값은 manifest 해시로만 고르고, 고정하지 않은 manifest는 거부한다")
    void selectsRealSamplePinsByManifestOnly() {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(dir);

        assertThat(Pins.REAL_SAMPLES).extracting(Pins::manifestSha256).doesNotHaveDuplicates();
        assertThat(Pins.REAL_SAMPLES).allSatisfy(p -> assertThat(p.from()).isBefore(p.to()));
        assertThatThrownBy(() -> Pins.realSampleFor(synthetic.snapshotDir)).hasMessage("SHA256_MISMATCH:manifest.json");
        assertThatThrownBy(
                        () -> FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, Pins.SCRUM77_20261204))
                .hasMessage("SHA256_MISMATCH:manifest.json");
    }

    @Test
    @DisplayName("소매 원천 선언이 아니면 해시가 맞아도 거부한다")
    void refusesNonRetailSource() {
        SyntheticSnapshot synthetic =
                SyntheticSnapshot.write(dir, "WHOLESALE", UnaryOperator.identity(), UnaryOperator.identity());

        assertThatThrownBy(() -> load(synthetic)).hasMessage("SOURCE_NOT_KAMIS_RETAIL");
    }

    @Test
    @DisplayName("표본 행이 원본 응답의 같은 위치 행과 다르면 거부한다")
    void refusesRowThatDiffersFromRawResponse() {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(
                dir, "RETAIL", UnaryOperator.identity(), body -> body.replace("\"5,000\"", "\"5,001\""));

        assertThatThrownBy(() -> load(synthetic)).hasMessage("ROW_DOES_NOT_MATCH_SOURCE");
    }

    @Test
    @DisplayName("카탈로그에 없는 시장에 코드를 붙이면 거부한다")
    void refusesInventedMarketCode() {
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(
                dir,
                "RETAIL",
                csv -> csv.replace("\"\",\"UNKNOWN\"", "\"9910009\",\"OFFICIAL_TABLE\""),
                UnaryOperator.identity());

        assertThatThrownBy(() -> load(synthetic)).hasMessage("MARKET_CODE_NOT_FROM_CATALOG");
    }

    private static FrozenRetailSample load(SyntheticSnapshot synthetic) {
        return FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, synthetic.pins);
    }
}
