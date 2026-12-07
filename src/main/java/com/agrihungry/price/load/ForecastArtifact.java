package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;
import static com.agrihungry.price.load.PriceLoadInputs.text;

import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * ML {@code forecast_artifact.py}의 산출물({@code scrum70-offline-forecast-v1}, schema 1). ML이 스스로 {@code OFFLINE_PROVISIONAL_NOT_FOR_SERVICE}로 표시하며
 * {@code model_version}·{@code generated_at}·{@code interval}은 {@code null}이다. 다른 모양은 받지 않는다.
 *
 * <p>머리({@link #read})와 점({@link #points})을 나눠 읽는다. 머리가 맞아야 배치를 만들 수 있고, 점 하나라도 거부되면 그 배치 전체가 실패한다(W5).
 */
final class ForecastArtifact {

    /** ML이 과거 holdout으로 검증한 horizon({@code backtest.DEFAULT_HORIZONS}). */
    private static final Set<Integer> VALIDATED_HORIZONS = Set.of(1, 7, 14, 28);

    private static final Set<String> PRODUCING_SCOPES = Set.of("SUPPORTED", "CONDITIONAL");

    /** W5: HALF_UP 결과가 {@code DECIMAL(14,4)}를 넘는 시작점. 양자화 전에 거른다. */
    private static final BigDecimal OVERFLOW_FROM = new BigDecimal("9999999999.99995");

    /** 이보다 작은 양수는 HALF_UP 소수 넷째 자리에서 0이 된다. */
    private static final BigDecimal ROUNDS_TO_ZERO_BELOW = new BigDecimal("0.00005");

    record Point(SeriesId series, int horizonDays, LocalDate targetDate, BigDecimal price) {}

    final String sha256;
    final LocalDate baseDate;
    private final JsonNode root;

    private ForecastArtifact(String sha256, LocalDate baseDate, JsonNode root) {
        this.sha256 = sha256;
        this.baseDate = baseDate;
        this.root = root;
    }

    static ForecastArtifact read(Path file) {
        return parse(PriceLoadInputs.read(file, "ARTIFACT_MISSING"));
    }

    /** 이미 읽은 바이트를 그대로 해석한다. v2 머리({@link ForecastBatchManifest})는 해시를 확인한 그 바이트를 넘긴다. */
    static ForecastArtifact parse(byte[] bytes) {
        JsonNode root = PriceLoadInputs.json(bytes, "ARTIFACT_INVALID");
        require(
                root.path("artifact_schema").asInt(-1) == 1
                        && "scrum70-offline-forecast-v1".equals(text(root, "artifact_id"))
                        && "OFFLINE_PROVISIONAL_NOT_FOR_SERVICE".equals(text(root, "status"))
                        && isNull(root, "generated_at")
                        && isNull(root, "interval")
                        && isNull(root.path("model"), "model_version")
                        && root.path("series").isArray(),
                "UNSUPPORTED_ARTIFACT");
        LocalDate baseDate = PriceLoadInputs.date(text(root, "base_date"), "INVALID_DATE", "base_date");
        boolean anyPoint = false;
        for (JsonNode series : root.path("series")) {
            require(series.path("predictions").isArray(), "UNSUPPORTED_ARTIFACT");
            anyPoint |= !series.path("predictions").isEmpty();
        }
        // 예측이 하나도 없는 실행을 서비스 배치로 어떻게 남길지는 미정이라 배치를 만들지 않는다.
        require(anyPoint, "NO_PREDICTION_POINTS");
        return new ForecastArtifact(PriceLoadInputs.sha256(bytes), baseDate, root);
    }

    /** 예측 점 전부. 점이 없는 시리즈(보류·기권)는 결과 행이 없으며 카탈로그도 조회하지 않는다. */
    List<Point> points() {
        List<Point> points = new ArrayList<>();
        Set<SeriesId> seen = new HashSet<>();
        int index = 0;
        for (JsonNode node : root.path("series")) {
            String at = "series=" + index++;
            SeriesId series = PriceLoadInputs.series(
                    text(node, "source_region_code"),
                    text(node, "category_code"),
                    text(node, "product_code"),
                    text(node, "variety_code"),
                    text(node, "grade_code"),
                    text(node, "unit"),
                    at);
            require(seen.add(series), "DUPLICATE_SERIES", series.location());
            if (node.path("predictions").isEmpty()) {
                continue;
            }
            require(
                    PRODUCING_SCOPES.stream().anyMatch(s -> s.equals(text(node, "scope"))),
                    "PREDICTION_IN_NON_PRODUCING_SCOPE",
                    series.location());
            Set<Integer> horizons = new HashSet<>();
            for (JsonNode point : node.path("predictions")) {
                JsonNode horizon = point.path("horizon_days");
                require(
                        horizon.isIntegralNumber() && VALIDATED_HORIZONS.contains(horizon.asInt()),
                        "UNVALIDATED_HORIZON",
                        series.location());
                int days = horizon.asInt();
                require(horizons.add(days), "DUPLICATE_PREDICTION", series.location());
                String where = series.location() + " horizon=" + days;
                LocalDate target = PriceLoadInputs.date(text(point, "target_date"), "INVALID_DATE", where);
                require(target.equals(baseDate.plusDays(days)), "TARGET_DATE_MISMATCH", where);
                // 구간은 검증 전까지 NULL이다(price.md §6.2). 값이 들어온 산출물은 받지 않는다.
                require(
                        isNull(point, "lower_bound") && isNull(point, "upper_bound"),
                        "UNVALIDATED_BOUND_PRESENT",
                        where);
                JsonNode value = point.path("predicted_price");
                require(value.isNumber(), "PREDICTION_NOT_FINITE", where);
                points.add(new Point(series, days, target, amount(value.decimalValue(), where)));
            }
        }
        return points;
    }

    /** W5 변환: 원값 양수 → 범위 → HALF_UP 소수 넷째 자리 → 반올림 후 양수. DB의 암묵 반올림에 기대지 않는다. */
    static BigDecimal amount(BigDecimal value, String location) {
        require(value.signum() > 0, "PREDICTION_NONPOSITIVE", location);
        require(value.compareTo(OVERFLOW_FROM) < 0, "PREDICTION_OUT_OF_RANGE", location);
        require(value.compareTo(ROUNDS_TO_ZERO_BELOW) >= 0, "PREDICTION_ROUNDS_NONPOSITIVE", location);
        return value.setScale(4, RoundingMode.HALF_UP);
    }

    /** 키가 있고 값이 {@code null}. */
    private static boolean isNull(JsonNode node, String field) {
        return node.has(field) && node.get(field).isNull();
    }
}
