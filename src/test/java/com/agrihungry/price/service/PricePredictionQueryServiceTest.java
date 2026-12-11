package com.agrihungry.price.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.dto.PriceResponses.Prediction;
import com.agrihungry.price.dto.PriceResponses.PredictionSeries;
import com.agrihungry.price.mapper.PriceActualMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.mapper.PricePredictionMapper;
import com.agrihungry.price.mapper.PricePredictionMapper.BatchRow;
import com.agrihungry.price.mapper.PricePredictionMapper.PointRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

/** I-4 서비스 규칙(저장소는 대역). 배치 선택 SQL은 PricePredictionApiIntegrationTest가 검증한다. 값은 합성이다. */
class PricePredictionQueryServiceTest {

    private static final RegionRow REGION = new RegionRow(10, "9001", "테스트지역", true);
    private static final ItemRow ITEM = new ItemRow(1, "배추", "가을", "상품", "1포기", true);
    private static final ItemRow INACTIVE_ITEM = new ItemRow(2, "무", "가을", "상품", "1개", false);
    private static final ItemRow UNOFFERED_ITEM = new ItemRow(4, "파", "대파", "상품", "1kg", true);
    private static final String INTERVAL = "TEST_DAY";
    private static final LocalDate BASE = LocalDate.of(2026, 11, 20);
    private static final BatchRow BATCH = new BatchRow(7, BASE, LocalDateTime.of(2026, 11, 20, 9, 30), "test-model");

    private PriceCatalogMapper catalog;
    private RegionItemAvailability availability;
    private PricePredictionMapper predictions;
    private PriceQueryService service;
    private final MutableClock clock = new MutableClock();

    @BeforeEach
    void setUp() {
        catalog = mock(PriceCatalogMapper.class);
        availability = mock(RegionItemAvailability.class);
        predictions = mock(PricePredictionMapper.class);
        service = serviceAt(clock);
        todayIs(BASE);
        when(catalog.findRegionByCode("9001")).thenReturn(Optional.of(REGION));
        when(catalog.findRegionByCode("0000")).thenReturn(Optional.empty());
        when(catalog.findItem(1)).thenReturn(Optional.of(ITEM));
        when(catalog.findItem(2)).thenReturn(Optional.of(INACTIVE_ITEM));
        when(catalog.findItem(3)).thenReturn(Optional.empty());
        when(catalog.findItem(4)).thenReturn(Optional.of(UNOFFERED_ITEM));
        when(availability.isAvailable(REGION, ITEM)).thenReturn(true);
    }

    @Test
    @DisplayName("지역 → 품목 → 조합 순으로 거부하고 예측 저장소는 읽지 않는다")
    void errorOrder() {
        assertCode("0000", 3, ErrorCode.REGION_NOT_FOUND);
        assertCode("9001", 3, ErrorCode.ITEM_NOT_FOUND);
        assertCode("9001", 2, ErrorCode.ITEM_NOT_FOUND);
        assertCode("9001", 4, ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
        verifyNoInteractions(predictions);
    }

    @Test
    @DisplayName("배치가 없으면 available false, 배치 필드는 모두 null")
    void noBatch() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.empty());

        PredictionSeries series = service.predictions("9001", 1, null, null);

        assertThat(series.available()).isFalse();
        assertThat(series.predictions()).isEmpty();
        assertThat(series.baseDate()).isNull();
        assertThat(series.generatedAt()).isNull();
        assertThat(series.modelVersion()).isNull();
        assertThat(series.interval()).isNull();
        assertThat(series.source()).isEqualTo("SYNTHETIC");
        assertThat(series.unit()).isEqualTo("1포기");
    }

    @Test
    @DisplayName("배치는 있고 기간에 점이 없으면 배치 필드를 채우고 available false")
    void batchWithoutPointsInRange() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.of(BATCH));
        when(predictions.points(7, 10, 1, INTERVAL, BASE, BASE)).thenReturn(List.of());

        PredictionSeries series = service.predictions("9001", 1, BASE, BASE);

        assertThat(series.available()).isFalse();
        assertThat(series.predictions()).isEmpty();
        assertThat(series.baseDate()).isEqualTo(BASE);
        assertThat(series.modelVersion()).isEqualTo("test-model");
        assertThat(series.interval()).isEqualTo(INTERVAL);
    }

    @Test
    @DisplayName("가격은 HALF_UP 정수 원, 저장된 구간이 없으면 null, 생성 시각은 KST 오프셋")
    void points() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.of(BATCH));
        when(predictions.points(7, 10, 1, INTERVAL, null, null))
                .thenReturn(List.of(new PointRow(BASE.plusDays(1), new BigDecimal("3899.5000"), null, null)));

        PredictionSeries series = service.predictions("9001", 1, null, null);

        assertThat(series.available()).isTrue();
        assertThat(series.generatedAt()).isEqualTo(OffsetDateTime.parse("2026-11-20T09:30:00+09:00"));
        assertThat(series.predictions()).containsExactly(new Prediction(BASE.plusDays(1), 3900L, null, null));
    }

    @Test
    @DisplayName("저장된 구간은 가격과 같은 HALF_UP 정수 원으로 낸다")
    void bounds() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.of(BATCH));
        when(predictions.points(7, 10, 1, INTERVAL, null, null))
                .thenReturn(List.of(new PointRow(
                        BASE.plusDays(1),
                        new BigDecimal("3899.5000"),
                        new BigDecimal("3500.4999"),
                        new BigDecimal("4200.5000"))));

        assertThat(service.predictions("9001", 1, null, null).predictions())
                .containsExactly(new Prediction(BASE.plusDays(1), 3900L, 3500L, 4201L));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 7})
    @DisplayName("기준일이 오늘·1일 전·7일 전이면 표시한다")
    void freshBatch(int age) {
        todayIs(BASE.plusDays(age));
        stubBatchWithPoint();

        assertShown(service.predictions("9001", 1, null, null));
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 30})
    @DisplayName("기준일이 8일 이상 지났으면 배치 없음과 같고 예측점은 조회하지 않는다")
    void staleBatch(int age) {
        todayIs(BASE.plusDays(age));
        stubBatchWithPoint();

        assertNoBatch(service.predictions("9001", 1, null, null));
        assertNoBatch(service.predictions("9001", 1, BASE, BASE.plusDays(60)));
        verify(predictions, never()).points(anyLong(), anyLong(), anyLong(), anyString(), any(), any());
    }

    @Test
    @DisplayName("날짜는 KST 자정에 바뀐다(시계의 시간대가 UTC여도 같다)")
    void kstMidnight() {
        stubBatchWithPoint();
        LocalDate lastDay = BASE.plusDays(7);

        clock.setTo(OffsetDateTime.of(lastDay, LocalTime.of(23, 59, 59), ZoneOffset.ofHours(9))
                .toInstant());
        assertShown(service.predictions("9001", 1, null, null));

        clock.setTo(OffsetDateTime.of(lastDay.plusDays(1), LocalTime.MIDNIGHT, ZoneOffset.ofHours(9))
                .toInstant());
        assertNoBatch(service.predictions("9001", 1, null, null));

        Instant lastSecond = Instant.parse("2026-11-27T14:59:59Z");
        assertShown(serviceAt(Clock.fixed(lastSecond, ZoneOffset.UTC)).predictions("9001", 1, null, null));
        assertNoBatch(serviceAt(Clock.fixed(lastSecond.plusSeconds(1), ZoneOffset.UTC))
                .predictions("9001", 1, null, null));
    }

    @Test
    @DisplayName("기준일이 오늘보다 미래인 배치는 거르지 않는다(규칙 미결)")
    void futureBaseDate() {
        todayIs(BASE.minusDays(1));
        stubBatchWithPoint();

        assertShown(service.predictions("9001", 1, null, null));
    }

    private PriceQueryService serviceAt(Clock at) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty(PriceReadApiGate.ENABLED_PROPERTY, "true")
                .withProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY, "synthetic")
                .withProperty(PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY, INTERVAL);
        environment.setActiveProfiles("test");
        return new PriceQueryService(
                catalog,
                mock(PriceActualMapper.class),
                predictions,
                availability,
                new PriceReadApiGate(environment),
                at);
    }

    private void stubBatchWithPoint() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.of(BATCH));
        when(predictions.points(7, 10, 1, INTERVAL, null, null))
                .thenReturn(List.of(new PointRow(BASE.plusDays(1), new BigDecimal("3900"), null, null)));
    }

    private void todayIs(LocalDate today) {
        clock.setTo(today.atTime(12, 0).atZone(ClockConfig.KST).toInstant());
    }

    private static void assertShown(PredictionSeries series) {
        assertThat(series.available()).isTrue();
        assertThat(series.predictions()).hasSize(1);
        assertThat(series.baseDate()).isEqualTo(BASE);
        assertThat(series.generatedAt()).isNotNull();
        assertThat(series.modelVersion()).isEqualTo("test-model");
        assertThat(series.interval()).isEqualTo(INTERVAL);
    }

    private static void assertNoBatch(PredictionSeries series) {
        assertThat(series.available()).isFalse();
        assertThat(series.predictions()).isEmpty();
        assertThat(series.baseDate()).isNull();
        assertThat(series.generatedAt()).isNull();
        assertThat(series.modelVersion()).isNull();
        assertThat(series.interval()).isNull();
    }

    private void assertCode(String region, long item, ErrorCode code) {
        assertThatThrownBy(() -> service.predictions(region, item, null, null))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
