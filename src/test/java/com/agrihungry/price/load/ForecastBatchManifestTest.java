package com.agrihungry.price.load;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** SCRUM-71 v2 머리({@code forecast-batch.json})의 읽기와 거부(DB 없음). */
class ForecastBatchManifestTest {

    private static final String LABEL = "D1_D7_D14_D28";

    @TempDir
    Path dir;

    private Path batch(UnaryOperator<String> manifestEdit) {
        return MlSyntheticOutputs.forecastBatch(dir.resolve("batch"), body -> body, manifestEdit);
    }

    @Test
    @DisplayName("머리의 값과 v1 몸통: 네 horizon 모두 같은 라벨, 해시는 몸통 바이트 그대로")
    void readsManifest() throws IOException {
        Path file = batch(json -> json);

        ForecastBatchManifest manifest = ForecastBatchManifest.read(file);

        assertThat(manifest.request)
                .isEqualTo(new PredictionLoadService.Request(
                        "test-batch-v2",
                        "test-model",
                        LocalDateTime.of(2026, 11, 7, 9, 30, 0, 123_456_000),
                        Map.of(1, LABEL, 7, LABEL, 14, LABEL, 28, LABEL)));
        assertThat(manifest.evaluationId).isEqualTo("test-evaluation-1");
        assertThat(manifest.artifact.baseDate).isEqualTo(LocalDate.of(2026, 11, 7));
        byte[] body = Files.readAllBytes(dir.resolve("batch/forecast_artifact.json"));
        assertThat(manifest.artifact.sha256).isEqualTo(PriceLoadInputs.sha256(body));
        assertThat(body).isEqualTo(Files.readAllBytes(MlSyntheticOutputs.artifact()));
        assertThat(manifest.manifestSha256).isEqualTo(PriceLoadInputs.sha256(Files.readAllBytes(file)));
        assertThat(manifest.artifact.points())
                .extracting(p -> p.horizonDays() + "|" + p.targetDate())
                .containsExactly("1|2026-11-08", "7|2026-11-14", "14|2026-11-21", "28|2026-12-05");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "2026-11-07T09:30:00",
                "2026-11-07T09:30:00.1",
                "2026-11-07T09:30:00.123456",
                "2026-11-07T23:59:59.000001"
            })
    @DisplayName("generated_at: offset 없는 KST 벽시계, 소수 초 0~6자리")
    void acceptsGeneratedAt(String raw) {
        Path file = batch(json -> replaceFirst(json, "\"2026-11-07T09:30:00.123456\"", "\"" + raw + "\""));

        assertThat(ForecastBatchManifest.read(file).request.generatedAt()).isEqualTo(LocalDateTime.parse(raw));
    }

    @Test
    @DisplayName("식별자 길이 상한: batch_key·model_version 64자, evaluation_id 128자, 마침표·밑줄·하이픈")
    void acceptsLongestIds() {
        String key = "K" + "a._-".repeat(15) + "abc";
        String evaluation = "E" + "9".repeat(127);
        Path file = batch(json -> replaceFirst(
                replaceFirst(
                        replaceFirst(json, "\"test-batch-v2\"", "\"" + key + "\""),
                        "\"test-model\"",
                        "\"" + key + "\""),
                "\"test-evaluation-1\"",
                "\"" + evaluation + "\""));

        ForecastBatchManifest manifest = ForecastBatchManifest.read(file);

        assertThat(key).hasSize(64);
        assertThat(manifest.request.batchKey()).isEqualTo(key);
        assertThat(manifest.request.modelVersion()).isEqualTo(key);
        assertThat(manifest.evaluationId).isEqualTo(evaluation);
    }

    static Stream<Arguments> rejectedManifests() {
        return Stream.of(
                // 모양
                edit("MANIFEST_INVALID", "\"artifact_schema\": 2,", "\"artifact_schema\": 2"),
                edit("MANIFEST_INVALID", "{\n", "[{\n"),
                edit("MANIFEST_INVALID", "\"artifact_schema\": 2,", "\"artifact_schema\": 2, \"artifact_schema\": 2,"),
                edit("MANIFEST_INVALID", "\"test-evaluation-1\"\n}", "\"test-evaluation-1\"\n} {}"),
                edit("MANIFEST_INVALID", "\"test-evaluation-1\"\n}", "\"test-evaluation-1\"\n} 1"),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"0999-11-07T09:30:00\""),
                edit("UNSUPPORTED_MANIFEST", "  \"evaluation_id\": \"test-evaluation-1\"\n", "  \"x\": \"y\"\n"),
                edit(
                        "UNSUPPORTED_MANIFEST",
                        "\"evaluation_id\": \"test-evaluation-1\"\n",
                        "\"evaluation_id\": \"test-evaluation-1\",\n  \"status\": \"OK\"\n"),
                edit("UNSUPPORTED_MANIFEST", ",\n  \"evaluation_id\": \"test-evaluation-1\"\n", "\n"),
                edit("UNSUPPORTED_MANIFEST", "\"artifact_schema\": 2", "\"artifact_schema\": 1"),
                edit("UNSUPPORTED_MANIFEST", "\"artifact_schema\": 2", "\"artifact_schema\": \"2\""),
                edit("UNSUPPORTED_MANIFEST", "\"artifact_schema\": 2", "\"artifact_schema\": 2.0"),
                edit("UNSUPPORTED_MANIFEST", "agrihungry-forecast-batch-v2", "agrihungry-forecast-batch-v1"),
                edit("UNSUPPORTED_MANIFEST", "\"D1_D7_D14_D28\"", "\"d1_d7_d14_d28\""),
                edit("UNSUPPORTED_MANIFEST", "\"D1_D7_D14_D28\"", "\"DAY\""),
                edit("UNSUPPORTED_MANIFEST", "\"test-batch-v2\"", "12345"),
                edit("UNSUPPORTED_MANIFEST", "\"test-evaluation-1\"", "null"),
                // 경로: 이름이 정확히 같아야 하며 폴더를 벗어나지 않는다
                edit("UNSUPPORTED_MANIFEST", "\"forecast_artifact.json\"", "\"../batch/forecast_artifact.json\""),
                edit("UNSUPPORTED_MANIFEST", "\"forecast_artifact.json\"", "\"./forecast_artifact.json\""),
                edit("UNSUPPORTED_MANIFEST", "\"forecast_artifact.json\"", "\"/tmp/forecast_artifact.json\""),
                edit("UNSUPPORTED_MANIFEST", "\"forecast_artifact.json\"", "\"FORECAST_ARTIFACT.JSON\""),
                // 식별자: ASCII, 첫 글자 영숫자, 다듬지 않음
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"\""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\" test-batch-v2\""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"test-batch-v2 \""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"-test\""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"test/batch\""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"배치\""),
                edit("INVALID_BATCH_KEY", "\"test-batch-v2\"", "\"" + "k".repeat(65) + "\""),
                edit("INVALID_MODEL_VERSION", "\"test-model\"", "\"model\\n\""),
                edit("INVALID_MODEL_VERSION", "\"test-model\"", "\"" + "m".repeat(65) + "\""),
                edit("INVALID_EVALUATION_ID", "\"test-evaluation-1\"", "\"\""),
                edit("INVALID_EVALUATION_ID", "\"test-evaluation-1\"", "\"" + "e".repeat(129) + "\""),
                edit("INVALID_EVALUATION_ID", "\"test-evaluation-1\"", "\".hidden\""),
                // 시각·날짜
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07T09:30:00+09:00\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07T09:30:00Z\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07T09:30:00.1234567\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07T09:30\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07 09:30:00\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-02-30T09:30:00\""),
                edit("INVALID_GENERATED_AT", "\"2026-11-07T09:30:00.123456\"", "\"2026-11-07T24:00:00\""),
                edit("INVALID_DATE", "\"base_date\": \"2026-11-07\"", "\"base_date\": \"2026-11-7\""),
                edit("BASE_DATE_MISMATCH", "\"base_date\": \"2026-11-07\"", "\"base_date\": \"2026-11-06\""),
                // 해시: 소문자 64자, 몸통 바이트와 같아야 한다
                digest("INVALID_FORECAST_SHA256", String::toUpperCase),
                digest("INVALID_FORECAST_SHA256", d -> d.substring(1)),
                digest("INVALID_FORECAST_SHA256", d -> "sha256:" + d),
                digest("FORECAST_DIGEST_MISMATCH", d -> (d.charAt(0) == '0' ? "1" : "0") + d.substring(1)));
    }

    private static Arguments edit(String code, String old, String replacement) {
        return Arguments.of(code, (UnaryOperator<String>) json -> replaceFirst(json, old, replacement));
    }

    private static Arguments digest(String code, UnaryOperator<String> change) {
        return Arguments.of(code, (UnaryOperator<String>) json -> {
            int at = json.indexOf("\"forecast_sha256\": \"") + "\"forecast_sha256\": \"".length();
            String digest = json.substring(at, at + 64);
            return json.substring(0, at) + change.apply(digest) + json.substring(at + 64);
        });
    }

    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("rejectedManifests")
    @DisplayName("머리의 모양·식별자·시각·경로·해시가 하나라도 틀리면 거부")
    void rejects(String code, UnaryOperator<String> manifestEdit) {
        Path file = batch(manifestEdit);

        assertThatThrownBy(() -> ForecastBatchManifest.read(file))
                .isInstanceOfSatisfying(PriceLoadException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    @DisplayName("몸통이 머리를 만든 뒤 바뀌면(한 바이트) 해시 불일치")
    void bodyChangedAfterManifest() throws IOException {
        Path file = batch(json -> json);
        Path body = dir.resolve("batch/forecast_artifact.json");
        String changed = replaceFirst(
                Files.readString(body, StandardCharsets.UTF_8),
                "\"predicted_price\": 2200.0",
                "\"predicted_price\": 2200.1");
        Files.writeString(body, changed, StandardCharsets.UTF_8);

        assertCode(file, "FORECAST_DIGEST_MISMATCH");
    }

    static Stream<Arguments> rejectedBodies() {
        return Stream.of(
                // 몸통은 v1 그대로여야 한다: 해시가 맞아도 모양·의미 검사는 v1과 같다
                Arguments.of("UNSUPPORTED_ARTIFACT", "OFFLINE_PROVISIONAL_NOT_FOR_SERVICE", "SERVICE_APPROVED"),
                Arguments.of("UNSUPPORTED_ARTIFACT", "\"artifact_schema\": 1", "\"artifact_schema\": 2"),
                Arguments.of("UNSUPPORTED_ARTIFACT", "scrum70-offline-forecast-v1", "agrihungry-forecast-batch-v2"),
                Arguments.of("UNSUPPORTED_ARTIFACT", "\"interval\": null", "\"interval\": \"D1_D7_D14_D28\""),
                Arguments.of("UNVALIDATED_HORIZON", "\"horizon_days\": 1,", "\"horizon_days\": 2,"),
                Arguments.of("ARTIFACT_INVALID", "\"predicted_price\": 2200.0", "\"predicted_price\": NaN"));
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("rejectedBodies")
    @DisplayName("해시가 맞는 몸통도 v1 산출물 검사를 그대로 거친다")
    void bodyKeepsV1Contract(String code, String old, String replacement) {
        Path file = MlSyntheticOutputs.forecastBatch(
                dir.resolve("batch"), body -> replaceFirst(body, old, replacement), json -> json);

        assertThatThrownBy(() -> ForecastBatchManifest.read(file).artifact.points())
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    @DisplayName("몸통 파일이 없거나 폴더이면 거부")
    void missingBody() throws IOException {
        Path file = batch(json -> json);
        Path body = dir.resolve("batch/forecast_artifact.json");
        Files.delete(body);
        assertCode(file, "ARTIFACT_MISSING");

        Files.createDirectory(body);
        assertCode(file, "ARTIFACT_MISSING");
    }

    @Test
    @DisplayName("머리 파일 이름은 forecast-batch.json이어야 하고, 없으면 거부")
    void manifestFile() throws IOException {
        Path file = batch(json -> json);
        Path renamed = Files.copy(file, dir.resolve("batch/attempt-1.forecast-batch.json"));
        assertCode(renamed, "UNSUPPORTED_MANIFEST");

        assertCode(dir.resolve("absent/forecast-batch.json"), "MANIFEST_MISSING");
    }

    @Test
    @DisplayName("머리가 UTF-8이 아니면 거부")
    void manifestNotUtf8() throws IOException {
        Path file = batch(json -> json);
        byte[] bytes = Files.readAllBytes(file);
        byte[] broken = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, broken, 0, bytes.length);
        broken[bytes.length] = (byte) 0xC3;
        Files.write(file, broken);

        assertCode(file, "MANIFEST_INVALID");
    }

    private static void assertCode(Path file, String code) {
        assertThatThrownBy(() -> ForecastBatchManifest.read(file))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
