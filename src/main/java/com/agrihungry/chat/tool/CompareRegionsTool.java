package com.agrihungry.chat.tool;

import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.tool.PriceResults.CompareResult;
import com.agrihungry.chat.tool.PriceResults.RegionPrice;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.service.PriceQueryService.RegionComparison;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 한 품목의 지원 지역별 최신 관측 비교. 지역마다 관측일이 다를 수 있어 날짜를 함께 준다. 평균(표시 정수 가격의 산술 평균, HALF_UP)·순위·최고·최저는 가격이 있는 지역만으로
 * 서버가 계산한다. 비싼 지역부터, 가격 없는 지역은 뒤에 둔다.
 */
@Component
@RequiredArgsConstructor
class CompareRegionsTool implements PriceTool {

    private final PriceCatalog catalog;

    @Override
    public String name() {
        return "compare_regions";
    }

    @Override
    public String description() {
        return "한 품목의 최신 소매가를 지원하는 모든 지역끼리 비교한다(순위, 평균, 가장 비싼 곳과 싼 곳).";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object",
                 "properties":{
                   "item":{"type":"string","description":"사용자가 말한 품목 이름 그대로 또는 itemId. 제공 품목인지는 서버의 목록으로 확인한다"}},
                 "required":["item"],
                 "additionalProperties":false}
                """;
    }

    private record Observed(PriceRegion region, DailyPrice latest) {

        Long price() {
            return latest == null ? null : latest.price();
        }
    }

    @Override
    public String execute(AiToolContext context, String argumentsJson) {
        return catalog.run(argumentsJson, arguments -> {
            Item item = catalog.item(arguments);
            // 모든 지역을 한 읽기 트랜잭션에서 읽는다.
            RegionComparison comparison = catalog.prices().latestByRegion(item.itemId());
            if (comparison.regions().isEmpty()) {
                throw new PriceCatalog.Rejected("ITEM_NOT_AVAILABLE_IN_REGION", "이 품목의 시세를 제공하는 지역이 없습니다.", Map.of());
            }
            List<Observed> observed = new ArrayList<>(comparison.regions().stream()
                    .map(r -> new Observed(r.region(), r.latest()))
                    .toList());
            observed.sort(Comparator.comparing(Observed::price, Comparator.nullsLast(Comparator.<Long>reverseOrder())));

            List<Long> priced = observed.stream()
                    .map(Observed::price)
                    .filter(Objects::nonNull)
                    .toList();
            Long average = priced.isEmpty()
                    ? null
                    : BigDecimal.valueOf(
                                    priced.stream().mapToLong(Long::longValue).sum())
                            .divide(BigDecimal.valueOf(priced.size()), 0, RoundingMode.HALF_UP)
                            .longValueExact();
            List<RegionPrice> regions = observed.stream()
                    .map(o -> new RegionPrice(
                            o.region().regionCode(),
                            o.region().name(),
                            PriceResults.status(o.latest()),
                            o.latest() == null ? null : o.latest().date(),
                            o.price(),
                            // 내림차순 목록에서 처음 나온 자리 + 1 = 같은 값은 같은 순위
                            o.price() == null ? null : priced.indexOf(o.price()) + 1,
                            o.price() == null ? null : o.price() - average))
                    .toList();
            return new CompareResult(
                    item,
                    comparison.priceType(),
                    comparison.source(),
                    PriceCatalog.priceTypeLabel(comparison.source()),
                    priced.size(),
                    average,
                    named(observed, priced.isEmpty() ? null : priced.getFirst()),
                    named(observed, priced.isEmpty() ? null : priced.getLast()),
                    observed.stream()
                                    .filter(o -> o.price() != null)
                                    .map(o -> o.latest().date())
                                    .distinct()
                                    .count()
                            <= 1,
                    regions);
        });
    }

    private static List<String> named(List<Observed> observed, Long price) {
        return price == null
                ? List.of()
                : observed.stream()
                        .filter(o -> price.equals(o.price()))
                        .map(o -> o.region().name())
                        .toList();
    }

    @Override
    public boolean regionSpecified() {
        return false;
    }

    @Override
    public List<Evidence> evidence(JsonNode result) {
        if (result.has("error")) {
            return List.of();
        }
        List<Evidence> evidence = new ArrayList<>();
        for (JsonNode region : result.path("regions")) {
            String basis = region.path("price").isNumber() ? "지역별 최신 관측 비교" : "지역별 최신 관측 비교(가격 없음)";
            evidence.add(PriceCatalog.evidence(result, region, region, basis));
        }
        return evidence;
    }
}
