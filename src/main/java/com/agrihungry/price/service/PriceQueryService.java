package com.agrihungry.price.service;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDisplay;
import com.agrihungry.price.domain.PriceDisplay.Comparison;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.ItemRef;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.LatestItem;
import com.agrihungry.price.dto.PriceResponses.LatestPriceOverview;
import com.agrihungry.price.dto.PriceResponses.Prediction;
import com.agrihungry.price.dto.PriceResponses.PredictionSeries;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.repository.PriceActualJdbcRepository;
import com.agrihungry.price.repository.PriceActualJdbcRepository.ActualRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.repository.PricePredictionJdbcRepository;
import com.agrihungry.price.repository.PricePredictionJdbcRepository.BatchRow;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가격 조회(W27 SCRUM-41 실측 I-0~I-3, W32 SCRUM-46 예측 I-4). 읽기 전용이며 한 요청의 조회는 한 읽기 트랜잭션(InnoDB 일관 스냅샷)에서 한다. 그래서 I-2의 기준일과 품목 행, I-3의
 * {@code latest}와 {@code prices}, I-4의 배치와 예측점이 적재 도중 서로 다른 시점을 보지 않는다.
 *
 * <p>{@link PriceReadApiGate}가 켜졌을 때만 빈으로 등록된다(기본 꺼짐).
 *
 * <p>정해지지 않은 규칙과 이 구현의 임시 선택은 {@code docs/price/price-read-api.md}에 모았다. 요약:
 *
 * <ul>
 *   <li>조합 제공 여부: {@link RegionItemAvailability}(서비스 목록 {@link ServiceListRegionItemAvailability} 또는 개발·테스트용 {@link
 *       ConfiguredRegionItemAvailability}).
 *   <li>{@code source}: 행에서 읽는 값이 아니라 {@link PriceReadApiGate#dataOrigin()} 선언(kamis·synthetic)이다.
 *   <li>{@code collectedAt}: 수집 시각을 보장하는 저장 위치가 없어 항상 {@code null}(명세의 "최신 수집 시각이 없으면 null").
 *   <li>I-2 {@code baseDate}: 그 지역의 제공 품목 행 중 가장 최근 날짜(상태 무관). {@code items}는 그 날짜에 행이 있는 품목만 담는다 — 행이 없는 품목을
 *       {@code MISSING}으로 채우지 않는다(D19).
 * </ul>
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@Transactional(readOnly = true)
public class PriceQueryService {

    private final PriceCatalogJdbcRepository catalog;
    private final PriceActualJdbcRepository actuals;
    private final PricePredictionJdbcRepository predictionRows;
    private final RegionItemAvailability availability;
    private final PriceReadApiGate gate;

    /** I-0. */
    public List<PriceRegion> regions() {
        return catalog.activeRegions().stream()
                .map(r -> new PriceRegion(r.regionCode(), r.name()))
                .toList();
    }

    /**
     * I-1. {@code regionCode}가 {@code null}이면 활성 지역들이 제공하는 활성 품목의 합집합(중복 없이 itemId 오름차순), 지정하면 그 지역의 제공 품목.
     * 어느 지역도 제공하지 않으면 {@code []}.
     */
    public List<Item> items(String regionCode) {
        Collection<ItemRow> rows;
        if (regionCode == null) {
            Map<Long, ItemRow> union = new TreeMap<>();
            for (RegionRow region : catalog.activeRegions()) {
                availability.itemsIn(region).forEach(i -> union.putIfAbsent(i.id(), i));
            }
            rows = union.values();
        } else {
            rows = availability.itemsIn(activeRegion(regionCode));
        }
        return rows.stream()
                .map(i -> new Item(i.id(), i.productName(), i.varietyName(), i.gradeName(), i.unit()))
                .toList();
    }

    /** I-2. */
    public LatestPriceOverview latest(String regionCode) {
        RegionRow region = activeRegion(regionCode);
        Map<Long, ItemRow> items =
                availability.itemsIn(region).stream().collect(Collectors.toMap(ItemRow::id, Function.identity()));
        Optional<LocalDate> baseDate = actuals.latestDate(region.id(), items.keySet());
        List<LatestItem> rows = baseDate.map(date -> actuals.rowsOn(region.id(), date, items.keySet()).stream()
                        .map(row -> {
                            ItemRow item = items.get(row.itemId());
                            return LatestItem.of(
                                    ref(item),
                                    item.unit(),
                                    PriceDisplay.price(row.price()),
                                    row.status(),
                                    compare(region, row));
                        })
                        .toList())
                .orElse(List.of());
        return new LatestPriceOverview(
                region.regionCode(),
                baseDate.orElse(null),
                gate.dataOrigin().source(),
                PriceResponses.PRICE_TYPE,
                PriceResponses.CURRENCY,
                null,
                rows);
    }

    /** I-3. 지역 → 품목 → 조합 순으로 검사한다(지역·품목이 모두 없으면 {@code REGION_NOT_FOUND}). */
    public PriceSeries series(String regionCode, long itemId, LocalDate from, LocalDate to) {
        RegionRow region = activeRegion(regionCode);
        ItemRow item = offeredItem(region, itemId);
        Latest latest = actuals.latest(region.id(), item.id())
                .map(row -> Latest.of(row.date(), PriceDisplay.price(row.price()), row.status(), compare(region, row)))
                .orElse(null);
        List<DailyPrice> prices = actuals.series(region.id(), item.id(), from, to).stream()
                .map(row -> new DailyPrice(row.date(), PriceDisplay.price(row.price()), row.status()))
                .toList();
        return new PriceSeries(
                ref(item),
                region.regionCode(),
                item.unit(),
                gate.dataOrigin().source(),
                PriceResponses.PRICE_TYPE,
                PriceResponses.CURRENCY,
                null,
                latest,
                prices);
    }

    /**
     * I-4. 지역·품목·조합 검사는 I-3과 같다. 설정한 간격 라벨의 결과가 있는 최신 {@code SUCCEEDED} 배치 하나(W7)만 읽고 배치를 섞지 않는다. 그런 배치가
     * 없으면 배치 필드는 모두 {@code null}이고, 배치는 있으나 요청 기간에 점이 없으면 배치 필드는 채우고 {@code available:false}다.
     *
     * @param from {@code to}와 함께 {@code null}이면 배치의 점 전부
     */
    public PredictionSeries predictions(String regionCode, long itemId, LocalDate from, LocalDate to) {
        RegionRow region = activeRegion(regionCode);
        ItemRow item = offeredItem(region, itemId);
        String interval = gate.predictionInterval();
        Optional<BatchRow> batch = predictionRows.latestSucceededBatch(region.id(), item.id(), interval);
        // 구간은 검증된 산출 근거가 없어 저장값과 무관하게 null이다(price.md §6.2).
        List<Prediction> points = batch.map(b ->
                        predictionRows.points(b.id(), region.id(), item.id(), interval, from, to).stream()
                                .map(p -> new Prediction(p.targetDate(), PriceDisplay.price(p.price()), null, null))
                                .toList())
                .orElse(List.of());
        return new PredictionSeries(
                ref(item),
                region.regionCode(),
                item.unit(),
                gate.dataOrigin().source(),
                PriceResponses.PRICE_TYPE,
                PriceResponses.CURRENCY,
                !points.isEmpty(),
                batch.map(BatchRow::baseDate).orElse(null),
                batch.map(b -> b.generatedAt().atZone(JpaAuditingConfig.KST).toOffsetDateTime())
                        .orElse(null),
                batch.map(BatchRow::modelVersion).orElse(null),
                batch.map(b -> interval).orElse(null),
                points);
    }

    private ItemRow offeredItem(RegionRow region, long itemId) {
        ItemRow item = catalog.findItem(itemId)
                .filter(ItemRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.ITEM_NOT_FOUND));
        if (!availability.isAvailable(region, item)) {
            throw new BusinessException(ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
        }
        return item;
    }

    private RegionRow activeRegion(String regionCode) {
        return catalog.findRegionByCode(regionCode)
                .filter(RegionRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.REGION_NOT_FOUND));
    }

    /** D33: 현재 행이 {@code TRADED}일 때만 직전 유효 거래가를 찾는다. */
    private Comparison compare(RegionRow region, ActualRow row) {
        if (row.status() != PriceStatus.TRADED) {
            return Comparison.NONE;
        }
        return actuals.previousTraded(region.id(), row.itemId(), row.date())
                .map(prev -> PriceDisplay.compare(row.price(), prev.date(), prev.price()))
                .orElse(Comparison.NONE);
    }

    private static ItemRef ref(ItemRow item) {
        return new ItemRef(item.id(), item.productName());
    }
}
