package com.agrihungry.price.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.dto.PriceResponses.Prediction;
import com.agrihungry.price.dto.PriceResponses.PredictionSeries;
import com.agrihungry.price.repository.PriceActualJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.repository.PricePredictionJdbcRepository;
import com.agrihungry.price.repository.PricePredictionJdbcRepository.BatchRow;
import com.agrihungry.price.repository.PricePredictionJdbcRepository.PointRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

    private PricePredictionJdbcRepository predictions;
    private PriceQueryService service;

    @BeforeEach
    void setUp() {
        PriceCatalogJdbcRepository catalog = mock(PriceCatalogJdbcRepository.class);
        RegionItemAvailability availability = mock(RegionItemAvailability.class);
        predictions = mock(PricePredictionJdbcRepository.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty(PriceReadApiGate.ENABLED_PROPERTY, "true")
                .withProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY, "synthetic")
                .withProperty(PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY, INTERVAL);
        environment.setActiveProfiles("test");
        service = new PriceQueryService(
                catalog,
                mock(PriceActualJdbcRepository.class),
                predictions,
                availability,
                new PriceReadApiGate(environment));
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
    @DisplayName("가격은 HALF_UP 정수 원, 구간은 null, 생성 시각은 KST 오프셋")
    void points() {
        when(predictions.latestSucceededBatch(10, 1, INTERVAL)).thenReturn(Optional.of(BATCH));
        when(predictions.points(7, 10, 1, INTERVAL, null, null))
                .thenReturn(List.of(new PointRow(BASE.plusDays(1), new BigDecimal("3899.5000"))));

        PredictionSeries series = service.predictions("9001", 1, null, null);

        assertThat(series.available()).isTrue();
        assertThat(series.generatedAt()).isEqualTo(OffsetDateTime.parse("2026-11-20T09:30:00+09:00"));
        assertThat(series.predictions()).containsExactly(new Prediction(BASE.plusDays(1), 3900L, null, null));
    }

    private void assertCode(String region, long item, ErrorCode code) {
        assertThatThrownBy(() -> service.predictions(region, item, null, null))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
