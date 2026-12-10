package com.agrihungry.watch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.watch.domain.ActualStatus;
import com.agrihungry.watch.dto.WatchResponses.Prediction;
import com.agrihungry.watch.mapper.WatchGroupMapper.WatchItemRow;
import com.agrihungry.watch.mapper.WatchPriceMapper;
import com.agrihungry.watch.mapper.WatchPriceMapper.BatchRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.env.MockEnvironment;

/** 실측·예측 조합의 꺼짐·실패 처리(DB 없음). 실제 조회는 {@code WatchGroupApiIntegrationTest}. */
class WatchPriceReaderTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    private final WatchPriceMapper mapper = mock(WatchPriceMapper.class);
    private final WatchCatalog catalog = mock(WatchCatalog.class);

    @Test
    @DisplayName("가격 조회 API는 켜졌지만 prediction-interval이 없으면(운영과 같은 I-4 꺼짐) 예측은 조회 없이 모두 DISABLED")
    void predictionDisabledWithoutInterval() {
        WatchPriceReader reader = new WatchPriceReader(mapper, catalog, gate(null));

        Map<Long, Prediction> predictions = reader.predictions(List.of(row(1), row(2)), TODAY);

        assertThat(predictions.values()).extracting(Prediction::status).containsExactly("DISABLED", "DISABLED");
        assertThat(predictions.get(1L)).isEqualTo(new Prediction("DISABLED", null, null, null, null));
        verifyNoInteractions(mapper);
    }

    @Test
    @DisplayName("가격 조회 API가 꺼져 있으면 예측 DISABLED, 실측 UNAVAILABLE이며 조회하지 않는다")
    void allOff() {
        WatchPriceReader reader = new WatchPriceReader(mapper, catalog, new PriceReadApiGate(new MockEnvironment()));
        when(catalog.priceEnabled()).thenReturn(false);

        assertThat(reader.predictions(List.of(row(1)), TODAY).get(1L).status()).isEqualTo("DISABLED");
        assertThat(reader.actuals(List.of(row(1)), TODAY).get(1L).status()).isEqualTo(ActualStatus.UNAVAILABLE);
        verifyNoInteractions(mapper);
    }

    @Test
    @DisplayName("예측 묶음 조회가 실패해도 예외를 올리지 않고 모든 항목을 NOT_SUPPORTED로 답한다")
    void predictionFailureIsContained() {
        WatchPriceReader reader = new WatchPriceReader(mapper, catalog, gate("TEST_DAY"));
        when(mapper.latestBatches(any(), anyString())).thenThrow(new QueryTimeoutException("injected"));

        Map<Long, Prediction> predictions = reader.predictions(List.of(row(1), row(2)), TODAY);

        assertThat(predictions.values())
                .extracting(Prediction::status)
                .containsExactly("NOT_SUPPORTED", "NOT_SUPPORTED");
    }

    @Test
    @DisplayName("한 항목의 예측 계산이 실패하면 그 항목만 NOT_SUPPORTED다")
    void onePredictionFailureIsContained() {
        WatchPriceReader reader = new WatchPriceReader(mapper, catalog, gate("TEST_DAY"));
        // 대상일 범위가 비어(null) 있는 배치 행: 범위 비교에서 실패한다. 다른 계열의 항목은 영향이 없다.
        when(mapper.latestBatches(any(), anyString()))
                .thenReturn(List.of(
                        new BatchRow(10, 1, 7, TODAY, LocalDateTime.of(2026, 12, 10, 9, 0), "m", null, null),
                        new BatchRow(10, 3, 8, TODAY, LocalDateTime.of(2026, 12, 10, 9, 0), "m", TODAY, TODAY)));
        when(mapper.points(any(), anyString())).thenReturn(List.of());

        Map<Long, Prediction> predictions =
                reader.predictions(List.of(row(1, 1, TODAY.plusDays(1)), row(2, 3, TODAY.plusDays(1))), TODAY);

        assertThat(predictions.get(1L).status()).isEqualTo("NOT_SUPPORTED");
        assertThat(predictions.get(2L)).isEqualTo(new Prediction("OUT_OF_RANGE", "2026-12-10", null, null, null));
    }

    private static PriceReadApiGate gate(String interval) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty(PriceReadApiGate.ENABLED_PROPERTY, "true")
                .withProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY, "synthetic");
        if (interval != null) {
            environment.setProperty(PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY, interval);
        }
        environment.setActiveProfiles("test");
        return new PriceReadApiGate(environment);
    }

    private static WatchItemRow row(long id) {
        return row(id, 1, TODAY.plusDays(1));
    }

    private static WatchItemRow row(long id, long itemId, LocalDate shipDate) {
        LocalDateTime at = LocalDateTime.of(2026, 12, 10, 12, 0);
        return new WatchItemRow(
                id,
                1,
                10,
                "3211",
                "춘천",
                true,
                itemId,
                "배추",
                "가을",
                "상품",
                "1포기",
                true,
                shipDate,
                null,
                new BigDecimal("2100"),
                TODAY,
                at,
                at);
    }
}
