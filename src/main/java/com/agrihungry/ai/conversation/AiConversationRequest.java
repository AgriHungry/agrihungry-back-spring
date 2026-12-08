package com.agrihungry.ai.conversation;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiResponseFormat;
import java.util.List;
import java.util.Objects;

/**
 * 회원의 질문 하나.
 *
 * @param memberId 인증에서 얻은 회원 ID. 요청 본문의 값을 쓰지 않는다
 * @param messages 대화(마지막 {@link AiMessage.User}의 글이 사용량 기록의 질문이 된다). 용도의 프롬프트는 실행기가 앞에 붙이므로 넣지 않는다
 * @param responseFormat 선택
 */
public record AiConversationRequest(
        String profile, long memberId, List<AiMessage> messages, AiResponseFormat responseFormat) {

    public AiConversationRequest {
        Objects.requireNonNull(profile, "profile");
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages is empty");
        }
        messages = List.copyOf(messages);
    }

    public AiConversationRequest(String profile, long memberId, List<AiMessage> messages) {
        this(profile, memberId, messages, null);
    }

    @Override
    public String toString() {
        return "AiConversationRequest[profile=" + profile + ", memberId=" + memberId + "]";
    }
}
