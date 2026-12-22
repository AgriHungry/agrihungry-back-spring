package com.agrihungry.ai;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;

/**
 * 제공처·통신 탓의 일시 장애: 응답 시간 초과(제공처 504 포함), 연결 실패, 제공처 5xx·429. {@link AiClient} 구현체가 이 경우에만 던지며
 * {@link com.agrihungry.ai.conversation.AiConversationRunner}는 이 타입일 때만 하루 횟수를 돌려준다.
 *
 * <p>회원에게 보이는 응답은 같은 코드의 {@link BusinessException}과 같다. 원인 예외는 싣지 않는다.
 */
public final class AiTransientException extends BusinessException {

    private AiTransientException(ErrorCode errorCode) {
        super(errorCode);
    }

    /** {@code AI_TIMEOUT} */
    public static AiTransientException timeout() {
        return new AiTransientException(ErrorCode.AI_TIMEOUT);
    }

    /** {@code AI_UNAVAILABLE} */
    public static AiTransientException unavailable() {
        return new AiTransientException(ErrorCode.AI_UNAVAILABLE);
    }
}
