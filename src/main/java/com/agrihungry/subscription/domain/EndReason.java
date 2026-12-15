package com.agrihungry.subscription.domain;

public enum EndReason {
    /** 카드 등록이나 첫 결제가 이루어지지 않았다(상태 FAILED). */
    FIRST_PAYMENT_FAILED,
    REFUNDED,
    WITHDRAWN,
    /** 해지 예약한 기간이 끝났거나 PAST_DUE에서 해지했다. */
    CANCELED,
    /** 갱신 결제 재시도가 모두 실패했다. */
    PAYMENT_FAILED
}
