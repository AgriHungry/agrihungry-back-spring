package com.agrihungry.ai.usage;

import com.agrihungry.global.exception.ErrorCode;

/** 사용량 기록의 결과 상태. 한도 초과로 거절한 요청은 기록하지 않는다. 값을 더하면 {@code ck_ai_usage_log_status}를 바꾸는 마이그레이션이 필요하다. */
public enum AiUsageStatus {
    SUCCESS,
    TIMEOUT,
    UNAVAILABLE,
    /** 도구 반복 상한 초과. */
    TOOL_LIMIT,
    /** 답은 받았지만 기능이 요구한 형식이 아니어서 버렸다. */
    INVALID_RESPONSE,
    /** 그 밖의 실패. */
    ERROR;

    public static AiUsageStatus of(ErrorCode code) {
        return switch (code) {
            case AI_TIMEOUT -> TIMEOUT;
            case AI_UNAVAILABLE -> UNAVAILABLE;
            default -> ERROR;
        };
    }
}
