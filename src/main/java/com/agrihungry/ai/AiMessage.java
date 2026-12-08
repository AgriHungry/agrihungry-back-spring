package com.agrihungry.ai;

import java.util.List;
import java.util.Objects;

/**
 * 대화 메시지. {@link Instruction}은 서버가 만든 지시(system·developer)에만 쓴다. 클라이언트가 보낸 대화 기록은 {@link User}·{@link Assistant}로만 옮긴다.
 * {@code toString}은 본문을 드러내지 않는다.
 */
public sealed interface AiMessage {

    record Instruction(String text) implements AiMessage {
        public Instruction {
            Objects.requireNonNull(text, "text");
        }

        @Override
        public String toString() {
            return "Instruction[]";
        }
    }

    /** @param image 사진(선택). 저장하지 않고 이 호출에만 싣는다. */
    record User(String text, AiImage image) implements AiMessage {
        public User {
            Objects.requireNonNull(text, "text");
        }

        public User(String text) {
            this(text, null);
        }

        @Override
        public String toString() {
            return "User[image=" + (image != null) + "]";
        }
    }

    /** @param text 도구만 부른 응답이면 {@code null}. 도구 호출도 없는데 {@code null}이면 만들 수 없다 */
    record Assistant(String text, List<AiToolCall> toolCalls) implements AiMessage {
        public Assistant {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            if (text == null && toolCalls.isEmpty()) {
                throw new IllegalArgumentException("assistant message needs text or tool calls");
            }
        }

        public Assistant(String text) {
            this(text, List.of());
        }

        @Override
        public String toString() {
            return "Assistant[toolCalls=" + toolCalls.size() + "]";
        }
    }

    record ToolResult(String toolCallId, String content) implements AiMessage {
        public ToolResult {
            Objects.requireNonNull(toolCallId, "toolCallId");
            Objects.requireNonNull(content, "content");
        }

        @Override
        public String toString() {
            return "ToolResult[]";
        }
    }
}
