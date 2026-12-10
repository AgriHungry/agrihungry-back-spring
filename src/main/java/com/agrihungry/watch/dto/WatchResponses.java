package com.agrihungry.watch.dto;

import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import java.math.BigDecimal;
import java.util.List;

/**
 * 출하 전 시세 지켜보기 응답(docs/watch/shipment-watch-contract.md 5~7장). 날짜는 {@code yyyy-MM-dd}, 시각은 KST 오프셋({@code +09:00}) ISO-8601 문자열이다.
 * nullable 필드는 생략하지 않고 {@code null}로 내린다. {@code item}·{@code region}은 I-1·I-0과 같은 record다.
 */
public final class WatchResponses {

    private WatchResponses() {}

    /** WG-1. */
    public record WatchGroupList(List<WatchGroupSummary> groups) {}

    /**
     * WG-1 항목.
     *
     * @param nextShipDate 오늘(KST) 이후(오늘 포함) 가장 가까운 출하 예정일. 없으면 {@code null}
     * @param summary 항목별 {@code actual.status} 개수. 가격 조회 기능이 꺼져 있으면 {@code null}
     */
    public record WatchGroupSummary(
            long groupId,
            String name,
            int itemCount,
            String nextShipDate,
            StatusSummary summary,
            String createdAt,
            String updatedAt) {}

    public record StatusSummary(int up, int down, int unchanged, int noNewObservation, int noBaseline, int noPrice) {}

    /** WG-2·WG-3·WG-4. {@code items}는 출하일 오름차순 → 항목 ID 오름차순. */
    public record WatchGroupDetail(
            long groupId,
            String name,
            String createdAt,
            String updatedAt,
            String priceType,
            String currency,
            List<WatchItem> items) {}

    /** WG-3의 항목, WG-6·WG-7의 응답. */
    public record WatchItem(
            long watchItemId,
            Item item,
            PriceRegion region,
            String shipDate,
            boolean shipDatePassed,
            String label,
            Boolean offered,
            String createdAt,
            String updatedAt,
            Actual actual,
            Prediction prediction) {}

    /** 관측일과 표시 가격(원 단위 정수). */
    public record PricePoint(String date, long price) {}

    public record Actual(String status, PricePoint base, PricePoint latest, Long changeAmount, BigDecimal changeRate) {}

    public record Prediction(String status, String baseDate, String targetDate, Long price, String modelVersion) {}
}
