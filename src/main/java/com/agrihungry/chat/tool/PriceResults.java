package com.agrihungry.chat.tool;

import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 도구가 모델에게 돌려주는 결과 모양. 가격은 원 단위 정수이고 단위는 {@code item.unit}이다. */
final class PriceResults {

    static final String NO_OBSERVATION = "NO_OBSERVATION";

    private PriceResults() {}

    /** 최신 관측 상태. 관측이 없으면 {@value #NO_OBSERVATION}, 그 밖은 저장된 상태 이름. */
    static String status(Latest latest) {
        return latest == null ? NO_OBSERVATION : latest.status().name();
    }

    static String status(DailyPrice latest) {
        return latest == null ? NO_OBSERVATION : latest.status().name();
    }

    record LatestResult(
            Item item,
            PriceRegion region,
            String priceType,
            String source,
            String priceTypeLabel,
            String status,
            LocalDate observedAt,
            Long price) {}

    record ChangeResult(
            Item item,
            PriceRegion region,
            String priceType,
            String source,
            String priceTypeLabel,
            int days,
            String basis,
            String status,
            LocalDate observedAt,
            Long price,
            LocalDate baseObservedAt,
            Long basePrice,
            Long change,
            BigDecimal changeRate) {}

    /** @param rank 비싼 순서(1이 가장 비쌈, 같은 값은 같은 순위). 가격이 없으면 {@code null} */
    record RegionPrice(
            String regionCode,
            String name,
            String status,
            LocalDate observedAt,
            Long price,
            Integer rank,
            Long differenceFromAverage) {}

    /** @param sameObservedDate 가격이 있는 지역의 관측일이 모두 같은가 */
    record CompareResult(
            Item item,
            String priceType,
            String source,
            String priceTypeLabel,
            int pricedRegionCount,
            Long averagePrice,
            List<String> highestRegions,
            List<String> lowestRegions,
            boolean sameObservedDate,
            List<RegionPrice> regions) {}
}
