package com.agrihungry.price.load;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.UnaryOperator;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * ML {@code origin/dev} {@code ba001c7}의 코드(수집기 가짜 전송 → 정규화 → 고정 표본 → {@code forecast-batch})가 <b>합성</b> 응답으로 만든 산출물. 형식은 ML이 실제로
 * 내보낸 그대로이고 값은 지어낸 것이다(KAMIS 데이터 아님). 만든 방법: {@code docs/verification/SCRUM-72-be-batch-load.md}.
 *
 * <p>표본: 지역 3211, 양파(200/245/00/04, 1kg). 11-02 2000 / 11-03 2100 / 11-04 행 없음 / 11-05 {@code -} / 11-06 중앙 2200 + 춘천 {@code -}. 예측: 기준일
 * 11-07, horizon 1·7·14·28 모두 2200.0.
 */
public final class MlSyntheticOutputs {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MlSyntheticOutputs() {}

    public static Path snapshot() {
        return resource("price/load/ml-synthetic/snapshot");
    }

    public static Path artifact() {
        return resource("price/load/ml-synthetic/forecast_artifact.json");
    }

    /** 표본 CSV를 바꾼 사본. manifest의 CSV 해시와 행 수는 바꾼 내용에 맞춘다. */
    public static Path snapshot(Path directory, UnaryOperator<String> csvEdit) {
        String rows = csvEdit.apply(read(snapshot().resolve("market_rows.csv")));
        write(directory.resolve("market_rows.csv"), rows);
        ObjectNode manifest = (ObjectNode) JSON.readTree(read(snapshot().resolve("manifest.json")));
        ((ObjectNode) manifest.get("outputs_sha256"))
                .put("market_rows.csv", PriceLoadInputs.sha256(rows.getBytes(StandardCharsets.UTF_8)));
        ((ObjectNode) manifest.get("counts"))
                .put("market_rows", ActualSnapshotReader.csv(rows).size() - 1);
        write(directory.resolve("manifest.json"), JSON.writeValueAsString(manifest));
        return directory;
    }

    /** 산출물 JSON을 바꾼 사본. */
    public static Path artifact(Path file, UnaryOperator<String> edit) {
        write(file, edit.apply(read(artifact())));
        return file;
    }

    /**
     * SCRUM-71 v2 묶음: {@code directory}에 v1 산출물 바이트 그대로의 {@code forecast_artifact.json}과 그 SHA-256을 실은
     * {@code forecast-batch.json}을 쓰고 머리 경로를 돌려준다. 머리는 키마다 한 줄({@code "키": 값})이라 {@link #replaceFirst}로 고칠 수 있다.
     */
    public static Path forecastBatch(Path directory, String batchKey, String generatedAt) {
        return forecastBatch(
                directory,
                body -> body,
                json -> json.replace("\"test-batch-v2\"", "\"" + batchKey + "\"")
                        .replace("\"2026-11-07T09:30:00.123456\"", "\"" + generatedAt + "\""));
    }

    /** 몸통을 {@code bodyEdit}로 바꾼 뒤 그 해시로 머리를 만들고, 머리를 {@code manifestEdit}로 바꾼다. */
    public static Path forecastBatch(
            Path directory, UnaryOperator<String> bodyEdit, UnaryOperator<String> manifestEdit) {
        byte[] body = bodyEdit.apply(read(artifact())).getBytes(StandardCharsets.UTF_8);
        try {
            Files.createDirectories(directory);
            Files.write(directory.resolve("forecast_artifact.json"), body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String manifest = "{\n"
                + "  \"artifact_schema\": 2,\n"
                + "  \"artifact_id\": \"agrihungry-forecast-batch-v2\",\n"
                + "  \"batch_key\": \"test-batch-v2\",\n"
                + "  \"model_version\": \"test-model\",\n"
                + "  \"generated_at\": \"2026-11-07T09:30:00.123456\",\n"
                + "  \"base_date\": \"2026-11-07\",\n"
                + "  \"prediction_interval\": \"D1_D7_D14_D28\",\n"
                + "  \"forecast_file\": \"forecast_artifact.json\",\n"
                + "  \"forecast_sha256\": \"" + PriceLoadInputs.sha256(body) + "\",\n"
                + "  \"evaluation_id\": \"test-evaluation-1\"\n"
                + "}\n";
        Path file = directory.resolve("forecast-batch.json");
        write(file, manifestEdit.apply(manifest));
        return file;
    }

    /** {@code old}가 있어야 바꾼다. 바뀌지 않은 입력으로 거부를 시험하지 않기 위함. */
    public static String replaceFirst(String text, String old, String replacement) {
        int at = text.indexOf(old);
        if (at < 0) {
            throw new IllegalArgumentException("fixture에 없는 문자열: " + old);
        }
        return text.substring(0, at) + replacement + text.substring(at + old.length());
    }

    static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path resource(String name) {
        try {
            return new ClassPathResource(name).getFile().toPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
