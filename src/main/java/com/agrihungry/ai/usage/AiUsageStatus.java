package com.agrihungry.ai.usage;

import com.agrihungry.global.exception.ErrorCode;

/** 사용량 기록의 결과 상태. 값을 더하면 {@code ck_ai_usage_log_status}를 바꾸는 마이그레이션이 필요하다. */
public enum AiUsageStatus {
    SUCCESS,
    QUOTA_EXCEEDED,
    TIMEOUT,
    UNAVAILABLE,
    /** 도구 반복 상한 초과. */
    TOOL_LIMIT,
    /** 그 밖의 실패. */
    ERROR;

    public static AiUsageStatus of(ErrorCode code) {
        return switch (code) {
            case AI_QUOTA_EXCEEDED -> QUOTA_EXCEEDED;
            case AI_TIMEOUT -> TIMEOUT;
            case AI_UNAVAILABLE -> UNAVAILABLE;
            default -> ERROR;
        };
    }
}
