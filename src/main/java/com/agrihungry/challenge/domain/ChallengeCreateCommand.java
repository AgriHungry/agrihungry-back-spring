package com.agrihungry.challenge.domain;

import java.time.LocalDate;

/** CH-1 요청에서 검증·정규화를 마친 값. 유형은 {@link ChallengeType#CHECKIN}으로 고정이다. */
public record ChallengeCreateCommand(
        String title, String description, LocalDate startDate, LocalDate endDate, int goalCount) {}
