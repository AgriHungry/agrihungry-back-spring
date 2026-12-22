package com.agrihungry.coaching.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.ai.AiImage;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiResponseFormat;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.openai.OpenAiCompatibleAiClient;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.coaching.image.CoachingImageProcessor;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.config.ImageProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 실제 GMS에 실제 사진을 보내 프롬프트 판을 비교한다(SCRUM-110). <b>기본으로 건너뛴다.</b> {@code AI_LIVE_SMOKE=true}와 {@code AI_API_KEY}가 있고, 사진 단계는
 * {@code AI_CROP_PHOTO_DIR}(하위 폴더 포함 JPEG·PNG, 사진당 1번 호출), 확인 단계는 {@code AI_CROP_CONFIRM_NAME}(1번 호출)을 줄 때만 돈다(재시도 끔, 과금 가능).
 *
 * <p>선택: {@code AI_CROP_PROMPT_VERSION}(기본 3), {@code AI_CROP_PHOTO_FILTER}(상대 경로에 이 글이 든 사진만), {@code AI_CROP_DETAIL}(기본 low).
 *
 * <p>서비스의 사진 처리·프롬프트·스키마·서버 검증을 그대로 쓴다. 결과(모델의 글 포함)는 {@code target/gms-crop-compare.txt}에 UTF-8로 덧붙인다. 키는 쓰지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "AI_API_KEY", matches = ".*[!-~].*")
class GmsLiveCropPhotoCompareTest {

    private static final String PROFILE = "crop-coaching";
    private static final Path REPORT = Path.of("target", "gms-crop-compare.txt");

    private final int version = Integer.parseInt(env("AI_CROP_PROMPT_VERSION", "3"));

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
                            env("AI_VISION_MODEL", "gpt-4o-mini"),
                            1000,
                            1,
                            List.of(),
                            new AiProperties.Prompt(PROFILE, version))),
            new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1)));

    @Test
    @EnabledIfEnvironmentVariable(named = "AI_CROP_PHOTO_DIR", matches = ".+")
    @DisplayName("폴더의 사진마다 사진 단계를 1번 부른다")
    void photos() throws IOException {
        // 설정의 기본값(768px, low)을 그대로 쓴다.
        CropCoachingProperties coaching =
                new CropCoachingProperties(10_000_000, 50_000_000, 768, AiImage.Detail.LOW, Duration.ofMinutes(10), 1);
        CoachingImageProcessor processor = new CoachingImageProcessor(
                new ImageUploadValidator(new ImageProperties(coaching.maxImageBytes(), null, null, null)), coaching);
        AiImage.Detail detail =
                AiImage.Detail.valueOf(env("AI_CROP_DETAIL", "low").toUpperCase());
        Path root = Path.of(System.getenv("AI_CROP_PHOTO_DIR"));
        String filter = env("AI_CROP_PHOTO_FILTER", "");
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().toLowerCase().matches(".*\\.(jpe?g|png)"))
                    .filter(path -> root.relativize(path).toString().contains(filter))
                    .sorted()
                    .toList();
        }
        assertThat(files).isNotEmpty();

        List<String> rejected = new ArrayList<>();
        for (Path file : files) {
            String name = root.relativize(file).toString();
            byte[] jpeg =
                    processor.prepare(new MockMultipartFile("image", name, "image/jpeg", Files.readAllBytes(file)));
            AiConversationResult result = call(
                    new AiMessage.User(CropCoachingService.PHOTO_QUESTION, new AiImage(jpeg, "image/jpeg", detail)),
                    CropAnswers.PHOTO_FORMAT);
            String head = "photo=" + name + " detail=" + detail;
            CropAnswers.photoRejection(result)
                    .ifPresentOrElse(
                            reason -> {
                                report(head, result, "rejection=" + reason);
                                rejected.add(name);
                            },
                            () -> {
                                CropAnswers.Answer answer = CropAnswers.photo(result);
                                String status = !answer.crop()
                                        ? "NOT_A_CROP"
                                        : answer.confident() ? "COACHED" : "NEEDS_CONFIRMATION";
                                report(head, result, "status=" + status + shape(answer));
                            });
        }
        assertThat(rejected).as("server validation").isEmpty();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AI_CROP_CONFIRM_NAME", matches = ".+")
    @DisplayName("확인 단계를 1번 부른다")
    void confirmed() {
        String crop =
                CropAnswers.cropName(System.getenv("AI_CROP_CONFIRM_NAME")).orElseThrow();

        AiConversationResult result =
                call(new AiMessage.User(CropCoachingService.CONFIRMED_QUESTION + crop), CropAnswers.CONFIRMED_FORMAT);

        assertThat(CropAnswers.confirmedRejection(result)).isEmpty();
        CropAnswers.Answer answer = CropAnswers.confirmed(result);
        report(
                "confirmed crop=" + crop,
                result,
                "status=" + (answer.crop() ? "COACHED" : "NOT_A_CROP") + shape(answer));
    }

    private AiConversationResult call(AiMessage.User question, AiResponseFormat format) {
        String prompt =
                new AiPromptLoader(properties).forProfile(PROFILE).orElseThrow().text();
        AiResponse response = new OpenAiCompatibleAiClient(properties)
                .chat(new AiRequest(PROFILE, List.of(new AiMessage.Instruction(prompt), question), List.of(), format));
        return new AiConversationResult(
                response.text(), response.finishReason(), List.of(), response.usage(), response.model(), null);
    }

    private static String shape(CropAnswers.Answer answer) {
        StringBuilder text = new StringBuilder(" candidates=" + answer.candidates());
        answer.checklist()
                .forEach(item ->
                        text.append("\n  ").append(item.category()).append(' ').append(item.text()));
        return text.toString();
    }

    private void report(String head, AiConversationResult result, String body) {
        // raw는 서버가 다듬거나 버리기 전의 답이다.
        String line = "GMS-CROP prompt=v" + version + " " + head + " model=" + result.model() + " finish="
                + result.finishReason() + " inputTokens=" + result.usage().inputTokens() + " outputTokens="
                + result.usage().outputTokens() + " " + body + "\n  raw=" + result.text() + "\n";
        System.out.print(line);
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(
                    REPORT, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
