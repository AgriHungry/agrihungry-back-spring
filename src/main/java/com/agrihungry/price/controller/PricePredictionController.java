package com.agrihungry.price.controller;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.controller.PriceRequestParser.PredictionQuery;
import com.agrihungry.price.dto.PriceResponses.PredictionSeries;
import com.agrihungry.price.service.PriceQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 예측 시계열 조회(W32 SCRUM-46, API v2 I-4). 공개(게스트 허용).
 *
 * <p>I-0~I-3과 같은 게이트({@value PriceReadApiGate#ENABLED_PROPERTY}{@code =true}, local·test 전용) <b>그리고</b> 노출할 간격 라벨
 * ({@value PriceReadApiGate#PREDICTION_INTERVAL_PROPERTY}, 잠정) 지정이 모두 있어야 등록된다. 하나라도 없으면 같은 경로가 503 {@code PRICE_API_UNAVAILABLE}로
 * 응답한다(게이트 꺼짐은 {@link PriceReadApiDisabledController}, 라벨 미지정은 {@link PricePredictionDisabledController}). 상세는 {@code docs/price/price-read-api.md} 8장.
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@ConditionalOnProperty(name = PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY)
@RequiredArgsConstructor
public class PricePredictionController {

    private final PriceQueryService prices;

    /** I-4. {@code from}·{@code to}는 함께 지정하거나 함께 생략한다. */
    @GetMapping("/price-predictions")
    public PredictionSeries predictions(
            @RequestParam(required = false) String itemId,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        PredictionQuery query = PriceRequestParser.predictions(itemId, region, from, to);
        return prices.predictions(query.region(), query.itemId(), query.from(), query.to());
    }
}
