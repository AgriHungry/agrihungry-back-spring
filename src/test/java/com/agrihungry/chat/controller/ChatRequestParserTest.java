package com.agrihungry.chat.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.chat.dto.ChatRequest;
import com.agrihungry.chat.dto.ChatRequest.Message;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ChatRequestParserTest {

    @Test
    @DisplayName("user·assistant 글만 옮긴다. 20개·메시지 500자(이전 답 2000자)·합계 8000자까지 받는다")
    void acceptsBoundaries() {
        assertThat(ChatRequestParser.parse(new ChatRequest(List.of(user("a"), assistant("b"), user("c")))))
                .hasExactlyElementsOfTypes(AiMessage.User.class, AiMessage.Assistant.class, AiMessage.User.class);

        List<Message> twenty = new ArrayList<>(Collections.nCopies(19, assistant("답")));
        twenty.add(user("끝"));
        assertThat(ChatRequestParser.parse(new ChatRequest(twenty))).hasSize(20);

        // 이모지는 코드 포인트 하나로 센다.
        assertThat(ChatRequestParser.parse(new ChatRequest(List.of(user("🧅".repeat(500))))))
                .hasSize(1);
        assertThat(ChatRequestParser.parse(new ChatRequest(total(1500)))).hasSize(5);
    }

    @Test
    @DisplayName("비었거나 20개를 넘거나 길이를 넘으면 거절한다")
    void rejectsSizes() {
        rejects("messages", null);
        rejects("messages", List.of());
        rejects("messages", Collections.nCopies(21, user("q")));
        rejects("messages[0].content", List.of(user("가".repeat(501))));
        rejects("messages[0].content", List.of(assistant("가".repeat(2001)), user("q")));
        rejects("messages", total(1501));
    }

    @Test
    @DisplayName("system·developer·tool 역할, 빈 글, null 항목, 마지막이 user가 아닌 대화를 거절한다")
    void rejectsRolesAndContent() {
        for (String role : new String[] {"system", "developer", "tool", "User", "", null}) {
            rejects("messages[0].role", List.of(new Message(role, "x"), user("q")));
        }
        rejects("messages[0].content", List.of(user("  ")));
        rejects("messages[0].content", List.of(new Message("user", null)));
        rejects("messages[0]", Arrays.asList(null, user("q")));
        rejects("messages", List.of(user("q"), assistant("a")));
    }

    /** 합계 6000 + {@code lastAssistant} + 500자. */
    private static List<Message> total(int lastAssistant) {
        return List.of(
                assistant("가".repeat(2000)),
                assistant("가".repeat(2000)),
                assistant("가".repeat(2000)),
                assistant("가".repeat(lastAssistant)),
                user("가".repeat(500)));
    }

    private static void rejects(String field, List<Message> messages) {
        assertThatThrownBy(() -> ChatRequestParser.parse(new ChatRequest(messages)))
                .isInstanceOfSatisfying(
                        InvalidRequestException.class,
                        e -> assertThat(e.getErrors())
                                .extracting(FieldErrorDetail::field)
                                .contains(field));
    }

    private static Message user(String content) {
        return new Message("user", content);
    }

    private static Message assistant(String content) {
        return new Message("assistant", content);
    }
}
