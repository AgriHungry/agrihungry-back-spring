package com.agrihungry.ai.quota;

import java.util.Optional;

/**
 * 회원별·용도별 하루 한도를 정하는 지점. AI 모듈은 등급이나 구독을 모른다. 무료 한도는 설정값({@code app.ai.profiles.<용도>.daily-limit})이며, 구현이 그보다 큰 값을
 * 돌려주면 무료 한도를 넘는 사용(유료분)이 생긴다.
 *
 * <p>구현은 조회 오류를 삼키지 않는다(무료나 유료로 바꿔 치지 않는다).
 */
@FunctionalInterface
public interface AiDailyLimits {

    int dailyLimit(String profile, long memberId);

    /** 무료 한도를 넘는 호출을 시작하기 직전에 부른다. 빈 값이면 지금은 유료분을 쓸 수 없는 회원이며 그 호출은 실행하지 않는다. */
    default Optional<PaidUsage> beginPaidUsage(long memberId) {
        return Optional.empty();
    }

    /** 시작한 유료분 사용. 횟수를 돌려받지 않고 끝나면 {@link #confirm()}을 부른다. 돌려받으면 아무것도 부르지 않는다. */
    @FunctionalInterface
    interface PaidUsage {
        void confirm();
    }
}
