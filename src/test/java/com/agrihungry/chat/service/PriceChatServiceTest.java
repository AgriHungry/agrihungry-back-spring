package com.agrihungry.chat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.conversation.AiToolExecution;
import com.agrihungry.chat.dto.ChatResponse;
import com.agrihungry.chat.tool.PriceTool;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PriceChatServiceTest {

    private final AiConversationRunner runner = mock(AiConversationRunner.class);

    @Test
    @DisplayName("모델이 답을 비우면 고정 문구, 긴 답은 코드 포인트 2,000자에서 자른다")
    void answerText() {
        PriceChatService service = new PriceChatService(runner, List.of());

        for (String empty : new String[] {null, "  "}) {
            result(empty, List.of());
            assertThat(ask(service).answer()).isEqualTo(PriceChatService.NO_ANSWER);
        }

        result("🧅".repeat(2001), List.of());
        assertThat(ask(service).answer()).isEqualTo("🧅".repeat(2000));
    }

    @Test
    @DisplayName("실패한 도구 실행에서는 근거를 만들지 않는다")
    void failedExecutionIgnored() {
        PriceTool tool = mock(PriceTool.class);
        when(tool.name()).thenReturn("get_latest_price");
        result("답", List.of(new AiToolExecution("get_latest_price", "{}", "{\"error\":\"TOOL_FAILED\"}", true)));

        ChatResponse response = ask(new PriceChatService(runner, List.of(tool)));

        assertThat(response.evidence()).isEmpty();
        assertThat(response.links()).isEmpty();
        verify(tool, never()).evidence(any());
    }

    private void result(String text, List<AiToolExecution> executions) {
        when(runner.run(any()))
                .thenReturn(new AiConversationResult(
                        text, AiFinishReason.STOP, executions, AiUsage.NONE, "m", "price-chat.v1"));
    }

    private static ChatResponse ask(PriceChatService service) {
        return service.answer(1L, List.of(new AiMessage.User("q")));
    }
}
