package com.agrihungry.watch.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.watch.mapper.WatchPriceMapper.BatchRow;
import com.agrihungry.watch.mapper.WatchPriceMapper.SeriesKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 지켜보기의 예측 배치 선택 방식을 바꾼 뒤(SCRUM-175)에도 결과가 바꾸기 전 SQL과 같은지 본다. 바꾸기 전 SQL은 이 테스트에 그대로 남겨 같은 데이터에서 비교한다. 데이터는 모두
 * 합성 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class LatestBatchQueryEquivalenceTest {

    private static final LocalDate BASE = LocalDate.of(2026, 1, 1);
    private static final List<Long> REGIONS = List.of(11L, 12L, 13L);
    private static final List<Long> ITEMS = LongStream.rangeClosed(1, 9).boxed().toList();
    private static final String SUCCEEDED = "SUCCEEDED";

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

        // 지역 11은 계열(품목)마다 한 가지 경우를 만든다. 품목 1은 결과가 없다.
        // 2: 더 새 배치가 FAILED·RUNNING.
        batch(101, 10, 10, SUCCEEDED);
        batch(102, 11, 11, "FAILED");
        batch(103, 12, null, "RUNNING");
        for (long id : List.of(101L, 102L, 103L)) {
            results(id, 11, 2, "daily", (int) (id - 100), 3);
        }
        // 3: 가장 새 SUCCEEDED 배치(105)에 이 계열의 결과가 없다.
        batch(104, 20, 20, SUCCEEDED);
        batch(105, 21, 21, SUCCEEDED);
        results(104, 11, 3, "daily", 1, 5);
        results(105, 11, 9, "daily", 1, 5);
        // 4: 같은 base_date면 id가 작아도 generated_at이 늦은 배치.
        batch(106, 30, 32, SUCCEEDED);
        batch(107, 30, 31, SUCCEEDED);
        results(106, 11, 4, "daily", 1, 4);
        results(107, 11, 4, "daily", 2, 6);
        // 5: base_date와 generated_at이 같으면 id가 큰 배치.
        batch(108, 40, 40, SUCCEEDED);
        batch(109, 40, 40, SUCCEEDED);
        results(108, 11, 5, "daily", 1, 4);
        results(109, 11, 5, "daily", 3, 2);
        // 6: 가장 새 배치에는 다른 간격만 있다. 앞 배치에는 두 간격의 대상일 범위가 다르다.
        batch(110, 50, 50, SUCCEEDED);
        batch(111, 51, 51, SUCCEEDED);
        results(110, 11, 6, "daily", 1, 3);
        results(110, 11, 6, "weekly", 7, 3);
        results(111, 11, 6, "weekly", 14, 2);
        // 7: SUCCEEDED가 아닌 배치에만 결과가 있다. 8: 다른 간격만 있다.
        results(102, 11, 7, "daily", 1, 2);
        results(111, 11, 8, "weekly", 1, 2);

        // 지역 12·13은 임의. base_date·generated_at이 겹치게 좁은 범위에서 고른다.
        Random random = new Random(175);
        for (long id = 1; id <= 60; id++) {
            String status = random.nextInt(4) == 0 ? (random.nextBoolean() ? "FAILED" : "RUNNING") : SUCCEEDED;
            batch(id, random.nextInt(15), SUCCEEDED.equals(status) ? random.nextInt(4) : null, status);
            for (long region : List.of(12L, 13L)) {
                for (long item : ITEMS) {
                    if (random.nextInt(3) == 0) {
                        String interval = random.nextInt(4) == 0 ? "weekly" : "daily";
                        results(id, region, item, interval, 1 + random.nextInt(5), 1 + random.nextInt(4));
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("계열별 최신 배치와 대상일 범위가 바꾸기 전 전체 이력 집계와 같다")
    void latestBatches() {
        List<SeriesKey> all = new ArrayList<>();
        REGIONS.forEach(region -> ITEMS.forEach(item -> all.add(new SeriesKey(region, item))));
        all.add(new SeriesKey(99, 99));

        for (String interval : List.of("daily", "weekly", "none")) {
            assertThat(watch.latestBatches(all, interval))
                    .as("interval=%s", interval)
                    .containsExactlyInAnyOrderElementsOf(oldLatestBatches(all, interval));
            for (SeriesKey series : all) {
                assertThat(watch.latestBatches(List.of(series), interval))
                        .as("interval=%s series=%s", interval, series)
                        .containsExactlyElementsOf(oldLatestBatches(List.of(series), interval));
            }
        }
    }

    @Test
    @DisplayName("선택 규칙: 상태, 결과 없는 배치, 같은 기준일의 순서, 간격 라벨")
    void selectionRules() {
        List<SeriesKey> series = LongStream.rangeClosed(1, 8)
                .mapToObj(item -> new SeriesKey(11, item))
                .toList();

        Map<Long, Long> batchByItem = watch.latestBatches(series, "daily").stream()
                .collect(Collectors.toMap(BatchRow::itemId, BatchRow::batchId));

        assertThat(batchByItem)
                .containsExactlyInAnyOrderEntriesOf(Map.of(2L, 101L, 3L, 104L, 4L, 106L, 5L, 109L, 6L, 110L));
    }

    @Test
    @DisplayName("읽는 행: 배치 선택은 이력 길이가 아니라 계열 수에 비례한다")
    void readsDoNotScaleWithHistory() {
        // 배치 200개가 날마다 쌓인 이력. 품목 1은 결과가 한 번도 없는 계열이다.
        for (long id = 1001; id <= 1200; id++) {
            batch(id, (int) id, (int) id, SUCCEEDED);
            for (long item = 6; item <= 8; item++) {
                results(id, 11, item, "daily", 1, 7);
            }
        }
        List<SeriesKey> series =
                List.of(new SeriesKey(11, 1), new SeriesKey(11, 6), new SeriesKey(11, 7), new SeriesKey(11, 8));

        assertThat(watch.latestBatches(series, "daily"))
                .extracting(BatchRow::batchId)
                .containsExactly(1200L, 1200L, 1200L);
        // 계열마다 인덱스 탐색 몇 번과 그 배치의 대상일 7행이다.
        assertThat(rowsRead(() -> watch.latestBatches(series, "daily"))).isLessThan(20L * series.size());
        assertThat(rowsRead(() -> watch.latestBatches(List.of(new SeriesKey(11, 1)), "daily")))
                .isLessThan(20);
    }

    /** 이 연결의 인덱스 탐색과 차례 읽기 수. 파생·임시 테이블을 훑는 {@code rnd*}는 세지 않는다. */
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
        return status.entrySet().stream()
                .filter(e -> !e.getKey().startsWith("Handler_read_rnd"))
                .mapToLong(Map.Entry::getValue)
                .sum();
    }

    // ------------------------------------------------------------ 바꾸기 전 SQL

    private List<BatchRow> oldLatestBatches(List<SeriesKey> series, String interval) {
        String keys = series.stream()
                .map(s -> "(" + s.regionId() + "," + s.itemId() + ")")
                .collect(Collectors.joining(","));
        return jdbc.query(
                "SELECT t.region_id, t.item_id, t.batch_id, t.base_date, t.generated_at, t.model_version,"
                        + " t.min_target_date, t.max_target_date FROM ("
                        + " SELECT r.region_id, r.item_id, b.id AS batch_id, b.base_date, b.generated_at,"
                        + " b.model_version, MIN(r.target_date) AS min_target_date,"
                        + " MAX(r.target_date) AS max_target_date,"
                        + " ROW_NUMBER() OVER (PARTITION BY r.region_id, r.item_id"
                        + " ORDER BY b.base_date DESC, b.generated_at DESC, b.id DESC) AS rn"
                        + " FROM price_prediction_result r"
                        + " JOIN price_prediction_batch b ON b.id = r.batch_id AND b.status = 'SUCCEEDED'"
                        + " WHERE r.prediction_interval = ?"
                        + " AND (r.region_id, r.item_id) IN (" + keys + ")"
                        + " GROUP BY r.region_id, r.item_id, b.id, b.base_date, b.generated_at, b.model_version"
                        + " ) t WHERE t.rn = 1",
                (rs, i) -> new BatchRow(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDateTime.class),
                        rs.getString(6),
                        rs.getObject(7, LocalDate.class),
                        rs.getObject(8, LocalDate.class)),
                interval);
    }

    // ------------------------------------------------------------ 데이터

    private void batch(long id, int baseOffset, Integer generatedOffset, String status) {
        jdbc.update(
                "INSERT INTO price_prediction_batch (id, batch_key, base_date, model_version, status, generated_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, NOW(6), NOW(6))",
                id,
                "synthetic-" + id,
                BASE.plusDays(baseOffset),
                "model-" + id,
                status,
                generatedOffset == null ? null : BASE.atStartOfDay().plusDays(generatedOffset));
    }

    /** 배치 기준일과 무관하게 {@code BASE + from}일부터 {@code days}일치 대상일. */
    private void results(long batch, long region, long item, String interval, int from, int days) {
        for (int offset = from; offset < from + days; offset++) {
            jdbc.update(
                    "INSERT INTO price_prediction_result (batch_id, item_id, region_id, target_date,"
                            + " prediction_interval, predicted_price, created_at)"
                            + " VALUES (?, ?, ?, ?, ?, 1000, NOW(6))",
                    batch,
                    item,
                    region,
                    BASE.plusDays(offset),
                    interval);
        }
    }
}
