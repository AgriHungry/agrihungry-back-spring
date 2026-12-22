package com.agrihungry.chat.dto;

import java.util.List;

/** AI-1 요청. 검증은 {@code ChatRequestParser}가 한다. {@code toString}은 대화 본문을 드러내지 않는다. */
public record ChatRequest(List<Message> messages) {

    @Override
    public String toString() {
        return "ChatRequest[messages=" + (messages == null ? 0 : messages.size()) + "]";
    }

    public record Message(String role, String content) {

        @Override
        public String toString() {
            return "Message[]";
        }
    }
}
