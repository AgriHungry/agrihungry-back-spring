package com.agrihungry.chat.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.ItemRef;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.service.PriceQueryService;
import com.agrihungry.price.service.PriceQueryService.LatestAndBase;
import com.agrihungry.price.service.PriceQueryService.RegionComparison;
import com.agrihungry.price.service.PriceQueryService.RegionLatest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 가격 도구 단위 테스트. 가격 서비스는 메모리 대역이며 값은 모두 지어낸 값이다. */
class PriceToolsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AiToolContext CONTEXT = new AiToolContext(1L, OffsetDateTime.parse("2026-12-08T12:00+09:00"));

    private static final Item ONION = new Item(101, "양파", "양파", "상품", "1kg");
    private static final Item APPLE = new Item(102, "사과", "후지", "상품", "10개");
    private static final List<PriceRegion> REGIONS = List.of(
            new PriceRegion("3211", "춘천"),
            new PriceRegion("3214", "강릉"),
            new PriceRegion("3311", "청주"),
            new PriceRegion("3511", "전주"),
            new PriceRegion("3911", "제주"));

    private final Map<String, List<DailyPrice>> rows = new HashMap<>();
    private final PriceQueryService service = mock(PriceQueryService.class);

    private PriceCatalog catalog;

    @BeforeEach
    void setUp() {
        when(service.items(null)).thenReturn(List.of(ONION, APPLE));
        when(service.items(anyString())).thenReturn(List.of(ONION, APPLE));
        when(service.regions()).thenReturn(REGIONS);
        when(service.series(anyString(), anyLong(), any(), any()))
                .thenAnswer(call ->
                        series(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)));
        // 묶음 조회의 실제 규칙은 PriceQueryServiceTest와 통합 테스트가 검증한다.
        doAnswer(call -> comparison(call.getArgument(0))).when(service).latestByRegion(anyLong());
        doAnswer(call -> latestAndBase(call.getArgument(0), call.getArgument(1), call.getArgument(2)))
                .when(service)
                .latestAndBase(anyString(), anyLong(), anyInt());
        catalog = catalog(service);
    }

    private String source = "KAMIS";

    private DailyPrice newest(String region, long itemId, LocalDate onOrBefore, boolean tradedOnly) {
        return rows.getOrDefault(region + ":" + itemId, List.of()).stream()
                .filter(p -> onOrBefore == null || !p.date().isAfter(onOrBefore))
                .filter(p -> !tradedOnly || p.status() == PriceStatus.TRADED)
                .max(Comparator.comparing(DailyPrice::date))
                .orElse(null);
    }

    private RegionComparison comparison(long itemId) {
        return new RegionComparison(
                source,
                "RETAIL",
                REGIONS.stream()
                        .map(r -> new RegionLatest(r, newest(r.regionCode(), itemId, null, false)))
                        .toList());
    }

    private LatestAndBase latestAndBase(String region, long itemId, int days) {
        DailyPrice latest = newest(region, itemId, null, false);
        DailyPrice base = latest == null || latest.status() != PriceStatus.TRADED
                ? null
                : newest(region, itemId, latest.date().minusDays(days), true);
        return new LatestAndBase(source, "RETAIL", latest, base);
    }

    @Test
    @DisplayName("이름·ID·코드 해석: 품목명·품종명·합친 이름·itemId, 지역명·'시'·지역코드. 공백은 무시한다")
    void resolvesNamesAndIds() {
        traded("3211", ONION, "2026-12-07", 2000);
        traded("3211", APPLE, "2026-12-07", 30000);

        for (String item : List.of("\"양파\"", "\" 양 파 \"", "\"101\"", "101")) {
            for (String region : List.of("\"춘천\"", "\"춘천시\"", "\"3211\"", "3211")) {
                JsonNode result = latest("{\"item\":" + item + ",\"region\":" + region + "}");
                assertThat(result.path("item").path("itemId").longValue()).isEqualTo(101);
                assertThat(result.path("region").path("regionCode").stringValue())
                        .isEqualTo("3211");
                assertThat(result.path("price").longValue()).isEqualTo(2000);
            }
        }
        for (String item : List.of("사과", "후지", "사과 후지", "후지사과")) {
            assertThat(latest("{\"item\":\"" + item + "\",\"region\":\"춘천\"}")
                            .path("item")
                            .path("unit")
                            .stringValue())
                    .as(item)
                    .isEqualTo("10개");
        }
    }

    @Test
    @DisplayName("서비스 12품목: 품목명·품종명·합친 이름 어느 것으로 불러도 그 품목 하나이고 AMBIGUOUS_ITEM이 없다")
    void everyServiceItemNameResolvesToOneItem() {
        List<Item> served = ServiceCatalogFixture.ITEMS.stream()
                .map(i -> new Item(i.id(), i.productName(), i.varietyName(), i.gradeName(), i.unit()))
                .toList();
        when(service.items(null)).thenReturn(served);

        for (Item item : served) {
            for (String name : List.of(
                    item.name(), item.kind(), item.name() + " " + item.kind(), item.kind() + " " + item.name())) {
                assertThat(catalog.findItem(Map.of("item", name))).as(name).contains(item);
            }
        }
        Map.of(
                        "대파", 110L,
                        "청양고추", 112L,
                        "깐마늘", 106L,
                        "상추", 113L,
                        "고구마", 109L,
                        "바나나", 105L,
                        "당근", 107L,
                        "토마토", 108L,
                        "시금치", 111L,
                        "팽이버섯", 114L)
                .forEach((name, itemId) -> assertThat(catalog.findItem(Map.of("item", name)))
                        .as(name)
                        .map(Item::itemId)
                        .contains(itemId));
        // KAMIS 품종 명칭은 흔한 낱말이라 이름으로 두지 않았다. 어떤 품목으로도 이어지지 않는다.
        for (String kamisKind : List.of("밤", "국산", "수입", "적", "무세척")) {
            assertThat(catalog.findItem(Map.of("item", kamisKind)))
                    .as(kamisKind)
                    .isEmpty();
        }
        for (Map.Entry<String, Long> variety : Map.of("밤고구마", 109L, "적상추", 113L).entrySet()) {
            assertThat(catalog.findItem(Map.of("item", variety.getKey())))
                    .as(variety.getKey())
                    .map(Item::itemId)
                    .contains(variety.getValue());
        }
        // 부분 일치는 하지 않는다.
        for (String partial : List.of("파", "마늘", "고추", "버섯")) {
            assertThat(catalog.findItem(Map.of("item", partial))).as(partial).isEmpty();
        }
    }

    @Test
    @DisplayName("100g·150g 품목의 도구 결과와 근거는 카탈로그의 단위를 그대로 싣는다")
    void smallUnitsAreCarried() {
        List<Item> served =
                List.of(new Item(105, "바나나", "바나나", "상품", "100g"), new Item(114, "팽이버섯", "팽이버섯", "상품", "150g"));
        when(service.items(null)).thenReturn(served);
        when(service.items(anyString())).thenReturn(served);

        for (Item item : served) {
            traded("3211", item, "2026-11-30", 300);
            traded("3211", item, "2026-12-07", 350);
            String arguments = "{\"item\":\"" + item.name() + "\",\"region\":\"춘천\"}";
            for (PriceTool tool : List.of(
                    new GetLatestPriceTool(catalog),
                    new GetPriceChangeTool(catalog),
                    new CompareRegionsTool(catalog))) {
                JsonNode result = JSON.readTree(tool.execute(CONTEXT, arguments));
                assertThat(result.path("item").path("unit").stringValue()).isEqualTo(item.unit());
                assertThat(tool.evidence(result))
                        .isNotEmpty()
                        .allSatisfy(e -> assertThat(e.unit()).isEqualTo(item.unit()));
            }
        }
    }

    @Test
    @DisplayName("미지원·모호한 품목과 지역은 지원 목록을 담은 오류 결과이고 근거가 없다")
    void unsupportedAndAmbiguous() {
        JsonNode item = latest("{\"item\":\"배추\",\"region\":\"춘천\"}");
        assertThat(item.path("error").stringValue()).isEqualTo("UNSUPPORTED_ITEM");
        assertThat(item.path("supportedItems").size()).isEqualTo(2);
        assertThat(new GetLatestPriceTool(catalog).evidence(item)).isEmpty();

        JsonNode region = latest("{\"item\":\"양파\",\"region\":\"서울\"}");
        assertThat(region.path("error").stringValue()).isEqualTo("UNSUPPORTED_REGION");
        assertThat(region.path("supportedRegions").size()).isEqualTo(REGIONS.size());
        assertThat(region.path("supportedRegions").get(0).stringValue()).isEqualTo("춘천");

        assertThat(latest("{}").path("error").stringValue()).isEqualTo("UNSUPPORTED_ITEM");

        when(service.items(null)).thenReturn(List.of(APPLE, new Item(103, "사과", "홍로", "상품", "10개")));
        assertThat(latest("{\"item\":\"사과\",\"region\":\"춘천\"}").path("error").stringValue())
                .isEqualTo("AMBIGUOUS_ITEM");
    }

    @Test
    @DisplayName("지역에서 제공하지 않는 조합은 오류 결과다")
    void itemNotOfferedInRegion() {
        when(service.items("3214")).thenReturn(List.of(APPLE));

        assertThat(latest("{\"item\":\"양파\",\"region\":\"강릉\"}").path("error").stringValue())
                .isEqualTo("ITEM_NOT_AVAILABLE_IN_REGION");
    }

    @Test
    @DisplayName("가격 조회 API가 꺼져 서비스 빈이 없으면 세 도구 모두 오류 결과다")
    void priceApiOff() {
        PriceCatalog off = catalog(null);
        String arguments = "{\"item\":\"양파\",\"region\":\"춘천\"}";

        for (PriceTool tool :
                List.of(new GetLatestPriceTool(off), new GetPriceChangeTool(off), new CompareRegionsTool(off))) {
            JsonNode result = JSON.readTree(tool.execute(CONTEXT, arguments));
            assertThat(result.path("error").stringValue()).isEqualTo("PRICE_API_UNAVAILABLE");
            assertThat(tool.evidence(result)).isEmpty();
        }
    }

    @Test
    @DisplayName("최신 관측의 MISSING·수집 실패·관측 없음은 값 없이 그대로 알린다")
    void missingAndNoObservation() {
        traded("3211", ONION, "2026-12-04", 2000);
        row("3211", ONION, "2026-12-07", PriceStatus.MISSING, null);

        JsonNode missing = latest("{\"item\":\"양파\",\"region\":\"춘천\"}");
        assertThat(missing.path("status").stringValue()).isEqualTo("MISSING");
        assertThat(missing.path("observedAt").stringValue()).isEqualTo("2026-12-07");
        assertThat(missing.path("price").isNull()).isTrue();
        assertThat(new GetLatestPriceTool(catalog).evidence(missing))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.observedAt()).isEqualTo(LocalDate.parse("2026-12-07"));
                    assertThat(e.price()).isNull();
                });

        row("3214", ONION, "2026-12-07", PriceStatus.COLLECTION_FAILED, null);
        assertThat(latest("{\"item\":\"양파\",\"region\":\"강릉\"}").path("status").stringValue())
                .isEqualTo("COLLECTION_FAILED");

        JsonNode none = latest("{\"item\":\"양파\",\"region\":\"청주\"}");
        assertThat(none.path("status").stringValue()).isEqualTo("NO_OBSERVATION");
        assertThat(new GetLatestPriceTool(catalog).evidence(none))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.observedAt()).isNull();
                    assertThat(e.price()).isNull();
                    assertThat(e.basis()).isEqualTo("관측 없음");
                });
    }

    @Test
    @DisplayName("변화: days일 전 날짜(포함) 이전의 가장 가까운 TRADED 관측과 비교한다")
    void changeBaseSelection() {
        traded("3211", ONION, "2026-11-28", 1000);
        traded("3211", ONION, "2026-11-30", 1800);
        traded("3211", ONION, "2026-12-01", 1900);
        traded("3211", ONION, "2026-12-07", 2000);

        // 12-07의 7일 전은 11-30(포함). 12-01은 6일 전이라 쓰지 않는다.
        JsonNode week = change("{\"item\":\"양파\",\"region\":\"춘천\"}");
        assertThat(week.path("days").intValue()).isEqualTo(7);
        assertThat(week.path("observedAt").stringValue()).isEqualTo("2026-12-07");
        assertThat(week.path("baseObservedAt").stringValue()).isEqualTo("2026-11-30");
        assertThat(week.path("change").longValue()).isEqualTo(200);
        assertThat(week.path("changeRate").decimalValue()).isEqualByComparingTo("11.1");
        assertThat(week.path("basis").stringValue()).contains("2026-12-07", "2026-11-30");

        assertThat(change("{\"item\":\"양파\",\"region\":\"춘천\",\"days\":6}")
                        .path("baseObservedAt")
                        .stringValue())
                .isEqualTo("2026-12-01");
        // 8일 전(11-29)에는 행이 없어 그 이전의 11-28이다.
        assertThat(change("{\"item\":\"양파\",\"region\":\"춘천\",\"days\":8}")
                        .path("baseObservedAt")
                        .stringValue())
                .isEqualTo("2026-11-28");

        assertThat(new GetPriceChangeTool(catalog).evidence(week))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.price()).isEqualTo(2000);
                    assertThat(e.basePrice()).isEqualTo(1800);
                    assertThat(e.baseObservedAt()).isEqualTo(LocalDate.parse("2026-11-30"));
                    assertThat(e.change()).isEqualTo(200);
                    assertThat(e.unit()).isEqualTo("1kg");
                });
    }

    @Test
    @DisplayName("변화: 비교 대상이 MISSING이면 건너뛰고, 대상이 없거나 최신이 MISSING이면 증감을 비운다")
    void changeWithoutBase() {
        traded("3211", ONION, "2026-11-27", 1500);
        row("3211", ONION, "2026-11-30", PriceStatus.MISSING, null);
        traded("3211", ONION, "2026-12-07", 1400);
        JsonNode skipped = change("{\"item\":\"양파\",\"region\":\"춘천\"}");
        assertThat(skipped.path("baseObservedAt").stringValue()).isEqualTo("2026-11-27");
        assertThat(skipped.path("change").longValue()).isEqualTo(-100);

        JsonNode noBase = change("{\"item\":\"양파\",\"region\":\"춘천\",\"days\":30}");
        assertThat(noBase.path("price").longValue()).isEqualTo(1400);
        assertThat(noBase.path("basePrice").isNull()).isTrue();
        assertThat(noBase.path("change").isNull()).isTrue();
        assertThat(noBase.path("basis").stringValue()).contains("관측 없음");

        traded("3214", ONION, "2026-11-30", 1500);
        row("3214", ONION, "2026-12-07", PriceStatus.MISSING, null);
        JsonNode latestMissing = change("{\"item\":\"양파\",\"region\":\"강릉\"}");
        assertThat(latestMissing.path("status").stringValue()).isEqualTo("MISSING");
        assertThat(latestMissing.path("basePrice").isNull()).isTrue();
        assertThat(latestMissing.path("change").isNull()).isTrue();

        assertThat(change("{\"item\":\"양파\",\"region\":\"청주\"}").path("status").stringValue())
                .isEqualTo("NO_OBSERVATION");
    }

    @Test
    @DisplayName("변화: days는 1~30의 정수만 받는다")
    void changeDaysRange() {
        traded("3211", ONION, "2026-12-07", 2000);
        for (String valid : List.of("1", "30", "null")) {
            assertThat(change("{\"item\":\"양파\",\"region\":\"춘천\",\"days\":" + valid + "}")
                            .has("error"))
                    .as(valid)
                    .isFalse();
        }
        for (String invalid : List.of("0", "31", "-7", "7.5", "\"7\"", "99999999999")) {
            assertThat(change("{\"item\":\"양파\",\"region\":\"춘천\",\"days\":" + invalid + "}")
                            .path("error")
                            .stringValue())
                    .as(invalid)
                    .isEqualTo("INVALID_DAYS");
        }
    }

    @Test
    @DisplayName("지역 비교: 평균·순위·최고·최저는 가격 있는 지역만, 가격 없는 지역은 뒤에 두고 날짜를 함께 준다")
    void compareRegions() {
        traded("3211", ONION, "2026-12-07", 2000);
        traded("3214", ONION, "2026-12-04", 2501);
        traded("3311", ONION, "2026-12-07", 2000);
        row("3511", ONION, "2026-12-07", PriceStatus.MISSING, null);
        CompareRegionsTool tool = new CompareRegionsTool(catalog);

        JsonNode result = JSON.readTree(tool.execute(CONTEXT, "{\"item\":\"양파\"}"));

        assertThat(result.path("pricedRegionCount").intValue()).isEqualTo(3);
        // (2000 + 2501 + 2000) / 3 = 2167
        assertThat(result.path("averagePrice").longValue()).isEqualTo(2167);
        assertThat(strings(result.path("highestRegions"))).containsExactly("강릉");
        assertThat(strings(result.path("lowestRegions"))).containsExactly("춘천", "청주");
        assertThat(result.path("sameObservedDate").booleanValue()).isFalse();
        JsonNode regions = result.path("regions");
        assertThat(regions.size()).isEqualTo(5);
        assertThat(regions.get(0).path("name").stringValue()).isEqualTo("강릉");
        assertThat(regions.get(0).path("rank").intValue()).isEqualTo(1);
        assertThat(regions.get(0).path("differenceFromAverage").longValue()).isEqualTo(334);
        assertThat(regions.get(1).path("rank").intValue()).isEqualTo(2);
        assertThat(regions.get(2).path("rank").intValue()).isEqualTo(2);
        assertThat(regions.get(2).path("differenceFromAverage").longValue()).isEqualTo(-167);
        assertThat(regions.get(3).path("status").stringValue()).isEqualTo("MISSING");
        assertThat(regions.get(3).path("rank").isNull()).isTrue();
        assertThat(regions.get(4).path("status").stringValue()).isEqualTo("NO_OBSERVATION");
        assertThat(regions.get(4).path("observedAt").isNull()).isTrue();
        assertThat(tool.evidence(result))
                .extracting(Evidence::regionName, Evidence::price)
                .containsExactly(
                        tuple("강릉", 2501L),
                        tuple("춘천", 2000L),
                        tuple("청주", 2000L),
                        tuple("전주", null),
                        tuple("제주", null));
    }

    @Test
    @DisplayName("지역 비교: 평균은 HALF_UP이고, 가격이 하나도 없으면 계산 값이 비어 있다")
    void compareRoundingAndEmpty() {
        traded("3211", ONION, "2026-12-07", 2000);
        traded("3214", ONION, "2026-12-07", 2001);
        CompareRegionsTool tool = new CompareRegionsTool(catalog);
        JsonNode half = JSON.readTree(tool.execute(CONTEXT, "{\"item\":\"양파\"}"));
        assertThat(half.path("averagePrice").longValue()).isEqualTo(2001);
        assertThat(half.path("sameObservedDate").booleanValue()).isTrue();

        JsonNode empty = JSON.readTree(tool.execute(CONTEXT, "{\"item\":\"사과\"}"));
        assertThat(empty.path("pricedRegionCount").intValue()).isZero();
        assertThat(empty.path("averagePrice").isNull()).isTrue();
        assertThat(empty.path("highestRegions").size()).isZero();
    }

    @Test
    @DisplayName("변화·지역 비교는 기간 조회(series) 없이 가격 서비스의 묶음 조회 한 번만 쓴다")
    void changeAndCompareUseOneBundledRead() {
        traded("3211", ONION, "2026-11-30", 1800);
        traded("3211", ONION, "2026-12-07", 2000);

        change("{\"item\":\"양파\",\"region\":\"춘천\"}");
        new CompareRegionsTool(catalog).execute(CONTEXT, "{\"item\":\"양파\"}");

        verify(service).latestAndBase("3211", 101, 7);
        verify(service).latestByRegion(101);
        verify(service, never()).series(anyString(), anyLong(), any(), any());
    }

    @Test
    @DisplayName("지역 이름이 둘 이상에 맞으면 고르지 않고 AMBIGUOUS_REGION과 지원 지역 목록을 돌려준다")
    void ambiguousRegion() {
        when(service.regions()).thenReturn(List.of(new PriceRegion("2401", "광주"), new PriceRegion("3112", "광주")));

        for (String region : List.of("광주", "광주시")) {
            JsonNode result = latest("{\"item\":\"양파\",\"region\":\"" + region + "\"}");
            assertThat(result.path("error").stringValue()).isEqualTo("AMBIGUOUS_REGION");
            assertThat(strings(result.path("supportedRegions"))).containsExactly("광주", "광주");
        }
        // 코드는 하나만 가리킨다.
        assertThat(latest("{\"item\":\"양파\",\"region\":\"3112\"}").has("error")).isFalse();
    }

    @Test
    @DisplayName("세 도구의 근거에는 자료 출처와 그에 맞는 가격 종류 설명이 있다")
    void evidenceCarriesSource() {
        traded("3211", ONION, "2026-12-07", 2000);
        for (String declared : List.of("KAMIS", "SYNTHETIC")) {
            source = declared;
            when(service.series(anyString(), anyLong(), any(), any()))
                    .thenAnswer(call ->
                            series(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)));
            for (PriceTool tool : List.of(
                    new GetLatestPriceTool(catalog),
                    new GetPriceChangeTool(catalog),
                    new CompareRegionsTool(catalog))) {
                JsonNode result = JSON.readTree(tool.execute(CONTEXT, "{\"item\":\"양파\",\"region\":\"춘천\"}"));
                assertThat(tool.evidence(result)).isNotEmpty().allSatisfy(e -> {
                    assertThat(e.source()).isEqualTo(declared);
                    assertThat(e.priceTypeLabel()).isEqualTo(PriceCatalog.priceTypeLabel(declared));
                });
            }
        }
    }

    @Test
    @DisplayName("지역 비교: 품목을 제공하는 지역이 없으면 시험용 자료로 표시하지 않고 오류 결과다")
    void compareWithoutOfferingRegion() {
        doAnswer(call -> new RegionComparison("KAMIS", "RETAIL", List.of()))
                .when(service)
                .latestByRegion(anyLong());
        when(service.items(anyString())).thenReturn(List.of());
        CompareRegionsTool tool = new CompareRegionsTool(catalog);

        JsonNode result = JSON.readTree(tool.execute(CONTEXT, "{\"item\":\"양파\"}"));

        assertThat(result.path("error").stringValue()).isEqualTo("ITEM_NOT_AVAILABLE_IN_REGION");
        assertThat(result.has("priceTypeLabel")).isFalse();
        assertThat(tool.evidence(result)).isEmpty();
    }

    @Test
    @DisplayName("합성 자료는 KAMIS 값으로 부르지 않는다")
    void syntheticSourceLabel() {
        assertThat(PriceCatalog.priceTypeLabel("KAMIS")).isEqualTo("KAMIS 소매가");
        assertThat(PriceCatalog.priceTypeLabel("SYNTHETIC")).contains("실제 가격 아님");
    }

    private JsonNode latest(String arguments) {
        return JSON.readTree(new GetLatestPriceTool(catalog).execute(CONTEXT, arguments));
    }

    private JsonNode change(String arguments) {
        return JSON.readTree(new GetPriceChangeTool(catalog).execute(CONTEXT, arguments));
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.stringValue()));
        return values;
    }

    @SuppressWarnings("unchecked")
    private static PriceCatalog catalog(PriceQueryService service) {
        ObjectProvider<PriceQueryService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(service);
        return new PriceCatalog(provider);
    }

    private void traded(String region, Item item, String date, long price) {
        row(region, item, date, PriceStatus.TRADED, price);
    }

    private void row(String region, Item item, String date, PriceStatus status, Long price) {
        rows.computeIfAbsent(region + ":" + item.itemId(), key -> new ArrayList<>())
                .add(new DailyPrice(LocalDate.parse(date), price, status));
    }

    /** I-3처럼 최신 행은 기간과 무관하고 목록은 양끝 포함·날짜 내림차순이다. */
    private PriceSeries series(String region, long itemId, LocalDate from, LocalDate to) {
        List<DailyPrice> all = rows.getOrDefault(region + ":" + itemId, List.of()).stream()
                .sorted(Comparator.comparing(DailyPrice::date).reversed())
                .toList();
        Latest latest = all.stream()
                .findFirst()
                .map(p -> new Latest(p.date(), p.price(), p.status(), null, null, null))
                .orElse(null);
        List<DailyPrice> within = all.stream()
                .filter(p -> !p.date().isBefore(from) && !p.date().isAfter(to))
                .toList();
        return new PriceSeries(new ItemRef(itemId, "x"), region, "1kg", source, "RETAIL", "KRW", null, latest, within);
    }
}
