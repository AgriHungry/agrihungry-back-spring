package com.agrihungry.price.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.mapper.PriceActualMapper.ComparedRow;
import com.agrihungry.price.mapper.PriceActualMapper.RegionActualRow;
import com.agrihungry.watch.mapper.WatchPriceMapper;
import com.agrihungry.watch.mapper.WatchPriceMapper.LatestRow;
import com.agrihungry.watch.mapper.WatchPriceMapper.SeriesKey;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 최신가 조회 방식을 바꾼 뒤(SCRUM-175)에도 결과가 바꾸기 전 SQL과 같은지 본다. 바꾸기 전 SQL은 이 테스트에 그대로 남겨 같은 데이터에서 비교한다. 데이터는 모두 합성
 * 값이다: 행 없는 계열, 하루만 있는 계열, 마지막 날짜가 다른 계열, 최신 행이 거래가 아닌 계열, 같은 가격이 이어지는 계열, 미래 날짜 행.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class LatestPriceQueryEquivalenceTest {

    private static final LocalDate FIRST = LocalDate.of(2026, 1, 1);
    private static final int DAYS = 200;
    private static final List<Long> REGIONS = List.of(11L, 12L, 13L);
    // 1: 행 없음, 2: 하루만, 3: 거래 없이 MISSING만, 4: 일찍 끊김, 5: 마지막 거래 뒤 MISSING·수집 실패, 6~8: 임의.
    private static final List<Long> ITEMS = LongStream.rangeClosed(1, 8).boxed().toList();

    @Autowired
    private PriceActualMapper actuals;

    @Autowired
    private WatchPriceMapper watch;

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
        REGIONS.forEach(id -> jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, '합성', TRUE, NOW(6), NOW(6))",
                id,
                "90" + id));
        ITEMS.forEach(id -> jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '900', ?, '01', '04', '1kg', '합성', '합성', '상품', TRUE, NOW(6), NOW(6))",
                id,
                "P" + id));
        Random random = new Random(175);
        for (long region : REGIONS) {
            insert(region, 2, day(100), "TRADED", "1000");
            insert(region, 3, day(10), "MISSING", null);
            insert(region, 3, day(DAYS - 1), "MISSING", null);
            insert(region, 4, day(5), "TRADED", "700");
            insert(region, 4, day(6), "TRADED", "700");
            insert(region, 5, day(20), "TRADED", "500.5000");
            insert(region, 5, day(DAYS - 2), "COLLECTION_FAILED", null);
            insert(region, 5, day(DAYS - 1), "MISSING", null);
            for (long item = 6; item <= 8; item++) {
                for (int offset = 0; offset < DAYS; offset++) {
                    int pick = random.nextInt(10);
                    if (pick < 6) {
                        // 가격 종류를 좁혀 직전 거래가와 같은 값(변화 0)이 자주 나오게 한다.
                        insert(region, item, day(offset), "TRADED", Integer.toString(1000 + random.nextInt(3)));
                    } else if (pick == 6) {
                        insert(region, item, day(offset), "MISSING", null);
                    } else if (pick == 7) {
                        insert(region, item, day(offset), "COLLECTION_FAILED", null);
                    }
                }
            }
        }
        // 지역마다 기준일이 달라지게 한 지역에만 뒤 날짜를 더한다.
        insert(12, 7, day(DAYS + 3), "TRADED", "1234.5678");
    }

    @Test
    @DisplayName("I-2: 기준일이 바꾸기 전 MAX 조회와 같다(지역·품목 묶음마다)")
    void baseDate() {
        List<List<Long>> subsets =
                List.of(ITEMS, List.of(1L), List.of(1L, 2L), List.of(3L, 4L), List.of(4L), List.of(7L, 1L));
        for (long region : REGIONS) {
            for (List<Long> items : subsets) {
                assertThat(actuals.latestDate(region, items))
                        .as("region=%s items=%s", region, items)
                        .isEqualTo(oldLatestDate(region, items));
            }
        }
        assertThat(actuals.latestDate(11, List.of(1L))).isEmpty();
        assertThat(actuals.latestDate(11, List.of(2L, 4L))).contains(day(100));
        assertThat(actuals.latestDate(12, ITEMS)).contains(day(DAYS + 3));
    }

    @Test
    @DisplayName("I-2: 모든 날짜에서 행과 직전 거래가가 바꾸기 전(날짜 행 + 행마다 직전 거래가)과 같다")
    void rowsAndPreviousTraded() {
        for (long region : REGIONS) {
            for (int offset = -1; offset <= DAYS + 4; offset++) {
                assertThat(actuals.rowsWithPreviousOn(region, day(offset), ITEMS))
                        .as("region=%s date=%s", region, day(offset))
                        .containsExactlyElementsOf(oldRows(region, day(offset)));
            }
        }
    }

    @Test
    @DisplayName("지켜보기: 모든 오늘 날짜에서 계열별 최신 거래가가 바꾸기 전 GROUP BY 조회와 같다")
    void watchLatestTraded() {
        List<SeriesKey> series = new ArrayList<>();
        REGIONS.forEach(region -> ITEMS.forEach(item -> series.add(new SeriesKey(region, item))));
        series.add(new SeriesKey(99, 99));
        for (int offset = -1; offset <= DAYS + 4; offset++) {
            assertThat(watch.latestTraded(series, day(offset)))
                    .as("today=%s", day(offset))
                    .containsExactlyInAnyOrderElementsOf(oldLatestTraded(series, day(offset)));
        }
    }

    @Test
    @DisplayName("지역 비교: 지역별 최신 행이 바꾸기 전 지역마다의 latest 조회와 같다(상태 무관, 행 없는 지역은 없음)")
    void latestByRegions() {
        // 14: 행이 하나도 없는 지역, 99: 없는 지역. 제공 여부 필터는 서비스가 하므로 여기서는 요청한 지역만 읽는지 본다.
        List<Long> requested = List.of(13L, 11L, 14L, 99L, 12L);
        for (long item : ITEMS) {
            for (List<Long> regions : List.of(requested, List.of(12L), List.of(14L), List.of(11L, 13L))) {
                assertThat(actuals.latestByRegions(item, regions))
                        .as("item=%s regions=%s", item, regions)
                        .containsExactlyInAnyOrderElementsOf(oldLatestByRegions(item, regions));
            }
        }
        assertThat(actuals.latestByRegions(1, requested)).isEmpty();
        assertThat(actuals.latestByRegions(5, requested))
                .hasSize(3)
                .allSatisfy(row -> assertThat(row.status()).isEqualTo(PriceStatus.MISSING));
        assertThat(actuals.latestByRegions(6, List.of())).isEmpty();
    }

    @Test
    @DisplayName("읽는 행: 지역 비교의 한 조회는 이력 길이를 따라 늘지 않는다")
    void latestByRegionsReadsDoNotScaleWithHistory() {
        assertThat(rowsRead(() -> actuals.latestByRegions(6, REGIONS))).isLessThan(30);
    }

    @Test
    @DisplayName("읽는 행: 최신가 조회는 계열의 이력 길이를 따라 늘지 않는다")
    void readsDoNotScaleWithHistory() {
        List<SeriesKey> series = List.of(new SeriesKey(11, 6), new SeriesKey(11, 7), new SeriesKey(11, 8));
        List<Long> items = List.of(6L, 7L, 8L);
        LocalDate date = actuals.latestDate(11, items).orElseThrow();

        // 계열마다 100행이 넘는다. 끝에서 몇 행만 읽으면 30행을 넘지 않는다.
        assertThat(rowsRead(() -> actuals.latestDate(11, items))).isLessThan(30);
        assertThat(rowsRead(() -> actuals.rowsWithPreviousOn(11, date, items))).isLessThan(30);
        assertThat(rowsRead(() -> watch.latestTraded(series, day(DAYS)))).isLessThan(30);
    }

    /** 이 연결에서 인덱스·테이블을 차례로 읽은 행 수. 파생 테이블을 훑는 {@code rnd_next}와 키 탐색은 세지 않는다. */
    private long rowsRead(Runnable query) {
        long before = scanned();
        query.run();
        return scanned() - before;
    }

    private long scanned() {
        Map<String, Long> status = new LinkedHashMap<>();
        jdbc.query(
                "SHOW SESSION STATUS LIKE 'Handler_read%'",
                rs -> {
                    status.put(rs.getString(1), rs.getLong(2));
                });
        return status.get("Handler_read_next") + status.get("Handler_read_prev");
    }

    // ------------------------------------------------------------ 바꾸기 전 SQL

    private Optional<LocalDate> oldLatestDate(long region, List<Long> items) {
        return Optional.ofNullable(jdbc.queryForObject(
                "SELECT MAX(price_date) FROM price_daily_actual WHERE region_id = ? AND item_id IN (" + join(items)
                        + ")",
                LocalDate.class,
                region));
    }

    private List<ComparedRow> oldRows(long region, LocalDate date) {
        return jdbc.query(
                "SELECT item_id, price_date, status, price FROM price_daily_actual"
                        + " WHERE region_id = ? AND price_date = ? AND item_id IN (" + join(ITEMS) + ")"
                        + " ORDER BY item_id",
                (rs, i) -> {
                    long item = rs.getLong("item_id");
                    LocalDate priceDate = rs.getObject("price_date", LocalDate.class);
                    PriceStatus status = PriceStatus.valueOf(rs.getString("status"));
                    BigDecimal price = rs.getBigDecimal("price");
                    List<Object[]> previous = status == PriceStatus.TRADED
                            ? jdbc.query(
                                    "SELECT price_date, price FROM price_daily_actual WHERE region_id = ?"
                                            + " AND item_id = ? AND price_date < ? AND status = 'TRADED'"
                                            + " ORDER BY price_date DESC LIMIT 1",
                                    (p, n) -> new Object[] {p.getObject(1, LocalDate.class), p.getBigDecimal(2)},
                                    region,
                                    item,
                                    priceDate)
                            : List.of();
                    return previous.isEmpty()
                            ? new ComparedRow(item, priceDate, status, price, null, null)
                            : new ComparedRow(
                                    item, priceDate, status, price, (LocalDate) previous.getFirst()[0], (BigDecimal)
                                            previous.getFirst()[1]);
                },
                region,
                date);
    }

    /** 바꾸기 전: 지역마다 PriceActualMapper.latest를 한 번씩. */
    private List<RegionActualRow> oldLatestByRegions(long item, List<Long> regions) {
        return regions.stream()
                .flatMap(region -> jdbc
                        .query(
                                "SELECT item_id, price_date, status, price FROM price_daily_actual"
                                        + " WHERE region_id = ? AND item_id = ?"
                                        + " ORDER BY price_date DESC LIMIT 1",
                                (rs, i) -> new RegionActualRow(
                                        region,
                                        rs.getObject("price_date", LocalDate.class),
                                        PriceStatus.valueOf(rs.getString("status")),
                                        rs.getBigDecimal("price")),
                                region,
                                item)
                        .stream())
                .toList();
    }

    private List<LatestRow> oldLatestTraded(List<SeriesKey> series, LocalDate today) {
        String keys = series.stream()
                .map(s -> "(" + s.regionId() + "," + s.itemId() + ")")
                .collect(Collectors.joining(","));
        return jdbc.query(
                "SELECT a.region_id, a.item_id, a.price_date, a.price FROM price_daily_actual a"
                        + " JOIN (SELECT x.region_id, x.item_id, MAX(x.price_date) AS price_date"
                        + " FROM price_daily_actual x WHERE x.status = 'TRADED' AND x.price_date <= ?"
                        + " AND (x.region_id, x.item_id) IN (" + keys + ") GROUP BY x.region_id, x.item_id) m"
                        + " ON m.region_id = a.region_id AND m.item_id = a.item_id AND m.price_date = a.price_date",
                (rs, i) -> new LatestRow(
                        rs.getLong(1), rs.getLong(2), rs.getObject(3, LocalDate.class), rs.getBigDecimal(4)),
                today);
    }

    // ------------------------------------------------------------ 데이터

    private static String join(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private static LocalDate day(int offset) {
        return FIRST.plusDays(offset);
    }

    private void insert(long region, long item, LocalDate date, String status, String price) {
        boolean traded = "TRADED".equals(status);
        jdbc.update(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,"
                        + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'SYNTHETIC_TEST_V0', ?, NOW(6), NOW(6))",
                region,
                item,
                date,
                status,
                price == null ? null : new BigDecimal(price),
                traded ? 1 : 0,
                "MISSING".equals(status) ? 1 : 0,
                "COLLECTION_FAILED".equals(status) ? "synthetic-run" : null);
    }
}
