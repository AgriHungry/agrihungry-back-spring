package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.load.MlSyntheticOutputs;
import com.agrihungry.price.load.PredictionLoadService;
import com.agrihungry.price.load.PriceLoadGate;
import com.agrihungry.price.mapper.PricePredictionMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * I-4를 실제 MySQL(Flyway 가격 스키마)·보안 체인으로 검증한다. 카탈로그·배치·결과는 모두 <b>합성 값</b>이며 테스트가 넣고 비운다. 간격 라벨 {@code TEST_DAY}·
 * 모델 버전·배치 키·허용 목록은 이 테스트에서만 뜻이 있다. 서비스 날짜는 {@link MutableClock}으로 고정한다(기본 {@code TODAY}).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY",
            PriceLoadGate.ENABLED_PROPERTY + "=true",
            PriceLoadGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            "app.price.read-api.availability.regions.3211=1,2,3",
            "app.price.read-api.availability.regions.9102=1"
        })
class PricePredictionApiIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(PricePredictionApiIntegrationTest.class);

    private static final long REGION = 31;
    private static final long OTHER_REGION = 32;
    private static final long CABBAGE = 1;
    private static final long INACTIVE = 2;
    private static final long ONION = 3;
    private static final long UNOFFERED = 4;
    private static final String INTERVAL = "TEST_DAY";
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 27);
    private static final List<String> TABLES =
            List.of("price_prediction_result", "price_prediction_batch", "price_item", "price_region");

    private static final Path REPORTS = temporaryDirectory();

    @DynamicPropertySource
    static void reportDirectory(DynamicPropertyRegistry registry) {
        registry.add("app.price.load.report-dir", REPORTS::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private PredictionLoadService loader;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private MutableClock clock;

    @BeforeEach
    void catalog() {
        clean();
        todayIs(TODAY);
        region(REGION, "3211", true);
        region(OTHER_REGION, "9102", true);
        region(33, "9103", false);
        item(CABBAGE, "211", "1포기", "배추", true);
        item(INACTIVE, "231", "1개", "무", false);
        item(ONION, "245", "1kg", "양파", true);
        item(UNOFFERED, "246", "1kg", "파", true);
    }

    @AfterEach
    void clean() {
        TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
    }

    @Test
    @DisplayName("정상 조회: 대상일 오름차순 전부, 정수 원 HALF_UP, 저장된 구간은 같은 규칙으로 내고 없으면 null, KST 오프셋 시각")
    void series() throws Exception {
        long batch = batch("b1", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        // 날짜 역순으로 넣는다. 앞의 두 점에만 구간 값을 저장한다.
        point(batch, CABBAGE, REGION, "2027-11-20", INTERVAL, "4100.4999");
        point(batch, CABBAGE, REGION, "2026-11-22", INTERVAL, "4000.5000");
        jdbc.update("UPDATE price_prediction_result SET lower_bound = 3000.4999, upper_bound = 4999.5000");
        point(batch, CABBAGE, REGION, "2026-11-21", INTERVAL, "3900.0000");
        // 다른 품목·지역·간격(대소문자만 다른 라벨 포함)의 점은 섞이지 않는다.
        point(batch, ONION, REGION, "2026-11-23", INTERVAL, "1111");
        point(batch, CABBAGE, OTHER_REGION, "2026-11-24", INTERVAL, "2222");
        point(batch, CABBAGE, REGION, "2026-11-21", "TEST_WEEK", "3333");
        point(batch, CABBAGE, REGION, "2026-11-25", "test_day", "4444");

        mockMvc.perform(predictions(CABBAGE, "3211"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.itemId").value(1))
                .andExpect(jsonPath("$.item.name").value("배추"))
                .andExpect(jsonPath("$.region").value("3211"))
                .andExpect(jsonPath("$.unit").value("1포기"))
                .andExpect(jsonPath("$.source").value("SYNTHETIC"))
                .andExpect(jsonPath("$.priceType").value("RETAIL"))
                .andExpect(jsonPath("$.currency").value("KRW"))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.baseDate").value("2026-11-20"))
                .andExpect(jsonPath("$.generatedAt").value("2026-11-20T09:30:00+09:00"))
                .andExpect(jsonPath("$.modelVersion").value("model-b1"))
                .andExpect(jsonPath("$.interval").value(INTERVAL))
                .andExpect(jsonPath("$.predictions[*].date", contains("2026-11-21", "2026-11-22", "2027-11-20")))
                .andExpect(jsonPath("$.predictions[*].price", contains(3900, 4001, 4100)))
                .andExpect(jsonPath("$.predictions[0]", hasKey("lowerBound")))
                .andExpect(jsonPath("$.predictions[0].lowerBound").value(nullValue()))
                .andExpect(jsonPath("$.predictions[0].upperBound").value(nullValue()))
                .andExpect(jsonPath("$.predictions[1].lowerBound").value(3000))
                .andExpect(jsonPath("$.predictions[1].upperBound").value(5000));
    }

    @Test
    @DisplayName("기간 지정은 양끝 포함, 기간에 점이 없으면 배치 정보는 있고 available false")
    void range() throws Exception {
        long batch = batch("b1", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        for (String date : List.of("2026-11-21", "2026-11-22", "2026-11-23", "2026-11-24")) {
            point(batch, CABBAGE, REGION, date, INTERVAL, "3900");
        }

        mockMvc.perform(predictions(CABBAGE, "3211", "2026-11-22", "2026-11-23"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.predictions[*].date", contains("2026-11-22", "2026-11-23")));
        mockMvc.perform(predictions(CABBAGE, "3211", "2026-12-01", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.predictions", hasSize(0)))
                .andExpect(jsonPath("$.baseDate").value("2026-11-20"))
                .andExpect(jsonPath("$.modelVersion").value("model-b1"))
                .andExpect(jsonPath("$.interval").value(INTERVAL));
    }

    @Test
    @DisplayName("배치가 없으면 available false와 null 배치 필드. 다른 조합·간격의 결과만 있는 SUCCEEDED 배치도 같다")
    void noBatch() throws Exception {
        expectNoBatch();

        long batch = batch("other", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        point(batch, ONION, REGION, "2026-11-21", INTERVAL, "1000");
        point(batch, CABBAGE, REGION, "2026-11-21", "TEST_WEEK", "1000");
        batch("empty", "2026-11-21", "SUCCEEDED", "2026-11-21T09:30:00");

        expectNoBatch();
    }

    @Test
    @DisplayName("RUNNING·FAILED 배치는 그것만 있어도, 더 최신이어도 노출하지 않는다")
    void onlySucceeded() throws Exception {
        long running = batch("running", "2026-11-25", "RUNNING", null);
        point(running, CABBAGE, REGION, "2026-11-26", INTERVAL, "7000");
        long failed = batch("failed", "2026-11-26", "FAILED", "2026-11-26T09:30:00");
        point(failed, CABBAGE, REGION, "2026-11-27", INTERVAL, "8000");

        expectNoBatch();

        long succeeded = batch("ok", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        point(succeeded, CABBAGE, REGION, "2026-11-21", INTERVAL, "3900");

        expectBatch("model-ok", 3900);
        mockMvc.perform(predictions(CABBAGE, "3211", "2026-11-26", "2026-11-27"))
                .andExpect(jsonPath("$.predictions", hasSize(0)));
    }

    @Test
    @DisplayName("W7: base_date → generated_at → id 순. 백필은 이기지 못하고, 조합 결과가 없는 새 배치는 건너뛴다")
    void latestBatch() throws Exception {
        long first = batch("first", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        point(first, CABBAGE, REGION, "2026-11-21", INTERVAL, "1000");
        point(first, CABBAGE, REGION, "2026-11-22", INTERVAL, "1001");
        expectBatch("model-first", 1000);

        long backfill = batch("backfill", "2026-11-19", "SUCCEEDED", "2026-11-30T09:30:00");
        point(backfill, CABBAGE, REGION, "2026-11-20", INTERVAL, "500");
        expectBatch("model-first", 1000);

        long regenerated = batch("regen", "2026-11-20", "SUCCEEDED", "2026-11-20T10:00:00");
        point(regenerated, CABBAGE, REGION, "2026-11-21", INTERVAL, "2000");
        expectBatch("model-regen", 2000);
        // 선택한 배치에 없는 날짜를 이전 배치에서 채우지 않는다.
        mockMvc.perform(predictions(CABBAGE, "3211")).andExpect(jsonPath("$.predictions", hasSize(1)));

        long tie = batch("tie", "2026-11-20", "SUCCEEDED", "2026-11-20T10:00:00");
        point(tie, CABBAGE, REGION, "2026-11-21", INTERVAL, "3000");
        expectBatch("model-tie", 3000);

        long otherItem = batch("other-item", "2026-11-28", "SUCCEEDED", "2026-11-28T09:30:00");
        point(otherItem, ONION, REGION, "2026-11-29", INTERVAL, "9000");
        expectBatch("model-tie", 3000);

        long newest = batch("newest", "2026-11-27", "SUCCEEDED", "2026-11-27T09:30:00");
        point(newest, CABBAGE, REGION, "2026-11-28", INTERVAL, "4000");
        expectBatch("model-newest", 4000);
        // 요청 기간은 배치 선택에 쓰지 않는다. 이전 배치에만 있는 날짜를 찾아가지 않는다.
        mockMvc.perform(predictions(CABBAGE, "3211", "2026-11-21", "2026-11-22"))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.modelVersion").value("model-newest"));
    }

    @Test
    @DisplayName("신선도: 기준일 7일째는 표시하고 8일째는 배치 없음과 같다. 이전 배치로 내려가지 않고 행은 남는다")
    void freshness() throws Exception {
        long older = batch("older", "2026-11-19", "SUCCEEDED", "2026-11-19T09:30:00");
        point(older, CABBAGE, REGION, "2026-12-01", INTERVAL, "1000");
        long latest = batch("latest", "2026-11-20", "SUCCEEDED", "2026-11-20T09:30:00");
        point(latest, CABBAGE, REGION, "2026-12-01", INTERVAL, "2000");

        todayIs(LocalDate.of(2026, 11, 27));
        expectBatch("model-latest", 2000);

        todayIs(LocalDate.of(2026, 11, 28));
        expectNoBatch();
        mockMvc.perform(predictions(CABBAGE, "3211", "2026-12-01", "2026-12-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.predictions", hasSize(0)))
                .andExpect(jsonPath("$.baseDate").value(nullValue()))
                .andExpect(jsonPath("$.interval").value(nullValue()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_prediction_batch", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_prediction_result", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("오류: 없는·비활성 지역과 품목, 제공 목록 밖 조합, 입력 오류. 공개 경로라 잘못된 Bearer도 200")
    void errors() throws Exception {
        expectCode(predictions(99, "0000"), 404, "REGION_NOT_FOUND");
        expectCode(predictions(CABBAGE, "9103"), 404, "REGION_NOT_FOUND");
        expectCode(predictions(99, "3211"), 404, "ITEM_NOT_FOUND");
        expectCode(predictions(INACTIVE, "3211"), 404, "ITEM_NOT_FOUND");
        expectCode(predictions(UNOFFERED, "3211"), 404, "ITEM_NOT_AVAILABLE_IN_REGION");
        expectCode(predictions(ONION, "9102"), 404, "ITEM_NOT_AVAILABLE_IN_REGION");
        expectCode(get("/api/v1/price-predictions"), 400, "INVALID_INPUT");
        expectCode(predictions(CABBAGE, "3211").param("from", "2026-11-21"), 400, "INVALID_INPUT");
        expectCode(predictions(CABBAGE, "3211", "2026-11-22", "2026-11-21"), 400, "INVALID_INPUT");
        expectCode(predictions(CABBAGE, "3211", "2026/11/21", "2026-11-22"), 400, "INVALID_INPUT");
        mockMvc.perform(predictions(CABBAGE, "3211").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("적재 경로(PredictionLoadService)로 넣은 ML 합성 산출물을 I-4로 읽는다")
    void loadedArtifactIsReadable() throws Exception {
        todayIs(LocalDate.of(2026, 11, 14));
        loader.load(
                MlSyntheticOutputs.artifact(),
                new PredictionLoadService.Request(
                        "synthetic-batch-1",
                        "test-model",
                        LocalDateTime.of(2026, 11, 7, 9, 30, 0, 123_456_000),
                        Map.of(1, INTERVAL, 7, INTERVAL, 14, INTERVAL, 28, INTERVAL)));

        mockMvc.perform(predictions(ONION, "3211"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.unit").value("1kg"))
                .andExpect(jsonPath("$.baseDate").value("2026-11-07"))
                .andExpect(jsonPath("$.generatedAt").value("2026-11-07T09:30:00.123456+09:00"))
                .andExpect(jsonPath("$.modelVersion").value("test-model"))
                .andExpect(jsonPath("$.interval").value(INTERVAL))
                .andExpect(jsonPath(
                        "$.predictions[*].date", contains("2026-11-08", "2026-11-14", "2026-11-21", "2026-12-05")))
                .andExpect(jsonPath("$.predictions[*].price", contains(2200, 2200, 2200, 2200)));
    }

    @Test
    @DisplayName("EXPLAIN: 배치 선택과 예측점 조회는 어느 테이블도 전체 스캔하지 않고 기존 인덱스를 쓴다")
    void queriesUseIndexes() {
        // 옵티마이저가 의미 있는 계획을 고르도록 합성 행을 늘린다. 상태·품목·지역을 섞는다.
        // 한 트랜잭션으로 넣는다(행마다 커밋하면 느린 로컬 Docker에서 수 분이 걸린다).
        long wanted = transaction.execute(status -> bulkRows());
        jdbc.queryForList("ANALYZE TABLE price_prediction_batch, price_prediction_result");
        Map<String, Object> all =
                Map.of("regionId", REGION, "itemId", CABBAGE, "interval", INTERVAL, "batchId", wanted);
        Map<String, Object> wholeBatch = new HashMap<>(all);
        wholeBatch.put("from", null);
        wholeBatch.put("to", null);
        Map<String, Object> inRange = new HashMap<>(all);
        inRange.put("from", LocalDate.of(2026, 10, 31));
        inRange.put("to", LocalDate.of(2026, 11, 3));

        for (BoundStatement statement :
                List.of(bound("latestSucceededBatch", all), bound("points", wholeBatch), bound("points", inRange))) {
            List<String> plan = jdbc.queryForList("EXPLAIN " + statement.sql(), statement.arguments()).stream()
                    .map(row -> "table=" + row.get("table") + " type=" + row.get("type") + " key=" + row.get("key")
                            + " rows=" + row.get("rows") + " extra=" + row.get("Extra"))
                    .toList();
            log.info("EXPLAIN {}", plan);
            assertThat(plan).isNotEmpty().allSatisfy(line -> assertThat(line).doesNotContain("type=ALL", "key=null"));
        }
    }

    private record BoundStatement(String sql, Object[] arguments) {}

    /** 매퍼가 실제로 실행하는 SQL({@code ?} 자리표시자)과 그 순서의 인자. */
    private BoundStatement bound(String id, Map<String, Object> parameters) {
        BoundSql sql = sqlSessionFactory
                .getConfiguration()
                .getMappedStatement(PricePredictionMapper.class.getName() + "." + id)
                .getBoundSql(parameters);
        return new BoundStatement(
                sql.getSql(),
                sql.getParameterMappings().stream()
                        .map(mapping -> parameters.get(mapping.getProperty()))
                        .toArray());
    }

    /** 배치 60개 × 품목 3 × 지역 2 × 대상일 10. 마지막 배치 id를 돌려준다. */
    private long bulkRows() {
        long last = 0;
        for (int i = 0; i < 60; i++) {
            LocalDate base = LocalDate.of(2026, 9, 1).plusDays(i);
            String state = i % 10 == 0 ? "FAILED" : "SUCCEEDED";
            last = batch("bulk-" + i, base.toString(), state, base + "T09:00:00");
            for (long item : List.of(CABBAGE, ONION, UNOFFERED)) {
                for (long region : List.of(REGION, OTHER_REGION)) {
                    for (int day = 1; day <= 10; day++) {
                        point(last, item, region, base.plusDays(day).toString(), INTERVAL, "1000");
                    }
                }
            }
        }
        return last;
    }

    private void todayIs(LocalDate date) {
        clock.setTo(date.atTime(12, 0).atZone(ClockConfig.KST).toInstant());
    }

    private void expectNoBatch() throws Exception {
        mockMvc.perform(predictions(CABBAGE, "3211"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.predictions", hasSize(0)))
                .andExpect(jsonPath("$", hasKey("baseDate")))
                .andExpect(jsonPath("$.baseDate").value(nullValue()))
                .andExpect(jsonPath("$", hasKey("generatedAt")))
                .andExpect(jsonPath("$.generatedAt").value(nullValue()))
                .andExpect(jsonPath("$", hasKey("modelVersion")))
                .andExpect(jsonPath("$.modelVersion").value(nullValue()))
                .andExpect(jsonPath("$", hasKey("interval")))
                .andExpect(jsonPath("$.interval").value(nullValue()))
                .andExpect(jsonPath("$.unit").value("1포기"));
    }

    private void expectBatch(String modelVersion, int firstPrice) throws Exception {
        mockMvc.perform(predictions(CABBAGE, "3211"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modelVersion").value(modelVersion))
                .andExpect(jsonPath("$.predictions[0].price").value(firstPrice));
    }

    private void expectCode(MockHttpServletRequestBuilder request, int expected, String code) throws Exception {
        mockMvc.perform(request)
                .andExpect(status().is(expected))
                .andExpect(jsonPath("$.code").value(code));
    }

    private static MockHttpServletRequestBuilder predictions(long itemId, String region) {
        return get("/api/v1/price-predictions")
                .param("itemId", String.valueOf(itemId))
                .param("region", region);
    }

    private static MockHttpServletRequestBuilder predictions(long itemId, String region, String from, String to) {
        return predictions(itemId, region).param("from", from).param("to", to);
    }

    private void region(long id, String code, boolean active) {
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, '합성지역', ?, NOW(6), NOW(6))",
                id,
                code,
                active);
    }

    private void item(long id, String product, String unit, String name, boolean active) {
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '200', ?, '00', '04', ?, ?, '합성품종', '합성등급', ?, NOW(6), NOW(6))",
                id,
                product,
                unit,
                name,
                active);
    }

    private long batch(String key, String baseDate, String state, String generatedAt) {
        jdbc.update(
                "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, generated_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, NOW(6), NOW(6))",
                key,
                LocalDate.parse(baseDate),
                "model-" + key,
                state,
                generatedAt == null ? null : LocalDateTime.parse(generatedAt));
        return jdbc.queryForObject("SELECT id FROM price_prediction_batch WHERE batch_key = ?", Long.class, key);
    }

    private void point(long batch, long item, long region, String date, String interval, String price) {
        jdbc.update(
                "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date, prediction_interval,"
                        + " predicted_price, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW(6))",
                batch,
                item,
                region,
                LocalDate.parse(date),
                interval,
                new BigDecimal(price));
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("price-prediction-reports");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
