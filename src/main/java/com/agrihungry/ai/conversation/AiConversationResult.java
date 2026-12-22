package com.agrihungry.ai.conversation;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiUsage;
import java.util.List;

/**
 * 질문 하나의 최종 결과.
 *
 * @param text 답 글. 모델이 거절했으면 {@code null}일 수 있다
 * @param toolExecutions 실행 순서대로의 도구 호출과 결과. 답의 근거를 화면에 보일 때 쓴다
 * @param usage 모든 모델 호출의 토큰 합
 * @param promptVersion 붙인 프롬프트({@code <name>.v<version>}), 없으면 {@code null}
 */
public record AiConversationResult(
        String text,
        AiFinishReason finishReason,
        List<AiToolExecution> toolExecutions,
        AiUsage usage,
        String model,
        String promptVersion) {

    @Override
    public String toString() {
        return "AiConversationResult[model=" + model + ", finishReason=" + finishReason + "]";
    }
}
