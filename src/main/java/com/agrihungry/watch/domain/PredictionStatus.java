package com.agrihungry.watch.domain;

/** 계약 7장의 출하일 예측 상태({@code prediction.status}). 보간·외삽하지 않는다. */
public enum PredictionStatus {
    /** I-4가 꺼짐(가격 조회 API 꺼짐 또는 {@code prediction-interval} 미지정). 운영은 항상 이 상태다. */
    DISABLED,
    /** 켜져 있지만 이 계열의 최신 정상 배치가 없거나 표시 기한이 지났다(I-4와 같은 규칙). 예측 조회가 실패한 경우도 이 상태로 답한다. */
    NOT_SUPPORTED,
    /** 최신 정상 배치는 있으나 출하일이 그 배치의 이 계열 대상일 범위 밖이다. */
    OUT_OF_RANGE,
    /** 범위 안이지만 출하일 당일 결과가 없다. */
    NO_DATA,
    AVAILABLE
}
