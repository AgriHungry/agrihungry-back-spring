package com.agrihungry.chat.tool;

import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.tool.PriceResults.ChangeResult;
import com.agrihungry.price.domain.PriceDisplay;
import com.agrihungry.price.domain.PriceDisplay.Comparison;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.service.PriceQueryService.LatestAndBase;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 가격 변화. <b>비교 기준:</b> 최신 관측과, 그 관측일에서 {@code days}일 전 날짜(포함) 이전의 가장 가까운 가격 있는({@code TRADED}) 관측. 최신 관측에 가격이 없으면 비교하지
 * 않는다(D33과 같다). 비교 대상 탐색은 I-3의 최대 조회 기간(4년)까지다. 두 관측은 {@code PriceQueryService.latestAndBase}가 한 시점에서 한 행씩 읽는다. 증감 계산은 가격 API와 같은 {@link PriceDisplay}를 쓴다.
 */
@Component
@RequiredArgsConstructor
class GetPriceChangeTool implements PriceTool {

    static final int DEFAULT_DAYS = 7;
    static final int MAX_DAYS = 30;

    private final PriceCatalog catalog;

    @Override
    public String name() {
        return "get_price_change";
    }

    @Override
    public String description() {
        return "한 품목의 한 지역 최신 소매가가 며칠 전보다 얼마나 올랐거나 내렸는지 조회한다.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object",
                 "properties":{
                   "item":{"type":"string","description":"사용자가 말한 품목 이름 그대로 또는 itemId. 제공 품목인지는 서버의 목록으로 확인한다"},
                   "region":{"type":"string","description":"지역 이름(예: 춘천) 또는 지역코드"},
                   "days":{"type":"integer","minimum":1,"maximum":30,
                           "description":"며칠 전과 비교할지. 생략하면 7(지난주)"}},
                 "required":["item","region"],
                 "additionalProperties":false}
                """;
    }

    @Override
    public String execute(AiToolContext context, String argumentsJson) {
        return catalog.run(argumentsJson, arguments -> {
            Item item = catalog.item(arguments);
            PriceRegion region = catalog.region(arguments);
            int days = days(arguments.path("days"));
            catalog.requireOffered(region, item);
            LatestAndBase found = catalog.prices().latestAndBase(region.regionCode(), item.itemId(), days);
            DailyPrice latest = found.latest();
            DailyPrice base = found.base();

            String basis;
            if (latest == null) {
                basis = "관측 없음";
            } else if (latest.status() != PriceStatus.TRADED) {
                basis = "최신 관측일에 가격이 없어 비교하지 않음";
            } else if (base == null) {
                basis = latest.date() + " 기준 " + days + "일 전 이전의 비교할 관측 없음";
            } else {
                basis = latest.date() + " 관측과 " + base.date() + " 관측 비교(" + days + "일 전 이전의 가장 가까운 관측)";
            }
            Comparison comparison = base == null
                    ? Comparison.NONE
                    : PriceDisplay.compare(
                            BigDecimal.valueOf(latest.price()), base.date(), BigDecimal.valueOf(base.price()));
            return new ChangeResult(
                    item,
                    region,
                    found.priceType(),
                    found.source(),
                    PriceCatalog.priceTypeLabel(found.source()),
                    days,
                    basis,
                    PriceResults.status(latest),
                    latest == null ? null : latest.date(),
                    latest == null ? null : latest.price(),
                    comparison.comparisonDate(),
                    base == null ? null : base.price(),
                    comparison.changeAmount(),
                    comparison.changeRate());
        });
    }

    private static int days(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return DEFAULT_DAYS;
        }
        if (value.isIntegralNumber() && value.canConvertToInt()) {
            int days = value.intValue();
            if (days >= 1 && days <= MAX_DAYS) {
                return days;
            }
        }
        throw new PriceCatalog.Rejected("INVALID_DAYS", "days는 1부터 " + MAX_DAYS + "까지의 정수입니다.", Map.of());
    }

    @Override
    public boolean regionSpecified() {
        return true;
    }

    @Override
    public List<Evidence> evidence(JsonNode result) {
        if (result.has("error")) {
            return List.of();
        }
        return List.of(PriceCatalog.evidence(
                result, result.path("region"), result, result.path("basis").stringValue()));
    }
}
