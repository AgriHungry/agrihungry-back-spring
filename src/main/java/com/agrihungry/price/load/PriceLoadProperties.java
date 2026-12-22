package com.agrihungry.price.load;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 적재 실행의 입력({@code app.price.load.*}). <b>어떤 값에도 기본값이 없다.</b> 배치 키·모델 버전·생성 시각·간격 이름은 팀 규칙이 정해지지 않았고
 * 서비스에 쓸 값이 ML 산출물에 없어 실행하는 쪽이 명시한다. 산출 규칙 버전도 실행하는 쪽이 준다(서비스 이름은 {@code docs/db/price.md} §5.1).
 *
 * @param reportDir 적재 기록(성공·거부·실패)을 남길 폴더
 */
@ConfigurationProperties("app.price.load")
public record PriceLoadProperties(String reportDir, Actuals actuals, Predictions predictions) {

    /**
     * @param snapshotDir ML {@code kamis-freeze-market} 출력 폴더
     * @param scope 적재 범위({@code all} 기본 | {@code service-list}). 값 검사와 해석은 {@link PriceLoadGate}가 한다. 여기에도 두는 이유는 범위만 지정해도
     *     실측 입력으로 묶여 표본 폴더 누락이 기동 실패가 되게 하기 위함이다.
     */
    public record Actuals(String snapshotDir, String calcRuleVersion, String scope) {}

    /**
     * 두 형식 중 하나만 쓴다. 섞으면 적재 전에 {@code PREDICTION_INPUT_MIXED}로 거부한다({@link PriceLoadRunner}).
     *
     * <ul>
     *   <li>v1(기존): {@code artifact} + {@code batchKey}·{@code modelVersion}·{@code generatedAt}·{@code intervals}.
     *   <li>v2(SCRUM-71): {@code manifest} 하나. 나머지 값은 머리 파일에서 읽는다({@link ForecastBatchManifest}).
     * </ul>
     *
     * <p>{@code prod}에서는 v2({@code manifest} 하나)만 허용하고 몸통은 운영 참고용 산출물이어야 한다({@link PriceLoadGate}, {@link PriceLoadRunner},
     * {@link PredictionLoadService}).
     *
     * @param artifact ML {@code forecast-artifact}·{@code forecast-batch} 산출물 JSON
     * @param generatedAt KST 벽시계 시각(ISO-8601, offset 없음)
     * @param intervals ML {@code horizon_days} → {@code prediction_interval}에 쓸 문자열
     * @param manifest ML {@code forecast-batch.json}(v2 머리). 몸통 {@code forecast_artifact.json}은 같은 폴더에 있어야 한다
     */
    public record Predictions(
            String artifact,
            String batchKey,
            String modelVersion,
            String generatedAt,
            Map<Integer, String> intervals,
            String manifest) {

        @ConstructorBinding
        public Predictions {}

        /** v1 호출자용(머리 없음). */
        public Predictions(
                String artifact,
                String batchKey,
                String modelVersion,
                String generatedAt,
                Map<Integer, String> intervals) {
            this(artifact, batchKey, modelVersion, generatedAt, intervals, null);
        }
    }
}
