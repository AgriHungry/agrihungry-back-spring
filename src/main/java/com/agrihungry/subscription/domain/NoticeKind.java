package com.agrihungry.subscription.domain;

/** 결제 실패 안내 메일의 종류. 같은 구독·회차·종류는 한 번만 만든다. */
public enum NoticeKind {
    /** 갱신 결제가 처음 거절돼 PAST_DUE가 됐다. 다음 재시도 시각과 혜택 끝을 알린다. */
    PAYMENT_FAILED,
    /** 재시도까지 거절돼 구독이 끝났다(EXPIRED·PAYMENT_FAILED). */
    ENDED_PAYMENT_FAILED
}
