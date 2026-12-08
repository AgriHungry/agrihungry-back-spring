package com.agrihungry.ai;

import java.util.List;

/**
 * 모델 호출 한 번의 결과.
 *
 * @param text 답 글. 도구만 부르거나 거절한 응답이면 {@code null}
 * @param model 제공처가 알려 준 실제 모델 이름(없으면 설정한 이름)
 */
public record AiResponse(
        String text, List<AiToolCall> toolCalls, AiFinishReason finishReason, AiUsage usage, String model) {

    public AiResponse {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    @Override
    public String toString() {
        return "AiResponse[model=" + model + ", finishReason=" + finishReason + ", toolCalls=" + toolCalls.size() + "]";
    }
}
