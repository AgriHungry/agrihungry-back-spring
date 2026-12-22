package com.agrihungry.ai.openai;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiImage;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiResponseFormat;
import com.agrihungry.ai.AiToolDefinition;
import com.agrihungry.ai.config.AiProperties;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 SSAFY GMS 확인(SCRUM-106). <b>기본은 건너뛴다.</b> {@code AI_LIVE_SMOKE=true}이고 {@code AI_API_KEY}가 있을 때만 돌며, 글(JSON 형식)·도구 호출·사진
 * 각 1회, 모두 3번만 부른다(재시도 끔). 모델 이름·토큰 수·지원 여부만 출력하고 키와 응답 원문은 출력하지 않는다(단언도 원문을 담지 않는다). 실행 방법은 {@code docs/ai/README.md}.
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "AI_API_KEY", matches = ".*[!-~].*")
class GmsLiveSmokeTest {

    private static final String PROFILE = "smoke";
    private static final JsonMapper JSON = JsonMapper.builder().build();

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
                            List.of("get_test_number"),
                            null)),
            new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1))));

    @Test
    @DisplayName("글 1회: developer·user 메시지와 JSON 스키마 응답 형식")
    void textWithJsonSchema() {
        AiResponse response = client.chat(new AiRequest(
                PROFILE,
                List.of(new AiMessage.Instruction("짧게 답한다."), new AiMessage.User("2 더하기 3은?")),
                List.of(),
                new AiResponseFormat("sum", """
                        {"type":"object","properties":{"sum":{"type":"integer"}},
                         "required":["sum"],"additionalProperties":false}
                        """)));

        boolean jsonFormat = false;
        if (response.text() != null) {
            try {
                JsonNode node = JSON.readTree(response.text());
                jsonFormat = node.size() == 1 && node.path("sum").isInt();
            } catch (RuntimeException e) {
                jsonFormat = false;
            }
        }
        report("text", response, "jsonSchema=" + jsonFormat);
        assertThat(jsonFormat).as("json schema response").isTrue();
    }

    @Test
    @DisplayName("도구 호출 1회: 모델이 테스트 도구를 부른다")
    void toolCall() {
        AiResponse response = client.chat(new AiRequest(
                PROFILE,
                List.of(new AiMessage.User("get_test_number 도구로 이름이 alpha인 번호를 조회해 줘.")),
                List.of(new AiToolDefinition("get_test_number", "테스트용 번호를 조회한다.", """
                        {"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}
                        """)),
                null));

        boolean called = response.finishReason() == AiFinishReason.TOOL_CALLS
                && response.toolCalls().size() == 1
                && response.toolCalls().getFirst().name().equals("get_test_number")
                && JSON.readTree(response.toolCalls().getFirst().argumentsJson())
                        .path("name")
                        .isString();
        report("tool", response, "toolCalls=" + called);
        assertThat(called).as("tool call").isTrue();
    }

    @Test
    @DisplayName("사진 1회: 테스트가 만든 빨간 원의 색을 읽는다")
    void image() throws IOException {
        AiResponse response = client.chat(new AiRequest(
                PROFILE,
                List.of(new AiMessage.User("그림 속 도형의 색을 영어 소문자 한 단어로만 답해.", new AiImage(redCircle(), "image/png")))));

        boolean seen = response.text() != null
                && response.text().toLowerCase(Locale.ROOT).contains("red");
        report("image", response, "imageUnderstood=" + seen);
        assertThat(seen).as("image understood").isTrue();
    }

    private static void report(String name, AiResponse response, String support) {
        System.out.println("GMS-SMOKE " + name + " ok model=" + response.model() + " finish=" + response.finishReason()
                + " inputTokens=" + response.usage().inputTokens() + " outputTokens="
                + response.usage().outputTokens() + " " + support);
    }

    private static byte[] redCircle() throws IOException {
        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 128, 128);
        graphics.setColor(Color.RED);
        graphics.fillOval(16, 16, 96, 96);
        graphics.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
