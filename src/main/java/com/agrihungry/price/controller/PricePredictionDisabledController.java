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
 * 가격 조회 API는 켜졌지만 I-4의 간격 라벨({@value PriceReadApiGate#PREDICTION_INTERVAL_PROPERTY}, <b>잠정, ML 확정 대기</b>)이 없거나 {@code false}일 때
 * I-4 경로를 맡는다. {@link PriceReadApiDisabledController}와 같이 파라미터를 읽거나 저장소를 조회하지 않고 항상 503 {@code PRICE_API_UNAVAILABLE}
 * ProblemDetail로 응답한다. 조회 API 전체가 꺼진 경우의 I-4는 {@link PriceReadApiDisabledController}가 맡는다.
 */
@Hidden
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@ConditionalOnProperty(
        name = PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY,
        havingValue = "false",
        matchIfMissing = true)
public class PricePredictionDisabledController {

    @GetMapping("/price-predictions")
    public void unavailable() {
        throw new BusinessException(ErrorCode.PRICE_API_UNAVAILABLE);
    }
}
