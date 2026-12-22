package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.PriceCatalogResolver.Ids;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.BatchRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ResultRow;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 예측 배치 적재({@code docs/db/price.md} §6, W5·W7). 트랜잭션 경계:
 *
 * <ol>
 *   <li>T1: {@code RUNNING} 배치 INSERT, 커밋.
 *   <li>T2: 점 검증·변환 → 결과 전부 INSERT → {@code SUCCEEDED} + {@code generated_at}. 하나라도 실패하면 전부 롤백된다. 따라서 일부 결과만 가진 배치는 생기지 않는다.
 *   <li>T3(T2 실패 때만): 그 배치를 {@code FAILED}로 표시. 이것도 실패하거나 프로세스가 죽으면 결과 0건의 {@code RUNNING}이 남는다(정리 규칙 미결).
 * </ol>
 *
 * <p>같은 {@code batch_key}: {@code SUCCEEDED}이고 내용이 같으면 아무것도 쓰지 않는다. 내용이 다르면 거부한다. {@code RUNNING}·{@code FAILED}는 재사용하지 않고
 * 거부한다(price.md §8 #16 미결). 실패 뒤 재시도는 새 {@code batch_key}의 새 배치다.
 */
public class PredictionLoadService {

    /**
     * @param generatedAt KST 벽시계 시각. 실험용 산출물에는 없어 실행 설정으로 준다
     * @param intervals {@code horizon_days} → {@code prediction_interval}. 허용 값이 미정이라 실행하는 쪽이 정한다
     */
    public record Request(
            String batchKey, String modelVersion, LocalDateTime generatedAt, Map<Integer, String> intervals) {}

    public enum Outcome {
        CREATED,
        UNCHANGED
    }

    public record Result(Outcome outcome, long batchId, int results) {}

    private final PriceWriteMapper repository;
    private final TransactionTemplate transaction;
    private final PriceLoadJournal journal;
    private final Clock clock;

    /** {@code prod}면 운영 참고용 산출물만 받는다. */
    private final boolean production;

    PredictionLoadService(
            PriceWriteMapper repository,
            TransactionTemplate transaction,
            PriceLoadJournal journal,
            Clock clock,
            boolean production) {
        this.repository = repository;
        this.transaction = transaction;
        this.journal = journal;
        this.clock = clock;
        this.production = production;
    }

    public Result load(Path artifactFile, Request request) {
        Map<String, Object> declared = new LinkedHashMap<>();
        declared.put("batchKey", request.batchKey());
        declared.put("modelVersion", request.modelVersion());
        declared.put("generatedAt", String.valueOf(request.generatedAt()));
        declared.put("intervals", request.intervals() == null ? null : new TreeMap<>(request.intervals()));
        return journal.record("predictions", declared, details -> {
            validate(request);
            ForecastArtifact artifact = ForecastArtifact.read(artifactFile);
            requireAllowed(artifact);
            // 운영 참고용 산출물의 배치 키·모델 버전·생성 시각은 머리가 정한다. 실행 설정으로 바꿔 넣지 않는다.
            require(!artifact.service, "SERVICE_ARTIFACT_REQUIRES_MANIFEST");
            return store(artifact, request, details);
        });
    }

    /**
     * v2 머리({@code forecast-batch.json}, {@link ForecastBatchManifest})로 적재한다. 배치 키·모델 버전·생성 시각·간격 라벨을 머리에서 읽는 것만
     * 다르고, 첫 적재·같은 내용 재실행·내용 충돌·실패한 키의 규칙은 {@link #load}와 같다. 머리·해시·몸통 검사가 끝나기 전에는 DB를 읽거나 쓰지 않는다.
     */
    public Result loadManifest(Path manifestFile) {
        Map<String, Object> declared = new LinkedHashMap<>();
        declared.put("artifactId", ForecastBatchManifest.ARTIFACT_ID);
        return journal.record("predictions", declared, details -> {
            ForecastBatchManifest manifest = ForecastBatchManifest.read(manifestFile);
            PredictionLoadService.Request request = manifest.request;
            details.put("manifestSha256", manifest.manifestSha256);
            details.put("batchKey", request.batchKey());
            details.put("modelVersion", request.modelVersion());
            details.put("generatedAt", request.generatedAt().toString());
            details.put("predictionInterval", ForecastBatchManifest.PREDICTION_INTERVAL);
            details.put("evaluationId", manifest.evaluationId);
            validate(request);
            requireAllowed(manifest.artifact);
            return store(manifest.artifact, request, details);
        });
    }

    private void requireAllowed(ForecastArtifact artifact) {
        require(!production || artifact.service, "OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION");
    }

    private Result store(ForecastArtifact artifact, Request request, Map<String, Object> details) {
        details.put("artifactSha256", artifact.sha256);
        details.put("baseDate", artifact.baseDate.toString());
        Optional<BatchRow> existing = repository.findBatch(request.batchKey());
        Result result = existing.isPresent()
                ? rerun(existing.get(), artifact, request, details)
                : create(artifact, request, details);
        details.put("outcome", result.outcome().name());
        details.put("results", result.results());
        return result;
    }

    private static void validate(Request request) {
        require(PriceLoadInputs.isLabel(request.batchKey(), 64), "INVALID_BATCH_KEY");
        require(PriceLoadInputs.isLabel(request.modelVersion(), 64), "INVALID_MODEL_VERSION");
        // DATETIME(6)보다 정밀한 값은 DB가 조용히 바꾸므로 받지 않는다.
        require(request.generatedAt() != null && request.generatedAt().getNano() % 1_000 == 0, "INVALID_GENERATED_AT");
        require(
                request.intervals() != null
                        && request.intervals().values().stream().allMatch(v -> PriceLoadInputs.isLabel(v, 20)),
                "INVALID_INTERVAL");
    }

    private Result rerun(BatchRow batch, ForecastArtifact artifact, Request request, Map<String, Object> details) {
        details.put("batchId", batch.id());
        details.put("batchStatus", batch.status());
        require("SUCCEEDED".equals(batch.status()), "BATCH_KEY_NOT_RETRYABLE");
        Set<ResultRow> expected = new HashSet<>(rows(artifact, request));
        Set<ResultRow> stored = new HashSet<>(repository.results(batch.id()));
        require(
                batch.baseDate().equals(artifact.baseDate)
                        && batch.modelVersion().equals(request.modelVersion())
                        && batch.generatedAt().equals(request.generatedAt())
                        && stored.equals(expected),
                "BATCH_KEY_CONTENT_CONFLICT");
        return new Result(Outcome.UNCHANGED, batch.id(), stored.size());
    }

    private Result create(ForecastArtifact artifact, Request request, Map<String, Object> details) {
        long batchId = transaction.execute(status -> {
            try {
                return repository.insertRunningBatch(
                        request.batchKey(), artifact.baseDate, request.modelVersion(), LocalDateTime.now(clock));
            } catch (DuplicateKeyException e) {
                throw new PriceLoadException("BATCH_KEY_IN_USE");
            }
        });
        details.put("batchId", batchId);
        try {
            int count = transaction.execute(status -> {
                LocalDateTime now = LocalDateTime.now(clock);
                List<ResultRow> rows = rows(artifact, request);
                rows.forEach(row -> repository.insertResult(batchId, row, now));
                require(
                        repository.finishBatch(batchId, "SUCCEEDED", request.generatedAt(), now) == 1,
                        "BATCH_STATE_CHANGED");
                return rows.size();
            });
            details.put("batchStatus", "SUCCEEDED");
            return new Result(Outcome.CREATED, batchId, count);
        } catch (RuntimeException e) {
            details.put("batchStatus", markFailed(request.batchKey(), batchId));
            throw e;
        }
    }

    /** 표시한 뒤 DB에서 다시 읽은 상태. 확인할 수 없으면 {@code UNKNOWN}. */
    private String markFailed(String batchKey, long batchId) {
        try {
            transaction.executeWithoutResult(
                    status -> repository.finishBatch(batchId, "FAILED", null, LocalDateTime.now(clock)));
            return repository.findBatch(batchKey).map(BatchRow::status).orElse("UNKNOWN");
        } catch (RuntimeException e) {
            return "UNKNOWN";
        }
    }

    private List<ResultRow> rows(ForecastArtifact artifact, Request request) {
        PriceCatalogResolver catalog = new PriceCatalogResolver(repository);
        List<ResultRow> rows = new ArrayList<>();
        Set<List<Object>> keys = new HashSet<>();
        for (ForecastArtifact.Point point : artifact.points()) {
            String at = point.series().location() + " horizon=" + point.horizonDays();
            String interval = request.intervals().get(point.horizonDays());
            require(interval != null, "INTERVAL_NOT_DECLARED", at);
            Ids ids = catalog.resolve(point.series());
            require(
                    keys.add(List.of(ids.itemId(), ids.regionId(), point.targetDate(), interval)),
                    "DUPLICATE_PREDICTION",
                    at);
            rows.add(new ResultRow(
                    ids.itemId(),
                    ids.regionId(),
                    point.targetDate(),
                    interval,
                    point.price(),
                    point.lower(),
                    point.upper()));
        }
        return rows;
    }
}
