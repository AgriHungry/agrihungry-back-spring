package com.agrihungry.chat.tool;

import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.service.PriceQueryService;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가격 도구 셋의 공통부: 인자 해석(이름 또는 ID·코드 → 카탈로그), 오류 결과, 근거 읽기. 가격은 {@link PriceQueryService}(I-0~I-3의 서비스 계층)에서 읽는다. 가격 조회
 * API가 꺼져 그 빈이 없어도 도구는 등록되며 실행하면 오류 결과를 돌려준다.
 *
 * <p>해석 규칙: 품목은 itemId, 품목명, 품종명, "품목명 품종명"(순서 무관), 지역은 지역코드, 지역명, "지역명+시"를 받는다. 공백은 무시하고 그 밖의 별칭·부분 일치는 하지
 * 않는다. 둘 이상에 맞으면 고르지 않는다.
 */
@Component
class PriceCatalog {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ObjectProvider<PriceQueryService> prices;

    PriceCatalog(ObjectProvider<PriceQueryService> prices) {
        this.prices = prices;
    }

    /** 도구가 모델에게 그대로 돌려줄 오류 결과를 담아 중단한다. */
    static final class Rejected extends RuntimeException {

        private final transient Map<String, Object> body;

        Rejected(String error, String message, Map<String, Object> extra) {
            super(error, null, false, false);
            body = new LinkedHashMap<>();
            body.put("error", error);
            body.put("message", message);
            body.putAll(extra);
        }
    }

    /** 도구 본문을 실행해 JSON 결과로 만든다. 인자·지원 범위 오류도 결과다. */
    String run(String argumentsJson, Function<JsonNode, Object> body) {
        try {
            return JSON.writeValueAsString(body.apply(JSON.readTree(argumentsJson)));
        } catch (Rejected e) {
            return JSON.writeValueAsString(e.body);
        }
    }

    PriceQueryService prices() {
        PriceQueryService service = prices.getIfAvailable();
        if (service == null) {
            throw new Rejected("PRICE_API_UNAVAILABLE", "가격 조회를 지금은 사용할 수 없습니다.", Map.of());
        }
        return service;
    }

    Item item(JsonNode arguments) {
        List<Item> items = prices().items(null);
        String wanted = text(arguments, "item");
        List<Item> matches = items.stream()
                .filter(i -> wanted.equals(Long.toString(i.itemId()))
                        || wanted.equals(compact(i.name()))
                        || wanted.equals(compact(i.kind()))
                        || wanted.equals(compact(i.name() + i.kind()))
                        || wanted.equals(compact(i.kind() + i.name())))
                .toList();
        if (matches.size() == 1) {
            return matches.getFirst();
        }
        boolean ambiguous = matches.size() > 1;
        throw new Rejected(
                ambiguous ? "AMBIGUOUS_ITEM" : "UNSUPPORTED_ITEM",
                ambiguous ? "품목이 여러 개에 해당합니다." : "아직 시세를 제공하지 않는 품목입니다.",
                Map.of("supportedItems", items));
    }

    /** {@link #item}과 같은 해석. 지원하지 않거나 여럿이면 비어 있다. */
    Optional<Item> findItem(Map<String, String> arguments) {
        try {
            return Optional.of(item(JSON.valueToTree(arguments)));
        } catch (Rejected e) {
            return Optional.empty();
        }
    }

    PriceRegion region(JsonNode arguments) {
        List<PriceRegion> regions = prices().regions();
        String wanted = text(arguments, "region");
        List<PriceRegion> matches = regions.stream()
                .filter(r -> wanted.equals(r.regionCode())
                        || wanted.equals(compact(r.name()))
                        || wanted.equals(compact(r.name()) + "시"))
                .toList();
        if (matches.size() == 1) {
            return matches.getFirst();
        }
        boolean ambiguous = matches.size() > 1;
        throw new Rejected(
                ambiguous ? "AMBIGUOUS_REGION" : "UNSUPPORTED_REGION",
                ambiguous ? "지역이 여러 곳에 해당합니다." : "아직 시세를 제공하지 않는 지역입니다.",
                Map.of(
                        "supportedRegions",
                        regions.stream().map(PriceRegion::name).toList()));
    }

    /** 그 지역에서 품목을 제공하지 않으면 오류 결과로 중단한다. */
    void requireOffered(PriceRegion region, Item item) {
        if (prices().items(region.regionCode()).stream().noneMatch(i -> i.itemId() == item.itemId())) {
            throw new Rejected("ITEM_NOT_AVAILABLE_IN_REGION", "해당 지역에서 제공하지 않는 품목입니다.", Map.of());
        }
    }

    /** 조합을 확인한 뒤 {@code from~to}의 실측과 최신 관측을 읽는다. */
    PriceSeries series(PriceRegion region, Item item, LocalDate from, LocalDate to) {
        requireOffered(region, item);
        return prices().series(region.regionCode(), item.itemId(), from, to);
    }

    /** 가격의 출처 설명. 합성 시험 자료를 KAMIS 값으로 말하지 않게 한다. */
    static String priceTypeLabel(String source) {
        return "KAMIS".equals(source) ? "KAMIS 소매가" : "시험용 합성 자료(실제 가격 아님)";
    }

    /** 결과 JSON의 품목·지역과 값으로 근거 한 건을 만든다. */
    static Evidence evidence(JsonNode result, JsonNode region, JsonNode values, String basis) {
        JsonNode item = result.path("item");
        return new Evidence(
                item.path("itemId").longValue(),
                item.path("name").stringValue(),
                region.path("regionCode").stringValue(),
                region.path("name").stringValue(),
                basis,
                date(values.path("observedAt")),
                result.path("priceType").stringValue(),
                result.path("source").stringValue(),
                result.path("priceTypeLabel").stringValue(),
                number(values.path("price")),
                item.path("unit").stringValue(),
                number(values.path("basePrice")),
                date(values.path("baseObservedAt")),
                number(values.path("change")));
    }

    private static Long number(JsonNode node) {
        return node.isNumber() ? node.longValue() : null;
    }

    private static LocalDate date(JsonNode node) {
        return node.isString() ? LocalDate.parse(node.stringValue()) : null;
    }

    /** 문자열 또는 숫자 인자를 공백 없이. 없으면 빈 문자열(어느 것에도 맞지 않는다). */
    private static String text(JsonNode arguments, String name) {
        JsonNode value = arguments.path(name);
        if (value.isString()) {
            return compact(value.stringValue());
        }
        return value.isIntegralNumber() ? Long.toString(value.longValue()) : "";
    }

    private static String compact(String value) {
        return value.replaceAll("\\s+", "");
    }
}
