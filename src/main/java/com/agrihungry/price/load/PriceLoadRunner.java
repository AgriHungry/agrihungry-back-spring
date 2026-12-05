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
 */
class PriceLoadRunner implements ApplicationRunner {

    private final PriceLoadProperties properties;
    private final ActualLoadService actuals;
    private final PredictionLoadService predictions;

    /** 실측 적재 범위가 제공 목록일 때의 목록. 전체 범위면 {@code null}. */
    private final ServiceItemList actualScopeList;

    PriceLoadRunner(
            PriceLoadProperties properties,
            ActualLoadService actuals,
            PredictionLoadService predictions,
            ServiceItemList actualScopeList) {
        this.properties = properties;
        this.actuals = actuals;
        this.predictions = predictions;
        this.actualScopeList = actualScopeList;
    }

    @Override
    public void run(ApplicationArguments args) {
        Actuals actual = properties.actuals();
        if (actual != null) {
            require(isSet(actual.snapshotDir()), "SNAPSHOT_DIR_NOT_SET");
            Path snapshot = Path.of(actual.snapshotDir());
            if (actualScopeList == null) {
                actuals.load(snapshot, actual.calcRuleVersion());
            } else {
                actuals.load(snapshot, actual.calcRuleVersion(), actualScopeList);
            }
        }
        Predictions prediction = properties.predictions();
        if (prediction != null) {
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
