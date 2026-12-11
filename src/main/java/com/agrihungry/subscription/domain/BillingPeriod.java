package com.agrihungry.subscription.domain;

import java.time.LocalDateTime;

/** 결제 기간 계산. 기간을 구하는 곳은 여기 하나다. */
public final class BillingPeriod {

    private BillingPeriod() {}

    /**
     * 한 달 뒤. 다음 달에 같은 날이 없으면 그 달의 말일이다(1월 31일 → 2월 28일 또는 29일).
     *
     * @param start Asia/Seoul 벽시계 시각
     */
    public static LocalDateTime endOf(LocalDateTime start) {
        return start.plusMonths(1);
    }
}
