package com.agrihungry.challenge.domain;

/** 내 참여 상태. 저장하지 않고 계산한다. */
public enum MyStatus {
    JOINED,
    COMPLETED,
    FAILED,
    QUIT;

    /**
     * 판정 순서: 그만둠 → {@link #QUIT}, 인증 수가 목표 이상 → {@link #COMPLETED}, 종료됐고 목표 미달 → {@link #FAILED}, 그 밖은 {@link #JOINED}.
     *
     * @param quit 그만둔 참여인지
     * @param checkinCount 실제 인증 수(목표를 넘을 수 있다)
     * @param status 챌린지 상태. 삭제된 챌린지는 호출자가 {@link ChallengeStatus#ENDED}로 넘긴다
     */
    public static MyStatus judge(boolean quit, int checkinCount, int goalCount, ChallengeStatus status) {
        if (quit) {
            return QUIT;
        }
        if (checkinCount >= goalCount) {
            return COMPLETED;
        }
        if (status == ChallengeStatus.ENDED) {
            return FAILED;
        }
        return JOINED;
    }
}
