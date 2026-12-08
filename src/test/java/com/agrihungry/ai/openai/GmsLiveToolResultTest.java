package com.agrihungry.ai.openai;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiToolCall;
import com.agrihungry.ai.AiToolDefinition;
import com.agrihungry.ai.config.AiProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 실제 SSAFY GMS에서 <b>도구 결과를 돌려보내는 두 번째 호출</b>({@code role: tool})이 되는지 확인한다(SCRUM-107). 기본은 건너뛴다. 모두 2번 호출(재시도 끔, 과금 가능)이며 가격은
 * 지어낸 값이다. 모델 이름·토큰 수·성공 여부만 출력하고 키와 응답 원문은 출력하지 않는다. 실행 방법은 {@code docs/ai/README.md}.
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "AI_API_KEY", matches = ".*[!-~].*")
class GmsLiveToolResultTest {

    private static final String PROFILE = "smoke";
    private static final String TOOL = "get_test_price";

    private final OpenAiCompatibleAiClient client = new OpenAiCompatibleAiClient(new AiProperties(
            true,
            new AiProperties.Provider(
                    System.getenv("AI_BASE_URL"),
                    System.getenv("AI_API_KEY"),
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(30),
                    0),
            3,
            Duration.ofSeconds(45),
            Map.of(
                    PROFILE,
                    new AiProperties.Profile(
                            true,
                            System.getenv().getOrDefault("AI_CHAT_MODEL", "gpt-4o-mini"),
                            100,
                            1,
                            List.of(TOOL),
                            null)),
            new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1))));

    @Test
    @DisplayName("도구 호출 뒤 결과를 돌려보내면 모델이 그 값으로 답한다")
    void toolResultRoundTrip() {
        List<AiToolDefinition> tools = List.of(new AiToolDefinition(TOOL, "테스트용 가격을 조회한다.", """
                {"type":"object","properties":{"item":{"type":"string"}},"required":["item"]}
                """));
        List<AiMessage> messages = new ArrayList<>(
                List.of(new AiMessage.Instruction("가격은 도구로 조회해 짧게 답한다."), new AiMessage.User("시험용 품목 alpha의 가격 알려줘.")));

        AiResponse first = client.chat(new AiRequest(PROFILE, messages, tools, null));
        report("first", first, "toolCalls=" + first.toolCalls().size());
        assertThat(first.finishReason() == AiFinishReason.TOOL_CALLS
                        && !first.toolCalls().isEmpty())
                .as("tool call")
                .isTrue();

        messages.add(new AiMessage.Assistant(first.text(), first.toolCalls()));
        for (AiToolCall call : first.toolCalls()) {
            messages.add(
                    new AiMessage.ToolResult(call.id(), "{\"item\":\"alpha\",\"price\":7391,\"currency\":\"KRW\"}"));
        }
        AiResponse second = client.chat(new AiRequest(PROFILE, messages, tools, null));

        boolean used = second.text() != null && second.text().replace(",", "").contains("7391");
        report("second", second, "usedToolResult=" + used);
        assertThat(second.finishReason()).isEqualTo(AiFinishReason.STOP);
        assertThat(used).as("answer uses the tool result").isTrue();
    }

    private static void report(String name, AiResponse response, String detail) {
        System.out.println("GMS-SMOKE tool-result " + name + " ok model=" + response.model() + " finish="
                + response.finishReason() + " inputTokens=" + response.usage().inputTokens() + " outputTokens="
                + response.usage().outputTokens() + " " + detail);
    }
}
