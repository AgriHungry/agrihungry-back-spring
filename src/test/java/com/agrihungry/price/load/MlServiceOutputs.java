package com.agrihungry.price.load;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.function.UnaryOperator;
import org.springframework.core.io.ClassPathResource;

/**
 * ML {@code origin/dev} {@code a3cba7a}의 {@code service_forecast.run}이 <b>합성</b> 이력과 가짜 모델로 만든 운영 참고용 산출물(KAMIS 데이터·실제 모델 아님). 만든 방법:
 * {@code docs/verification/SCRUM-122-service-forecast-load.md}.
 *
 * <p>28 시리즈(14지역 × 양파·사과) 중 지역 3911의 두 시리즈는 점 없이 사유만 있고, 나머지 26개는 horizon 1·7·14·28의 점이 있다(104점). 기준일 2026-11-07.
 * 양파의 +1일 점은 예측 2001.5, 구간 1901.25~2202.25({@code point-only}는 구간 {@code null}).
 */
public final class MlServiceOutputs {

    public static final String BATCH_KEY = "synthetic-model-v1-20261107";

    private MlServiceOutputs() {}

    /** 구간이 있는 묶음의 머리. */
    public static Path manifest() {
        return resource("interval");
    }

    /** 구간 없는 모델의 묶음의 머리. */
    public static Path pointOnlyManifest() {
        return resource("point-only");
    }

    /** 몸통과 머리를 바꾼 사본. 머리의 해시는 바꾼 몸통에 맞춘다. */
    static Path copy(Path directory, UnaryOperator<String> bodyEdit, UnaryOperator<String> manifestEdit) {
        Path source = manifest().getParent();
        String original = MlSyntheticOutputs.read(source.resolve(ForecastBatchManifest.FORECAST_FILE));
        String body = bodyEdit.apply(original);
        String header = MlSyntheticOutputs.read(manifest()).replace(sha256(original), sha256(body));
        MlSyntheticOutputs.write(directory.resolve(ForecastBatchManifest.FORECAST_FILE), body);
        Path file = directory.resolve(ForecastBatchManifest.FILE_NAME);
        MlSyntheticOutputs.write(file, manifestEdit.apply(header));
        return file;
    }

    private static String sha256(String text) {
        return PriceLoadInputs.sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Path resource(String folder) {
        try {
            return new ClassPathResource("price/load/ml-service/" + folder + "/forecast-batch.json")
                    .getFile()
                    .toPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
