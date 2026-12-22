package com.agrihungry.ai.conversation;

/** @param failed 허용되지 않은 도구·잘못된 인자·실행 오류라 {@code resultJson}이 오류 결과다 */
public record AiToolExecution(String name, String argumentsJson, String resultJson, boolean failed) {

    @Override
    public String toString() {
        return "AiToolExecution[name=" + name + ", failed=" + failed + "]";
    }
}
