package com.agrihungry.watch.domain;

/** 계약 6장의 실측 비교 상태({@code actual.status}). 저장하지 않고 조회할 때 계산한다. */
public enum ActualStatus {
    UP,
    DOWN,
    UNCHANGED,
    NO_NEW_OBSERVATION,
    NO_BASELINE,
    NO_PRICE,
    /** 서버에서 가격 조회 기능이 꺼져 있다({@code app.price.read-api.enabled}가 {@code true}가 아님). 요약({@code summary})에 세지 않는다. */
    UNAVAILABLE
}
