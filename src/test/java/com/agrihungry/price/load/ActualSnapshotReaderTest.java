package com.agrihungry.price.load;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.agrihungry.price.load.ActualSnapshotReader.Day;
import com.agrihungry.price.load.ActualSnapshotReader.Market;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ActualSnapshotReaderTest {

    private final ActualSnapshotReader reader = new ActualSnapshotReader();

    @TempDir
    Path dir;

    private static String line(Day d) {
        return String.join(
                "|",
                d.date().toString(),
                d.status(),
                d.price() == null ? "" : d.price().toPlainString(),
                Integer.toString(d.markets().size()),
                Integer.toString(d.dashCount()),
                String.join(";", d.markets().stream().map(Market::code).toList()));
    }

    @Test
    @DisplayName("ML이 만든 합성 표본: -만 있는 날은 MISSING, 일부 -는 TRADED, 원천 행 없는 날은 만들지 않음")
    void readsMlSnapshot() {
        var snapshot = reader.read(MlSyntheticOutputs.snapshot());

        assertThat(snapshot.rows()).isEqualTo(5);
        assertThat(snapshot.days().stream().map(ActualSnapshotReaderTest::line))
                .containsExactly(
                        "2026-11-02|TRADED|2000|1|0|0320001",
                        "2026-11-03|TRADED|2100|1|0|0320001",
                        "2026-11-05|MISSING||0|1|",
                        "2026-11-06|TRADED|2200|1|1|0320001");
    }

    @Test
    @DisplayName("짝수 시장의 중앙값은 반올림하지 않고, UNKNOWN 시장은 코드 없는 별도 시장")
    void evenMedianAndUnknownMarket() {
        Path edited = MlSyntheticOutputs.snapshot(
                dir,
                csv -> replaceFirst(
                        csv,
                        "2026-11-06,VALID,,DASH,1kg,KINDNAME,MATCH,MATCH,0321100,OFFICIAL_TABLE,NULL_PRICE",
                        "2026-11-06,VALID,2201,VALID,1kg,KINDNAME,MATCH,MATCH,,UNKNOWN,OBSERVATION"));

        Day day = reader.read(edited).days().getLast();

        assertThat(day.price()).isEqualByComparingTo("2200.5");
        assertThat(day.dashCount()).isZero();
        assertThat(day.markets()).containsExactlyInAnyOrder(new Market("중앙", "0320001"), new Market("춘천", null));
    }

    static Stream<Arguments> rejectedRows() {
        String first = "2026-11-02,VALID,2000,VALID,1kg,KINDNAME,MATCH,MATCH,0320001,OFFICIAL_TABLE,OBSERVATION";
        return Stream.of(
                row("INVALID_DATE", first, first.replace("2026-11-02", "2026/11/02")),
                row("INVALID_DATE", first, first.replace("2026-11-02", "2026-11-31")),
                row("DATE_OUT_OF_REQUEST_RANGE", first, first.replace("2026-11-02", "2026-11-09")),
                row("NONPOSITIVE_PRICE", first, first.replace(",2000,", ",0,")),
                row("VALID_WITHOUT_INTEGER_PRICE", first, first.replace(",2000,", ",2000.5,")),
                row("VALID_WITHOUT_INTEGER_PRICE", first, first.replace(",2000,", ",-2000,")),
                row("PRICE_OUT_OF_RANGE", first, first.replace(",2000,", ",10000000000,")),
                row(
                        "DASH_WITH_PRICE",
                        first,
                        first.replace("VALID,1kg", "DASH,1kg").replace("OBSERVATION", "NULL_PRICE")),
                row("UNKNOWN_PRICE_STATUS", first, first.replace("VALID,1kg", "EMPTY,1kg")),
                row("DISPOSITION_PRICE_STATUS_MISMATCH", first, first.replace("OBSERVATION", "NULL_PRICE")),
                row("NOT_ACCEPTED_DISPOSITION", first, first.replace("OBSERVATION", "QUARANTINE_INVALID_PRICE")),
                row("UNIT_MISMATCH", first, first.replace("KINDNAME,MATCH", "KINDNAME,MISMATCH")),
                row("INVALID_UNIT", first, first.replace(",1kg,", ",,")),
                row("UNKNOWN_MARKET_WITH_CODE", first, first.replace("OFFICIAL_TABLE", "UNKNOWN")),
                row("INVALID_MARKET_CODE", first, first.replace(",0320001,", ",,")),
                row("BAD_MARKET_CODE_STATUS", first, first.replace("OFFICIAL_TABLE", "CONFIRMED")),
                row("INVALID_REGION_CODE", ",3211,200,245,", ",32x1,200,245,"),
                row("CONVERT_KG_NOT_N", ",04,N,2026-11-02", ",04,Y,2026-11-02"),
                row("NOT_MARKET_ROW", ",MARKET,", ",SOURCE_AVERAGE,"),
                row("DUPLICATE_MARKET_DAY", "2026-11-03,VALID,2100", "2026-11-02,VALID,2100"),
                row("MISSING_COLUMNS", "price_krw,", "price,"));
    }

    private static Arguments row(String code, String old, String replacement) {
        return Arguments.of(code, old, replacement);
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("rejectedRows")
    @DisplayName("ML 집계의 중단 조건과 컬럼 범위: 고치지 않고 입력 전체를 거부")
    void rejectsRows(String code, String old, String replacement) {
        Path edited = MlSyntheticOutputs.snapshot(dir, csv -> replaceFirst(csv, old, replacement));

        PriceLoadException failure = catchThrowableOfType(PriceLoadException.class, () -> reader.read(edited));

        assertThat(failure.code()).isEqualTo(code);
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getMessage()).doesNotContain("2000", "2100", "10000000000");
    }

    @Test
    @DisplayName("manifest와 CSV가 맞지 않거나 잘린 표본, 다른 원천은 거부")
    void rejectsBrokenSnapshot() {
        Path checksum = MlSyntheticOutputs.snapshot(dir.resolve("checksum"), csv -> csv);
        MlSyntheticOutputs.write(
                checksum.resolve("market_rows.csv"),
                MlSyntheticOutputs.read(checksum.resolve("market_rows.csv")) + "\n");
        Path truncated = MlSyntheticOutputs.snapshot(dir.resolve("truncated"), csv -> csv);
        MlSyntheticOutputs.write(
                truncated.resolve("manifest.json"),
                replaceFirst(
                        MlSyntheticOutputs.read(truncated.resolve("manifest.json")),
                        "\"market_rows\":5",
                        "\"market_rows\":6"));
        Path wholesale = MlSyntheticOutputs.snapshot(dir.resolve("wholesale"), csv -> csv);
        MlSyntheticOutputs.write(
                wholesale.resolve("manifest.json"),
                replaceFirst(MlSyntheticOutputs.read(wholesale.resolve("manifest.json")), "RETAIL", "WHOLESALE"));

        assertCode(checksum, "CHECKSUM_MISMATCH");
        assertCode(truncated, "ROW_COUNT_MISMATCH");
        assertCode(wholesale, "SOURCE_NOT_KAMIS_RETAIL");
        assertCode(dir.resolve("absent"), "SNAPSHOT_FILES_MISSING");
    }

    private void assertCode(Path snapshot, String code) {
        assertThatThrownBy(() -> reader.read(snapshot))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    @DisplayName("CSV: 따옴표·쉼표 필드를 읽고 마지막 줄바꿈이 없으면 거부")
    void csv() {
        assertThat(ActualSnapshotReader.csv("a,b\n\"x \"\"y\"\", z\",\n"))
                .containsExactly(List.of("a", "b"), List.of("x \"y\", z", ""));
        assertThatThrownBy(() -> ActualSnapshotReader.csv("a,b\n1,2")).isInstanceOf(PriceLoadException.class);
    }
}
