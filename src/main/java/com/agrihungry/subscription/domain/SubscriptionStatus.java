package com.agrihungry.subscription.domain;

import java.time.LocalDateTime;

/** 구독 상태. 살아 있는 상태(PENDING·ACTIVE·PAST_DUE·REFUNDING)는 회원당 하나다(DB {@code uk_subscription_live_member}). */
public enum SubscriptionStatus {
    /** 첫 결제 결과를 아직 모른다. 혜택 없음. */
    PENDING,
    ACTIVE,
    /** 갱신 결제 실패 뒤 유예(BE-2). */
    PAST_DUE,
    /** 환불을 결제사에 요청했다. 혜택 없음. */
    REFUNDING,
    EXPIRED,
    /** 첫 결제가 이루어지지 않았다. API는 없는 것으로 취급한다. */
    FAILED;

    /** 지금 혜택 대상인가. 상태와 시각을 함께 본다: 스케줄러가 없어도 기간이 지난 구독은 혜택이 없다. */
    public boolean entitled(LocalDateTime benefitUntil, LocalDateTime now) {
        return (this == ACTIVE || this == PAST_DUE) && benefitUntil != null && now.isBefore(benefitUntil);
    }
}
