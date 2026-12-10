package com.agrihungry.watch.service;

import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.dto.PriceResponses;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.watch.domain.ActualComparison;
import com.agrihungry.watch.domain.ActualStatus;
import com.agrihungry.watch.dto.WatchResponses.Actual;
import com.agrihungry.watch.dto.WatchResponses.Prediction;
import com.agrihungry.watch.dto.WatchResponses.PricePoint;
import com.agrihungry.watch.dto.WatchResponses.StatusSummary;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupDetail;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupList;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupSummary;
import com.agrihungry.watch.dto.WatchResponses.WatchItem;
import com.agrihungry.watch.mapper.WatchGroupMapper;
import com.agrihungry.watch.mapper.WatchGroupMapper.GroupRow;
import com.agrihungry.watch.mapper.WatchGroupMapper.GroupSummaryRow;
import com.agrihungry.watch.mapper.WatchGroupMapper.WatchItemRow;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관찰 그룹 조회(WG-1·WG-3)와 쓰기 뒤 응답 조립(WG-2·WG-4·WG-6·WG-7). 한 요청은 한 읽기 트랜잭션(InnoDB 일관 스냅샷)이다.
 *
 * <p>쿼리 수는 항목 수와 무관하다: 그룹(목록은 항목 수·가까운 출하일 포함) 1회, 항목+카탈로그 1회, 실측 1회, 예측 최대 2회. 가격 조회 기능이 꺼져 있으면 실측·예측을 조회하지 않는다.
 * 소유권은 모든 문장의 {@code member_id} 조건으로 보며, 다른 회원의 그룹·항목은 404다.
 */
@Service
@RequiredArgsConstructor
public class WatchGroupQueryService {

    private final WatchGroupMapper groups;
    private final WatchPriceReader prices;
    private final WatchCatalog catalog;
    private final Clock clock;

    /** WG-1. */
    @Transactional(readOnly = true)
    public WatchGroupList list(long memberId) {
        LocalDate today = WatchPriceReader.today(clock);
        List<GroupSummaryRow> rows = groups.selectSummaries(memberId, today);
        boolean priced = catalog.priceEnabled();
        Map<Long, Map<ActualStatus, Integer>> counts = new HashMap<>();
        if (priced && rows.stream().anyMatch(row -> row.itemCount() > 0)) {
            List<WatchItemRow> items = groups.selectItems(memberId, null, null);
            Map<Long, ActualComparison> actuals = prices.actuals(items, today);
            for (WatchItemRow item : items) {
                counts.computeIfAbsent(item.groupId(), id -> new EnumMap<>(ActualStatus.class))
                        .merge(actuals.get(item.id()).status(), 1, Integer::sum);
            }
        }
        List<WatchGroupSummary> summaries = rows.stream()
                .map(row -> new WatchGroupSummary(
                        row.id(),
                        row.name(),
                        row.itemCount(),
                        row.nextShipDate() == null ? null : row.nextShipDate().toString(),
                        priced ? summary(counts.getOrDefault(row.id(), Map.of())) : null,
                        format(row.createdAt()),
                        format(row.updatedAt())))
                .toList();
        return new WatchGroupList(summaries);
    }

    /** WG-3. 없거나 다른 회원의 그룹은 404 {@code WATCH_GROUP_NOT_FOUND}. */
    @Transactional(readOnly = true)
    public WatchGroupDetail detail(long memberId, long groupId) {
        GroupRow group = groups.selectOwned(memberId, groupId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WATCH_GROUP_NOT_FOUND));
        List<WatchItemRow> rows = groups.selectItems(memberId, groupId, null);
        return new WatchGroupDetail(
                group.id(),
                group.name(),
                format(group.createdAt()),
                format(group.updatedAt()),
                PriceResponses.PRICE_TYPE,
                PriceResponses.CURRENCY,
                items(rows));
    }

    /** WG-6·WG-7 응답. 경로 그룹에 속한 내 항목이 아니면 404 {@code WATCH_ITEM_NOT_FOUND}. */
    @Transactional(readOnly = true)
    public WatchItem item(long memberId, long groupId, long watchItemId) {
        List<WatchItemRow> rows = groups.selectItems(memberId, groupId, watchItemId);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.WATCH_ITEM_NOT_FOUND);
        }
        return items(rows).getFirst();
    }

    private List<WatchItem> items(List<WatchItemRow> rows) {
        LocalDate today = WatchPriceReader.today(clock);
        Map<Long, ActualComparison> actuals = prices.actuals(rows, today);
        Map<Long, Prediction> predictions = prices.predictions(rows, today);
        return rows.stream()
                .map(row -> new WatchItem(
                        row.id(),
                        new Item(row.itemId(), row.productName(), row.varietyName(), row.gradeName(), row.unit()),
                        new PriceRegion(row.regionCode(), row.regionName()),
                        row.shipDate().toString(),
                        row.shipDate().isBefore(today),
                        row.label(),
                        catalog.offered(row),
                        format(row.createdAt()),
                        format(row.updatedAt()),
                        actual(actuals.get(row.id())),
                        predictions.get(row.id())))
                .toList();
    }

    static Actual actual(ActualComparison c) {
        return new Actual(
                c.status().name(),
                c.baseDate() == null ? null : new PricePoint(c.baseDate().toString(), c.basePrice()),
                c.latestDate() == null ? null : new PricePoint(c.latestDate().toString(), c.latestPrice()),
                c.changeAmount(),
                c.changeRate());
    }

    private static StatusSummary summary(Map<ActualStatus, Integer> counts) {
        return new StatusSummary(
                counts.getOrDefault(ActualStatus.UP, 0),
                counts.getOrDefault(ActualStatus.DOWN, 0),
                counts.getOrDefault(ActualStatus.UNCHANGED, 0),
                counts.getOrDefault(ActualStatus.NO_NEW_OBSERVATION, 0),
                counts.getOrDefault(ActualStatus.NO_BASELINE, 0),
                counts.getOrDefault(ActualStatus.NO_PRICE, 0));
    }

    static String format(LocalDateTime kst) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                kst.atZone(ClockConfig.KST).toOffsetDateTime());
    }
}
