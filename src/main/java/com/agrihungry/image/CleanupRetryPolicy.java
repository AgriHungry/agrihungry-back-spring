package com.agrihungry.image;

import java.time.Duration;

/** 객체 삭제 대기열(게시글·프로필 이미지)이 함께 쓰는 임대 시간과 재시도 간격(D11). */
public final class CleanupRetryPolicy {

    /** 작업자가 가져간 항목을 다른 작업자가 다시 가져가지 못하는 시간. */
    public static final Duration LEASE = Duration.ofMinutes(5);

    public static final Duration MAX_BACKOFF = Duration.ofHours(6);

    private CleanupRetryPolicy() {}

    /** {@code attempts}번째 실패 뒤의 대기: 2^attempts분, 최대 6시간. 횟수 상한 없이 재시도한다. */
    public static Duration backoff(int attempts) {
        Duration delay = Duration.ofMinutes(1L << Math.min(Math.max(attempts, 0), 9));
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }
}
