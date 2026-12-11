package com.agrihungry.subscription.domain;

/** 청구되지 않은 결제 시도의 원인. {@link #CARD}만 회원의 상태를 바꾼다. 나머지는 {@code failure_kind}에 남기고 결제 내역에 내보내지 않는다. */
public enum FailureKind {
    /** 카드 거절 또는 못 쓰게 된 결제 수단. */
    CARD,
    /** 가맹점 쪽 문제(키·계약·요청 형식)이거나 모르는 코드. */
    MERCHANT,
    /** 결과를 몰랐다가 결제사에 승인이 없음을 확인했다. 원인은 모른다. 새 승인을 보내기 전에 한 번 더 조회한다. */
    UNCONFIRMED
}
