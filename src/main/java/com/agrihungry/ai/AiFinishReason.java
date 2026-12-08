package com.agrihungry.ai;

/** 모델이 응답을 끝낸 이유. */
public enum AiFinishReason {
    STOP,
    TOOL_CALLS,
    /** 최대 출력 길이에 걸려 잘렸다. */
    LENGTH,
    /** 제공처의 내용 필터 또는 모델의 거절. */
    CONTENT_FILTER,
    OTHER
}
