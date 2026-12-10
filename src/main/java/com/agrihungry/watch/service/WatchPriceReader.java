package com.agrihungry.watch.service;

import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDisplay;
import com.agrihungry.price.service.PriceQueryService;
import com.agrihungry.watch.domain.ActualComparison;
import com.agrihungry.watch.domain.PredictionStatus;
import com.agrihungry.watch.dto.WatchResponses.Prediction;
import com.agrihungry.watch.mapper.WatchGroupMapper.WatchItemRow;
import com.agrihungry.watch.mapper.WatchPriceMapper;
import com.agrihungry.watch.mapper.WatchPriceMapper.BatchRow;
import com.agrihungry.watch.mapper.WatchPriceMapper.LatestRow;
import com.agrihungry.watch.mapper.WatchPriceMapper.PointKey;
import com.agrihungry.watch.mapper.WatchPriceMapper.PointRow;
import com.agrihungry.watch.mapper.WatchPriceMapper.SeriesKey;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 관찰 항목들의 실측 비교(계약 6장)와 출하일 예측(7장)을 한꺼번에 읽는다. 항목 수와 무관하게 실측 1회, 예측 최대 2회(배치 선택, 예측점)만 조회한다.
 *
 * <ul>
 *   <li>실측: 가격 조회 기능이 꺼져 있으면 조회하지 않고 모두 {@code UNAVAILABLE}. 켜져 있으면 계열마다 오늘(KST) 이전(포함)의 최신 {@code TRADED} 행을 최신가로 쓴다
 *       (기준가를 고를 때와 같은 범위).
 *   <li>예측: I-4가 꺼져 있으면({@link PriceReadApiGate#predictionEnabled()}) 조회하지 않고 모두 {@code DISABLED}. 켜져 있으면 I-4와 같은 배치 선택 규칙(간격 라벨,
 *       최신 {@code SUCCEEDED}, 표시 기한 {@value PriceQueryService#PREDICTION_DISPLAY_MAX_AGE_DAYS}일)을 쓴다. 출하일 당일 점만 쓰고 보간·외삽하지 않는다.
 *   <li>예측 조회가 실패해도 응답은 실패하지 않는다. 묶음 조회가 실패하면 모든 항목, 한 항목의 계산이 실패하면 그 항목만 {@code NOT_SUPPORTED}로 답하고 WARN을 남긴다.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WatchPriceReader {

    private static final Prediction DISABLED = empty(PredictionStatus.DISABLED);
    private static final Prediction NOT_SUPPORTED = empty(PredictionStatus.NOT_SUPPORTED);

    private final WatchPriceMapper prices;
    private final WatchCatalog catalog;
    private final PriceReadApiGate gate;

    /** 항목 ID → 실측 비교. */
    public Map<Long, ActualComparison> actuals(List<WatchItemRow> rows, LocalDate today) {
        Map<Long, ActualComparison> result = new LinkedHashMap<>();
        if (!catalog.priceEnabled()) {
            rows.forEach(row -> result.put(row.id(), ActualComparison.UNAVAILABLE));
            return result;
        }
        Map<SeriesKey, LatestRow> latest = prices.latestTraded(series(rows), today).stream()
                .collect(Collectors.toMap(r -> new SeriesKey(r.regionId(), r.itemId()), Function.identity()));
        for (WatchItemRow row : rows) {
            LatestRow point = latest.get(new SeriesKey(row.regionId(), row.itemId()));
            result.put(
                    row.id(),
                    ActualComparison.judge(
                            row.basePrice(),
                            row.basePriceDate(),
                            point == null ? null : point.price(),
                            point == null ? null : point.date()));
        }
        return result;
    }

    /** 항목 ID → 출하일 예측. */
    public Map<Long, Prediction> predictions(List<WatchItemRow> rows, LocalDate today) {
        Map<Long, Prediction> result = new LinkedHashMap<>();
        if (!gate.enabled() || !gate.predictionEnabled()) {
            rows.forEach(row -> result.put(row.id(), DISABLED));
            return result;
        }
        Map<SeriesKey, BatchRow> batches;
        Map<PointKey, PointRow> points;
        try {
            String interval = gate.predictionInterval();
            // 신선도는 최신 배치를 고른 뒤에 본다(I-4와 같다). 기한이 지났으면 그보다 앞선 배치도 지났으므로 내려가지 않는다.
            batches = prices.latestBatches(series(rows), interval).stream()
                    .filter(batch -> displayable(batch, today))
                    .collect(Collectors.toMap(b -> new SeriesKey(b.regionId(), b.itemId()), Function.identity()));
            List<PointKey> keys = new ArrayList<>();
            for (WatchItemRow row : rows) {
                BatchRow batch = batches.get(new SeriesKey(row.regionId(), row.itemId()));
                // 한 항목의 판정 실패는 아래 항목별 계산에서 그 항목만 NOT_SUPPORTED로 처리한다.
                if (batch != null && inRangeOrFalse(batch, row.shipDate())) {
                    keys.add(new PointKey(batch.batchId(), row.regionId(), row.itemId(), row.shipDate()));
                }
            }
            points = prices.points(keys, interval).stream()
                    .collect(Collectors.toMap(
                            p -> new PointKey(p.batchId(), p.regionId(), p.itemId(), p.targetDate()),
                            Function.identity()));
        } catch (RuntimeException e) {
            log.warn("watch prediction lookup failed; answering NOT_SUPPORTED for {} items", rows.size(), e);
            rows.forEach(row -> result.put(row.id(), NOT_SUPPORTED));
            return result;
        }
        for (WatchItemRow row : rows) {
            try {
                result.put(row.id(), prediction(row, batches, points));
            } catch (RuntimeException e) {
                log.warn("watch prediction failed for one item; answering NOT_SUPPORTED. watchItemId={}", row.id(), e);
                result.put(row.id(), NOT_SUPPORTED);
            }
        }
        return result;
    }

    private static Prediction prediction(
            WatchItemRow row, Map<SeriesKey, BatchRow> batches, Map<PointKey, PointRow> points) {
        BatchRow batch = batches.get(new SeriesKey(row.regionId(), row.itemId()));
        if (batch == null) {
            return NOT_SUPPORTED;
        }
        String baseDate = batch.baseDate().toString();
        if (!inRange(batch, row.shipDate())) {
            return new Prediction(PredictionStatus.OUT_OF_RANGE.name(), baseDate, null, null, null);
        }
        PointRow point = points.get(new PointKey(batch.batchId(), row.regionId(), row.itemId(), row.shipDate()));
        if (point == null) {
            return new Prediction(PredictionStatus.NO_DATA.name(), baseDate, null, null, null);
        }
        return new Prediction(
                PredictionStatus.AVAILABLE.name(),
                baseDate,
                point.targetDate().toString(),
                PriceDisplay.price(point.price()),
                batch.modelVersion());
    }

    private static boolean inRangeOrFalse(BatchRow batch, LocalDate shipDate) {
        try {
            return inRange(batch, shipDate);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean inRange(BatchRow batch, LocalDate shipDate) {
        return !shipDate.isBefore(batch.minTargetDate()) && !shipDate.isAfter(batch.maxTargetDate());
    }

    /** I-4({@code PriceQueryService.displayable})와 같다: 기준일이 오늘(KST)보다 표시 기한을 넘게 지나지 않았다. 기준일이 미래인 배치는 거르지 않는다. */
    private static boolean displayable(BatchRow batch, LocalDate today) {
        return !batch.baseDate().isBefore(today.minusDays(PriceQueryService.PREDICTION_DISPLAY_MAX_AGE_DAYS));
    }

    private static Set<SeriesKey> series(List<WatchItemRow> rows) {
        Set<SeriesKey> series = new LinkedHashSet<>();
        rows.forEach(row -> series.add(new SeriesKey(row.regionId(), row.itemId())));
        return series;
    }

    private static Prediction empty(PredictionStatus status) {
        return new Prediction(status.name(), null, null, null, null);
    }

    /** 서비스 날짜(KST 오늘). */
    static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(ClockConfig.KST));
    }
}
