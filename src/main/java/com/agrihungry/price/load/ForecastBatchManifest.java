package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;
import static com.agrihungry.price.load.PriceLoadInputs.text;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ML {@code forecast-batch.json} 머리(SCRUM-71 팀 계약 초안, {@code agrihungry-forecast-batch-v2}, schema 2). 몸통은 같은 폴더의
 * {@code forecast_artifact.json}이며 v1 산출물({@code scrum70-offline-forecast-v1}, {@code OFFLINE_PROVISIONAL_NOT_FOR_SERVICE}) 그대로다.
 * 머리는 v1에서 실행 설정으로 주던 배치 키·모델 버전·생성 시각·간격 라벨과 몸통의 SHA-256, 평가 근거 참조를 싣는다. <b>서비스 승인을 뜻하지 않는다.</b>
 *
 * <p>머리 검사와 몸통의 해시 대조·해석이 모두 끝나야 값을 돌려준다. 그래서 어느 하나라도 틀리면 예측 배치 행이 생기지 않는다. 몸통은 한 번만 읽고 해시를 확인한
 * 그 바이트를 해석한다(확인한 내용과 적재한 내용이 다를 수 없다).
 */
final class ForecastBatchManifest {

    static final String FILE_NAME = "forecast-batch.json";
    static final String ARTIFACT_ID = "agrihungry-forecast-batch-v2";
    static final String FORECAST_FILE = "forecast_artifact.json";

    /** 모든 점이 같이 쓰는 간격 라벨. v1 실행 설정 {@code intervals}의 모든 horizon에 같은 값을 준 것과 같다. */
    static final String PREDICTION_INTERVAL = "D1_D7_D14_D28";

    /** {@link ForecastArtifact}가 받는 horizon과 같다. 라벨은 이 넷에만 준다. */
    private static final int[] HORIZONS = {1, 7, 14, 28};

    private static final Set<String> KEYS = Set.of(
            "artifact_schema",
            "artifact_id",
            "batch_key",
            "model_version",
            "generated_at",
            "base_date",
            "prediction_interval",
            "forecast_file",
            "forecast_sha256",
            "evaluation_id");

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    /** 연도는 1000~9999로 {@code base_date}({@link PriceLoadInputs#date})·DB {@code DATETIME}과 같다. */
    private static final Pattern GENERATED_AT =
            Pattern.compile("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?");

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /**
     * 머리는 같은 키가 두 번 나오거나 객체 뒤에 다른 값이 이어지면 거부한다. 뒤따르는 값의 거부는 {@link PriceLoadInputs}와 같은 규칙이며(Jackson 3 기본값이지만
     * 명시한다), 중복 키 거부는 머리에만 둔다. v1 몸통의 읽기는 바꾸지 않는다.
     */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    final String manifestSha256;
    final String evaluationId;
    final ForecastArtifact artifact;
    final PredictionLoadService.Request request;

    private ForecastBatchManifest(
            String manifestSha256,
            String evaluationId,
            ForecastArtifact artifact,
            PredictionLoadService.Request request) {
        this.manifestSha256 = manifestSha256;
        this.evaluationId = evaluationId;
        this.artifact = artifact;
        this.request = request;
    }

    static ForecastBatchManifest read(Path manifestFile) {
        Path manifest = manifestFile.toAbsolutePath().normalize();
        require(
                manifest.getFileName() != null
                        && FILE_NAME.equals(manifest.getFileName().toString())
                        && manifest.getParent() != null,
                "UNSUPPORTED_MANIFEST");
        byte[] header = PriceLoadInputs.read(manifest, "MANIFEST_MISSING");
        JsonNode root = json(header);
        require(new HashSet<>(root.propertyNames()).equals(KEYS), "UNSUPPORTED_MANIFEST");
        JsonNode schema = root.get("artifact_schema");
        require(schema.isInt() && schema.intValue() == 2, "UNSUPPORTED_MANIFEST");
        for (String key : KEYS) {
            require(key.equals("artifact_schema") || root.get(key).isString(), "UNSUPPORTED_MANIFEST");
        }
        require(
                ARTIFACT_ID.equals(text(root, "artifact_id"))
                        && PREDICTION_INTERVAL.equals(text(root, "prediction_interval"))
                        && FORECAST_FILE.equals(text(root, "forecast_file")),
                "UNSUPPORTED_MANIFEST");
        String batchKey = text(root, "batch_key");
        require(isId(batchKey, 64), "INVALID_BATCH_KEY");
        String modelVersion = text(root, "model_version");
        require(isId(modelVersion, 64), "INVALID_MODEL_VERSION");
        String evaluationId = text(root, "evaluation_id");
        require(isId(evaluationId, 128), "INVALID_EVALUATION_ID");
        LocalDateTime generatedAt = generatedAt(text(root, "generated_at"));
        LocalDate baseDate = PriceLoadInputs.date(text(root, "base_date"), "INVALID_DATE", "base_date");
        String digest = text(root, "forecast_sha256");
        require(SHA256.matcher(digest).matches(), "INVALID_FORECAST_SHA256");

        // 파일 이름이 상수라 경로를 벗어날 수 없다. 링크를 따라가면 다른 폴더의 바이트가 될 수 있어 받지 않는다.
        Path payload = manifest.getParent().resolve(FORECAST_FILE);
        require(Files.isRegularFile(payload, LinkOption.NOFOLLOW_LINKS), "ARTIFACT_MISSING");
        byte[] body = PriceLoadInputs.read(payload, "ARTIFACT_MISSING");
        // 비밀이 없는 로컬 묶음의 무결성 확인이라 일정 시간 비교가 필요 없다. 둘 다 소문자 64자다.
        require(digest.equals(PriceLoadInputs.sha256(body)), "FORECAST_DIGEST_MISMATCH");
        ForecastArtifact artifact = ForecastArtifact.parse(body);
        require(artifact.baseDate.equals(baseDate), "BASE_DATE_MISMATCH");

        Map<Integer, String> intervals = new LinkedHashMap<>();
        for (int horizon : HORIZONS) {
            intervals.put(horizon, PREDICTION_INTERVAL);
        }
        return new ForecastBatchManifest(
                PriceLoadInputs.sha256(header),
                evaluationId,
                artifact,
                new PredictionLoadService.Request(batchKey, modelVersion, generatedAt, Map.copyOf(intervals)));
    }

    private static JsonNode json(byte[] bytes) {
        try {
            JsonNode node = JSON.readTree(PriceLoadInputs.utf8(bytes, "MANIFEST_INVALID"));
            require(node != null && node.isObject(), "MANIFEST_INVALID");
            return node;
        } catch (JacksonException e) {
            throw new PriceLoadException("MANIFEST_INVALID");
        }
    }

    /** 다듬지 않는다: 앞뒤 공백이나 다른 문자가 있으면 정규식이 맞지 않는다. */
    private static boolean isId(String value, int maxLength) {
        return value != null
                && !value.isEmpty()
                && value.length() <= maxLength
                && ID.matcher(value).matches();
    }

    /** KST 벽시계 시각. offset 없음, 소수 초는 1~6자리(DB {@code DATETIME(6)}). */
    private static LocalDateTime generatedAt(String raw) {
        require(raw != null && GENERATED_AT.matcher(raw).matches(), "INVALID_GENERATED_AT");
        try {
            return LocalDateTime.parse(raw);
        } catch (DateTimeParseException e) {
            throw new PriceLoadException("INVALID_GENERATED_AT");
        }
    }
}
