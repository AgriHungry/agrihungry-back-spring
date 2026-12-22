package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 가격 계약 스키마(SCRUM-65, docs/db/price.md)의 키·CHECK·FK와 최신 정상 배치 선택을 실제 MySQL로 검증한다. 카탈로그는 합성 값이다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class PriceSchemaTest {

    private static final String VERSION = "202612011700";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 27);

    @Autowired
    private JdbcTemplate jdbc;

    private long regionA;
    private long regionB;
    private long item;

    @BeforeEach
    void setUp() {
        clean();
        regionA = region("9001", "테스트지역A");
        regionB = region("9002", "테스트지역B");
        item = item("1포기");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "price_prediction_result",
                "price_prediction_batch",
                "price_daily_actual_market",
                "price_daily_actual",
                "price_source_market",
                "price_item",
                "price_region")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("Flyway 이력에 가격 마이그레이션이 성공으로 기록된다(ML 스키마 버전 가드의 기준)")
    void flywayHistory_recordsPriceMigration() {
        assertThat(jdbc.queryForObject(
                        "SELECT description FROM flyway_schema_history WHERE version = ? AND success = TRUE",
                        String.class,
                        VERSION))
                .isEqualTo("create price");
    }

    // ---------------------------------------------------------------------------------------------
    // 카탈로그 (D17)
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("카탈로그: 같은 코드라도 단위가 다르면 다른 item, 지역코드·item 조합은 유일하고 빈 값은 거부")
    void catalog_keys() {
        item("10개");
        assertRejected(() -> item("1포기"), "uk_price_item_codes_unit");
        assertRejected(() -> item(""), "ck_price_item_codes_not_blank");
        assertRejected(() -> region("9001", "중복"), "uk_price_region_source_region_code");
        assertRejected(() -> region("", "빈 코드"), "ck_price_region_code_not_blank");
    }

    // ---------------------------------------------------------------------------------------------
    // 시장 식별 (D17)
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("시장: UNKNOWN은 지역 + 원천 이름 원문으로 식별되고 다른 시장과 추정 병합되지 않는다")
    void unknownMarket_identifiedByRegionAndRawName() {
        String uk = "uk_price_source_market_region_id_unknown_market_name";
        market(regionA, null, "UNKNOWN", "C-유통");

        // 같은 지역·같은 원문 이름의 UNKNOWN은 한 행뿐이다.
        assertRejected(() -> market(regionA, null, "UNKNOWN", "C-유통"), uk);

        // 다른 지역, 대소문자·끝 공백만 다른 이름, 같은 이름의 공식 코드 시장은 모두 별개 행이다(병합하지 않음).
        market(regionB, null, "UNKNOWN", "C-유통");
        market(regionA, null, "UNKNOWN", "c-유통");
        market(regionA, null, "UNKNOWN", "C-유통 ");
        market(regionA, "0350401", "CONFIRMED", "C-유통");

        String sql = "SELECT source_market_name FROM price_source_market WHERE region_id = ? ORDER BY id";
        List<String> names = jdbc.queryForList(sql, String.class, regionA);
        assertThat(names).containsExactly("C-유통", "c-유통", "C-유통 ", "C-유통");
    }

    @Test
    @DisplayName("시장: 공식 코드는 지역 안에서 유일하고, 상태와 코드 유무가 맞지 않으면 CHECK로 거부")
    void confirmedMarket_codeRules() {
        String uk = "uk_price_source_market_region_id_market_code";
        String ck = "ck_price_source_market_code_status";
        long confirmed = market(regionA, "0330001", "CONFIRMED", "육거리");
        market(regionB, "0330001", "CONFIRMED", "육거리");
        assertRejected(() -> market(regionA, "0330001", "CONFIRMED", "육거리2"), uk);
        // UNKNOWN 식별 키(생성 컬럼)는 CONFIRMED 행에서 NULL이다.
        String keySql = "SELECT unknown_market_name FROM price_source_market WHERE id = ?";
        assertThat(jdbc.queryForObject(keySql, String.class, confirmed)).isNull();

        assertRejected(() -> market(regionA, "0330002", "UNKNOWN", "x"), ck);
        assertRejected(() -> market(regionA, null, "CONFIRMED", "x"), ck);
        assertRejected(() -> market(regionA, "", "CONFIRMED", "x"), ck);
        assertRejected(() -> market(regionA, null, "unknown", "x"), ck);
        assertRejected(() -> market(regionA, null, "UNKNOWN", ""), "ck_price_source_market_name_not_blank");
    }

    // ---------------------------------------------------------------------------------------------
    // 지역 대표 실측 (D18·D19)
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("실측: 중앙값은 반올림 없이 정확히 저장되고 상태별 가격·시장 수·근거 규칙을 CHECK로 강제")
    void dailyActual_statusRules() {
        long traded = actual(DAY, "TRADED", new BigDecimal("2985.5"), 2, 0, null);
        String priceSql = "SELECT price FROM price_daily_actual WHERE id = ?";
        assertThat(jdbc.queryForObject(priceSql, BigDecimal.class, traded)).isEqualByComparingTo("2985.5");

        actual(DAY.plusDays(1), "MISSING", null, 0, 2, null);
        actual(DAY.plusDays(2), "COLLECTION_FAILED", null, 0, 0, "run-20261130/attempt-1");

        String ck = "ck_price_daily_actual_status";
        LocalDate d = DAY.plusDays(10);
        assertRejected(() -> actual(d, "TRADED", null, 1, 0, null), ck);
        assertRejected(() -> actual(d, "TRADED", BigDecimal.ZERO, 1, 0, null), ck);
        assertRejected(() -> actual(d, "TRADED", new BigDecimal("100"), 0, 1, null), ck);
        assertRejected(() -> actual(d, "MISSING", BigDecimal.ZERO, 0, 1, null), ck);
        assertRejected(() -> actual(d, "MISSING", null, 1, 1, null), ck);
        assertRejected(() -> actual(d, "MISSING", null, 0, 0, null), ck);
        assertRejected(() -> actual(d, "COLLECTION_FAILED", null, 0, 0, null), ck);
        assertRejected(() -> actual(d, "COLLECTION_FAILED", null, 0, 0, ""), ck);
        assertRejected(() -> actual(d, "COLLECTION_FAILED", null, 0, 1, "run-1"), ck);
        // 근거 없는 휴장·미거래 상태와 소문자 상태는 만들 수 없다.
        assertRejected(() -> actual(d, "CLOSED", null, 0, 0, null), ck);
        assertRejected(() -> actual(d, "NO_TRADE", null, 0, 0, null), ck);
        assertRejected(() -> actual(d, "traded", new BigDecimal("100"), 1, 0, null), ck);

        String uk = "uk_price_daily_actual_region_id_item_id_price_date";
        assertRejected(() -> actual(DAY, "TRADED", new BigDecimal("3000"), 1, 0, null), uk);
    }

    @Test
    @DisplayName("실측: 사용 시장 이력은 같은 지역의 시장만 연결된다")
    void dailyActualMarket_sameRegionOnly() {
        long actualId = actual(DAY, "TRADED", new BigDecimal("2985.5"), 2, 0, null);
        long marketA1 = market(regionA, "0330001", "CONFIRMED", "육거리");
        long marketA2 = market(regionA, null, "UNKNOWN", "C-유통");
        long marketB = market(regionB, "0320001", "CONFIRMED", "중앙");

        actualMarket(actualId, marketA1, regionA);
        actualMarket(actualId, marketA2, regionA);
        assertRejected(() -> actualMarket(actualId, marketA1, regionA), "PRIMARY");
        // 다른 지역 시장: 지역을 B로 적으면 실측 FK, A로 적으면 시장 FK가 거부한다.
        assertRejected(() -> actualMarket(actualId, marketB, regionB), "fk_price_daily_actual_market_actual");
        assertRejected(() -> actualMarket(actualId, marketB, regionA), "fk_price_daily_actual_market_market");
    }

    // ---------------------------------------------------------------------------------------------
    // 예측 배치·결과 (D18·D21, I-4)
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("예측: 배치 키 유일·정상 배치 생성 시각 필수, 재생성은 새 배치, 결과 키는 배치+item+지역+대상일+간격")
    void predictionBatch_andResultKeys() {
        String batchUk = "uk_price_prediction_batch_batch_key";
        String batchCk = "ck_price_prediction_batch_status";
        String resultUk = "uk_price_prediction_result_batch_item_region_target_interval";
        String boundsCk = "ck_price_prediction_result_bounds";
        LocalDate target = DAY.plusDays(7);

        long b1 = batch("b-1", DAY, "SUCCEEDED", NOW);
        long b2 = batch("b-2", DAY, "SUCCEEDED", NOW.plusHours(1)); // 같은 기준일 재생성
        batch("b-3", DAY, "RUNNING", null);
        batch("b-4", DAY, "FAILED", null);

        assertRejected(() -> batch("b-1", DAY.plusDays(1), "RUNNING", null), batchUk);
        assertRejected(() -> batch("b-5", DAY, "SUCCEEDED", null), batchCk);
        assertRejected(() -> batch("b-6", DAY, "succeeded", NOW), batchCk);

        result(b1, regionA, target, "I1", new BigDecimal("3000.1234"), null, null);
        result(b2, regionA, target, "I1", new BigDecimal("3100"), null, null);
        result(b1, regionA, target, "I2", new BigDecimal("3000"), null, null);
        assertRejected(() -> result(b1, regionA, target, "I1", BigDecimal.ONE, null, null), resultUk);
        // 이력 보존: 결과가 있는 배치는 지울 수 없다.
        String deleteBatch = "DELETE FROM price_prediction_batch WHERE id = ?";
        assertRejected(() -> jdbc.update(deleteBatch, b1), "fk_price_prediction_result_batch");

        BigDecimal hundred = new BigDecimal("100");
        result(b1, regionB, target, "I1", hundred, new BigDecimal("90"), new BigDecimal("110"));
        LocalDate other = DAY.plusDays(8);
        assertRejected(() -> result(b1, regionB, other, "I1", hundred, new BigDecimal("101"), null), boundsCk);
        assertRejected(() -> result(b1, regionB, other, "I1", hundred, null, new BigDecimal("99")), boundsCk);

        // 저장 금액은 양수: 반올림 결과 0(0.0000)·음수 예측값과 0 구간은 거부, 소수 넷째 자리 최소 양수는 허용.
        String positiveCk = "ck_price_prediction_result_amounts_positive";
        assertRejected(() -> result(b1, regionB, other, "I1", new BigDecimal("0.0000"), null, null), positiveCk);
        assertRejected(() -> result(b1, regionB, other, "I1", new BigDecimal("-1"), null, null), positiveCk);
        assertRejected(() -> result(b1, regionB, other, "I1", hundred, BigDecimal.ZERO, null), positiveCk);
        result(b1, regionB, other, "I1", new BigDecimal("0.0001"), null, null);

        String sql = """
                SELECT predicted_price FROM price_prediction_result
                WHERE batch_id = ? AND region_id = ? AND prediction_interval = 'I1'
                """;
        assertThat(jdbc.queryForObject(sql, BigDecimal.class, b1, regionA)).isEqualByComparingTo("3000.1234");
    }

    @Test
    @DisplayName("예측: 최신 정상 배치는 조건에 맞는 결과가 있는 SUCCEEDED 중 기준일·생성 시각이 가장 늦은 한 건")
    void latestNormalBatchSelection() {
        long old = batch("old", DAY, "SUCCEEDED", NOW);
        long rerunSameBase = batch("rerun", DAY, "SUCCEEDED", NOW.plusHours(2));
        // 과거 기준일 재실행은 더 늦게 생성돼도 최신 기준일 배치를 이기지 않는다.
        long backfill = batch("backfill", DAY.minusDays(30), "SUCCEEDED", NOW.plusDays(1));
        // 더 늦은 기준일이라도 실패·진행 중이거나 조건에 맞는 결과가 없으면 고르지 않는다.
        long failed = batch("failed", DAY.plusDays(1), "FAILED", null);
        long running = batch("running", DAY.plusDays(1), "RUNNING", null);
        long otherInterval = batch("other-interval", DAY.plusDays(1), "SUCCEEDED", NOW.plusDays(1));

        LocalDate target = DAY.plusDays(7);
        BigDecimal price = new BigDecimal("3000");
        for (long b : List.of(old, rerunSameBase, backfill, failed, running)) {
            result(b, regionA, target, "I1", price, null, null);
        }
        result(otherInterval, regionA, target, "I2", price, null, null);

        assertThat(latestNormalBatch(item, regionA, "I1")).containsExactly(rerunSameBase);
        assertThat(latestNormalBatch(item, regionA, "I2")).containsExactly(otherInterval);
        assertThat(latestNormalBatch(item, regionB, "I1")).isEmpty();
    }

    /** docs/db/price.md §6.3의 선택 쿼리(BE 조회 구현의 기준안). */
    private List<Long> latestNormalBatch(long itemId, long regionId, String interval) {
        String sql = """
                SELECT b.id FROM price_prediction_batch b
                WHERE b.status = 'SUCCEEDED'
                  AND EXISTS (SELECT 1 FROM price_prediction_result r
                              WHERE r.batch_id = b.id AND r.item_id = ? AND r.region_id = ?
                                AND r.prediction_interval = ?)
                ORDER BY b.base_date DESC, b.generated_at DESC, b.id DESC
                LIMIT 1
                """;
        return jdbc.queryForList(sql, Long.class, itemId, regionId, interval);
    }

    // ---------------------------------------------------------------------------------------------
    // 헬퍼
    // ---------------------------------------------------------------------------------------------

    private long region(String code, String name) {
        Map<String, Object> row = timestamps();
        row.put("source_region_code", code);
        row.put("name", name);
        row.put("active", true);
        return insert("price_region", row);
    }

    private long item(String unit) {
        Map<String, Object> row = timestamps();
        row.put("category_code", "200");
        row.put("product_code", "211");
        row.put("variety_code", "03");
        row.put("grade_code", "04");
        row.put("unit", unit);
        row.put("product_name", "배추");
        row.put("variety_name", "가을");
        row.put("grade_name", "상품");
        row.put("active", true);
        return insert("price_item", row);
    }

    private long market(long regionId, String code, String status, String name) {
        Map<String, Object> row = timestamps();
        row.put("region_id", regionId);
        row.put("market_code", code);
        row.put("market_code_status", status);
        row.put("source_market_name", name);
        return insert("price_source_market", row);
    }

    private long actual(LocalDate date, String status, BigDecimal price, int valid, int missing, String ref) {
        Map<String, Object> row = timestamps();
        row.put("region_id", regionA);
        row.put("item_id", item);
        row.put("price_date", date);
        row.put("status", status);
        row.put("price", price);
        row.put("valid_market_count", valid);
        row.put("missing_market_count", missing);
        row.put("calc_rule_version", "TEST_RULE");
        row.put("collection_ref", ref);
        return insert("price_daily_actual", row);
    }

    private void actualMarket(long actualId, long marketId, long regionId) {
        String sql = """
                INSERT INTO price_daily_actual_market (daily_actual_id, source_market_id, region_id, created_at)
                VALUES (?, ?, ?, ?)
                """;
        jdbc.update(sql, actualId, marketId, regionId, NOW);
    }

    private long batch(String key, LocalDate baseDate, String status, LocalDateTime generatedAt) {
        Map<String, Object> row = timestamps();
        row.put("batch_key", key);
        row.put("base_date", baseDate);
        row.put("model_version", "test-model");
        row.put("status", status);
        row.put("generated_at", generatedAt);
        return insert("price_prediction_batch", row);
    }

    private void result(
            long batchId,
            long regionId,
            LocalDate target,
            String interval,
            BigDecimal price,
            BigDecimal lower,
            BigDecimal upper) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("batch_id", batchId);
        row.put("item_id", item);
        row.put("region_id", regionId);
        row.put("target_date", target);
        row.put("prediction_interval", interval);
        row.put("predicted_price", price);
        row.put("lower_bound", lower);
        row.put("upper_bound", upper);
        row.put("created_at", NOW);
        insert("price_prediction_result", row);
    }

    private static Map<String, Object> timestamps() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("created_at", NOW);
        row.put("updated_at", NOW);
        return row;
    }

    private long insert(String table, Map<String, Object> row) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private static void assertRejected(Runnable insert, String constraint) {
        assertThatThrownBy(insert::run).isInstanceOf(DataAccessException.class).hasMessageContaining(constraint);
    }
}
