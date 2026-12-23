package com.agrihungry.price.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.mapper.PriceActualMapper.ActualRow;
import com.agrihungry.price.mapper.PriceActualMapper.ComparedRow;
import com.agrihungry.price.mapper.PriceActualMapper.TradedPoint;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemSourceRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.mapper.PricePredictionMapper.BatchRow;
import com.agrihungry.price.mapper.PricePredictionMapper.PointRow;
import java.io.IOException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.session.AutoMappingBehavior;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 가격 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며 끝나면 되돌린다. 넣는 행은 모두 합성
 * 값이다. 가격 조회 API는 켜지 않는다(매퍼 빈은 스위치와 무관하게 있다).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class PriceMapperIntegrationTest {

    private static final long REGION = 11;
    private static final long OTHER_REGION = 12;
    private static final long INACTIVE_REGION = 13;
    private static final long CABBAGE = 1;
    private static final long ONION = 2;
    private static final long INACTIVE = 3;
    private static final long UNKNOWN = 999_999;
    private static final String INTERVAL = "TEST_DAY";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final LocalDateTime GENERATED = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);

    @Autowired
    private PriceActualMapper actuals;

    @Autowired
    private PriceCatalogMapper catalog;

    @Autowired
    private PricePredictionMapper predictions;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private JdbcTemplate jdbc;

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
        // ID 순서와 코드·이름 순서를 다르게 넣어 정렬 기준을 구별한다.
        region(REGION, "9002", true);
        region(OTHER_REGION, "9001", true);
        region(INACTIVE_REGION, "9000", false);
        item(INACTIVE, "다", false);
        item(ONION, "가", true);
        item(CABBAGE, "나", true);
    }

    @Test
    @DisplayName("설정: 1차 캐시 STATEMENT·2차 끔, 자동 매핑 끔, SQL 로거 접두어, 모든 추상 메서드에 문장이 있고 XML에 ${}가 없다")
    void configuration() throws IOException {
        Configuration configuration = sqlSessionFactory.getConfiguration();
        assertThat(configuration.getLocalCacheScope()).isEqualTo(LocalCacheScope.STATEMENT);
        assertThat(configuration.isCacheEnabled()).isFalse();
        assertThat(configuration.getAutoMappingBehavior()).isEqualTo(AutoMappingBehavior.NONE);
        assertThat(configuration.isMapUnderscoreToCamelCase()).isFalse();
        assertThat(configuration.getLogPrefix()).isEqualTo("mybatis.");
        for (Class<?> mapper :
                List.of(PriceActualMapper.class, PriceCatalogMapper.class, PricePredictionMapper.class)) {
            assertThat(Arrays.stream(mapper.getDeclaredMethods()).filter(method -> !method.isDefault()))
                    .extracting(Method::getName)
                    .isNotEmpty()
                    .allSatisfy(name -> assertThat(configuration.hasStatement(mapper.getName() + "." + name))
                            .as(name)
                            .isTrue());
        }
        Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml");
        assertThat(files).hasSizeGreaterThanOrEqualTo(3);
        for (Resource file : files) {
            assertThat(file.getContentAsString(StandardCharsets.UTF_8))
                    .as(file.getFilename())
                    .doesNotContain("${");
        }
    }

    @Test
    @DisplayName("결과 없음: Optional은 빈 값, 목록은 빈 목록, MAX의 NULL도 빈 값, 빈 ID 목록은 빈 결과")
    void noResult() {
        assertThat(actuals.latestDate(REGION, List.of())).isEmpty();
        assertThat(actuals.latestDate(REGION, List.of(CABBAGE))).isEmpty();
        assertThat(actuals.rowsWithPreviousOn(REGION, DAY, List.of())).isEmpty();
        assertThat(actuals.rowsWithPreviousOn(REGION, DAY, List.of(CABBAGE))).isEmpty();
        assertThat(actuals.series(REGION, CABBAGE, DAY, DAY)).isEmpty();
        assertThat(actuals.latest(REGION, CABBAGE)).isEmpty();
        assertThat(actuals.previousTraded(REGION, CABBAGE, DAY)).isEmpty();
        assertThat(catalog.findRegionByCode("none")).isEmpty();
        assertThat(catalog.findItem(UNKNOWN)).isEmpty();
        assertThat(catalog.findItemSource(UNKNOWN)).isEmpty();
        assertThat(catalog.activeItemsByIds(List.of())).isEmpty();
        assertThat(catalog.activeItemsByIds(List.of(UNKNOWN, INACTIVE))).isEmpty();
        assertThat(predictions.latestSucceededBatch(REGION, CABBAGE, INTERVAL)).isEmpty();
        assertThat(predictions.points(UNKNOWN, REGION, CABBAGE, INTERVAL, null, null))
                .isEmpty();
    }

    @Test
    @DisplayName("카탈로그: record 열 대응, 비활성 표시, 지역은 ID 오름차순, 품목은 ID 오름차순, 지역코드는 끝 공백까지 정확 일치")
    void catalogRows() {
        assertThat(catalog.activeRegions())
                .containsExactly(
                        new RegionRow(REGION, "9002", "지역9002", true),
                        new RegionRow(OTHER_REGION, "9001", "지역9001", true));
        assertThat(catalog.findRegionByCode("9000")).contains(new RegionRow(INACTIVE_REGION, "9000", "지역9000", false));
        assertThat(catalog.findRegionByCode("9000 ")).isEmpty();
        assertThat(catalog.findItem(INACTIVE)).contains(new ItemRow(INACTIVE, "다", "품종", "등급", "1포기", false));
        assertThat(catalog.findItemSource(CABBAGE))
                .contains(new ItemSourceRow(CABBAGE, "200", "P1", "V1", "G1", "1포기"));
        assertThat(catalog.activeItems()).extracting(ItemRow::id).containsExactly(CABBAGE, ONION);
        assertThat(catalog.activeItemsByIds(Set.of(ONION, INACTIVE, CABBAGE, UNKNOWN)))
                .extracting(ItemRow::id)
                .containsExactly(CABBAGE, ONION);
    }

    @Test
    @DisplayName("실측 타입: NULL 가격·상태 enum·DECIMAL 소수 넷째 자리, 같은 날짜는 itemId 오름차순")
    void actualTypes() {
        actual(REGION, ONION, DAY, "MISSING", null);
        actual(REGION, CABBAGE, DAY, "TRADED", "1234.5");
        actual(REGION, CABBAGE, DAY.minusDays(1), "COLLECTION_FAILED", null);

        actual(REGION, ONION, DAY.minusDays(1), "TRADED", "900");
        assertThat(actuals.rowsWithPreviousOn(REGION, DAY, List.of(ONION, CABBAGE)))
                .containsExactly(
                        // 직전 행이 COLLECTION_FAILED뿐이면 직전 거래가가 없다. 현재 행이 MISSING이면 직전 거래가가 있어도 읽지 않는다.
                        new ComparedRow(CABBAGE, DAY, PriceStatus.TRADED, new BigDecimal("1234.5000"), null, null),
                        new ComparedRow(ONION, DAY, PriceStatus.MISSING, null, null, null));
        assertThat(actuals.latest(REGION, ONION)).contains(new ActualRow(ONION, DAY, PriceStatus.MISSING, null));
        assertThat(actuals.series(REGION, CABBAGE, DAY.minusDays(1), DAY.minusDays(1)))
                .containsExactly(new ActualRow(CABBAGE, DAY.minusDays(1), PriceStatus.COLLECTION_FAILED, null));
    }

    @Test
    @DisplayName("실측 날짜 경계: 기간은 양끝 포함·날짜 내림차순, 직전 거래가는 당일 제외·미거래 건너뜀, 다른 지역·품목 제외")
    void actualDateBoundaries() {
        LocalDate first = LocalDate.of(2026, 12, 31);
        actual(REGION, CABBAGE, first.minusDays(1), "MISSING", null);
        actual(REGION, CABBAGE, first, "TRADED", "100");
        actual(REGION, CABBAGE, first.plusDays(1), "MISSING", null);
        actual(REGION, CABBAGE, first.plusDays(2), "MISSING", null);
        actual(REGION, CABBAGE, first.plusDays(3), "MISSING", null);
        actual(REGION, CABBAGE, first.plusDays(4), "TRADED", "200");
        actual(REGION, ONION, first.plusDays(9), "TRADED", "300");
        actual(OTHER_REGION, CABBAGE, first.plusDays(8), "TRADED", "400");

        assertThat(actuals.series(REGION, CABBAGE, first, first.plusDays(2)))
                .extracting(ActualRow::date)
                .containsExactly(first.plusDays(2), first.plusDays(1), first);
        assertThat(actuals.latestDate(REGION, List.of(CABBAGE))).contains(first.plusDays(4));
        assertThat(actuals.latestDate(REGION, List.of(CABBAGE, ONION))).contains(first.plusDays(9));
        assertThat(actuals.previousTraded(REGION, CABBAGE, first.plusDays(4)))
                .contains(new TradedPoint(first, new BigDecimal("100.0000")));
        assertThat(actuals.previousTraded(REGION, CABBAGE, first)).isEmpty();
    }

    @Test
    @DisplayName("배치 선택: 기준일 → 생성 시각(마이크로초) → ID 내림차순. 실패·진행 중 배치와 다른 간격·품목·지역은 제외")
    void batchTies() {
        long olderBase = batch("a", DAY.minusDays(1), "SUCCEEDED", GENERATED.plusDays(1));
        long earlier = batch("b", DAY, "SUCCEEDED", GENERATED.minusNanos(1_000));
        long tiedLow = batch("c", DAY, "SUCCEEDED", GENERATED);
        long tiedHigh = batch("d", DAY, "SUCCEEDED", GENERATED);
        long failed = batch("e", DAY.plusDays(1), "FAILED", null);
        long running = batch("f", DAY.plusDays(1), "RUNNING", null);
        long otherInterval = batch("g", DAY.plusDays(1), "SUCCEEDED", GENERATED);
        for (long id : List.of(olderBase, earlier, tiedLow, tiedHigh, failed, running)) {
            point(id, DAY, INTERVAL, "10");
        }
        point(otherInterval, DAY, "OTHER", "10");

        assertThat(predictions.latestSucceededBatch(REGION, CABBAGE, INTERVAL))
                .contains(new BatchRow(tiedHigh, DAY, GENERATED, "model-d"));
        assertThat(predictions.latestSucceededBatch(REGION, ONION, INTERVAL)).isEmpty();
        assertThat(predictions.latestSucceededBatch(OTHER_REGION, CABBAGE, INTERVAL))
                .isEmpty();
    }

    @Test
    @DisplayName("예측점: 기간 양끝 포함·대상일 오름차순, from·to가 null이면 전부")
    void pointBoundaries() {
        long id = batch("a", DAY, "SUCCEEDED", GENERATED);
        for (int day : new int[] {3, 1, 4, 2}) {
            point(id, DAY.plusDays(day), INTERVAL, "10.0001");
        }

        assertThat(predictions.points(id, REGION, CABBAGE, INTERVAL, DAY.plusDays(2), DAY.plusDays(3)))
                .containsExactly(
                        new PointRow(DAY.plusDays(2), new BigDecimal("10.0001"), null, null),
                        new PointRow(DAY.plusDays(3), new BigDecimal("10.0001"), null, null));
        assertThat(predictions.points(id, REGION, CABBAGE, INTERVAL, null, null))
                .extracting(PointRow::targetDate)
                .containsExactly(DAY.plusDays(1), DAY.plusDays(2), DAY.plusDays(3), DAY.plusDays(4));
    }

    @Test
    @DisplayName("트랜잭션: 같은 트랜잭션의 커밋 전 쓰기를 보고, 같은 조회를 반복해도 이전 결과를 재사용하지 않는다")
    void sharesTransactionWithoutStaleCache() {
        assertThat(actuals.latest(REGION, CABBAGE)).isEmpty();
        actual(REGION, CABBAGE, DAY, "TRADED", "100");
        assertThat(actuals.latest(REGION, CABBAGE)).map(ActualRow::price).contains(new BigDecimal("100.0000"));
        jdbc.update("UPDATE price_daily_actual SET price = 101 WHERE region_id = ?", REGION);
        assertThat(actuals.latest(REGION, CABBAGE)).map(ActualRow::price).contains(new BigDecimal("101.0000"));
    }

    private void region(long id, String code, boolean active) {
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, NOW(6), NOW(6))",
                id,
                code,
                "지역" + code,
                active);
    }

    private void item(long id, String name, boolean active) {
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '200', ?, 'V1', 'G1', '1포기', ?, '품종', '등급', ?, NOW(6), NOW(6))",
                id,
                "P" + id,
                name,
                active);
    }

    private void actual(long region, long item, LocalDate date, String status, String price) {
        jdbc.update(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,"
                        + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'SYNTHETIC', ?, NOW(6), NOW(6))",
                region,
                item,
                date,
                status,
                price == null ? null : new BigDecimal(price),
                status.equals("TRADED") ? 1 : 0,
                status.equals("MISSING") ? 1 : 0,
                status.equals("COLLECTION_FAILED") ? "synthetic-ref" : null);
    }

    private long batch(String key, LocalDate baseDate, String status, LocalDateTime generatedAt) {
        jdbc.update(
                "INSERT INTO price_prediction_batch (batch_key, base_date, model_version, status, generated_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, NOW(6), NOW(6))",
                key,
                baseDate,
                "model-" + key,
                status,
                generatedAt);
        return jdbc.queryForObject("SELECT id FROM price_prediction_batch WHERE batch_key = ?", Long.class, key);
    }

    private void point(long batch, LocalDate target, String interval, String price) {
        jdbc.update(
                "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date, prediction_interval,"
                        + " predicted_price, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW(6))",
                batch,
                CABBAGE,
                REGION,
                target,
                interval,
                new BigDecimal(price));
    }
}
