package com.agrihungry.global.exception;

import lombok.Getter;

/** 요청 제한 초과. 429 {@code TOO_MANY_REQUESTS}와 {@code Retry-After}(초)로 응답한다. */
@Getter
public class RateLimitExceededException extends BusinessException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super(ErrorCode.TOO_MANY_REQUESTS);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }
}
