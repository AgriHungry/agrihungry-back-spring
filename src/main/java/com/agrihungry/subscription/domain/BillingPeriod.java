package com.agrihungry.subscription.domain;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

/** 결제 기간 계산. 기간을 구하는 곳은 여기 하나다. */
public final class BillingPeriod {

    private BillingPeriod() {}

    /**
     * {@code anchor}(첫 기간 시작)에서 {@code cycle}번째 기간의 끝 = {@code cycle}개월 뒤. 그 달에 같은 날이 없으면 말일이다. 직전 끝이 아니라 기준 시각에서 세므로 1월 31일
     * 시작은 2월 말일을 거친 뒤 3월 31일로 돌아온다.
     *
     * @param anchor Asia/Seoul 벽시계 시각
     * @param cycle 회차(첫 결제 1)
     */
    public static LocalDateTime endOf(LocalDateTime anchor, int cycle) {
        return anchor.plusMonths(cycle);
    }

    /** 지금 기간의 끝이 {@code periodEnd}일 때 다음에 낼 회차. */
    public static int nextCycle(LocalDateTime anchor, LocalDateTime periodEnd) {
        return (int) YearMonth.from(anchor).until(YearMonth.from(periodEnd), ChronoUnit.MONTHS) + 1;
    }
}
