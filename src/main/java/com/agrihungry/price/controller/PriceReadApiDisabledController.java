package com.agrihungry.price.controller;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 가격 조회 API(I-0~I-4)가 꺼져 있을 때(기본) 같은 경로를 맡는다. 파라미터를 읽거나 저장소를 조회하지 않고 항상 503 {@code PRICE_API_UNAVAILABLE}
 * ProblemDetail로 응답한다. 그래서 검증 오류(400)나 지역·품목 404, 임시 조합 규칙의 결과가 밖으로 나가지 않는다. 자세한 이유는 {@link PriceReadApiGate}.
 */
@Hidden
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "false", matchIfMissing = true)
public class PriceReadApiDisabledController {

    @GetMapping({"/price-regions", "/items", "/prices/latest", "/prices", "/price-predictions"})
    public void unavailable() {
        throw new BusinessException(ErrorCode.PRICE_API_UNAVAILABLE);
    }
}
