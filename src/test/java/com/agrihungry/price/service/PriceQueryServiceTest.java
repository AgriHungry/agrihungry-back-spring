package com.agrihungry.price.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.LatestPriceOverview;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.mapper.PriceActualMapper;
import com.agrihungry.price.mapper.PriceActualMapper.ActualRow;
import com.agrihungry.price.mapper.PriceActualMapper.RegionActualRow;
import com.agrihungry.price.mapper.PriceActualMapper.TradedPoint;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.mapper.PricePredictionMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.env.MockEnvironment;

/** 저장소를 대역으로 바꾼 서비스 규칙 검증. 실제 SQL은 PriceApiIntegrationTest가 검증한다. 값은 합성이다. */
class PriceQueryServiceTest {

    private static final RegionRow REGION = new RegionRow(10, "9001", "테스트지역", true);
    private static final RegionRow INACTIVE_REGION = new RegionRow(11, "9002", "비활성지역", false);
    private static final ItemRow ITEM = new ItemRow(1, "배추", "가을", "상품", "1포기", true);
    private static final ItemRow INACTIVE_ITEM = new ItemRow(2, "무", "가을", "상품", "1개", false);
    private static final LocalDate D20 = LocalDate.of(2026, 11, 20);

    private PriceCatalogMapper catalog;
    private PriceActualMapper actuals;
    private RegionItemAvailability availability;
    private PriceQueryService service;

    @BeforeEach
    void setUp() {
        catalog = mock(PriceCatalogMapper.class);
        actuals = mock(PriceActualMapper.class);
        availability = mock(RegionItemAvailability.class);
        service = service(PriceDataOrigin.KAMIS);
        when(catalog.findRegionByCode("9001")).thenReturn(Optional.of(REGION));
        when(catalog.findRegionByCode("9002")).thenReturn(Optional.of(INACTIVE_REGION));
        when(catalog.findRegionByCode("0000")).thenReturn(Optional.empty());
        when(catalog.findItem(1)).thenReturn(Optional.of(ITEM));
        when(catalog.findItem(2)).thenReturn(Optional.of(INACTIVE_ITEM));
        when(catalog.findItem(3)).thenReturn(Optional.empty());
        when(availability.itemsIn(REGION)).thenReturn(List.of(ITEM));
        when(availability.isAvailable(REGION, ITEM)).thenReturn(true);
    }

    private PriceQueryService service(PriceDataOrigin origin) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty(PriceReadApiGate.ENABLED_PROPERTY, "true")
                .withProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY, origin.configValue());
        environment.setActiveProfiles("test");
        return new PriceQueryService(
                catalog,
                actuals,
                mock(PricePredictionMapper.class),
                availability,
                new PriceReadApiGate(environment),
                Clock.systemUTC());
    }

    @ParameterizedTest
    @EnumSource(PriceDataOrigin.class)
    @DisplayName("I-2·I-3의 source는 자료 출처 선언을 따른다(이력이 없는 빈 응답도 같다)")
    void source_followsDeclaredOrigin(PriceDataOrigin origin) {
        PriceQueryService declared = service(origin);

        assertThat(declared.latest("9001").source()).isEqualTo(origin.source());
        assertThat(declared.series("9001", 1, D20, D20).source()).isEqualTo(origin.source());
    }

    @Test
    @DisplayName("비교 대상은 기간을 읽지 않고 기준일 이하의 가장 가까운 TRADED 한 행만 읽는다")
    void latestAndBase_readsOneRow() {
        when(actuals.latest(10, 1))
                .thenReturn(Optional.of(new ActualRow(1, D20, PriceStatus.TRADED, new BigDecimal("3800.5"))));
        // previousTraded는 before 미만이므로 11-13(포함)을 찾으려면 11-14를 준다.
        when(actuals.previousTraded(10, 1, LocalDate.of(2026, 11, 14)))
                .thenReturn(Optional.of(new TradedPoint(LocalDate.of(2026, 11, 13), new BigDecimal("3700"))));

        PriceQueryService.LatestAndBase found = service.latestAndBase("9001", 1, 7);

        assertThat(found.latest()).isEqualTo(new DailyPrice(D20, 3801L, PriceStatus.TRADED));
        assertThat(found.base()).isEqualTo(new DailyPrice(LocalDate.of(2026, 11, 13), 3700L, PriceStatus.TRADED));
        assertThat(found.source()).isEqualTo("KAMIS");
        verify(actuals, never()).series(anyLong(), anyLong(), any(), any());
    }

    @Test
    @DisplayName("비교 대상은 4년보다 오래되면 쓰지 않고, 최신이 값 없음·관측 없음이면 찾지 않는다")
    void latestAndBase_limits() {
        assertThat(service.latestAndBase("9001", 1, 7).latest()).isNull();
        when(actuals.latest(10, 1)).thenReturn(Optional.of(new ActualRow(1, D20, PriceStatus.MISSING, null)));
        assertThat(service.latestAndBase("9001", 1, 7).base()).isNull();
        verify(actuals, never()).previousTraded(anyLong(), anyLong(), any());

        when(actuals.latest(10, 1))
                .thenReturn(Optional.of(new ActualRow(1, D20, PriceStatus.TRADED, new BigDecimal("1"))));
        LocalDate oldest = D20.minusDays(7).minusYears(4);
        when(actuals.previousTraded(anyLong(), anyLong(), any()))
                .thenReturn(Optional.of(new TradedPoint(oldest, BigDecimal.ONE)))
                .thenReturn(Optional.of(new TradedPoint(oldest.minusDays(1), BigDecimal.ONE)));
        assertThat(service.latestAndBase("9001", 1, 7).base()).isNotNull();
        assertThat(service.latestAndBase("9001", 1, 7).base()).isNull();
    }

    @Test
    @DisplayName("지역별 최신 관측은 품목을 제공하는 활성 지역만 담고 source는 선언을 따른다")
    void latestByRegion_offeringRegionsOnly() {
        RegionRow other = new RegionRow(12, "9003", "미제공지역", true);
        when(catalog.activeRegions()).thenReturn(List.of(REGION, other));

        PriceQueryService.RegionComparison found =
                service(PriceDataOrigin.SYNTHETIC).latestByRegion(1);

        assertThat(found.source()).isEqualTo("SYNTHETIC");
        assertThat(found.regions())
                .containsExactly(new PriceQueryService.RegionLatest(new PriceRegion("9001", "테스트지역"), null));

        when(availability.isAvailable(REGION, ITEM)).thenReturn(false);
        assertThat(service.latestByRegion(1).regions()).isEmpty();
    }

    @Test
    @DisplayName("지역별 최신 관측은 지역 수와 무관하게 한 번 읽고 지역 순서·표시 규칙·행 없는 지역의 null을 지킨다")
    void latestByRegion_singleQuery() {
        RegionRow first = new RegionRow(12, "9003", "앞지역", true);
        RegionRow empty = new RegionRow(13, "9004", "행없는지역", true);
        when(catalog.activeRegions()).thenReturn(List.of(first, empty, REGION));
        when(availability.isAvailable(any(), any())).thenReturn(true);
        // 조회 결과의 순서는 지역 순서와 다를 수 있다.
        when(actuals.latestByRegions(1, List.of(12L, 13L, 10L)))
                .thenReturn(List.of(
                        new RegionActualRow(10, D20, PriceStatus.MISSING, null),
                        new RegionActualRow(12, D20.minusDays(1), PriceStatus.TRADED, new BigDecimal("1234.5"))));

        assertThat(service.latestByRegion(1).regions())
                .containsExactly(
                        new PriceQueryService.RegionLatest(
                                new PriceRegion("9003", "앞지역"),
                                new DailyPrice(D20.minusDays(1), 1235L, PriceStatus.TRADED)),
                        new PriceQueryService.RegionLatest(new PriceRegion("9004", "행없는지역"), null),
                        new PriceQueryService.RegionLatest(
                                new PriceRegion("9001", "테스트지역"), new DailyPrice(D20, null, PriceStatus.MISSING)));

        verify(actuals).latestByRegions(1, List.of(12L, 13L, 10L));
        verifyNoMoreInteractions(actuals);
    }

    @Test
    @DisplayName("미존재·비활성 지역은 REGION_NOT_FOUND, 지역·품목이 모두 없으면 지역 오류가 먼저다")
    void region_notFound_precedence() {
        assertCode(() -> service.items("0000"), ErrorCode.REGION_NOT_FOUND);
        assertCode(() -> service.latest("9002"), ErrorCode.REGION_NOT_FOUND);
        assertCode(() -> service.series("0000", 3, D20, D20), ErrorCode.REGION_NOT_FOUND);
    }

    @Test
    @DisplayName("미존재·비활성 품목은 ITEM_NOT_FOUND")
    void item_notFound() {
        assertCode(() -> service.series("9001", 3, D20, D20), ErrorCode.ITEM_NOT_FOUND);
        assertCode(() -> service.series("9001", 2, D20, D20), ErrorCode.ITEM_NOT_FOUND);
    }

    @Test
    @DisplayName("제공 규칙이 조합을 거부하면 ITEM_NOT_AVAILABLE_IN_REGION이고 실측을 읽지 않는다")
    void combination_notAvailable() {
        when(availability.isAvailable(REGION, ITEM)).thenReturn(false);
        assertCode(() -> service.series("9001", 1, D20, D20), ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
        verify(actuals, never()).series(anyLong(), anyLong(), any(), any());
    }

    @Test
    @DisplayName("I-3 latest가 MISSING이면 직전 유효 거래가를 찾지 않고 비교 3필드가 null")
    void series_latestMissing_noComparison() {
        when(actuals.latest(10, 1)).thenReturn(Optional.of(new ActualRow(1, D20, PriceStatus.MISSING, null)));
        when(actuals.series(10, 1, D20, D20)).thenReturn(List.of());

        PriceSeries s = service.series("9001", 1, D20, D20);

        assertThat(s.latest().price()).isNull();
        assertThat(s.latest().status()).isEqualTo(PriceStatus.MISSING);
        assertThat(s.latest().comparisonDate()).isNull();
        assertThat(s.latest().changeAmount()).isNull();
        assertThat(s.latest().changeRate()).isNull();
        assertThat(s.collectedAt()).isNull();
        verify(actuals, never()).previousTraded(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("I-3 latest가 TRADED이면 직전 유효 거래가(D33)와 비교한다")
    void series_latestTraded_compares() {
        when(actuals.latest(10, 1))
                .thenReturn(Optional.of(new ActualRow(1, D20, PriceStatus.TRADED, new BigDecimal("3800.5"))));
        when(actuals.previousTraded(10, 1, D20))
                .thenReturn(Optional.of(new TradedPoint(LocalDate.of(2026, 11, 15), new BigDecimal("3700"))));
        when(actuals.series(10, 1, D20, D20)).thenReturn(List.of());

        PriceSeries s = service.series("9001", 1, D20, D20);

        assertThat(s.latest().price()).isEqualTo(3801L);
        assertThat(s.latest().comparisonDate()).isEqualTo(LocalDate.of(2026, 11, 15));
        assertThat(s.latest().changeAmount()).isEqualTo(101L);
    }

    @Test
    @DisplayName("I-2: 제공 품목이 없거나 행이 없으면 baseDate·collectedAt null, items []")
    void latest_noHistory() {
        when(actuals.latestDate(10, java.util.Set.of(1L))).thenReturn(Optional.empty());

        LatestPriceOverview o = service.latest("9001");

        assertThat(o.region()).isEqualTo("9001");
        assertThat(o.baseDate()).isNull();
        assertThat(o.collectedAt()).isNull();
        assertThat(o.items()).isEmpty();
        assertThat(o.source()).isEqualTo("KAMIS");
        assertThat(o.priceType()).isEqualTo("RETAIL");
        assertThat(o.currency()).isEqualTo("KRW");
    }

    @Test
    @DisplayName("I-1 region 생략: 활성 지역들의 제공 품목 합집합을 중복 없이 itemId 오름차순으로")
    void items_union_dedupedAndSorted() {
        RegionRow other = new RegionRow(12, "9003", "다른지역", true);
        RegionRow empty = new RegionRow(13, "9004", "미설정지역", true);
        ItemRow second = new ItemRow(5, "무", "가을", "상품", "1개", true);
        when(catalog.activeRegions()).thenReturn(List.of(REGION, other, empty));
        when(availability.itemsIn(REGION)).thenReturn(List.of(second, ITEM));
        when(availability.itemsIn(other)).thenReturn(List.of(second));
        when(availability.itemsIn(empty)).thenReturn(List.of());

        assertThat(service.items(null)).extracting(i -> i.itemId()).containsExactly(1L, 5L);
    }

    @Test
    @DisplayName("I-1 region 생략: 제공 지역이 없으면 []")
    void items_union_noneConfigured() {
        when(catalog.activeRegions()).thenReturn(List.of(REGION));
        when(availability.itemsIn(REGION)).thenReturn(List.of());
        assertThat(service.items(null)).isEmpty();
    }

    @Test
    @DisplayName("지원하지만 실측이 없는 조합은 latest null·prices [] (200), 미지원 조합은 ITEM_NOT_AVAILABLE_IN_REGION")
    void supportedWithoutObservation_vs_unsupported() {
        ItemRow other = new ItemRow(7, "무", "가을", "상품", "1개", true);
        when(catalog.findItem(7)).thenReturn(Optional.of(other));
        when(availability.isAvailable(REGION, other)).thenReturn(false);
        when(actuals.latest(10, 1)).thenReturn(Optional.empty());
        when(actuals.series(10, 1, D20, D20)).thenReturn(List.of());

        PriceSeries s = service.series("9001", 1, D20, D20);
        assertThat(s.latest()).isNull();
        assertThat(s.prices()).isEmpty();
        assertThat(s.collectedAt()).isNull(); // updated_at 등으로 대체하지 않는다
        assertCode(() -> service.series("9001", 7, D20, D20), ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
    }

    private static void assertCode(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }
}
