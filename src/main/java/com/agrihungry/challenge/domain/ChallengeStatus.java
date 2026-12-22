package com.agrihungry.challenge.domain;

import java.time.LocalDate;
import java.util.Optional;

/** 챌린지 상태. 저장하지 않고 KST 오늘 날짜로 계산한다. 시작일·종료일 당일은 {@link #ONGOING}이다(양끝 포함). */
public enum ChallengeStatus {
    UPCOMING,
    ONGOING,
    ENDED;

    public static ChallengeStatus of(LocalDate startDate, LocalDate endDate, LocalDate today) {
        if (today.isBefore(startDate)) {
            return UPCOMING;
        }
        if (today.isAfter(endDate)) {
            return ENDED;
        }
        return ONGOING;
    }

    /** 정확히 대문자 이름만 받는다. */
    public static Optional<ChallengeStatus> parse(String value) {
        for (ChallengeStatus status : values()) {
            if (status.name().equals(value)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
