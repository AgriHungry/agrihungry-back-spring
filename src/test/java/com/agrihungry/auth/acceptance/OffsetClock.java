package com.agrihungry.auth.acceptance;

import com.agrihungry.global.config.ClockConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

/** 시연 서버의 시계(테스트 코드). 평소에는 실제 시각처럼 흐르고, 코드·증명 만료를 볼 때만 앞당긴다. Redis TTL은 실제 시간이다. */
final class OffsetClock extends Clock {

    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);

    void advance(Duration duration) {
        offset.updateAndGet(current -> current.plus(duration));
    }

    void reset() {
        offset.set(Duration.ZERO);
    }

    Duration offset() {
        return offset.get();
    }

    @Override
    public ZoneId getZone() {
        return ClockConfig.KST;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return Clock.offset(Clock.system(zone), offset.get());
    }

    @Override
    public Instant instant() {
        return Instant.now().plus(offset.get());
    }
}
