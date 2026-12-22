package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.PriceLoadProperties.Actuals;
import com.agrihungry.price.load.PriceLoadProperties.Predictions;
import com.agrihungry.price.service.ServiceItemList;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 기동할 때 설정에 지정한 입력을 한 번 적재한다(실측 → 예측 순). 실패하면 예외로 기동이 실패한다. 일정 실행·HTTP 경로는 없다. 둘 다 지정하지 않으면 아무것도 하지 않아
 * 서비스 빈을 내부 호출에만 쓸 수 있다.
 *
 * <p>{@code prod}의 예측 입력은 v2 머리({@code manifest}) 하나뿐이다. 다른 예측 값이 바인딩돼 있으면 아무것도 적재하지 않고
 * {@code PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION}으로 실패한다({@link PriceLoadGate}의 설정 키 검사와 별개의 두 번째 방어). 머리의 몸통이 운영 참고용이 아니면
 * {@link PredictionLoadService}가 거부한다. 그때 같은 실행의 실측은 이미 적재돼 있다.
 *
 * <p>머리가 있고 실측의 표본 폴더·산출 규칙 버전이 둘 다 없으면 <b>예측만</b> 적재한다({@code prod}는 적재 범위 설정을 늘 요구해 실측 설정이 바인딩된다).
 *
 * <p>v2 머리와 v1 값을 섞은 설정은 실측을 포함해 아무것도 적재하지 않고 {@code PREDICTION_INPUT_MIXED}로 실패한다.
 */
class PriceLoadRunner implements ApplicationRunner {

    private final PriceLoadProperties properties;
    private final ActualLoadService actuals;
    private final PredictionLoadService predictions;

    /** 실측 적재 범위가 제공 목록일 때의 목록. 전체 범위면 {@code null}. */
    private final ServiceItemList actualScopeList;

    private final boolean production;

    /** 적재만 하고 종료하는 실행(SCRUM-80). 적재할 입력이 하나도 없으면 아무것도 안 하고 성공(종료 코드 0)으로 끝나지 않게 거부한다. */
    private final boolean runOnce;

    PriceLoadRunner(
            PriceLoadProperties properties,
            ActualLoadService actuals,
            PredictionLoadService predictions,
            ServiceItemList actualScopeList,
            boolean production) {
        this(properties, actuals, predictions, actualScopeList, production, false);
    }

    PriceLoadRunner(
            PriceLoadProperties properties,
            ActualLoadService actuals,
            PredictionLoadService predictions,
            ServiceItemList actualScopeList,
            boolean production,
            boolean runOnce) {
        this.properties = properties;
        this.actuals = actuals;
        this.predictions = predictions;
        this.actualScopeList = actualScopeList;
        this.production = production;
        this.runOnce = runOnce;
    }

    @Override
    public void run(ApplicationArguments args) {
        Predictions prediction = properties.predictions();
        boolean manifest = prediction != null && prediction.manifest() != null;
        require(
                !production || prediction == null || (manifest && hasNoLegacyValue(prediction)),
                "PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION");
        Actuals actual = properties.actuals();
        require(!runOnce || actual != null || prediction != null, "NOTHING_TO_LOAD");
        if (manifest) {
            // 형식을 섞은 설정은 어느 값이 이기는지 정하지 않고 실측까지 적재하지 않는다.
            require(hasNoLegacyValue(prediction), "PREDICTION_INPUT_MIXED");
            require(isSet(prediction.manifest()), "MANIFEST_NOT_SET");
            // 적재 범위만 있는 실측 설정은 "예측만"이다. 표본 폴더나 규칙 버전 중 하나라도 주면 아래 실측 검사를 그대로 받는다.
            if (actual != null && actual.snapshotDir() == null && actual.calcRuleVersion() == null) {
                actual = null;
            }
        }
        if (actual != null) {
            require(isSet(actual.snapshotDir()), "SNAPSHOT_DIR_NOT_SET");
            Path snapshot = Path.of(actual.snapshotDir());
            if (actualScopeList == null) {
                actuals.load(snapshot, actual.calcRuleVersion());
            } else {
                actuals.load(snapshot, actual.calcRuleVersion(), actualScopeList);
            }
        }
        if (manifest) {
            predictions.loadManifest(Path.of(prediction.manifest()));
        } else if (prediction != null) {
            require(isSet(prediction.artifact()), "ARTIFACT_NOT_SET");
            predictions.load(
                    Path.of(prediction.artifact()),
                    new PredictionLoadService.Request(
                            prediction.batchKey(),
                            prediction.modelVersion(),
                            generatedAt(prediction.generatedAt()),
                            prediction.intervals()));
        }
    }

    private static boolean hasNoLegacyValue(Predictions prediction) {
        return prediction.artifact() == null
                && prediction.batchKey() == null
                && prediction.modelVersion() == null
                && prediction.generatedAt() == null
                && prediction.intervals() == null;
    }

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    private static LocalDateTime generatedAt(String raw) {
        require(isSet(raw), "INVALID_GENERATED_AT");
        try {
            return LocalDateTime.parse(raw);
        } catch (DateTimeParseException e) {
            throw new PriceLoadException("INVALID_GENERATED_AT");
        }
    }
}
