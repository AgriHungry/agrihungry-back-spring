package com.agrihungry.challenge.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.global.config.ClockConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 챌린지 상태·내 참여 상태의 계산(35 API 명세 6-2). 저장하지 않고 KST 오늘 날짜와 인증 수로 계산한다. */
class ChallengeDomainTest {

    private static final LocalDate START = LocalDate.of(2026, 12, 10);
    private static final LocalDate END = LocalDate.of(2027, 1, 6);

    @ParameterizedTest
    @CsvSource({
        "2026-12-09,UPCOMING",
        "2026-12-10,ONGOING",
        "2026-12-25,ONGOING",
        "2027-01-06,ONGOING",
        "2027-01-07,ENDED"
    })
    @DisplayName("상태: 시작일·종료일 당일은 ONGOING(양끝 포함), 그 앞은 UPCOMING, 그 뒤는 ENDED")
    void statusBoundaries(LocalDate today, ChallengeStatus expected) {
        assertThat(ChallengeStatus.of(START, END, today)).isEqualTo(expected);
    }

    @Test
    @DisplayName("하루짜리 챌린지(시작일 = 종료일)는 그날만 ONGOING이다")
    void singleDay() {
        LocalDate day = LocalDate.of(2026, 12, 10);
        assertThat(ChallengeStatus.of(day, day, day.minusDays(1))).isEqualTo(ChallengeStatus.UPCOMING);
        assertThat(ChallengeStatus.of(day, day, day)).isEqualTo(ChallengeStatus.ONGOING);
        assertThat(ChallengeStatus.of(day, day, day.plusDays(1))).isEqualTo(ChallengeStatus.ENDED);
    }

    @Test
    @DisplayName("KST 자정 전후: 같은 UTC 날짜라도 KST 오늘이 바뀌는 순간 상태가 바뀐다")
    void kstMidnight() {
        // 2026-12-09T14:59:59Z = KST 23:59:59 (12월 9일), 15:00:00Z = KST 12월 10일 00:00:00
        Clock beforeMidnight = Clock.fixed(Instant.parse("2026-12-09T14:59:59Z"), ClockConfig.KST);
        Clock atMidnight = Clock.fixed(Instant.parse("2026-12-09T15:00:00Z"), ClockConfig.KST);

        assertThat(ChallengeStatus.of(START, END, LocalDate.now(beforeMidnight)))
                .isEqualTo(ChallengeStatus.UPCOMING);
        assertThat(ChallengeStatus.of(START, END, LocalDate.now(atMidnight))).isEqualTo(ChallengeStatus.ONGOING);

        // 종료일의 다음 날 KST 00:00:00에 ENDED가 된다.
        Clock endDayLast = Clock.fixed(Instant.parse("2027-01-06T14:59:59Z"), ClockConfig.KST);
        Clock nextDay = Clock.fixed(Instant.parse("2027-01-06T15:00:00Z"), ClockConfig.KST);
        assertThat(ChallengeStatus.of(START, END, LocalDate.now(endDayLast))).isEqualTo(ChallengeStatus.ONGOING);
        assertThat(ChallengeStatus.of(START, END, LocalDate.now(nextDay))).isEqualTo(ChallengeStatus.ENDED);
    }

    @Test
    @DisplayName("my.status 판정 순서: 그만둠 → 목표 달성 → 종료 후 미달 → 진행 중")
    void myStatusOrder() {
        // 그만둔 것이 가장 먼저다: 목표를 채웠어도, 종료됐어도 QUIT.
        assertThat(MyStatus.judge(true, 8, 8, ChallengeStatus.ENDED)).isEqualTo(MyStatus.QUIT);
        assertThat(MyStatus.judge(true, 0, 8, ChallengeStatus.ONGOING)).isEqualTo(MyStatus.QUIT);
        // 달성은 종료 여부보다 먼저다.
        assertThat(MyStatus.judge(false, 8, 8, ChallengeStatus.ONGOING)).isEqualTo(MyStatus.COMPLETED);
        assertThat(MyStatus.judge(false, 8, 8, ChallengeStatus.ENDED)).isEqualTo(MyStatus.COMPLETED);
        // 목표를 넘겨도(인증 수가 목표보다 큼) 달성이다.
        assertThat(MyStatus.judge(false, 9, 8, ChallengeStatus.ENDED)).isEqualTo(MyStatus.COMPLETED);
        // 종료됐고 목표 미달이면 FAILED.
        assertThat(MyStatus.judge(false, 7, 8, ChallengeStatus.ENDED)).isEqualTo(MyStatus.FAILED);
        // 그 밖(시작 전·진행 중, 목표 미달)은 JOINED.
        assertThat(MyStatus.judge(false, 0, 8, ChallengeStatus.UPCOMING)).isEqualTo(MyStatus.JOINED);
        assertThat(MyStatus.judge(false, 7, 8, ChallengeStatus.ONGOING)).isEqualTo(MyStatus.JOINED);
    }

    @Test
    @DisplayName("유형·상태 문자열은 정확히 대문자 이름만 받는다")
    void parse() {
        assertThat(ChallengeType.parse("CHECKIN")).contains(ChallengeType.CHECKIN);
        assertThat(ChallengeType.parse("checkin")).isEmpty();
        assertThat(ChallengeStatus.parse("ONGOING")).contains(ChallengeStatus.ONGOING);
        assertThat(ChallengeStatus.parse("ongoing")).isEmpty();
        assertThat(ChallengeStatus.parse("QUIT")).isEmpty();
    }
}
