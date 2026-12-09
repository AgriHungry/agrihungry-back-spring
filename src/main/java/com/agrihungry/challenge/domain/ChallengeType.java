package com.agrihungry.challenge.domain;

import java.util.Optional;

/** 챌린지 유형. 1단계는 {@link #CHECKIN}(영농 인증)만 등록할 수 있다. {@link #PRICE_GUESS}(시세 맞히기)는 2단계 예약 값이다. */
public enum ChallengeType {
    CHECKIN,
    PRICE_GUESS;

    /** 정확히 대문자 이름만 받는다. */
    public static Optional<ChallengeType> parse(String value) {
        for (ChallengeType type : values()) {
            if (type.name().equals(value)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
