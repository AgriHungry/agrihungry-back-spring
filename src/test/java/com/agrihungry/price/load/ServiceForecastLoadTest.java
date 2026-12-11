package com.agrihungry.price.load;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.BatchRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ResultRow;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SCRUM-122 운영 참고용 산출물({@code SERVICE_REFERENCE})의 적재(DB 대역). 입력은 ML 코드가 만든 합성 산출물({@link MlServiceOutputs}). */
class ServiceForecastLoadTest {

    private static final String LABEL = "D1_D7_D14_D28";
    private static final LocalDateTime GENERATED = LocalDateTime.of(2026, 11, 7, 9, 30);

    @TempDir
    Path dir;

    private final PriceWriteMapper repository = mock(PriceWriteMapper.class);

    @BeforeEach
    void catalog() {
        when(repository.findBatch(anyString())).thenReturn(Optional.empty());
        when(repository.insertRunningBatch(anyString(), any(), anyString(), any()))
                .thenReturn(7L);
        when(repository.findRegion(anyString()))
                .thenAnswer(call -> Optional.of(new CatalogRow(Long.parseLong(call.getArgument(0)), true)));
        when(repository.findItem(any())).thenAnswer(call -> {
            PriceWriteMapper.ItemKey key = call.getArgument(0);
            return Optional.of(new CatalogRow(Long.parseLong(key.product()), true));
        });
        when(repository.finishBatch(anyLong(), anyString(), any(), any())).thenReturn(1);
    }

    private PredictionLoadService service(boolean production) {
        Clock clock = Clock.fixed(Instant.parse("2026-11-07T01:00:00Z"), ZoneId.of("Asia/Seoul"));
        return new PredictionLoadService(
                repository,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                new PriceLoadJournal(dir.resolve("reports"), "synthetic", null, clock),
                clock,
                production);
    }

    private List<ResultRow> inserted() {
        ArgumentCaptor<ResultRow> rows = ArgumentCaptor.forClass(ResultRow.class);
        verify(repository, atLeast(1)).insertResult(eq(7L), rows.capture(), any());
        return rows.getAllValues();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("구간 포함: 머리의 배치 키·모델 버전·생성 시각을 저장하고, 점 없는 시리즈는 행이 없다(prod·local 같음)")
    void loadsIntervalArtifact(boolean production) {
        PredictionLoadService.Result result = service(production).loadManifest(MlServiceOutputs.manifest());

        assertThat(result).isEqualTo(new PredictionLoadService.Result(PredictionLoadService.Outcome.CREATED, 7L, 104));
        verify(repository)
                .insertRunningBatch(
                        eq(MlServiceOutputs.BATCH_KEY), eq(LocalDate.of(2026, 11, 7)), eq("synthetic-model-v1"), any());
        verify(repository).finishBatch(eq(7L), eq("SUCCEEDED"), eq(GENERATED), any());
        verify(repository, never()).findRegion("3911");
        assertThat(inserted())
                .hasSize(104)
                .allSatisfy(row -> assertThat(row.interval()).isEqualTo(LABEL))
                .contains(new ResultRow(
                        245,
                        3111,
                        LocalDate.of(2026, 11, 8),
                        LABEL,
                        new BigDecimal("2001.5000"),
                        new BigDecimal("1901.2500"),
                        new BigDecimal("2202.2500")));
    }

    @Test
    @DisplayName("구간 없는 모델: 하한·상한이 모두 NULL인 행")
    void loadsPointOnlyArtifact() {
        service(true).loadManifest(MlServiceOutputs.pointOnlyManifest());

        assertThat(inserted()).hasSize(104).allSatisfy(row -> {
            assertThat(row.price()).isPositive();
            assertThat(row.lower()).isNull();
            assertThat(row.upper()).isNull();
        });
    }

    @Test
    @DisplayName("같은 batch_key: 같은 내용은 쓰기 없이 UNCHANGED, 구간·생성 시각이 다르면 거부")
    void sameKeyRerun() {
        service(true).loadManifest(MlServiceOutputs.manifest());
        List<ResultRow> stored = inserted();
        clearInvocations(repository);
        when(repository.findBatch(MlServiceOutputs.BATCH_KEY))
                .thenReturn(Optional.of(
                        new BatchRow(7, "SUCCEEDED", LocalDate.of(2026, 11, 7), "synthetic-model-v1", GENERATED)));
        when(repository.results(7)).thenReturn(stored);

        assertThat(service(true).loadManifest(MlServiceOutputs.manifest()))
                .isEqualTo(new PredictionLoadService.Result(PredictionLoadService.Outcome.UNCHANGED, 7L, 104));

        Path changedBound = MlServiceOutputs.copy(
                dir.resolve("bound"),
                body -> replaceFirst(body, "\"upper_bound\": 2202.25", "\"upper_bound\": 2202.26"),
                header -> header);
        assertCode(() -> service(true).loadManifest(changedBound), "BATCH_KEY_CONTENT_CONFLICT");
        assertCode(
                () -> service(true).loadManifest(MlServiceOutputs.pointOnlyManifest()), "BATCH_KEY_CONTENT_CONFLICT");
        Path regenerated = MlServiceOutputs.copy(
                dir.resolve("time"),
                body -> replaceFirst(body, "\"2026-11-07T09:30:00\"", "\"2026-11-07T09:30:01\""),
                header -> replaceFirst(header, "\"2026-11-07T09:30:00\"", "\"2026-11-07T09:30:01\""));
        assertCode(() -> service(true).loadManifest(regenerated), "BATCH_KEY_CONTENT_CONFLICT");

        verify(repository, never()).insertRunningBatch(anyString(), any(), anyString(), any());
        verify(repository, never()).insertResult(anyLong(), any(), any());
        verify(repository, never()).finishBatch(anyLong(), anyString(), any(), any());
    }

    /** 첫 점(3111 양파 +1일: 예측 2001.5, 구간 1901.25~2202.25)을 바꾼다. */
    static Stream<Arguments> rejectedPoints() {
        String lower = "\"lower_bound\": 1901.25";
        String upper = "\"upper_bound\": 2202.25";
        return Stream.of(
                Arguments.of("INTERVAL_ONLY_ONE_BOUND", lower, "\"lower_bound\": null"),
                Arguments.of("INTERVAL_ONLY_ONE_BOUND", upper, "\"upper_bound\": null"),
                Arguments.of("UNSUPPORTED_ARTIFACT", lower, "\"lower\": 1901.25"),
                Arguments.of("LOWER_BOUND_NOT_FINITE", lower, "\"lower_bound\": \"1901\""),
                Arguments.of("UPPER_BOUND_NOT_FINITE", upper, "\"upper_bound\": \"2202\""),
                Arguments.of("LOWER_BOUND_NONPOSITIVE", lower, "\"lower_bound\": 0"),
                Arguments.of("LOWER_BOUND_ROUNDS_NONPOSITIVE", lower, "\"lower_bound\": 0.00004"),
                Arguments.of("UPPER_BOUND_OUT_OF_RANGE", upper, "\"upper_bound\": 10000000000"),
                Arguments.of("PREDICTION_OUTSIDE_INTERVAL", lower, "\"lower_bound\": 2001.50001"),
                Arguments.of("PREDICTION_OUTSIDE_INTERVAL", upper, "\"upper_bound\": 2001.49999"),
                Arguments.of("PREDICTION_NONPOSITIVE", "\"predicted_price\": 2001.5", "\"predicted_price\": -1"),
                Arguments.of("UNVALIDATED_HORIZON", "\"horizon_days\": 1,", "\"horizon_days\": 2,"));
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("rejectedPoints")
    @DisplayName("점 하나라도 어기면 결과를 하나도 쓰지 않고 배치 전체가 FAILED")
    void rejectsPoint(String code, String old, String replacement) {
        Path manifest = MlServiceOutputs.copy(
                dir.resolve("batch"), body -> replaceFirst(body, old, replacement), header -> header);

        assertCode(() -> service(true).loadManifest(manifest), code);

        verify(repository, never()).insertResult(anyLong(), any(), any());
        verify(repository).finishBatch(eq(7L), eq("FAILED"), isNull(), any());
    }

    @Test
    @DisplayName("하한 = 예측 = 상한은 받는다")
    void acceptsEqualBounds() {
        Path manifest = MlServiceOutputs.copy(
                dir.resolve("batch"),
                body -> replaceFirst(
                        replaceFirst(body, "\"lower_bound\": 1901.25", "\"lower_bound\": 2001.5"),
                        "\"upper_bound\": 2202.25",
                        "\"upper_bound\": 2001.5"),
                header -> header);

        assertThat(service(true).loadManifest(manifest).results()).isEqualTo(104);
    }

    static Stream<Arguments> rejectedBeforeDatabase() {
        String model = "\"model_version\": \"synthetic-model-v1\"";
        String generated = "\"generated_at\": \"2026-11-07T09:30:00\"";
        return Stream.of(
                body("INVALID_MODEL_VERSION", model, "\"model_version\": null"),
                body("INVALID_MODEL_VERSION", model, "\"model_name\": \"synthetic-model-v1\""),
                body("INVALID_GENERATED_AT", generated, "\"generated_at\": null"),
                body("MODEL_VERSION_MISMATCH", model, "\"model_version\": \"other-model\""),
                body("GENERATED_AT_MISMATCH", generated, "\"generated_at\": \"2026-11-07T09:30:01\""),
                body("UNSUPPORTED_ARTIFACT", "\"SERVICE_REFERENCE\"", "\"OFFLINE_PROVISIONAL_NOT_FOR_SERVICE\""),
                body("UNSUPPORTED_ARTIFACT", "\"artifact_schema\": 1", "\"artifact_schema\": 2"),
                body("UNSUPPORTED_ARTIFACT", "agrihungry-service-forecast-v1", "agrihungry-service-forecast-v2"));
    }

    private static Arguments body(String code, String old, String replacement) {
        return Arguments.of(code, (UnaryOperator<String>) text -> replaceFirst(text, old, replacement));
    }

    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("rejectedBeforeDatabase")
    @DisplayName("model_version·generated_at이 없거나 머리와 다르거나 모양이 다르면 DB에 손대기 전에 거부")
    void rejectsArtifact(String code, UnaryOperator<String> bodyEdit) {
        Path manifest = MlServiceOutputs.copy(dir.resolve("batch"), bodyEdit, header -> header);

        assertCode(() -> service(true).loadManifest(manifest), code);

        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("prod는 실험용 산출물을 머리·실행 설정 어느 경로로도 고정 코드로 거부하고 DB에 손대지 않는다")
    void productionRefusesOfflineArtifact() {
        Path offline = MlSyntheticOutputs.forecastBatch(dir.resolve("offline"), "offline-1", "2026-11-07T09:30:00");

        assertCode(() -> service(true).loadManifest(offline), "OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION");
        assertCode(
                () -> service(true).load(MlSyntheticOutputs.artifact(), request()),
                "OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION");

        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("운영 참고용 산출물은 실행 설정(v1) 경로로 적재할 수 없다")
    void serviceArtifactNeedsManifest(boolean production) {
        Path body = MlServiceOutputs.manifest().resolveSibling(ForecastBatchManifest.FORECAST_FILE);

        assertCode(() -> service(production).load(body, request()), "SERVICE_ARTIFACT_REQUIRES_MANIFEST");

        verifyNoInteractions(repository);
    }

    private static PredictionLoadService.Request request() {
        return new PredictionLoadService.Request(
                "key", "model", GENERATED, Map.of(1, LABEL, 7, LABEL, 14, LABEL, 28, LABEL));
    }

    private static void assertCode(Runnable load, String code) {
        assertThatThrownBy(load::run)
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
