package com.agrihungry.price.acceptance;

import static com.agrihungry.price.load.MlSyntheticOutputs.replaceFirst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import com.agrihungry.price.load.ActualLoadService;
import com.agrihungry.price.load.MlSyntheticOutputs;
import com.agrihungry.price.load.PredictionLoadService;
import com.agrihungry.price.load.PredictionLoadService.Outcome;
import com.agrihungry.price.load.PriceLoadException;
import com.agrihungry.price.load.PriceLoadGate;
import com.agrihungry.price.load.PriceLoadReportAssertions;
import com.agrihungry.price.load.SyntheticFourItemSnapshot;
import com.agrihungry.price.service.ServiceItemList;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;

/**
 * SCRUM-72 적재기를 실제 MySQL(Flyway 가격 스키마)에서 검증한다. 입력은 ML 코드가 <b>합성</b> 응답으로 만든 산출물({@link MlSyntheticOutputs})과 {@link SyntheticSnapshot}이며
 * KAMIS 값이 아니다. 카탈로그 id·허용 목록·배치 키·모델 버전·간격 이름·규칙 버전은 이 테스트에서만 뜻이 있는 합성 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            PriceLoadGate.ENABLED_PROPERTY + "=true",
            PriceLoadGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            "app.price.read-api.availability.regions.9101=1,2",
            "app.price.read-api.availability.regions.9102=1",
            "app.price.read-api.availability.regions.3211=3"
        })
class PriceLoadIntegrationTest extends AbstractFrozenRetailPriceAcceptance {

    /** 로그 전체에는 해시·ID·시각의 소수 자리도 있어, 가격 값이 앞뒤가 끊긴 숫자로 나오는지만 본다. */
    private static final String STANDALONE_PRICE = "(?<![0-9A-Za-z.])73519(?![0-9A-Za-z])";

    private static final Path REPORTS = temporaryDirectory();
    private static final String RULE = "SYNTHETIC_RULE_FOR_TEST";
    private static final LocalDateTime GENERATED = LocalDateTime.of(2026, 11, 7, 9, 30, 0, 123_456_000);
    private static final Map<Integer, String> INTERVALS =
            Map.of(1, "TEST_DAY", 7, "TEST_DAY", 14, "TEST_DAY", 28, "TEST_DAY");

    private static final List<String> TABLES = List.of(
            "price_prediction_result",
            "price_prediction_batch",
            "price_daily_actual_market",
            "price_daily_actual",
            "price_source_market",
            "price_item",
            "price_region");

    @DynamicPropertySource
    static void reportDirectory(DynamicPropertyRegistry registry) {
        registry.add("app.price.load.report-dir", REPORTS::toString);
    }

    @Autowired
    private ActualLoadService actuals;

    @Autowired
    private PredictionLoadService predictions;

    @Autowired
    private DataSource dataSource;

    @TempDir
    Path dir;

    @Override
    protected PriceDataOrigin declaredOrigin() {
        return PriceDataOrigin.SYNTHETIC;
    }

    @BeforeEach
    void catalog() {
        clean();
        region(31, "3211", "합성지역춘");
        item(3, "200", "245", "00", "1kg", "합성양파");
    }

    @AfterEach
    void clean() {
        TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
        files(REPORTS).forEach(file -> file.toFile().delete());
    }

    // ------------------------------------------------------------------ 실측

    @Test
    @DisplayName("실측 최초 적재와 같은 입력 재실행: 행·값·시각이 변하지 않고, MISSING·행 없음·시장 연결이 스키마대로")
    void initialLoadAndIdenticalRerun() {
        assertThat(actuals.load(MlSyntheticOutputs.snapshot(), RULE))
                .isEqualTo(new ActualLoadService.Result(4, 0, 0, 1));

        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', price_date, status, IFNULL(price, ''), valid_market_count,"
                                + " missing_market_count, calc_rule_version, IFNULL(collection_ref, ''),"
                                + " (SELECT COUNT(*) FROM price_daily_actual_market l WHERE l.daily_actual_id = a.id))"
                                + " FROM price_daily_actual a ORDER BY price_date",
                        String.class))
                .containsExactly(
                        "2026-11-02|TRADED|2000.0000|1|0|" + RULE + "||1",
                        "2026-11-03|TRADED|2100.0000|1|0|" + RULE + "||1",
                        "2026-11-05|MISSING||0|1|" + RULE + "||0",
                        "2026-11-06|TRADED|2200.0000|1|1|" + RULE + "||1");
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', market_code_status, market_code, source_market_name)"
                                + " FROM price_source_market",
                        String.class))
                .containsExactly("CONFIRMED|0320001|중앙");
        List<String> before = dump();

        assertThat(actuals.load(MlSyntheticOutputs.snapshot(), RULE))
                .isEqualTo(new ActualLoadService.Result(0, 0, 4, 0));

        assertThat(dump()).isEqualTo(before);
        assertThat(reports("result.json")).hasSize(2).allMatch(r -> r.contains("\"SUCCEEDED\""));
        assertThat(reports("started.json")).hasSize(2);
    }

    @Test
    @DisplayName("적재한 실측을 I-0~I-3으로 읽는다")
    void loadedActualsAreReadable() throws Exception {
        actuals.load(MlSyntheticOutputs.snapshot(), RULE);

        assertThat(json(get("/api/v1/price-regions")).get(0).get("regionCode").asString())
                .isEqualTo("3211");
        assertThat(json(get("/api/v1/items").param("region", "3211"))
                        .get(0)
                        .get("itemId")
                        .asLong())
                .isEqualTo(3);
        JsonNode series = json(get("/api/v1/prices")
                .param("region", "3211")
                .param("itemId", "3")
                .param("from", "2026-11-01")
                .param("to", "2026-11-30"));
        List<String> prices = new ArrayList<>();
        series.get("prices")
                .forEach(p -> prices.add(
                        p.get("date").asString() + "|" + p.get("status").asString() + "|"
                                + (p.get("price").isNull() ? "" : p.get("price").asString())));
        assertThat(prices)
                .containsExactly(
                        "2026-11-06|TRADED|2200",
                        "2026-11-05|MISSING|",
                        "2026-11-03|TRADED|2100",
                        "2026-11-02|TRADED|2000");
        JsonNode latest = json(get("/api/v1/prices/latest").param("region", "3211"));
        assertThat(latest.get("baseDate").asString()).isEqualTo("2026-11-06");
        assertThat(latest.get("items").get(0).get("comparisonDate").asString()).isEqualTo("2026-11-03");
        assertThat(latest.get("items").get(0).get("changeAmount").asLong()).isEqualTo(100);
        assertThat(latest.get("collectedAt").isNull()).isTrue();
    }

    @Test
    @DisplayName("정정 입력: 값·규칙 버전·시장 집합이 달라지면 거부하고, 같은 입력의 새 행까지 남기지 않으며 기록에 가격이 없다")
    void changedActualIsRejectedAsAWhole(CapturedOutput output) {
        actuals.load(MlSyntheticOutputs.snapshot(), RULE);
        jdbc.update("DELETE l FROM price_daily_actual_market l JOIN price_daily_actual a ON a.id = l.daily_actual_id"
                + " WHERE a.price_date = '2026-11-02'");
        jdbc.update("DELETE FROM price_daily_actual WHERE price_date = '2026-11-02'");
        List<String> before = dump();

        Path changedPrice =
                snapshot("price", csv -> replaceFirst(csv, ",2026-11-06,VALID,2200,", ",2026-11-06,VALID,73519,"));
        Path changedMarket = snapshot(
                "market",
                csv -> replaceFirst(csv, "중앙,2026,11/06", "새시장,2026,11/06")
                        .replaceFirst(
                                "2200,VALID,1kg,KINDNAME,MATCH,MATCH,0320001",
                                "2200,VALID,1kg,KINDNAME,MATCH,MATCH,0329999"));

        for (Path changed : List.of(changedPrice, changedMarket)) {
            PriceLoadException failure = rejection(() -> actuals.load(changed, RULE));
            assertThat(failure.code()).isEqualTo("UNAPPROVED_ACTUAL_CHANGE");
            assertThat(failure.location()).isEqualTo("region=3211 item=200/245/00/04 date=2026-11-06");
            assertThat(dump()).isEqualTo(before);
        }
        assertThat(rejection(() -> actuals.load(MlSyntheticOutputs.snapshot(), RULE + "_2"))
                        .code())
                .isEqualTo("UNAPPROVED_ACTUAL_CHANGE");
        assertThat(dump()).isEqualTo(before);

        assertThat(reports("result.json").stream().filter(r -> r.contains("UNAPPROVED_ACTUAL_CHANGE")))
                .hasSize(3)
                .allSatisfy(r -> {
                    assertThat(r).contains("\"REJECTED\"");
                    PriceLoadReportAssertions.assertNoPriceValues(r, "73519");
                });
        assertThat(output.getAll()).contains("UNAPPROVED_ACTUAL_CHANGE").doesNotContainPattern(STANDALONE_PRICE);
    }

    @Test
    @DisplayName("COLLECTION_FAILED 행은 새 값으로 갱신하고 collection_ref는 건드리지 않는다. 입력에 없는 행은 그대로")
    void collectionFailureRecovers() {
        jdbc.update(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, valid_market_count,"
                        + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at) VALUES"
                        + " (31, 3, '2026-11-02', 'COLLECTION_FAILED', 0, 0, 'FAILED_RULE', 'synthetic-run-1', NOW(6), NOW(6)),"
                        + " (31, 3, '2026-10-30', 'COLLECTION_FAILED', 0, 0, 'FAILED_RULE', 'synthetic-run-0', NOW(6), NOW(6))");

        assertThat(actuals.load(MlSyntheticOutputs.snapshot(), RULE))
                .isEqualTo(new ActualLoadService.Result(3, 1, 0, 1));

        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', price_date, status, IFNULL(price, ''), calc_rule_version,"
                                + " IFNULL(collection_ref, '')) FROM price_daily_actual"
                                + " WHERE price_date <= '2026-11-02' ORDER BY price_date",
                        String.class))
                .containsExactly(
                        "2026-10-30|COLLECTION_FAILED||FAILED_RULE|synthetic-run-0",
                        "2026-11-02|TRADED|2000.0000|" + RULE + "|synthetic-run-1");
        assertThat(count("price_daily_actual_market")).isEqualTo(3);
    }

    @Test
    @DisplayName("카탈로그에 없는 지역·품목·단위, 비활성 행, 같은 코드의 다른 시장명은 아무것도 쓰지 않고 거부")
    void catalogAndMarketRejections() {
        Path otherUnit = snapshot("unit", csv -> csv.replace(",1kg,KINDNAME", ",10kg,KINDNAME"));
        assertActualRejected(otherUnit, "ITEM_OR_UNIT_NOT_IN_CATALOG");
        Path otherRegion = snapshot("region", csv -> csv.replace(",3211,200,245", ",3311,200,245"));
        assertActualRejected(otherRegion, "REGION_NOT_IN_CATALOG");
        jdbc.update("UPDATE price_item SET active = FALSE");
        assertActualRejected(MlSyntheticOutputs.snapshot(), "ITEM_INACTIVE");
        jdbc.update("UPDATE price_item SET active = TRUE");
        jdbc.update("INSERT INTO price_source_market (region_id, market_code, market_code_status, source_market_name,"
                + " created_at, updated_at) VALUES (31, '0320001', 'CONFIRMED', '옛이름', NOW(6), NOW(6))");
        assertActualRejected(MlSyntheticOutputs.snapshot(), "MARKET_NAME_CHANGED_FOR_CODE");

        assertThat(count("price_daily_actual")).isZero();
        assertThat(count("price_source_market")).isEqualTo(1);
        assertThat(count("price_item")).isEqualTo(1);
    }

    @Test
    @DisplayName("실측 중간 DB 오류: 시장·실측·연결 전부 롤백, FAILED 기록, 원인 제거 뒤 같은 입력이 성공")
    void actualDatabaseErrorRollsBackThenRetrySucceeds() {
        // 앞선 날짜들이 INSERT된 뒤 마지막 날짜에서 실제 DB 오류가 나게 한다.
        jdbc.execute("ALTER TABLE price_daily_actual ADD CONSTRAINT ck_test_fault CHECK (price_date <> '2026-11-06')");
        try {
            PriceLoadException failure = rejection(() -> actuals.load(MlSyntheticOutputs.snapshot(), RULE));
            assertThat(failure.code()).isEqualTo("DB_ERROR");
            assertThat(failure.getCause()).isNull();
        } finally {
            jdbc.execute("ALTER TABLE price_daily_actual DROP CHECK ck_test_fault");
        }
        assertThat(count("price_daily_actual")).isZero();
        assertThat(count("price_daily_actual_market")).isZero();
        assertThat(count("price_source_market")).isZero();
        assertThat(reports("result.json"))
                .singleElement()
                .satisfies(r -> assertThat(r).contains("\"FAILED\"", "DB_ERROR"));

        assertThat(actuals.load(MlSyntheticOutputs.snapshot(), RULE).inserted()).isEqualTo(4);
    }

    @Test
    @DisplayName("고정 표본 인수 도구와 대조: 적재기가 저장한 대표값과 I-0~I-3 응답이 같은 기대값")
    void matchesFrozenSampleAcceptance() throws Exception {
        clean();
        region(1, "9101", "합성지역가");
        region(2, "9102", "합성지역나");
        item(1, "900", "901", "01", "1kg", "합성품목가");
        item(2, "900", "902", "01", "10개", "합성품목나");
        // 도구의 합성 표본에는 적재기가 확인하는 요청 열이 없어 같은 표본에 더한다.
        SyntheticSnapshot synthetic = SyntheticSnapshot.write(
                dir,
                "RETAIL",
                csv -> csv.replace("disposition\r\n", "disposition,request_convert_kg_yn,request_start,request_end\r\n")
                        .replaceAll("\"(OBSERVATION|NULL_PRICE)\"\r\n", "\"$1\",N,2026-11-01,2026-11-30\r\n"),
                UnaryOperator.identity());
        FrozenRetailSample sample = FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, synthetic.pins);
        Path manifest = synthetic.snapshotDir.resolve("manifest.json");
        Files.writeString(
                manifest,
                Files.readString(manifest)
                        .replaceFirst("\\{", "{\"snapshot_schema\":1,\"counts\":{\"market_rows\":9},"));

        actuals.load(synthetic.snapshotDir, FrozenRetailSample.RULE_VERSION);

        assertThat(FrozenRetailSample.digest(FrozenRetailSeeder.storedAggregateLines(jdbc)))
                .isEqualTo(synthetic.pins.aggregateSha256());
        assertThat(FrozenRetailSample.digest(apiLines(sample, synthetic.pins))).isEqualTo(synthetic.pins.apiSha256());
    }

    @Test
    @DisplayName("제공 목록 범위: 네 품목 합성 표본에서 초기 카탈로그의 두 품목만 적재하고 재실행은 무변경, 건너뛴 계열의 시장 행은 없다")
    void serviceListScopeLoadsOnlyTheInitialCatalogItems() {
        clean();
        initialCatalog();
        Path snapshot = SyntheticFourItemSnapshot.write(dir.resolve("four-items"));
        // 전체 범위로는 카탈로그에 없는 품목 때문에 입력 전체가 거부된다.
        assertActualRejected(snapshot, "ITEM_OR_UNIT_NOT_IN_CATALOG");
        assertThat(count("price_source_market")).isZero();
        files(REPORTS).forEach(file -> file.toFile().delete());

        assertThat(actuals.load(snapshot, RULE, ServiceItemList.bundled()))
                .isEqualTo(new ActualLoadService.Result(8, 0, 0, 3));

        assertThat(jdbc.queryForList(
                        "SELECT DISTINCT CONCAT_WS('|', region_id, item_id) FROM price_daily_actual ORDER BY 1",
                        String.class))
                .containsExactly("101|101", "101|102", "102|101", "102|102");
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', region_id, market_code_status, source_market_name)"
                                + " FROM price_source_market ORDER BY region_id, source_market_name",
                        String.class))
                .containsExactlyInAnyOrder(
                        "101|CONFIRMED|" + SyntheticFourItemSnapshot.SHARED_MARKET,
                        "102|CONFIRMED|" + SyntheticFourItemSnapshot.SHARED_MARKET,
                        "102|UNKNOWN|" + SyntheticFourItemSnapshot.UNKNOWN_MARKET);
        // 코드 미확인 시장의 값은 지역 대표값에 들어간다(1000·1200 → 1100).
        assertThat(jdbc.queryForObject(
                        "SELECT CONCAT_WS('|', price, valid_market_count) FROM price_daily_actual"
                                + " WHERE region_id = 102 AND item_id = 101 AND price_date = '2026-11-02'",
                        String.class))
                .isEqualTo("1100.0000|2");
        List<String> before = dump();

        assertThat(actuals.load(snapshot, RULE, ServiceItemList.bundled()))
                .isEqualTo(new ActualLoadService.Result(0, 0, 8, 0));

        assertThat(dump()).isEqualTo(before);
        // 목록 v3는 14곳 × 12품목에서 성남 바나나·춘천 시금치를 뺀 166조합. 표본에 있는 4개를 뺀 162개가 표본에 없는 목록 계열이다.
        assertThat(reports("result.json"))
                .hasSize(2)
                .allSatisfy(r -> assertThat(r.replace(" ", ""))
                        .contains(
                                "\"seriesLoaded\":4",
                                "\"seriesSkipped\":4",
                                "\"listSeriesNotInSample\":162",
                                "\"SUCCEEDED\""));
        assertThat(rejection(() -> actuals.load(snapshot, RULE + "_2", ServiceItemList.bundled()))
                        .code())
                .isEqualTo("UNAPPROVED_ACTUAL_CHANGE");
        assertThat(dump()).isEqualTo(before);
    }

    // ------------------------------------------------------------------ 예측

    @Test
    @DisplayName("예측 배치: SUCCEEDED와 결과 4건. 같은 키·같은 내용은 무변경, 내용이 다르면 거부")
    void predictionBatchIsIdempotent() {
        var created = predictions.load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED));

        assertThat(created.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(batches())
                .containsExactly("test-batch-1|SUCCEEDED|2026-11-07|test-model|2026-11-07 09:30:00.123456|4");
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', item_id, region_id, target_date, prediction_interval, predicted_price,"
                                + " IFNULL(lower_bound, ''), IFNULL(upper_bound, ''))"
                                + " FROM price_prediction_result ORDER BY target_date",
                        String.class))
                .containsExactly(
                        "3|31|2026-11-08|TEST_DAY|2200.0000||",
                        "3|31|2026-11-14|TEST_DAY|2200.0000||",
                        "3|31|2026-11-21|TEST_DAY|2200.0000||",
                        "3|31|2026-12-05|TEST_DAY|2200.0000||");
        List<String> before = dump();

        var again = predictions.load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED));

        assertThat(again).isEqualTo(new PredictionLoadService.Result(Outcome.UNCHANGED, created.batchId(), 4));
        assertThat(dump()).isEqualTo(before);
        Path changed = artifact(
                "changed", json -> replaceFirst(json, "\"predicted_price\": 2200.0", "\"predicted_price\": 2201.0"));
        assertThat(rejection(() -> predictions.load(changed, request("test-batch-1", GENERATED)))
                        .code())
                .isEqualTo("BATCH_KEY_CONTENT_CONFLICT");
        assertThat(rejection(() -> predictions.load(
                                MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED.plusHours(1))))
                        .code())
                .isEqualTo("BATCH_KEY_CONTENT_CONFLICT");
        assertThat(dump()).isEqualTo(before);
    }

    @Test
    @DisplayName("거부되는 예측값 하나: 배치는 FAILED·결과 0건, 이전 정상 배치가 계속 선택되고, 새 batch_key 재시도는 성공")
    void rejectedValueFailsTheWholeBatch(CapturedOutput output) {
        long first = predictions
                .load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED))
                .batchId();
        // 마지막 점만 거부되게 한다.
        Path bad = artifact("bad", json -> {
            int last = json.lastIndexOf("\"predicted_price\": 2200.0");
            return json.substring(0, last) + "\"predicted_price\": -73519.0"
                    + json.substring(last + "\"predicted_price\": 2200.0".length());
        });

        PriceLoadException failure =
                rejection(() -> predictions.load(bad, request("test-batch-2", GENERATED.plusDays(1))));

        assertThat(failure.code()).isEqualTo("PREDICTION_NONPOSITIVE");
        assertThat(batches())
                .containsExactly(
                        "test-batch-1|SUCCEEDED|2026-11-07|test-model|2026-11-07 09:30:00.123456|4",
                        "test-batch-2|FAILED|2026-11-07|test-model||0");
        assertThat(latestSucceededBatch()).containsExactly(first);
        assertThat(reports("result.json").stream().filter(r -> r.contains("PREDICTION_NONPOSITIVE")))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r).contains("test-batch-2", "\"FAILED\"", "horizon=28");
                    PriceLoadReportAssertions.assertNoPriceValues(r, "73519");
                });
        assertThat(output.getAll()).contains("PREDICTION_NONPOSITIVE").doesNotContainPattern(STANDALONE_PRICE);

        assertThat(rejection(() -> predictions.load(MlSyntheticOutputs.artifact(), request("test-batch-2", GENERATED)))
                        .code())
                .isEqualTo("BATCH_KEY_NOT_RETRYABLE");
        long retried = predictions
                .load(MlSyntheticOutputs.artifact(), request("test-batch-3", GENERATED.plusDays(1)))
                .batchId();
        assertThat(latestSucceededBatch()).containsExactly(retried);
    }

    @Test
    @DisplayName("결과 INSERT 중간의 DB 오류: 먼저 넣은 결과까지 롤백, 배치 FAILED, 원인 제거 뒤 새 키가 성공")
    void predictionDatabaseErrorLeavesNoPartialResults() {
        jdbc.execute(
                "ALTER TABLE price_prediction_result ADD CONSTRAINT ck_test_fault CHECK (target_date <> '2026-11-21')");
        try {
            assertThat(rejection(() ->
                                    predictions.load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED)))
                            .code())
                    .isEqualTo("DB_ERROR");
        } finally {
            jdbc.execute("ALTER TABLE price_prediction_result DROP CHECK ck_test_fault");
        }

        assertThat(batches()).containsExactly("test-batch-1|FAILED|2026-11-07|test-model||0");
        assertThat(latestSucceededBatch()).isEmpty();
        assertThat(predictions
                        .load(MlSyntheticOutputs.artifact(), request("test-batch-2", GENERATED))
                        .results())
                .isEqualTo(4);
    }

    @Test
    @DisplayName("카탈로그에 없는 품목·선언하지 않은 간격은 FAILED, 남은 RUNNING 키는 건드리지 않고 거부, 머리가 틀리면 배치 없음")
    void batchStateBoundaries() {
        jdbc.update("UPDATE price_item SET unit = '10kg'");
        assertThat(rejection(() -> predictions.load(MlSyntheticOutputs.artifact(), request("no-item", GENERATED)))
                        .code())
                .isEqualTo("ITEM_OR_UNIT_NOT_IN_CATALOG");
        jdbc.update("UPDATE price_item SET unit = '1kg'");
        assertThat(rejection(() -> predictions.load(
                                MlSyntheticOutputs.artifact(),
                                new PredictionLoadService.Request(
                                        "no-interval", "test-model", GENERATED, Map.of(1, "TEST_DAY"))))
                        .code())
                .isEqualTo("INTERVAL_NOT_DECLARED");
        jdbc.update("INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, created_at,"
                + " updated_at) VALUES ('left-running', '2026-11-07', 'test-model', 'RUNNING', NOW(6), NOW(6))");
        assertThat(rejection(() -> predictions.load(MlSyntheticOutputs.artifact(), request("left-running", GENERATED)))
                        .code())
                .isEqualTo("BATCH_KEY_NOT_RETRYABLE");
        Path unsupported =
                artifact("unsupported", json -> replaceFirst(json, "\"artifact_schema\": 1", "\"artifact_schema\": 2"));
        assertThat(rejection(() -> predictions.load(unsupported, request("bad-header", GENERATED)))
                        .code())
                .isEqualTo("UNSUPPORTED_ARTIFACT");

        assertThat(batches())
                .containsExactly(
                        "no-item|FAILED|2026-11-07|test-model||0",
                        "no-interval|FAILED|2026-11-07|test-model||0",
                        "left-running|RUNNING|2026-11-07|test-model||0");
        assertThat(count("price_prediction_result")).isZero();
        assertThat(latestSucceededBatch()).isEmpty();
    }

    // ------------------------------------------------------------------ 예측 v2 머리(SCRUM-71)

    @Test
    @DisplayName("v2 머리: 해시가 틀리면 배치 행 없음. 맞으면 같은 라벨 4건, 같은 머리는 무변경, 같은 키·다른 머리는 충돌, 실패한 키는 재사용 거부")
    void manifestBatchFollowsTheSameRules() throws IOException {
        Path tampered = MlSyntheticOutputs.forecastBatch(
                dir.resolve("tampered"), "test-batch-v2", "2026-11-07T09:30:00.123456");
        // 머리를 만든 뒤 몸통을 바꾼다(머리의 해시는 형식상 맞지만 몸통 바이트와 다르다).
        Path body = dir.resolve("tampered/forecast_artifact.json");
        Files.writeString(
                body,
                replaceFirst(
                        Files.readString(body, StandardCharsets.UTF_8),
                        "\"predicted_price\": 2200.0",
                        "\"predicted_price\": 2201.0"),
                StandardCharsets.UTF_8);
        assertThat(rejection(() -> predictions.loadManifest(tampered)).code()).isEqualTo("FORECAST_DIGEST_MISMATCH");
        assertThat(count("price_prediction_batch")).isZero();
        assertThat(count("price_prediction_result")).isZero();

        Path manifest =
                MlSyntheticOutputs.forecastBatch(dir.resolve("v2"), "test-batch-v2", "2026-11-07T09:30:00.123456");
        var created = predictions.loadManifest(manifest);

        assertThat(created.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(batches())
                .containsExactly("test-batch-v2|SUCCEEDED|2026-11-07|test-model|2026-11-07 09:30:00.123456|4");
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', item_id, region_id, target_date, prediction_interval, predicted_price,"
                                + " IFNULL(lower_bound, ''), IFNULL(upper_bound, ''))"
                                + " FROM price_prediction_result ORDER BY target_date",
                        String.class))
                .containsExactly(
                        "3|31|2026-11-08|D1_D7_D14_D28|2200.0000||",
                        "3|31|2026-11-14|D1_D7_D14_D28|2200.0000||",
                        "3|31|2026-11-21|D1_D7_D14_D28|2200.0000||",
                        "3|31|2026-12-05|D1_D7_D14_D28|2200.0000||");
        assertThat(reports("result.json").stream().filter(r -> r.contains("test-evaluation-1")))
                .singleElement()
                .satisfies(r -> assertThat(r).contains("\"SUCCEEDED\"", "agrihungry-forecast-batch-v2"));
        List<String> before = dump();

        assertThat(predictions.loadManifest(manifest))
                .isEqualTo(new PredictionLoadService.Result(Outcome.UNCHANGED, created.batchId(), 4));
        Path regenerated =
                MlSyntheticOutputs.forecastBatch(dir.resolve("v2-later"), "test-batch-v2", "2026-11-07T10:30:00");
        assertThat(rejection(() -> predictions.loadManifest(regenerated)).code())
                .isEqualTo("BATCH_KEY_CONTENT_CONFLICT");
        assertThat(dump()).isEqualTo(before);

        jdbc.update("UPDATE price_item SET unit = '10kg'");
        Path noItem =
                MlSyntheticOutputs.forecastBatch(dir.resolve("no-item"), "test-batch-v2-b", "2026-11-08T09:00:00");
        assertThat(rejection(() -> predictions.loadManifest(noItem)).code()).isEqualTo("ITEM_OR_UNIT_NOT_IN_CATALOG");
        jdbc.update("UPDATE price_item SET unit = '1kg'");
        assertThat(rejection(() -> predictions.loadManifest(noItem)).code()).isEqualTo("BATCH_KEY_NOT_RETRYABLE");
        assertThat(batches())
                .containsExactly(
                        "test-batch-v2|SUCCEEDED|2026-11-07|test-model|2026-11-07 09:30:00.123456|4",
                        "test-batch-v2-b|FAILED|2026-11-07|test-model||0");
    }

    // ------------------------------------------------------------------ 커넥션

    @Test
    @DisplayName("적재 경로는 커넥션 하나로 끝난다: 풀의 나머지를 모두 잡아도 실측·예측 생성·재실행·실패 표시가 된다(mybatis.md 9.1)")
    void loadPathsNeedOneConnection() throws SQLException {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 1; i < pool.getMaximumPoolSize(); i++) {
                held.add(pool.getConnection());
            }
            assertThat(actuals.load(MlSyntheticOutputs.snapshot(), RULE).inserted())
                    .isEqualTo(4);
            assertThat(predictions
                            .load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED))
                            .outcome())
                    .isEqualTo(Outcome.CREATED);
            assertThat(predictions
                            .load(MlSyntheticOutputs.artifact(), request("test-batch-1", GENERATED))
                            .outcome())
                    .isEqualTo(Outcome.UNCHANGED);
            assertThat(rejection(() -> predictions.load(
                                    MlSyntheticOutputs.artifact(),
                                    new PredictionLoadService.Request(
                                            "test-batch-2", "test-model", GENERATED, Map.of(1, "TEST_DAY"))))
                            .code())
                    .isEqualTo("INTERVAL_NOT_DECLARED");
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(held.size());
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }
        assertThat(batches())
                .containsExactly(
                        "test-batch-1|SUCCEEDED|2026-11-07|test-model|2026-11-07 09:30:00.123456|4",
                        "test-batch-2|FAILED|2026-11-07|test-model||0");
    }

    // ------------------------------------------------------------------ 보조

    private static PredictionLoadService.Request request(String key, LocalDateTime generatedAt) {
        return new PredictionLoadService.Request(key, "test-model", generatedAt, INTERVALS);
    }

    private static PriceLoadException rejection(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        PriceLoadException failure = catchThrowableOfType(PriceLoadException.class, call);
        assertThat(failure).isNotNull();
        return failure;
    }

    private void assertActualRejected(Path snapshot, String code) {
        assertThat(rejection(() -> actuals.load(snapshot, RULE)).code()).isEqualTo(code);
    }

    private Path snapshot(String name, UnaryOperator<String> edit) {
        return MlSyntheticOutputs.snapshot(dir.resolve(name), edit);
    }

    private Path artifact(String name, UnaryOperator<String> edit) {
        return MlSyntheticOutputs.artifact(dir.resolve(name + ".json"), edit);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    /** 가격 테이블 전체(id·시각 포함). 두 값이 같으면 어떤 행도 추가·변경·삭제되지 않았다. */
    private List<String> dump() {
        List<String> lines = new ArrayList<>();
        for (String table : TABLES) {
            jdbc.queryForList("SELECT * FROM " + table).stream()
                    .map(row -> table + row.toString())
                    .sorted()
                    .forEach(lines::add);
        }
        return lines;
    }

    private List<String> batches() {
        return jdbc.queryForList(
                "SELECT CONCAT_WS('|', batch_key, status, base_date, model_version, IFNULL(generated_at, ''),"
                        + " (SELECT COUNT(*) FROM price_prediction_result r WHERE r.batch_id = b.id))"
                        + " FROM price_prediction_batch b ORDER BY id",
                String.class);
    }

    /** {@code docs/db/price.md} §6.3(W7)의 선택 쿼리. I-4 자체의 선택은 PricePredictionApiIntegrationTest가 본다. */
    private List<Long> latestSucceededBatch() {
        return jdbc.queryForList(
                "SELECT b.id FROM price_prediction_batch b WHERE b.status = 'SUCCEEDED'"
                        + " AND EXISTS (SELECT 1 FROM price_prediction_result r WHERE r.batch_id = b.id"
                        + " AND r.item_id = 3 AND r.region_id = 31 AND r.prediction_interval = 'TEST_DAY')"
                        + " ORDER BY b.base_date DESC, b.generated_at DESC, b.id DESC LIMIT 1",
                Long.class);
    }

    /** 이 클래스는 테스트마다 가격 테이블을 비우므로 초기 카탈로그의 식별 값을 다시 넣는다. */
    private void initialCatalog() {
        ServiceCatalogFixture.REGIONS.forEach(r -> region(r.id(), r.code(), r.name()));
        ServiceCatalogFixture.ITEMS.forEach(
                i -> item(i.id(), i.categoryCode(), i.productCode(), i.varietyCode(), i.unit(), i.productName()));
    }

    private void region(long id, String code, String name) {
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, TRUE, NOW(6), NOW(6))",
                id,
                code,
                name);
    }

    private void item(long id, String category, String product, String variety, String unit, String name) {
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, '04', ?, ?, '합성품종', '합성등급', TRUE, NOW(6), NOW(6))",
                id,
                category,
                product,
                variety,
                unit,
                name);
    }

    private static List<String> reports(String suffix) {
        return files(REPORTS).stream()
                .filter(f -> f.getFileName().toString().endsWith(suffix))
                .map(f -> {
                    try {
                        return Files.readString(f, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .toList();
    }

    private static List<Path> files(Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            return files.sorted(Comparator.naturalOrder()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("price-load-reports");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
