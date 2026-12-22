package com.agrihungry.price.load;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class ForecastArtifactTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("ML이 만든 합성 산출물: 점이 있는 시리즈만, 소수 넷째 자리 십진 값")
    void readsMlArtifact() {
        ForecastArtifact artifact = ForecastArtifact.read(MlSyntheticOutputs.artifact());

        assertThat(artifact.baseDate).isEqualTo(LocalDate.of(2026, 11, 7));
        assertThat(artifact.points())
                .extracting(p -> p.series().region() + "|" + p.horizonDays() + "|" + p.targetDate() + "|"
                        + p.price().toPlainString())
                .containsExactly(
                        "3211|1|2026-11-08|2200.0000",
                        "3211|7|2026-11-14|2200.0000",
                        "3211|14|2026-11-21|2200.0000",
                        "3211|28|2026-12-05|2200.0000");
    }

    /** ML {@code price-db-adapter-mapping.md} §6.2의 경계 표. */
    @ParameterizedTest
    @CsvSource({
        "3.0, 3.0000",
        "1234.56785, 1234.5679",
        "1234.56784, 1234.5678",
        "5e-05, 0.0001",
        "9999999999.99994, 9999999999.9999"
    })
    @DisplayName("W5: HALF_UP 소수 넷째 자리")
    void quantizes(String raw, String stored) {
        assertThat(ForecastArtifact.amount(new BigDecimal(raw), null)).isEqualTo(new BigDecimal(stored));
    }

    @ParameterizedTest
    @CsvSource({
        "0.0, PREDICTION_NONPOSITIVE",
        "-12.5, PREDICTION_NONPOSITIVE",
        "4e-05, PREDICTION_ROUNDS_NONPOSITIVE",
        "9999999999.99995, PREDICTION_OUT_OF_RANGE",
        "1e30, PREDICTION_OUT_OF_RANGE"
    })
    @DisplayName("W5: 거부하는 값")
    void rejectsAmounts(String raw, String code) {
        assertThatThrownBy(() -> ForecastArtifact.amount(new BigDecimal(raw), null))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    static Stream<Arguments> rejected() {
        return Stream.of(
                edit("PREDICTION_NONPOSITIVE", "\"predicted_price\": 2200.0", "\"predicted_price\": 0"),
                edit("PREDICTION_NOT_FINITE", "\"predicted_price\": 2200.0", "\"predicted_price\": \"2200\""),
                edit("PREDICTION_NOT_FINITE", "\"predicted_price\": 2200.0", "\"predicted_price\": null"),
                edit("ARTIFACT_INVALID", "\"predicted_price\": 2200.0", "\"predicted_price\": NaN"),
                edit("UNVALIDATED_BOUND_PRESENT", "\"lower_bound\": null", "\"lower_bound\": 2100.0"),
                edit("UNVALIDATED_HORIZON", "\"horizon_days\": 1,", "\"horizon_days\": 2,"),
                edit("DUPLICATE_PREDICTION", "\"horizon_days\": 7,", "\"horizon_days\": 1,"),
                edit("TARGET_DATE_MISMATCH", "\"2026-11-08\"", "\"2026-11-09\""),
                edit(
                        "PREDICTION_IN_NON_PRODUCING_SCOPE",
                        "\"scope\": \"SUPPORTED\",\n      \"source_region_code\": \"3211\"",
                        "\"scope\": \"HELD\",\n      \"source_region_code\": \"3211\""),
                edit("UNSUPPORTED_ARTIFACT", "\"model_version\": null", "\"model_version\": \"x\""),
                edit("UNSUPPORTED_ARTIFACT", "OFFLINE_PROVISIONAL_NOT_FOR_SERVICE", "SERVICE"),
                edit("UNSUPPORTED_ARTIFACT", "\"artifact_schema\": 1", "\"artifact_schema\": 2"),
                edit("INVALID_DATE", "\"base_date\": \"2026-11-07\"", "\"base_date\": \"20261107\""));
    }

    private static Arguments edit(String code, String old, String replacement) {
        return Arguments.of(code, old, replacement);
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("rejected")
    @DisplayName("다른 모양·검증되지 않은 값의 산출물은 거부")
    void rejects(String code, String old, String replacement) {
        Path file = MlSyntheticOutputs.artifact(dir.resolve("a.json"), json -> replaceFirst(json, old, replacement));

        assertThatThrownBy(() -> ForecastArtifact.read(file).points())
                .isInstanceOfSatisfying(PriceLoadException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    @DisplayName("예측 점이 하나도 없는 산출물은 배치를 만들 수 없다")
    void noPoints() {
        Path file = dir.resolve("empty.json");
        MlSyntheticOutputs.write(
                file,
                "{\"artifact_schema\":1,\"artifact_id\":\"scrum70-offline-forecast-v1\","
                        + "\"status\":\"OFFLINE_PROVISIONAL_NOT_FOR_SERVICE\",\"generated_at\":null,\"interval\":null,"
                        + "\"model\":{\"model_version\":null},\"base_date\":\"2026-11-07\","
                        + "\"series\":[{\"predictions\":[]}]}");

        assertThatThrownBy(() -> ForecastArtifact.read(file))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("NO_PREDICTION_POINTS"));
    }
}
