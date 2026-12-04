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
