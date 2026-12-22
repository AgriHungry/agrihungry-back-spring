package com.agrihungry.chat.tool;

import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.tool.PriceResults.LatestResult;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 품목·지역의 최신 관측(I-3 {@code latest}). 값이 없는 상태({@code MISSING} 등)와 관측 없음은 그대로 알린다. */
@Component
@RequiredArgsConstructor
class GetLatestPriceTool implements PriceTool {

    private final PriceCatalog catalog;

    @Override
    public String name() {
        return "get_latest_price";
    }

    @Override
    public String description() {
        return "한 품목의 한 지역 가장 최근 소매가(원)와 관측일을 조회한다.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object",
                 "properties":{
                   "item":{"type":"string","description":"사용자가 말한 품목 이름 그대로 또는 itemId. 제공 품목인지는 서버의 목록으로 확인한다"},
                   "region":{"type":"string","description":"지역 이름(예: 춘천) 또는 지역코드"}},
                 "required":["item","region"],
                 "additionalProperties":false}
                """;
    }

    @Override
    public String execute(AiToolContext context, String argumentsJson) {
        return catalog.run(argumentsJson, arguments -> {
            Item item = catalog.item(arguments);
            PriceRegion region = catalog.region(arguments);
            LocalDate today = context.requestedAt().toLocalDate();
            PriceSeries series = catalog.series(region, item, today, today);
            Latest latest = series.latest();
            return new LatestResult(
                    item,
                    region,
                    series.priceType(),
                    series.source(),
                    PriceCatalog.priceTypeLabel(series.source()),
                    PriceResults.status(latest),
                    latest == null ? null : latest.date(),
                    latest == null ? null : latest.price());
        });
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
        String basis = switch (result.path("status").stringValue()) {
            case "TRADED" -> "최신 관측";
            case "MISSING" -> "최신 관측일에 가격 값 없음";
            case "COLLECTION_FAILED" -> "최신 관측일의 가격 수집 실패";
            default -> "관측 없음";
        };
        return List.of(PriceCatalog.evidence(result, result.path("region"), result, basis));
    }
}
