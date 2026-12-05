package com.agrihungry.price.controller;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.controller.PriceRequestParser.SeriesQuery;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.LatestPriceOverview;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.service.PriceQueryService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 지역·품목·최신·기간 실측 가격 조회(W27 SCRUM-41, 35 API 명세 v2 §5 I-0~I-3). 모두 공개(게스트 허용)이며 응답에 개인 정보가 없다. I-4 예측은 {@link PricePredictionController}.
 *
 * <p><b>기본 꺼짐.</b> {@value PriceReadApiGate#ENABLED_PROPERTY}{@code =true}({@link PriceReadApiGate}의 조건)일 때만 등록된다. 꺼져 있으면 같은 경로는
 * {@link PriceReadApiDisabledController}가 503으로 응답한다. 켜도 계약 공백(서비스 적재 경로, collectedAt 등)은 그대로다.
 *
 * <p>파라미터는 {@code String}으로 받아 {@link PriceRequestParser}가 검증한다(누락·형식 오류를 field별 {@code errors}로 내리기 위함).
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@RequiredArgsConstructor
public class PriceController {

    private final PriceQueryService prices;

    /** I-0. 지원(active) 지역이 없으면 {@code []}. */
    @GetMapping("/price-regions")
    public List<PriceRegion> regions() {
        return prices.regions();
    }

    /**
     * I-1. {@code region} 지정 시 지역별 카탈로그, 생략 시 활성 제공 지역들의 활성 품목 합집합(중복 없이 itemId 오름차순). 값은 {@code price_item.id}(공통 숫자
     * itemId 방향, Notion 승인)이며 게시글 태그는
     * 기본 {@code app.community.items}를 쓰고 {@code app.community.item-source=price-catalog}일 때만 지역 미지정 합집합과 같은 품목을 받는다(잠정).
     * 제공 조합은
     * {@link com.agrihungry.price.service.RegionItemAvailability}가 정한다.
     */
    @GetMapping("/items")
    public List<Item> items(@RequestParam(required = false) String region) {
        return prices.items(region == null ? null : PriceRequestParser.region(region));
    }

    /** I-2. */
    @GetMapping("/prices/latest")
    public LatestPriceOverview latest(@RequestParam(required = false) String region) {
        return prices.latest(PriceRequestParser.region(region));
    }

    /** I-3. */
    @GetMapping("/prices")
    public PriceSeries series(
            @RequestParam(required = false) String itemId,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        SeriesQuery query = PriceRequestParser.series(itemId, region, from, to);
        return prices.series(query.region(), query.itemId(), query.from(), query.to());
    }
}
