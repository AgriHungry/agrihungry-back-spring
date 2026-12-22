package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;
import static com.agrihungry.price.load.PriceLoadInputs.text;

import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * ML 예측 산출물(schema 1). 두 모양만 받는다.
 *
 * <ul>
 *   <li>운영 참고용({@code agrihungry-service-forecast-v1}, {@code SERVICE_REFERENCE}, ML {@code service_forecast.py}): {@code model_version}·{@code generated_at}이
 *       있고 점마다 하한·상한이 둘 다 숫자이거나 둘 다 {@code null}이다. 정확도를 보증하지 않는 참고값이다. v2 머리({@link ForecastBatchManifest})로만 적재한다.
 *   <li>오프라인 실험용({@code scrum70-offline-forecast-v1}, {@code OFFLINE_PROVISIONAL_NOT_FOR_SERVICE}, ML {@code forecast_artifact.py}): {@code model_version}·
 *       {@code generated_at}·{@code interval}과 구간 값이 {@code null}이다. {@code prod}에서는 적재하지 않는다.
 * </ul>
 *
 * <p>머리({@link #read})와 점({@link #points})을 나눠 읽는다. 머리가 맞아야 배치를 만들 수 있고, 점 하나라도 거부되면 그 배치 전체가 실패한다(W5).
 */
final class ForecastArtifact {

    static final String SERVICE_ARTIFACT_ID = "agrihungry-service-forecast-v1";
    static final String SERVICE_STATUS = "SERVICE_REFERENCE";
    static final String OFFLINE_ARTIFACT_ID = "scrum70-offline-forecast-v1";
    static final String OFFLINE_STATUS = "OFFLINE_PROVISIONAL_NOT_FOR_SERVICE";

    /** ML이 과거 holdout으로 검증한 horizon({@code backtest.DEFAULT_HORIZONS}). */
    private static final Set<Integer> VALIDATED_HORIZONS = Set.of(1, 7, 14, 28);

    private static final Set<String> PRODUCING_SCOPES = Set.of("SUPPORTED", "CONDITIONAL");

    /** W5: HALF_UP 결과가 {@code DECIMAL(14,4)}를 넘는 시작점. 양자화 전에 거른다. */
    private static final BigDecimal OVERFLOW_FROM = new BigDecimal("9999999999.99995");

    /** 이보다 작은 양수는 HALF_UP 소수 넷째 자리에서 0이 된다. */
    private static final BigDecimal ROUNDS_TO_ZERO_BELOW = new BigDecimal("0.00005");

    /** {@code lower}·{@code upper}는 둘 다 있거나 둘 다 {@code null}. */
    record Point(
            SeriesId series,
            int horizonDays,
            LocalDate targetDate,
            BigDecimal price,
            BigDecimal lower,
            BigDecimal upper) {}

    final String sha256;
    final LocalDate baseDate;

    /** 운영 참고용 산출물이면 {@code true}. */
    final boolean service;

    /** 몸통의 값. 실험용 산출물은 {@code null}. */
    final String modelVersion;

    /** 몸통의 값(KST). 실험용 산출물은 {@code null}. */
    final LocalDateTime generatedAt;

    private final JsonNode root;

    private ForecastArtifact(
            String sha256,
            LocalDate baseDate,
            boolean service,
            String modelVersion,
            LocalDateTime generatedAt,
            JsonNode root) {
        this.sha256 = sha256;
        this.baseDate = baseDate;
        this.service = service;
        this.modelVersion = modelVersion;
        this.generatedAt = generatedAt;
        this.root = root;
    }

    static ForecastArtifact read(Path file) {
        return parse(PriceLoadInputs.read(file, "ARTIFACT_MISSING"));
    }

    /** 이미 읽은 바이트를 그대로 해석한다. v2 머리({@link ForecastBatchManifest})는 해시를 확인한 그 바이트를 넘긴다. */
    static ForecastArtifact parse(byte[] bytes) {
        JsonNode root = PriceLoadInputs.json(bytes, "ARTIFACT_INVALID");
        boolean service = SERVICE_ARTIFACT_ID.equals(text(root, "artifact_id"));
        require(
                root.path("artifact_schema").asInt(-1) == 1
                        && root.path("series").isArray()
                        && (service ? SERVICE_STATUS.equals(text(root, "status")) : isOffline(root)),
                "UNSUPPORTED_ARTIFACT");
        String modelVersion = null;
        LocalDateTime generatedAt = null;
        if (service) {
            modelVersion = text(root, "model_version");
            require(PriceLoadInputs.isLabel(modelVersion, 64), "INVALID_MODEL_VERSION");
            generatedAt = PriceLoadInputs.generatedAt(text(root, "generated_at"));
        }
        LocalDate baseDate = PriceLoadInputs.date(text(root, "base_date"), "INVALID_DATE", "base_date");
        boolean anyPoint = false;
        for (JsonNode series : root.path("series")) {
            require(series.path("predictions").isArray(), "UNSUPPORTED_ARTIFACT");
            anyPoint |= !series.path("predictions").isEmpty();
        }
        // 예측이 하나도 없는 실행을 서비스 배치로 어떻게 남길지는 미정이라 배치를 만들지 않는다.
        require(anyPoint, "NO_PREDICTION_POINTS");
        return new ForecastArtifact(PriceLoadInputs.sha256(bytes), baseDate, service, modelVersion, generatedAt, root);
    }

    private static boolean isOffline(JsonNode root) {
        return OFFLINE_ARTIFACT_ID.equals(text(root, "artifact_id"))
                && OFFLINE_STATUS.equals(text(root, "status"))
                && isNull(root, "generated_at")
                && isNull(root, "interval")
                && isNull(root.path("model"), "model_version");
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
            // 운영 참고용 산출물에는 scope가 없다. 예측하지 못한 시리즈는 점이 없다.
            require(
                    service || PRODUCING_SCOPES.stream().anyMatch(s -> s.equals(text(node, "scope"))),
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
                // 실험용 산출물의 구간은 검증 전까지 NULL이다(price.md §6.2). 값이 들어온 산출물은 받지 않는다.
                require(
                        service || (isNull(point, "lower_bound") && isNull(point, "upper_bound")),
                        "UNVALIDATED_BOUND_PRESENT",
                        where);
                JsonNode value = point.path("predicted_price");
                require(value.isNumber(), "PREDICTION_NOT_FINITE", where);
                BigDecimal price = amount(value.decimalValue(), where);
                BigDecimal lower = null;
                BigDecimal upper = null;
                if (service) {
                    JsonNode low = point.get("lower_bound");
                    JsonNode high = point.get("upper_bound");
                    require(low != null && high != null, "UNSUPPORTED_ARTIFACT", where);
                    require(low.isNull() == high.isNull(), "INTERVAL_ONLY_ONE_BOUND", where);
                    if (!low.isNull()) {
                        require(low.isNumber(), "LOWER_BOUND_NOT_FINITE", where);
                        require(high.isNumber(), "UPPER_BOUND_NOT_FINITE", where);
                        lower = amount("LOWER_BOUND", low.decimalValue(), where);
                        upper = amount("UPPER_BOUND", high.decimalValue(), where);
                        // 원값으로 비교한다. HALF_UP은 순서를 뒤집지 않으므로 저장값도 같은 순서다.
                        require(
                                low.decimalValue().compareTo(value.decimalValue()) <= 0
                                        && value.decimalValue().compareTo(high.decimalValue()) <= 0,
                                "PREDICTION_OUTSIDE_INTERVAL",
                                where);
                    }
                }
                points.add(new Point(series, days, target, price, lower, upper));
            }
        }
        return points;
    }

    /** W5 변환: 원값 양수 → 범위 → HALF_UP 소수 넷째 자리 → 반올림 후 양수. DB의 암묵 반올림에 기대지 않는다. */
    static BigDecimal amount(BigDecimal value, String location) {
        return amount("PREDICTION", value, location);
    }

    /** 예측값과 구간 값에 같은 규칙을 쓴다. 거부 코드의 앞부분만 다르다. */
    private static BigDecimal amount(String name, BigDecimal value, String location) {
        require(value.signum() > 0, name + "_NONPOSITIVE", location);
        require(value.compareTo(OVERFLOW_FROM) < 0, name + "_OUT_OF_RANGE", location);
        require(value.compareTo(ROUNDS_TO_ZERO_BELOW) >= 0, name + "_ROUNDS_NONPOSITIVE", location);
        return value.setScale(4, RoundingMode.HALF_UP);
    }

    /** 키가 있고 값이 {@code null}. */
    private static boolean isNull(JsonNode node, String field) {
        return node.has(field) && node.get(field).isNull();
    }
}
