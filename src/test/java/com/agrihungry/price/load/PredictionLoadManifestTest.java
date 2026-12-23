package com.agrihungry.price.load;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ResultRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** v2 머리 적재의 서비스 경계(DB 대역). 거부되는 머리는 저장소를 한 번도 부르지 않고, 받는 머리는 v1 경로와 같은 행을 만든다. */
class PredictionLoadManifestTest {

    private static final String LABEL = "D1_D7_D14_D28";
    private static final LocalDateTime GENERATED = LocalDateTime.of(2026, 11, 7, 9, 30, 0, 123_456_000);

    @TempDir
    Path dir;

    private final PriceWriteMapper repository = mock(PriceWriteMapper.class);

    private PredictionLoadService service() {
        return new PredictionLoadService(
                repository,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                new PriceLoadJournal(dir.resolve("reports"), "synthetic", null, clock()),
                clock(),
                false);
    }

    private static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-07T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    }

    static Stream<Arguments> rejectedBeforeDatabase() {
        return Stream.of(
                Arguments.of("FORECAST_DIGEST_MISMATCH", (Edit) (body, manifest) -> Files.writeString(
                        body,
                        replaceFirst(
                                Files.readString(body, StandardCharsets.UTF_8),
                                "\"predicted_price\": 2200.0",
                                "\"predicted_price\": 2201.0"),
                        StandardCharsets.UTF_8)),
                Arguments.of("BASE_DATE_MISMATCH", manifestEdit("\"2026-11-07\"", "\"2026-11-08\"")),
                Arguments.of("UNSUPPORTED_MANIFEST", manifestEdit("D1_D7_D14_D28", "TEST_DAY")),
                Arguments.of("INVALID_GENERATED_AT", manifestEdit("09:30:00.123456", "09:30:00.123456+09:00")),
                Arguments.of("MANIFEST_INVALID", manifestEdit("}", "")),
                Arguments.of("ARTIFACT_MISSING", (Edit) (body, manifest) -> Files.delete(body)));
    }

    @FunctionalInterface
    interface Edit {
        void apply(Path body, Path manifest) throws IOException;
    }

    private static Edit manifestEdit(String old, String replacement) {
        return (body, manifest) -> Files.writeString(
                manifest,
                replaceFirst(Files.readString(manifest, StandardCharsets.UTF_8), old, replacement),
                StandardCharsets.UTF_8);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedBeforeDatabase")
    @DisplayName("머리·해시·몸통이 틀리면 배치 행을 만들기 전에(저장소 호출 0회) 거부하고 기록에 REJECTED를 남긴다")
    void rejectsBeforeAnyDatabaseCall(String code, Edit edit) throws IOException {
        Path manifest = MlSyntheticOutputs.forecastBatch(dir.resolve("batch"), "test-batch-v2", GENERATED.toString());
        edit.apply(dir.resolve("batch/forecast_artifact.json"), manifest);

        assertThatThrownBy(() -> service().loadManifest(manifest))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo(code));

        verifyNoInteractions(repository);
        try (Stream<Path> files = Files.list(dir.resolve("reports"))) {
            assertThat(files.filter(f -> f.toString().endsWith(".result.json")))
                    .singleElement()
                    .satisfies(f -> {
                        String report = Files.readString(f, StandardCharsets.UTF_8);
                        assertThat(report).contains("\"REJECTED\"", code, ForecastBatchManifest.ARTIFACT_ID);
                        PriceLoadReportAssertions.assertNoPriceValues(report, "2201");
                    });
        }
    }

    @Test
    @DisplayName("받는 머리: 4 horizon에 같은 라벨, 머리의 배치 키·모델 버전·생성 시각, v1 경로와 같은 결과 행")
    void createsSameRowsAsLegacy() throws IOException {
        stubCatalogAndNewBatch();
        Path manifest = MlSyntheticOutputs.forecastBatch(dir.resolve("batch"), "test-batch-v2", GENERATED.toString());

        PredictionLoadService.Result v2 = service().loadManifest(manifest);

        assertThat(v2).isEqualTo(new PredictionLoadService.Result(PredictionLoadService.Outcome.CREATED, 7L, 4));
        verify(repository)
                .insertRunningBatch(eq("test-batch-v2"), eq(LocalDate.of(2026, 11, 7)), eq("test-model"), any());
        verify(repository).finishBatch(7L, "SUCCEEDED", GENERATED, LocalDateTime.of(2026, 11, 7, 10, 0));
        List<ResultRow> v2Rows = insertedRows();
        assertThat(v2Rows)
                .extracting(r ->
                        r.targetDate() + "|" + r.interval() + "|" + r.price().toPlainString())
                .containsExactly(
                        "2026-11-08|" + LABEL + "|2200.0000",
                        "2026-11-14|" + LABEL + "|2200.0000",
                        "2026-11-21|" + LABEL + "|2200.0000",
                        "2026-12-05|" + LABEL + "|2200.0000");
        try (Stream<Path> files = Files.list(dir.resolve("reports"))) {
            assertThat(files.filter(f -> f.toString().endsWith(".result.json")))
                    .singleElement()
                    .satisfies(f -> assertThat(Files.readString(f, StandardCharsets.UTF_8))
                            .contains("\"SUCCEEDED\"", "test-evaluation-1", "test-batch-v2", LABEL));
        }

        // 같은 몸통을 v1 실행 설정(모든 horizon에 같은 라벨)으로 적재한 행과 같다.
        clearInvocations(repository);
        service()
                .load(
                        dir.resolve("batch/forecast_artifact.json"),
                        new PredictionLoadService.Request(
                                "test-batch-v1",
                                "test-model",
                                GENERATED,
                                Map.of(1, LABEL, 7, LABEL, 14, LABEL, 28, LABEL)));
        assertThat(insertedRows()).isEqualTo(v2Rows);
        verify(repository).finishBatch(7L, "SUCCEEDED", GENERATED, LocalDateTime.of(2026, 11, 7, 10, 0));
    }

    private void stubCatalogAndNewBatch() {
        when(repository.findBatch(anyString())).thenReturn(Optional.empty());
        when(repository.insertRunningBatch(anyString(), any(), anyString(), any()))
                .thenReturn(7L);
        when(repository.findRegion("3211")).thenReturn(Optional.of(new CatalogRow(31, true)));
        when(repository.findItem(any())).thenReturn(Optional.of(new CatalogRow(3, true)));
        when(repository.finishBatch(anyLong(), anyString(), any(), any())).thenReturn(1);
    }

    private List<ResultRow> insertedRows() {
        ArgumentCaptor<ResultRow> rows = ArgumentCaptor.forClass(ResultRow.class);
        verify(repository, times(4)).insertResult(eq(7L), rows.capture(), any());
        return rows.getAllValues();
    }
}
