package com.agrihungry.ai;

import java.util.List;
import java.util.Objects;

/**
 * 모델 호출 한 번의 입력. 모델 이름·최대 출력 길이는 용도 설정({@code app.ai.profiles.<profile>})에서 온다.
 *
 * @param tools 이 호출에서 쓸 수 있는 도구. 용도 설정의 {@code tools}에 있는 이름만 허용한다
 * @param responseFormat 선택. {@code null}이면 글 답변
 */
public record AiRequest(
        String profile, List<AiMessage> messages, List<AiToolDefinition> tools, AiResponseFormat responseFormat) {

    public AiRequest {
        Objects.requireNonNull(profile, "profile");
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages is empty");
        }
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public AiRequest(String profile, List<AiMessage> messages) {
        this(profile, messages, List.of(), null);
    }

    @Override
    public String toString() {
        return "AiRequest[profile=" + profile + ", messages=" + messages.size() + ", tools=" + tools.size() + "]";
    }
}
