package com.agrihungry.price.load.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.load.ActualLoadService;
import com.agrihungry.price.load.PredictionLoadService;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ActualRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.BatchRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.DailyValue;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ItemKey;
import com.agrihungry.price.load.mapper.PriceWriteMapper.MarketRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ResultRow;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.MyBatisSystemException;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 가격 적재 쓰기 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다. 적재 스위치는 켜지 않는다(기본 꺼짐의 빈 구성도 여기서 본다). 각 테스트는 한 트랜잭션이며 끝나면
 * 되돌린다. 넣는 행은 모두 합성 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class PriceWriteMapperIntegrationTest {

    private static final long REGION = 11;
    private static final long OTHER_REGION = 12;
    private static final long ITEM = 1;
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);
    private static final LocalDateTime LATER = LocalDateTime.of(2026, 12, 1, 0, 0, 0, 1_000);
    private static final String NOW_TEXT = "2026-11-30 23:59:59.999999";
    private static final String LATER_TEXT = "2026-12-01 00:00:00.000001";

    private record Key(String category, String product, String variety, String grade, String unit) implements ItemKey {}

    private record Value(LocalDate date, BigDecimal price, List<?> markets, int dashCount) implements DailyValue {
        @Override
        public String status() {
            return price != null ? "TRADED" : "MISSING";
        }
    }

    @Autowired
    private PriceWriteMapper mapper;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NamedParameterJdbcTemplate named;

    @BeforeEach
    void setUp() {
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
        region(REGION, "9001", true);
        region(OTHER_REGION, "9002", false);
        jdbc.update("INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit,"
                + " product_name, variety_name, grade_name, active, created_at, updated_at) VALUES"
                + " (1, '200', '245', '00', '04', '1kg', '합성품목', '합성품종', '합성등급', TRUE, NOW(6), NOW(6))");
    }

    @Test
    @DisplayName("적재가 꺼진 기본 실행: 매퍼 빈만 있고 적재 서비스·러너·저널 빈은 없다. 모든 추상 메서드에 문장이 있다")
    void defaultOffContext() {
        assertThat(context.getBeansOfType(PriceWriteMapper.class)).hasSize(1);
        assertThat(context.getBeansOfType(ActualLoadService.class)).isEmpty();
        assertThat(context.getBeansOfType(PredictionLoadService.class)).isEmpty();
        assertThat(context.containsBean("priceLoadRunner")).isFalse();
        assertThat(context.containsBean("priceLoadJournal")).isFalse();
        assertThat(Arrays.stream(PriceWriteMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isSynthetic() && Modifier.isAbstract(method.getModifiers())))
                .extracting(Method::getName)
                .isNotEmpty()
                .allSatisfy(name -> assertThat(sqlSessionFactory
                                .getConfiguration()
                                .hasStatement(PriceWriteMapper.class.getName() + "." + name))
                        .as(name)
                        .isTrue());
    }

    @Test
    @DisplayName("카탈로그: 비활성도 돌려주고, 다섯 값 중 하나라도 다르면(콜레이션 포함) 결과 없음")
    void catalog() {
        assertThat(mapper.findRegion("9001")).contains(new CatalogRow(REGION, true));
        assertThat(mapper.findRegion("9002")).contains(new CatalogRow(OTHER_REGION, false));
        assertThat(mapper.findRegion("9001 ")).isEmpty();
        assertThat(mapper.findRegion("9999")).isEmpty();
        assertThat(mapper.findItem(new Key("200", "245", "00", "04", "1kg"))).contains(new CatalogRow(ITEM, true));
        for (Key other : List.of(
                new Key("100", "245", "00", "04", "1kg"),
                new Key("200", "246", "00", "04", "1kg"),
                new Key("200", "245", "01", "04", "1kg"),
                new Key("200", "245", "00", "05", "1kg"),
                new Key("200", "245", "00", "04", "1KG"))) {
            assertThat(mapper.findItem(other)).as(other.toString()).isEmpty();
        }
    }

    @Test
    @DisplayName("시장: 생성 키, 코드가 있으면 CONFIRMED·없으면 NULL 코드의 UNKNOWN, 두 식별은 합치지 않고 관측일은 NULL")
    void markets() {
        assertThat(mapper.findMarket(REGION, "0320001", "중앙")).isEmpty();
        assertThat(mapper.findMarket(REGION, null, "중앙")).isEmpty();

        long confirmed = mapper.insertMarket(REGION, "0320001", "중앙", NOW);
        assertThat(mapper.findMarket(REGION, null, "중앙")).isEmpty();
        long unknown = mapper.insertMarket(REGION, null, "중앙", NOW);

        assertThat(unknown).isGreaterThan(confirmed);
        assertThat(mapper.findMarket(REGION, "0320001", "다른이름")).contains(new MarketRow(confirmed, "중앙"));
        assertThat(mapper.findMarket(REGION, null, "중앙")).contains(new MarketRow(unknown, "중앙"));
        assertThat(mapper.findMarket(OTHER_REGION, "0320001", "중앙")).isEmpty();
        assertThat(strings("SELECT CONCAT_WS('|', id, region_id, IFNULL(market_code, 'NULL'), market_code_status,"
                        + " source_market_name, IFNULL(first_observed_date, 'NULL'),"
                        + " IFNULL(last_observed_date, 'NULL'), created_at, updated_at)"
                        + " FROM price_source_market ORDER BY id"))
                .containsExactly(
                        confirmed + "|11|0320001|CONFIRMED|중앙|NULL|NULL|" + NOW_TEXT + "|" + NOW_TEXT,
                        unknown + "|11|NULL|UNKNOWN|중앙|NULL|NULL|" + NOW_TEXT + "|" + NOW_TEXT);
    }

    @Test
    @DisplayName("실측: 생성 키, 금액 넷째 자리·NULL 가격·마이크로초, 잠금 조회, 시장 링크")
    void actualsAndLinks() {
        assertThat(mapper.lockActual(REGION, ITEM, DAY)).isEmpty();
        long market = mapper.insertMarket(REGION, "0320001", "중앙", NOW);
        long other = mapper.insertMarket(REGION, null, "미확인", NOW);

        long traded = mapper.insertActual(
                REGION, ITEM, new Value(DAY, new BigDecimal("1234567890.1234"), List.of(1, 2), 3), "RULE", NOW);
        long missing = mapper.insertActual(REGION, ITEM, new Value(DAY.plusDays(1), null, List.of(), 2), "RULE", NOW);

        assertThat(mapper.linkedMarkets(traded)).isEmpty();
        mapper.insertLink(traded, market, REGION, NOW);
        mapper.insertLink(traded, other, REGION, LATER);
        assertThat(mapper.linkedMarkets(traded)).containsExactlyInAnyOrder(market, other);
        assertThat(mapper.linkedMarkets(missing)).isEmpty();
        assertThat(mapper.lockActual(REGION, ITEM, DAY))
                .contains(new ActualRow(traded, "TRADED", new BigDecimal("1234567890.1234"), 2, 3, "RULE"));
        assertThat(mapper.lockActual(REGION, ITEM, DAY.plusDays(1)))
                .contains(new ActualRow(missing, "MISSING", null, 0, 2, "RULE"));
        assertThat(mapper.lockActual(OTHER_REGION, ITEM, DAY)).isEmpty();
        assertThat(actualLines())
                .containsExactly(
                        "2026-11-30|TRADED|1234567890.1234|2|3|RULE|NULL|" + NOW_TEXT + "|" + NOW_TEXT,
                        "2026-12-01|MISSING|NULL|0|2|RULE|NULL|" + NOW_TEXT + "|" + NOW_TEXT);
        assertThat(strings("SELECT CONCAT_WS('|', source_market_id, region_id, created_at)"
                        + " FROM price_daily_actual_market ORDER BY source_market_id"))
                .containsExactly(market + "|11|" + NOW_TEXT, other + "|11|" + LATER_TEXT);
    }

    @Test
    @DisplayName("COLLECTION_FAILED 갱신: 1행, collection_ref·created_at 유지, NULL 가격 가능. 다른 상태와 없는 행은 0행")
    void recover() {
        for (String[] row : new String[][] {{"2026-11-30", "ref-a"}, {"2026-12-01", "ref-b"}}) {
            jdbc.update(
                    "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, valid_market_count,"
                            + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)"
                            + " VALUES (11, 1, ?, 'COLLECTION_FAILED', 0, 0, 'FAILED_RULE', ?, ?, ?)",
                    row[0],
                    row[1],
                    NOW_TEXT,
                    NOW_TEXT);
        }
        long first = mapper.lockActual(REGION, ITEM, DAY).orElseThrow().id();
        long second =
                mapper.lockActual(REGION, ITEM, DAY.plusDays(1)).orElseThrow().id();
        Value traded = new Value(DAY, new BigDecimal("1100.5"), List.of(1), 0);

        assertThat(mapper.recoverActual(first, traded, "RULE", LATER)).isEqualTo(1);
        assertThat(mapper.recoverActual(second, new Value(DAY, null, List.of(), 4), "RULE", LATER))
                .isEqualTo(1);
        assertThat(mapper.recoverActual(first, new Value(DAY, new BigDecimal("1"), List.of(1), 0), "X", LATER))
                .isZero();
        assertThat(mapper.recoverActual(999_999, traded, "RULE", LATER)).isZero();

        assertThat(actualLines())
                .containsExactly(
                        "2026-11-30|TRADED|1100.5000|1|0|RULE|ref-a|" + NOW_TEXT + "|" + LATER_TEXT,
                        "2026-12-01|MISSING|NULL|0|4|RULE|ref-b|" + NOW_TEXT + "|" + LATER_TEXT);
    }

    @Test
    @DisplayName("예측 배치: 생성 키, RUNNING의 NULL generated_at, RUNNING에서만 전이(0행)")
    void batches() {
        assertThat(mapper.findBatch("key")).isEmpty();

        long done = mapper.insertRunningBatch("key", DAY, "model", NOW);
        long failed = mapper.insertRunningBatch("key-2", DAY, "model", NOW);

        assertThat(failed).isGreaterThan(done);
        assertThat(mapper.findBatch("key")).contains(new BatchRow(done, "RUNNING", DAY, "model", null));
        assertThat(mapper.findBatch("KEY")).isEmpty();
        assertThat(mapper.finishBatch(done, "SUCCEEDED", NOW, LATER)).isEqualTo(1);
        assertThat(mapper.finishBatch(failed, "FAILED", null, LATER)).isEqualTo(1);
        assertThat(mapper.finishBatch(done, "FAILED", null, LATER.plusDays(1))).isZero();
        assertThat(mapper.finishBatch(failed, "SUCCEEDED", NOW, LATER.plusDays(1)))
                .isZero();
        assertThat(mapper.finishBatch(999_999, "FAILED", null, LATER)).isZero();
        assertThat(mapper.findBatch("key")).contains(new BatchRow(done, "SUCCEEDED", DAY, "model", NOW));
        assertThat(mapper.findBatch("key-2")).contains(new BatchRow(failed, "FAILED", DAY, "model", null));
        assertThat(strings("SELECT CONCAT_WS('|', batch_key, base_date, status, IFNULL(generated_at, 'NULL'),"
                        + " created_at, updated_at) FROM price_prediction_batch ORDER BY id"))
                .containsExactly(
                        "key|2026-11-30|SUCCEEDED|" + NOW_TEXT + "|" + NOW_TEXT + "|" + LATER_TEXT,
                        "key-2|2026-11-30|FAILED|NULL|" + NOW_TEXT + "|" + LATER_TEXT);
    }

    @Test
    @DisplayName("예측 결과: 금액 넷째 자리, NULL 구간과 값이 있는 구간, 저장값을 읽은 record가 넣은 값과 같다")
    void predictionResults() {
        long batch = mapper.insertRunningBatch("key", DAY, "model", NOW);
        assertThat(mapper.results(batch)).isEmpty();
        ResultRow noBounds =
                new ResultRow(ITEM, REGION, DAY.plusDays(1), "TEST_DAY", new BigDecimal("2200.1234"), null, null);
        ResultRow bounds = new ResultRow(
                ITEM,
                REGION,
                DAY.plusDays(7),
                "TEST_DAY",
                new BigDecimal("2200.0000"),
                new BigDecimal("2100.0001"),
                new BigDecimal("2300.9999"));

        mapper.insertResult(batch, noBounds, NOW);
        mapper.insertResult(batch, bounds, LATER);

        assertThat(mapper.results(batch)).containsExactlyInAnyOrder(noBounds, bounds);
        assertThat(mapper.results(batch + 999)).isEmpty();
        assertThat(strings("SELECT CONCAT_WS('|', item_id, region_id, target_date, predicted_price,"
                        + " IFNULL(lower_bound, 'NULL'), IFNULL(upper_bound, 'NULL'), created_at)"
                        + " FROM price_prediction_result ORDER BY target_date"))
                .containsExactly(
                        "1|11|2026-12-01|2200.1234|NULL|NULL|" + NOW_TEXT,
                        "1|11|2026-12-07|2200.0000|2100.0001|2300.9999|" + LATER_TEXT);
    }

    @Test
    @DisplayName("DB 오류의 예외 클래스(적재 기록의 DB_ERROR 위치)는 같은 위반을 JdbcTemplate으로 낼 때와 같다")
    void sameExceptionTypesAsJdbcTemplate() {
        long batch = mapper.insertRunningBatch("key", DAY, "model", NOW);
        Map<String, Object> none = Map.of();

        // 유일 키
        assertThat(sameType(
                        () -> mapper.insertRunningBatch("key", DAY, "model", NOW),
                        "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, created_at,"
                                + " updated_at) VALUES ('key', '2026-11-30', 'model', 'RUNNING', NOW(6), NOW(6))",
                        none))
                .isEqualTo(DuplicateKeyException.class);
        // 외래 키
        assertThat(sameType(
                        () -> mapper.insertLink(999_999, 999_999, REGION, NOW),
                        "INSERT INTO price_daily_actual_market (daily_actual_id, source_market_id, region_id,"
                                + " created_at) VALUES (999999, 999999, 11, NOW(6))",
                        none))
                .isEqualTo(DataIntegrityViolationException.class);
        // CHECK(통합 테스트의 적재 중간 오류와 같은 종류)
        sameType(
                () -> mapper.insertResult(
                        batch, new ResultRow(ITEM, REGION, DAY, "TEST_DAY", BigDecimal.ZERO, null, null), NOW),
                "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date, prediction_interval,"
                        + " predicted_price, created_at) VALUES (:batch, 1, 11, '2026-11-30', 'TEST_DAY', 0, NOW(6))",
                Map.of("batch", batch));
        // 길이 초과
        sameType(
                () -> mapper.insertRunningBatch("long", DAY, "m".repeat(65), NOW),
                "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, created_at,"
                        + " updated_at) VALUES ('long', '2026-11-30', :model, 'RUNNING', NOW(6), NOW(6))",
                Map.of("model", "m".repeat(65)));
    }

    @Test
    @DisplayName("커넥션 획득 실패(트랜잭션 밖 findBatch·results): 둘 다 DataAccessException이지만 클래스는 다르다")
    void connectionFailureTypeDiffers() throws Exception {
        DataSource down = mock(DataSource.class);
        when(down.getConnection()).thenThrow(new SQLException("down", "08001"));
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(down);
        factory.setMapperLocations(new ClassPathResource("mapper/price/PriceWriteMapper.xml"));
        PriceWriteMapper offline = new SqlSessionTemplate(factory.getObject()).getMapper(PriceWriteMapper.class);

        assertThat(catchThrowable(() -> offline.findBatch("key"))).isExactlyInstanceOf(MyBatisSystemException.class);
        assertThat(catchThrowable(() -> offline.results(1))).isExactlyInstanceOf(MyBatisSystemException.class);
        assertThat(catchThrowable(() -> new JdbcTemplate(down).queryForList("SELECT 1")))
                .isExactlyInstanceOf(CannotGetJdbcConnectionException.class);
    }

    /** 매퍼와 JdbcTemplate이 같은 클래스를 던지는지 보고 그 클래스를 돌려준다. */
    private Class<?> sameType(Runnable throughMapper, String sql, Map<String, ?> params) {
        Throwable fromJdbc = catchThrowable(() -> named.update(sql, params));
        Throwable fromMapper = catchThrowable(throughMapper::run);
        assertThat(fromJdbc).isNotNull();
        assertThat(fromMapper).as(sql).isExactlyInstanceOf(fromJdbc.getClass());
        return fromMapper.getClass();
    }

    private void region(long id, String code, boolean active) {
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, '합성지역', ?, NOW(6), NOW(6))",
                id,
                code,
                active);
    }

    private List<String> strings(String sql) {
        return jdbc.queryForList(sql, String.class);
    }

    private List<String> actualLines() {
        return strings("SELECT CONCAT_WS('|', price_date, status, IFNULL(price, 'NULL'), valid_market_count,"
                + " missing_market_count, calc_rule_version, IFNULL(collection_ref, 'NULL'), created_at, updated_at)"
                + " FROM price_daily_actual ORDER BY price_date");
    }
}
