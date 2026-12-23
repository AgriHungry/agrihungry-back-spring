package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import com.agrihungry.price.service.ServiceItemList;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실측 적재 범위의 선택과 기록(DB 없음, 저장소는 대역). 실제 DB 결과는 {@code PriceLoadIntegrationTest}. */
class ActualLoadScopeTest {

    private static final String RULE = "SYNTHETIC_RULE_FOR_TEST";

    @TempDir
    Path dir;

    private final PriceWriteMapper repository = mock(PriceWriteMapper.class);
    private Path reports;
    private ActualLoadService actuals;

    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(ActualLoadService.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @AfterEach
    void detachLog() {
        serviceLogger.detachAppender(logged);
    }

    @BeforeEach
    void setUp() {
        logged.start();
        serviceLogger.addAppender(logged);
        reports = dir.resolve("reports");
        when(repository.findRegion(anyString())).thenReturn(Optional.of(new CatalogRow(1, true)));
        when(repository.findItem(any())).thenReturn(Optional.of(new CatalogRow(2, true)));
        actuals = new ActualLoadService(
                repository,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                new PriceLoadJournal(reports, "KAMIS", "TEST-APPROVAL-1", Clock.systemUTC()),
                Clock.systemUTC());
    }

    @Test
    @DisplayName("제공 목록 범위: 목록 계열만 카탈로그·시장·실측에 닿고, 건너뛴 수와 표본에 없는 목록 계열 수를 가격 없이 기록한다")
    void loadsOnlyListedSeries() {
        var result =
                actuals.load(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), RULE, ServiceItemList.bundled());

        assertThat(result.inserted()).isEqualTo(8);
        ArgumentCaptor<SeriesId> series = ArgumentCaptor.forClass(SeriesId.class);
        verify(repository, times(4)).findItem(series.capture());
        assertThat(series.getAllValues())
                .extracting(s -> s.region() + "|" + s.product())
                .containsExactlyInAnyOrder("3211|245", "3211|411", "3214|245", "3214|411");
        verify(repository, atLeastOnce())
                .insertMarket(anyLong(), anyString(), eq(SyntheticFourItemSnapshot.SHARED_MARKET), any());
        verify(repository).insertMarket(anyLong(), isNull(), eq(SyntheticFourItemSnapshot.UNKNOWN_MARKET), any());
        verify(repository, never())
                .insertMarket(anyLong(), anyString(), eq(SyntheticFourItemSnapshot.SKIPPED_ONLY_MARKET), any());

        JsonNode report = report();
        assertThat(report.get("outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(report.get("productionApproval").asString()).isEqualTo("TEST-APPROVAL-1");
        assertThat(report.get("declared").get("scope").asString()).isEqualTo("service-list");
        assertThat(report.get("declared").get("listVersion").asString()).isEqualTo("service-actual-v3");
        JsonNode details = report.get("details");
        assertThat(details.get("days").asInt()).isEqualTo(16);
        assertThat(details.get("seriesLoaded").asInt()).isEqualTo(4);
        assertThat(details.get("seriesSkipped").asInt()).isEqualTo(4);
        assertThat(details.get("listSeriesNotInSample").asInt()).isEqualTo(162);
        assertThat(details.get("daysSkipped").asInt()).isEqualTo(8);
        // 166조합 중 표본(3211·3214 × 101·102)에 있는 4개를 뺀 162개가 목록 순서대로: 3211의 새 품목(111 제외)부터.
        assertThat(missing(details))
                .startsWith("3211|105", "3211|106", "3211|107", "3211|108", "3211|109", "3211|110", "3211|112")
                .contains("3311|101", "3112|114")
                .doesNotContain("3112|105", "3211|111")
                .endsWith("3911|113", "3911|114")
                .hasSize(162);
        PriceLoadReportAssertions.assertNoPriceValues(report, "1500", "1200", "1100");
        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .asString()
                .contains(
                        "162건",
                        "regionCode=3311, itemId=101",
                        "regionCode=3711, itemId=102",
                        "regionCode=3911, itemId=114")
                .doesNotContain("1500", "1200", "1100");
    }

    @Test
    @DisplayName("새 10품목의 계열(원천 코드·단위)은 목록 범위에 들어 적재되고, 성남 바나나·춘천 시금치 계열은 카탈로그에 닿지 않고 건너뛴다")
    void loadsAddedItemSeries() {
        var result = actuals.load(
                SyntheticFourItemSnapshot.writeAddedItems(dir.resolve("snapshot")), RULE, ServiceItemList.bundled());

        // 3214의 새 10품목 + 3211의 9품목(시금치 제외) = 19계열, 계열마다 이틀.
        assertThat(result.inserted()).isEqualTo(38);
        ArgumentCaptor<SeriesId> series = ArgumentCaptor.forClass(SeriesId.class);
        verify(repository, times(19)).findItem(series.capture());
        assertThat(series.getAllValues())
                .filteredOn(s -> s.region().equals("3214"))
                .extracting(s -> String.join("|", s.category(), s.product(), s.variety(), s.grade(), s.unit()))
                .containsExactlyInAnyOrderElementsOf(ServiceCatalogFixture.ITEMS.stream()
                        .filter(i -> i.id() >= 105)
                        .map(i -> String.join(
                                "|", i.categoryCode(), i.productCode(), i.varietyCode(), i.gradeCode(), i.unit()))
                        .toList());
        assertThat(series.getAllValues())
                .extracting(s -> s.region() + "|" + s.product())
                .doesNotContain("3112|418", "3211|213");
        JsonNode details = report().get("details");
        assertThat(details.get("seriesLoaded").asInt()).isEqualTo(19);
        assertThat(details.get("seriesSkipped").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("목록의 활성 조합이 모두 표본에 있으면 WARN과 누락 목록을 남기지 않는다")
    void completeSampleHasNoWarning() {
        ServiceItemList bundled = ServiceItemList.bundled();
        ServiceItemList list = withContent(
                bundled,
                bundled.items(),
                List.of(
                        new ServiceItemList.Combination("3211", 101, true),
                        new ServiceItemList.Combination("3311", 101, false)));

        actuals.load(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), RULE, list);

        JsonNode details = report().get("details");
        assertThat(details.get("listSeriesNotInSample").asInt()).isZero();
        assertThat(details.has("missingListSeries")).isFalse();
        assertThat(logged.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }

    @Test
    @DisplayName("조합의 itemId가 items에 없으면 이름 있는 코드로 거부하고 DB에 손대지 않는다")
    void unknownItemIdIsRejected() {
        ServiceItemList bundled = ServiceItemList.bundled();
        assertListRejected(
                withContent(bundled, bundled.items(), List.of(new ServiceItemList.Combination("3211", 999, true))),
                "SERVICE_LIST_UNKNOWN_ITEM_ID",
                "itemId=999");
    }

    @Test
    @DisplayName("items의 itemId가 중복이면 이름 있는 코드로 거부하고 DB에 손대지 않는다")
    void duplicateItemIdIsRejected() {
        ServiceItemList bundled = ServiceItemList.bundled();
        assertListRejected(
                withContent(
                        bundled,
                        List.of(
                                bundled.items().getFirst(),
                                new ServiceItemList.Item("apple", 101, "400", "411", "05", "04", "10개")),
                        List.of(new ServiceItemList.Combination("3211", 101, true))),
                "SERVICE_LIST_DUPLICATE_ITEM_ID",
                "itemId=101");
    }

    private void assertListRejected(ServiceItemList list, String code, String location) {
        Path snapshot = SyntheticFourItemSnapshot.write(dir.resolve("snapshot"));

        assertThatThrownBy(() -> actuals.load(snapshot, RULE, list))
                .isInstanceOfSatisfying(PriceLoadException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.location()).isEqualTo(location);
                });

        verifyNoInteractions(repository);
        assertThat(report().get("outcome").asString()).isEqualTo("REJECTED");
        assertThat(report().get("errorCode").asString()).isEqualTo(code);
    }

    private static ServiceItemList withContent(
            ServiceItemList base, List<ServiceItemList.Item> items, List<ServiceItemList.Combination> combinations) {
        return new ServiceItemList(
                base.listVersion(), base.effectiveDate(), base.approvalStatus(), base.evidence(), items, combinations);
    }

    private static List<String> missing(JsonNode details) {
        return details.get("missingListSeries")
                .valueStream()
                .map(s -> s.get("regionCode").asString() + "|" + s.get("itemId").asLong())
                .toList();
    }

    @Test
    @DisplayName("전체 범위(기본)는 표본의 모든 계열을 적재하고 범위 건수를 남기지 않는다")
    void allScopeLoadsEverySeries() {
        var result = actuals.load(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), RULE);

        assertThat(result.inserted()).isEqualTo(16);
        verify(repository, times(8)).findItem(any());
        assertThat(report().get("declared").get("scope").asString()).isEqualTo("all");
        assertThat(report().get("details").has("seriesSkipped")).isFalse();
    }

    @Test
    @DisplayName("active=false 조합과 단위·코드가 다른 계열은 목록 범위에 들지 않는다")
    void inactiveCombinationAndDifferentUnitAreSkipped() {
        ServiceItemList bundled = ServiceItemList.bundled();
        List<ServiceItemList.Combination> combinations = List.of(
                new ServiceItemList.Combination("3211", 101, true),
                new ServiceItemList.Combination("3214", 101, false),
                new ServiceItemList.Combination("3214", 102, true));
        List<ServiceItemList.Item> items = List.of(
                bundled.items().getFirst(), new ServiceItemList.Item("apple", 102, "400", "411", "05", "04", "1개"));
        ServiceItemList list = new ServiceItemList(
                bundled.listVersion(),
                bundled.effectiveDate(),
                bundled.approvalStatus(),
                bundled.evidence(),
                items,
                combinations);

        var result = actuals.load(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), RULE, list);

        assertThat(result.inserted()).isEqualTo(2);
        JsonNode details = report().get("details");
        assertThat(details.get("seriesLoaded").asInt()).isEqualTo(1);
        assertThat(details.get("seriesSkipped").asInt()).isEqualTo(7);
        assertThat(details.get("listSeriesNotInSample").asInt()).isEqualTo(1);
        assertThat(missing(details)).containsExactly("3214|102");
    }

    @Test
    @DisplayName("목록에 있는 계열이 하나도 없으면 DB에 손대지 않고 거부하며 건수를 남긴다")
    void noListedSeriesIsRejected() {
        Path snapshot = SyntheticFourItemSnapshot.writeUnofferedOnly(dir.resolve("snapshot"));

        assertThatThrownBy(() -> actuals.load(snapshot, RULE, ServiceItemList.bundled()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("NO_SERVICE_LIST_SERIES"));

        verifyNoInteractions(repository);
        JsonNode report = report();
        assertThat(report.get("outcome").asString()).isEqualTo("REJECTED");
        assertThat(report.get("details").get("seriesSkipped").asInt()).isEqualTo(4);
        assertThat(report.get("details").get("listSeriesNotInSample").asInt()).isEqualTo(166);
    }

    private JsonNode report() {
        try (Stream<Path> files = Files.list(reports)) {
            Path result = files.filter(f -> f.getFileName().toString().endsWith("result.json"))
                    .findFirst()
                    .orElseThrow();
            return JsonMapper.builder().build().readTree(Files.readString(result));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
