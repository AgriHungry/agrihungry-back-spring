package com.agrihungry.coaching.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.ai.AiImage;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.openai.OpenAiCompatibleAiClient;
import com.agrihungry.ai.prompt.AiPromptLoader;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 실제 GMS의 사진 + JSON 스키마 확인. <b>기본으로 건너뛴다.</b> {@code AI_LIVE_SMOKE=true}와 {@code AI_API_KEY}가 있을 때만 돌며 {@code detail} {@code low}·{@code high} 각 1회,
 * 모두 2번만 부른다(재시도 끔, 과금 가능). 서비스의 프롬프트·스키마·서버 검증을 그대로 쓰고 그림은 코드로 그린다. 모델 이름·토큰 수·검증 결과만 출력하며 키와 응답 원문은
 * 출력하지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "AI_API_KEY", matches = ".*[!-~].*")
class GmsLiveCropCoachingTest {

    private static final String PROFILE = "crop-coaching";
    private static final int SIZE = 512;

    private final AiProperties properties = new AiProperties(
            true,
            new AiProperties.Provider(
                    System.getenv("AI_BASE_URL"),
                    System.getenv("AI_API_KEY"),
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(40),
                    0),
            3,
            Duration.ofSeconds(45),
            Map.of(
                    PROFILE,
                    new AiProperties.Profile(
                            true,
                            System.getenv().getOrDefault("AI_VISION_MODEL", "gpt-4o-mini"),
                            1000,
                            1,
                            List.of(),
                            new AiProperties.Prompt("crop-coaching", 2))),
            new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1)));

    @Test
    @DisplayName("같은 그림을 detail low·high로 1회씩 보내 JSON 스키마 답과 입력 토큰 수를 확인한다")
    void photoWithJsonSchema() throws IOException {
        OpenAiCompatibleAiClient client = new OpenAiCompatibleAiClient(properties);
        String prompt =
                new AiPromptLoader(properties).forProfile(PROFILE).orElseThrow().text();
        byte[] image = drawing();

        Outcome low = call(client, prompt, image, AiImage.Detail.LOW);
        Outcome high = call(client, prompt, image, AiImage.Detail.HIGH);

        assertThat(low.rejection()).as("low: server validation").isEmpty();
        assertThat(high.rejection()).as("high: server validation").isEmpty();
    }

    private record Outcome(String rejection) {}

    private static Outcome call(OpenAiCompatibleAiClient client, String prompt, byte[] image, AiImage.Detail detail) {
        AiResponse response = client.chat(new AiRequest(
                PROFILE,
                List.of(
                        new AiMessage.Instruction(prompt),
                        new AiMessage.User(
                                CropCoachingService.PHOTO_QUESTION, new AiImage(image, "image/jpeg", detail))),
                List.of(),
                CropAnswers.PHOTO_FORMAT));
        AiConversationResult result = new AiConversationResult(
                response.text(), response.finishReason(), List.of(), response.usage(), response.model(), null);
        String rejection = CropAnswers.photoRejection(result).orElse("");
        String shape = "";
        if (rejection.isEmpty()) {
            CropAnswers.Answer answer = CropAnswers.photo(result);
            shape = " isCrop=" + answer.crop() + " candidates="
                    + answer.candidates().size() + " confident=" + answer.confident() + " checklist="
                    + answer.checklist().size();
        }
        System.out.println("GMS-CROP detail=" + detail + " image=" + SIZE + "x" + SIZE + " model=" + response.model()
                + " finish=" + response.finishReason() + " inputTokens="
                + response.usage().inputTokens() + " outputTokens="
                + response.usage().outputTokens() + " rejection=" + (rejection.isEmpty() ? "none" : rejection) + shape);
        return new Outcome(rejection);
    }

    /** 흰 바탕의 갈색 둥근 몸통과 초록 줄기(양파 모양의 단순 도형). */
    private static byte[] drawing() throws IOException {
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, SIZE, SIZE);
        graphics.setColor(new Color(0x4C, 0x8C, 0x3A));
        graphics.fillRect(244, 60, 24, 120);
        graphics.setColor(new Color(0xC8, 0x8A, 0x3C));
        graphics.fillOval(106, 150, 300, 290);
        graphics.setColor(new Color(0x9A, 0x64, 0x28));
        graphics.drawArc(170, 160, 170, 270, 90, 180);
        graphics.drawArc(172, 160, 170, 270, 270, 180);
        graphics.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", bytes);
        return bytes.toByteArray();
    }
}
