package com.agrihungry.price.service;

import com.agrihungry.global.config.ClockConfig;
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
import com.agrihungry.price.mapper.PriceActualMapper;
import com.agrihungry.price.mapper.PriceActualMapper.ActualRow;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.mapper.PricePredictionMapper;
import com.agrihungry.price.mapper.PricePredictionMapper.BatchRow;
import java.time.Clock;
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
 *   <li>I-4 신선도: 선택한 배치의 기준일이 오늘(KST)보다 {@value #PREDICTION_DISPLAY_MAX_AGE_DAYS}일을 넘게 지났으면 선택할 배치가 없는 것과 같이 답한다.
 *   <li>I-2 {@code baseDate}: 그 지역의 제공 품목 행 중 가장 최근 날짜(상태 무관). {@code items}는 그 날짜에 행이 있는 품목만 담는다 — 행이 없는 품목을
 *       {@code MISSING}으로 채우지 않는다(D19).
 * </ul>
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@Transactional(readOnly = true)
public class PriceQueryService {

    /**
     * I-4에서 예측 배치를 표시하는 기준일의 최대 경과 일수(경계 포함). Notion 팀 결정 "D18·D21 · 예측 배치 이력과 최신 결과 선택"의 포트폴리오 MVP 7일 권장안이며, 그 기록이
     * "향후 변경 가능한 작업상 권장값"이라고 적은 값이다. ML 주별 산출물의 {@code last_displayable_service_date = base_date + 7}과 같은 경계다.
     */
    public static final int PREDICTION_DISPLAY_MAX_AGE_DAYS = 7;

    private static final int BASE_LOOKBACK_YEARS = 4;

    private final PriceCatalogMapper catalog;
    private final PriceActualMapper actuals;
    private final PricePredictionMapper predictionRows;
    private final RegionItemAvailability availability;
    private final PriceReadApiGate gate;
    private final Clock clock;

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
        List<LatestItem> rows = baseDate.map(date ->
                        actuals.rowsWithPreviousOn(region.id(), date, items.keySet()).stream()
                                .map(row -> {
                                    ItemRow item = items.get(row.itemId());
                                    return LatestItem.of(
                                            ref(item),
                                            item.unit(),
                                            PriceDisplay.price(row.price()),
                                            row.status(),
                                            row.previousDate() == null
                                                    ? Comparison.NONE
                                                    : PriceDisplay.compare(
                                                            row.price(), row.previousDate(), row.previousPrice()));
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

    /** 한 지역의 최신 관측. {@code latest}는 행이 없으면 {@code null}. */
    public record RegionLatest(PriceRegion region, DailyPrice latest) {}

    /** 한 품목을 제공하는 활성 지역들의 최신 관측. */
    public record RegionComparison(String source, String priceType, List<RegionLatest> regions) {}

    /** 최신 관측과 비교 대상. 없는 값은 {@code null}. */
    public record LatestAndBase(String source, String priceType, DailyPrice latest, DailyPrice base) {}

    /** 품목을 제공하는 활성 지역들의 최신 관측(상태 무관). 제공하는 지역이 없으면 {@code regions}가 비어 있다. 모두 한 시점에서 읽는다. */
    public RegionComparison latestByRegion(long itemId) {
        ItemRow item = activeItem(itemId);
        List<RegionRow> offering = catalog.activeRegions().stream()
                .filter(region -> availability.isAvailable(region, item))
                .toList();
        // 지역마다 조회하지 않고 한 번에 읽는다. 행이 없는 지역은 latest가 null이다.
        Map<Long, DailyPrice> latest =
                actuals
                        .latestByRegions(
                                item.id(), offering.stream().map(RegionRow::id).toList())
                        .stream()
                        .collect(Collectors.toMap(
                                PriceActualMapper.RegionActualRow::regionId,
                                row -> new DailyPrice(row.date(), PriceDisplay.price(row.price()), row.status())));
        List<RegionLatest> regions = offering.stream()
                .map(region ->
                        new RegionLatest(new PriceRegion(region.regionCode(), region.name()), latest.get(region.id())))
                .toList();
        return new RegionComparison(gate.dataOrigin().source(), PriceResponses.PRICE_TYPE, regions);
    }

    /**
     * 최신 관측과, 그 관측일의 {@code days}일 전 날짜(포함) 이전의 가장 가까운 {@code TRADED} 관측 한 행. 둘을 한 시점에서 읽는다. 최신 관측이 {@code TRADED}가 아니면 대상을
     * 찾지 않고, 대상 날짜에서 {@value #BASE_LOOKBACK_YEARS}년(I-3의 최대 조회 기간)보다 오래된 행은 쓰지 않는다. 지역·품목·조합 검사는 I-3과 같다.
     */
    public LatestAndBase latestAndBase(String regionCode, long itemId, int days) {
        RegionRow region = activeRegion(regionCode);
        ItemRow item = offeredItem(region, itemId);
        DailyPrice latest = latestDaily(region, item);
        DailyPrice base = null;
        if (latest != null && latest.status() == PriceStatus.TRADED) {
            LocalDate target = latest.date().minusDays(days);
            // previousTraded는 before 미만이라 하루를 더한다.
            base = actuals.previousTraded(region.id(), item.id(), target.plusDays(1))
                    .filter(point -> !point.date().isBefore(target.minusYears(BASE_LOOKBACK_YEARS)))
                    .map(point -> new DailyPrice(point.date(), PriceDisplay.price(point.price()), PriceStatus.TRADED))
                    .orElse(null);
        }
        return new LatestAndBase(gate.dataOrigin().source(), PriceResponses.PRICE_TYPE, latest, base);
    }

    private DailyPrice latestDaily(RegionRow region, ItemRow item) {
        return actuals.latest(region.id(), item.id())
                .map(row -> new DailyPrice(row.date(), PriceDisplay.price(row.price()), row.status()))
                .orElse(null);
    }

    /**
     * I-4. 지역·품목·조합 검사는 I-3과 같다. 설정한 간격 라벨의 결과가 있는 최신 {@code SUCCEEDED} 배치 하나(W7)만 읽고 배치를 섞지 않는다. 그런 배치가
     * 없거나 그 배치의 기준일이 표시 기한({@link #PREDICTION_DISPLAY_MAX_AGE_DAYS})을 지났으면 배치 필드는 모두 {@code null}이고, 배치는 있으나 요청 기간에 점이 없으면 배치
     * 필드는 채우고 {@code available:false}다. 기한이 지난 배치는 읽지 않을 뿐 이력에 그대로 남는다.
     *
     * @param from {@code to}와 함께 {@code null}이면 배치의 점 전부
     */
    public PredictionSeries predictions(String regionCode, long itemId, LocalDate from, LocalDate to) {
        RegionRow region = activeRegion(regionCode);
        ItemRow item = offeredItem(region, itemId);
        String interval = gate.predictionInterval();
        // 신선도는 최신 배치를 고른 뒤에 본다. 기한이 지났다면 그보다 앞선 배치도 모두 지났으므로 내려가지 않는다.
        Optional<BatchRow> batch = predictionRows
                .latestSucceededBatch(region.id(), item.id(), interval)
                .filter(this::displayable);
        // 구간은 저장값이 있으면 가격과 같은 표시 규칙으로 낸다. 운영 참고용 산출물만 구간을 저장한다(price.md §6.2).
        List<Prediction> points = batch.map(b ->
                        predictionRows.points(b.id(), region.id(), item.id(), interval, from, to).stream()
                                .map(p -> new Prediction(
                                        p.targetDate(),
                                        PriceDisplay.price(p.price()),
                                        PriceDisplay.price(p.lower()),
                                        PriceDisplay.price(p.upper())))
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
                batch.map(b -> b.generatedAt().atZone(ClockConfig.KST).toOffsetDateTime())
                        .orElse(null),
                batch.map(BatchRow::modelVersion).orElse(null),
                batch.map(b -> interval).orElse(null),
                points);
    }

    /** 서비스 날짜(KST 오늘)와 기준일의 차이로 본다. 기준일이 미래인 배치의 규칙은 정해지지 않아 거르지 않는다. */
    private boolean displayable(BatchRow batch) {
        LocalDate today = LocalDate.now(clock.withZone(ClockConfig.KST));
        return !batch.baseDate().isBefore(today.minusDays(PREDICTION_DISPLAY_MAX_AGE_DAYS));
    }

    private ItemRow offeredItem(RegionRow region, long itemId) {
        ItemRow item = activeItem(itemId);
        if (!availability.isAvailable(region, item)) {
            throw new BusinessException(ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
        }
        return item;
    }

    private ItemRow activeItem(long itemId) {
        return catalog.findItem(itemId)
                .filter(ItemRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.ITEM_NOT_FOUND));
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
