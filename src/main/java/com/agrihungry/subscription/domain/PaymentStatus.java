package com.agrihungry.subscription.domain;

public enum PaymentStatus {
    /** 결제사에 보내기 전에 적은 의도. 여기서 멈춘 행은 주기 처리가 조회로 맞춘다. */
    REQUESTED,
    SUCCEEDED,
    FAILED,
    /** 결제사가 처리했는지 모른다. 다시 보내지 않고 조회로 맞춘다. */
    UNKNOWN,
    REFUNDED
}
