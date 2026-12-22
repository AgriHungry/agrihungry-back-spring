package com.agrihungry.subscription.service;

import com.agrihungry.global.config.ClockConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** 구독의 저장 시각(Asia/Seoul 벽시계, 마이크로초)과 응답 표기. */
final class SubscriptionTimes {

    private SubscriptionTimes() {}

    static LocalDateTime now(Clock clock) {
        return at(clock.instant());
    }

    static LocalDateTime at(Instant instant) {
        return LocalDateTime.ofInstant(instant, ClockConfig.KST).truncatedTo(ChronoUnit.MICROS);
    }

    /** 오프셋을 붙인 ISO-8601. {@code null}은 {@code null}. */
    static String format(LocalDateTime time) {
        return time == null
                ? null
                : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                        time.atZone(ClockConfig.KST).toOffsetDateTime());
    }
}
