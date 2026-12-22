package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.ActualSnapshotReader.Day;
import com.agrihungry.price.load.ActualSnapshotReader.Market;
import com.agrihungry.price.load.ActualSnapshotReader.Snapshot;
import com.agrihungry.price.load.PriceCatalogResolver.Ids;
import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.ActualRow;
import com.agrihungry.price.load.mapper.PriceWriteMapper.MarketRow;
import com.agrihungry.price.service.ServiceItemList;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지역 대표 실측 적재({@code docs/db/price.md} §5.4, W2·W3). <b>트랜잭션 경계 = 표본 하나 전체</b>: 새 시장, 실측 행, 시장 링크가 함께 커밋되거나 모두 롤백된다.
 *
 * <ul>
 *   <li>키 {@code (region_id, item_id, price_date)}에 행이 없으면 INSERT.
 *   <li>{@code TRADED}·{@code MISSING} 행과 비교 값(상태·가격·두 시장 수·규칙 버전·시장 집합)이 같으면 그 행에는 아무것도 쓰지 않는다.
 *   <li>비교 값이 다르면 {@code UNAPPROVED_ACTUAL_CHANGE}로 입력 전체를 거부한다. 승인된 정정(§5.5) 경로는 구현하지 않았다.
 *   <li>{@code COLLECTION_FAILED} 행은 새 값으로 갱신한다.
 *   <li>입력에 없는 기존 행은 손대지 않는다.
 * </ul>
 *
 * <p>제공 목록 범위({@link #load(Path, String, ServiceItemList)})는 표본 전체를 같은 검사로 읽은 뒤 목록의 활성 조합(지역 코드 × 품목 원천 다섯 값)과 정확히 같은
 * 계열만 쓴다. 그 밖의 계열은 카탈로그 조회도 시장 등록도 하지 않는다. 기록에는 건너뛴 계열·날짜의 <b>수</b>만 남긴다. 반대로 목록의 활성 조합인데 표본에 없는 계열은
 * 거부하지 않되 지역 코드와 itemId를 WARN 로그와 기록({@code missingListSeries})에 남긴다.
 */
public class ActualLoadService {

    public record Result(int inserted, int recovered, int unchanged, int marketsInserted) {}

    /** 목록의 활성 조합인데 표본에 없는 계열. 기록과 로그에 쓴다. */
    record MissingSeries(String regionCode, long itemId) {}

    private static final Logger log = LoggerFactory.getLogger(ActualLoadService.class);

    private final ActualSnapshotReader reader = new ActualSnapshotReader();
    private final PriceWriteMapper repository;
    private final TransactionTemplate transaction;
    private final PriceLoadJournal journal;
    private final Clock clock;

    ActualLoadService(
            PriceWriteMapper repository, TransactionTemplate transaction, PriceLoadJournal journal, Clock clock) {
        this.repository = repository;
        this.transaction = transaction;
        this.journal = journal;
        this.clock = clock;
    }

    /** 표본 전체를 적재한다. */
    public Result load(Path snapshotDir, String calcRuleVersion) {
        return loadScoped(snapshotDir, calcRuleVersion, null);
    }

    /** 표본 중 제공 목록의 활성 조합에 있는 계열만 적재한다. 그런 계열이 하나도 없으면 {@code NO_SERVICE_LIST_SERIES}로 거부한다. */
    public Result load(Path snapshotDir, String calcRuleVersion, ServiceItemList list) {
        return loadScoped(snapshotDir, calcRuleVersion, Objects.requireNonNull(list));
    }

    private Result loadScoped(Path snapshotDir, String calcRuleVersion, ServiceItemList list) {
        Map<String, Object> declared = new LinkedHashMap<>();
        declared.put("calcRuleVersion", calcRuleVersion);
        declared.put("scope", list == null ? PriceLoadGate.SCOPE_ALL : PriceLoadGate.SCOPE_SERVICE_LIST);
        if (list != null) {
            declared.put("listVersion", list.listVersion());
        }
        return journal.record("actuals", declared, details -> {
            require(PriceLoadInputs.isLabel(calcRuleVersion, 40), "INVALID_CALC_RULE_VERSION");
            Snapshot snapshot = reader.read(snapshotDir);
            details.put("manifestSha256", snapshot.manifestSha256());
            details.put("marketRowsSha256", snapshot.rowsSha256());
            details.put("marketRows", snapshot.rows());
            details.put("days", snapshot.days().size());
            List<Day> days = list == null ? snapshot.days() : listed(snapshot.days(), list, details);
            Result result = transaction.execute(status -> write(days, calcRuleVersion));
            details.put("inserted", result.inserted());
            details.put("recovered", result.recovered());
            details.put("unchanged", result.unchanged());
            details.put("marketsInserted", result.marketsInserted());
            return result;
        });
    }

    private static List<Day> listed(List<Day> days, ServiceItemList list, Map<String, Object> details) {
        Map<SeriesId, ServiceItemList.Combination> offered = offered(list);
        List<Day> selected =
                days.stream().filter(day -> offered.containsKey(day.series())).toList();
        Set<SeriesId> inSample = days.stream().map(Day::series).collect(Collectors.toSet());
        long loaded = selected.stream().map(Day::series).distinct().count();
        List<MissingSeries> missing = offered.entrySet().stream()
                .filter(entry -> !inSample.contains(entry.getKey()))
                .map(entry -> new MissingSeries(
                        entry.getValue().regionCode(), entry.getValue().itemId()))
                .toList();
        details.put("seriesLoaded", loaded);
        details.put("seriesSkipped", inSample.size() - loaded);
        details.put("listSeriesNotInSample", missing.size());
        details.put("daysSkipped", days.size() - selected.size());
        if (!missing.isEmpty()) {
            details.put("missingListSeries", missing);
            log.warn("price load actuals: 제공 목록의 활성 조합 {}건이 표본에 없습니다: {}", missing.size(), missing);
        }
        require(loaded > 0, "NO_SERVICE_LIST_SERIES");
        return selected;
    }

    /** 목록의 활성 조합을 계열로 바꾼다(목록 순서). 목록이 스스로 맞지 않으면 일부만 고르지 않고 거부한다. */
    private static Map<SeriesId, ServiceItemList.Combination> offered(ServiceItemList list) {
        Map<Long, ServiceItemList.Item> items = new HashMap<>();
        for (ServiceItemList.Item item : list.items()) {
            require(
                    items.put(item.itemId(), item) == null,
                    "SERVICE_LIST_DUPLICATE_ITEM_ID",
                    "itemId=" + item.itemId());
        }
        Map<SeriesId, ServiceItemList.Combination> offered = new LinkedHashMap<>();
        for (ServiceItemList.Combination combination : list.combinations()) {
            if (!combination.active()) {
                continue;
            }
            ServiceItemList.Item item = items.get(combination.itemId());
            require(item != null, "SERVICE_LIST_UNKNOWN_ITEM_ID", "itemId=" + combination.itemId());
            offered.putIfAbsent(
                    new SeriesId(
                            combination.regionCode(),
                            item.categoryCode(),
                            item.productCode(),
                            item.varietyCode(),
                            item.gradeCode(),
                            item.unit()),
                    combination);
        }
        return offered;
    }

    private Result write(List<Day> days, String calcRuleVersion) {
        LocalDateTime now = LocalDateTime.now(clock);
        PriceCatalogResolver catalog = new PriceCatalogResolver(repository);
        Markets markets = new Markets(now);
        int inserted = 0;
        int recovered = 0;
        int unchanged = 0;
        for (Day day : days) {
            Ids ids = catalog.resolve(day.series());
            Set<Long> used = new HashSet<>();
            for (Market market : day.markets()) {
                used.add(markets.id(ids.regionId(), market, day.location()));
            }
            Optional<ActualRow> existing = repository.lockActual(ids.regionId(), ids.itemId(), day.date());
            if (existing.isEmpty()) {
                long id = repository.insertActual(ids.regionId(), ids.itemId(), day, calcRuleVersion, now);
                used.forEach(market -> repository.insertLink(id, market, ids.regionId(), now));
                inserted++;
            } else if ("COLLECTION_FAILED".equals(existing.get().status())) {
                long id = existing.get().id();
                require(repository.linkedMarkets(id).isEmpty(), "FAILED_ROW_HAS_MARKETS", day.location());
                require(
                        repository.recoverActual(id, day, calcRuleVersion, now) == 1,
                        "ACTUAL_STATE_CHANGED",
                        day.location());
                used.forEach(market -> repository.insertLink(id, market, ids.regionId(), now));
                recovered++;
            } else {
                require(
                        same(existing.get(), day, calcRuleVersion)
                                && repository.linkedMarkets(existing.get().id()).equals(used),
                        "UNAPPROVED_ACTUAL_CHANGE",
                        day.location());
                unchanged++;
            }
        }
        return new Result(inserted, recovered, unchanged, markets.inserted);
    }

    private static boolean same(ActualRow row, Day day, String calcRuleVersion) {
        boolean samePrice = row.price() == null
                ? day.price() == null
                : day.price() != null && row.price().compareTo(day.price()) == 0;
        return row.status().equals(day.status())
                && samePrice
                && row.validCount() == day.markets().size()
                && row.missingCount() == day.dashCount()
                && row.calcRuleVersion().equals(calcRuleVersion);
    }

    /** 한 트랜잭션 안의 원천 시장 식별(D17). 같은 코드에 다른 이름이 오면 덮어쓰지 않고 멈춘다. */
    private final class Markets {

        private record Key(long regionId, Market market) {}

        private final Map<Key, Long> ids = new LinkedHashMap<>();
        private final LocalDateTime now;
        private int inserted;

        private Markets(LocalDateTime now) {
            this.now = now;
        }

        private long id(long regionId, Market market, String location) {
            Key key = new Key(regionId, market);
            Long cached = ids.get(key);
            if (cached != null) {
                return cached;
            }
            Optional<MarketRow> row = repository.findMarket(regionId, market.code(), market.name());
            long id;
            if (row.isPresent()) {
                require(row.get().sourceName().equals(market.name()), "MARKET_NAME_CHANGED_FOR_CODE", location);
                id = row.get().id();
            } else {
                id = repository.insertMarket(regionId, market.code(), market.name(), now);
                inserted++;
            }
            ids.put(key, id);
            return id;
        }
    }
}
