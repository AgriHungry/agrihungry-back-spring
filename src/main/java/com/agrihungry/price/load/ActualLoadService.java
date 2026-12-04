package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.ActualSnapshotReader.Day;
import com.agrihungry.price.load.ActualSnapshotReader.Market;
import com.agrihungry.price.load.ActualSnapshotReader.Snapshot;
import com.agrihungry.price.load.PriceCatalogResolver.Ids;
import com.agrihungry.price.load.PriceWriteJdbcRepository.ActualRow;
import com.agrihungry.price.load.PriceWriteJdbcRepository.MarketRow;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 */
public class ActualLoadService {

    public record Result(int inserted, int recovered, int unchanged, int marketsInserted) {}

    private final ActualSnapshotReader reader = new ActualSnapshotReader();
    private final PriceWriteJdbcRepository repository;
    private final TransactionTemplate transaction;
    private final PriceLoadJournal journal;
    private final Clock clock;

    ActualLoadService(
            PriceWriteJdbcRepository repository,
            TransactionTemplate transaction,
            PriceLoadJournal journal,
            Clock clock) {
        this.repository = repository;
        this.transaction = transaction;
        this.journal = journal;
        this.clock = clock;
    }

    public Result load(Path snapshotDir, String calcRuleVersion) {
        Map<String, Object> declared = new LinkedHashMap<>();
        declared.put("calcRuleVersion", calcRuleVersion);
        return journal.record("actuals", declared, details -> {
            require(PriceLoadInputs.isLabel(calcRuleVersion, 40), "INVALID_CALC_RULE_VERSION");
            Snapshot snapshot = reader.read(snapshotDir);
            details.put("manifestSha256", snapshot.manifestSha256());
            details.put("marketRowsSha256", snapshot.rowsSha256());
            details.put("marketRows", snapshot.rows());
            details.put("days", snapshot.days().size());
            Result result = transaction.execute(status -> write(snapshot, calcRuleVersion));
            details.put("inserted", result.inserted());
            details.put("recovered", result.recovered());
            details.put("unchanged", result.unchanged());
            details.put("marketsInserted", result.marketsInserted());
            return result;
        });
    }

    private Result write(Snapshot snapshot, String calcRuleVersion) {
        LocalDateTime now = LocalDateTime.now(clock);
        PriceCatalogResolver catalog = new PriceCatalogResolver(repository);
        Markets markets = new Markets(now);
        int inserted = 0;
        int recovered = 0;
        int unchanged = 0;
        for (Day day : snapshot.days()) {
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
