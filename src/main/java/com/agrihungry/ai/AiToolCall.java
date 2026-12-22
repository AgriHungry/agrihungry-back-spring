package com.agrihungry.ai;

/** 모델이 요청한 도구 호출. 인자는 모델이 만든 JSON 문자열이며 믿지 않는다. */
public record AiToolCall(String id, String name, String argumentsJson) {

    @Override
    public String toString() {
        return "AiToolCall[name=" + name + "]";
    }
}
