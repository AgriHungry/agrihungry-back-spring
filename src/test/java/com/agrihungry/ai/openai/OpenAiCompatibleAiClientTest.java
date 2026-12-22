package com.agrihungry.ai.openai;

import static com.agrihungry.ai.support.AiTestSettings.KEY;
import static com.agrihungry.ai.support.AiTestSettings.PROFILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiImage;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiResponseFormat;
import com.agrihungry.ai.AiToolCall;
import com.agrihungry.ai.AiToolDefinition;
import com.agrihungry.ai.AiTransientException;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.support.AiTestSettings;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.ai.support.FakeGmsServer.Reply;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

/** 가짜 GMS 서버를 상대로 요청 모양·응답 해석·오류 변환·재시도·로그를 확인한다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenAiCompatibleAiClientTest {

    private final FakeGmsServer gms = new FakeGmsServer();
    private final AiTestSettings settings = new AiTestSettings();

    @AfterEach
    void close() {
        gms.close();
    }

    private OpenAiCompatibleAiClient client() {
        return new OpenAiCompatibleAiClient(settings.build(gms.baseUrl()));
    }

    private static AiRequest question(String text) {
        return new AiRequest(PROFILE, List.of(new AiMessage.Instruction("지시"), new AiMessage.User(text)));
    }

    @Test
    @DisplayName("글 답변: 주소·헤더·모델·최대 길이를 보내고 답·종료 사유·토큰·실제 모델을 읽는다")
    void textAnswer() {
        gms.enqueue(FakeGmsServer.text("안녕하세요", 11, 7));

        AiResponse response = client().chat(question("안녕"));

        assertThat(response.text()).isEqualTo("안녕하세요");
        assertThat(response.toolCalls()).isEmpty();
        assertThat(response.finishReason()).isEqualTo(AiFinishReason.STOP);
        assertThat(response.usage()).isEqualTo(new AiUsage(11, 7));
        assertThat(response.model()).isEqualTo("gpt-4o-mini-2024-07-18");

        FakeGmsServer.Request sent = gms.requests().getFirst();
        assertThat(sent.path()).isEqualTo("/v1/chat/completions");
        assertThat(sent.authorization()).isEqualTo("Bearer " + KEY);
        assertThat(sent.contentType()).startsWith("application/json");
        JsonNode body = sent.json();
        assertThat(body.path("model").stringValue()).isEqualTo("gpt-4o-mini");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(321);
        assertThat(body.path("messages").path(0).path("role").stringValue()).isEqualTo("developer");
        assertThat(body.path("messages").path(1).path("role").stringValue()).isEqualTo("user");
        assertThat(body.path("messages").path(1).path("content").stringValue()).isEqualTo("안녕");
        assertThat(body.has("tools")).isFalse();
        assertThat(body.has("response_format")).isFalse();
    }

    @Test
    @DisplayName("도구 정의와 도구 호출·결과 메시지를 OpenAI 형식으로 보내고 호출 ID·이름·인자를 읽는다")
    void toolCalls() {
        settings.tools = List.of("lookup");
        gms.enqueue(FakeGmsServer.toolCall("call_9", "lookup", "{\"item\":\"onion\"}", 20, 5));
        AiToolDefinition tool = new AiToolDefinition("lookup", "조회", "{\"type\":\"object\",\"properties\":{}}");

        AiResponse response = client().chat(new AiRequest(
                PROFILE,
                List.of(
                        new AiMessage.User("양파"),
                        new AiMessage.Assistant(null, List.of(new AiToolCall("call_1", "lookup", "{\"item\":\"a\"}"))),
                        new AiMessage.ToolResult("call_1", "{\"price\":1}")),
                List.of(tool),
                null));

        assertThat(response.finishReason()).isEqualTo(AiFinishReason.TOOL_CALLS);
        assertThat(response.text()).isNull();
        assertThat(response.toolCalls()).containsExactly(new AiToolCall("call_9", "lookup", "{\"item\":\"onion\"}"));

        JsonNode body = gms.requests().getFirst().json();
        assertThat(body.path("tools").path(0).path("type").stringValue()).isEqualTo("function");
        assertThat(body.path("tools").path(0).path("function").path("name").stringValue())
                .isEqualTo("lookup");
        assertThat(body.path("tools")
                        .path(0)
                        .path("function")
                        .path("parameters")
                        .path("type")
                        .stringValue())
                .isEqualTo("object");
        JsonNode assistant = body.path("messages").path(1);
        assertThat(assistant.path("content").isNull()).isTrue();
        assertThat(assistant.path("tool_calls").path(0).path("id").stringValue())
                .isEqualTo("call_1");
        assertThat(assistant
                        .path("tool_calls")
                        .path(0)
                        .path("function")
                        .path("arguments")
                        .stringValue())
                .isEqualTo("{\"item\":\"a\"}");
        JsonNode result = body.path("messages").path(2);
        assertThat(result.path("role").stringValue()).isEqualTo("tool");
        assertThat(result.path("tool_call_id").stringValue()).isEqualTo("call_1");
        assertThat(result.path("content").stringValue()).isEqualTo("{\"price\":1}");
    }

    @Test
    @DisplayName("사진은 image_url의 data URL로 나간다")
    void imageAsDataUrl() {
        byte[] image = {1, 2, 3, 4, 5};

        client().chat(new AiRequest(PROFILE, List.of(new AiMessage.User("무슨 작물?", new AiImage(image, "image/png")))));

        JsonNode content =
                gms.requests().getFirst().json().path("messages").path(0).path("content");
        assertThat(content.path(0).path("type").stringValue()).isEqualTo("text");
        assertThat(content.path(1).path("type").stringValue()).isEqualTo("image_url");
        assertThat(content.path(1).path("image_url").path("url").stringValue())
                .isEqualTo("data:image/png;base64," + Base64.getEncoder().encodeToString(image));
        assertThatThrownBy(() -> new AiImage(image, "image/svg+xml")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("사진의 detail을 고르면 image_url.detail에 소문자로 넣고, 고르지 않으면 넣지 않는다")
    void imageDetail() {
        byte[] image = {1, 2, 3};
        for (AiImage.Detail detail :
                new AiImage.Detail[] {null, AiImage.Detail.LOW, AiImage.Detail.HIGH, AiImage.Detail.AUTO}) {
            gms.reset();

            client().chat(new AiRequest(
                    PROFILE, List.of(new AiMessage.User("작물", new AiImage(image, "image/jpeg", detail)))));

            JsonNode url = gms.requests()
                    .getFirst()
                    .json()
                    .path("messages")
                    .path(0)
                    .path("content")
                    .path(1)
                    .path("image_url");
            assertThat(url.path("url").stringValue()).startsWith("data:image/jpeg;base64,");
            if (detail == null) {
                assertThat(url.has("detail")).isFalse();
            } else {
                assertThat(url.path("detail").stringValue())
                        .isEqualTo(detail.name().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    @Test
    @DisplayName("JSON 응답 형식은 strict json_schema로 요청한다")
    void jsonSchemaFormat() {
        client().chat(new AiRequest(
                PROFILE,
                List.of(new AiMessage.User("색")),
                List.of(),
                new AiResponseFormat("color", "{\"type\":\"object\"}")));

        JsonNode format = gms.requests().getFirst().json().path("response_format");
        assertThat(format.path("type").stringValue()).isEqualTo("json_schema");
        assertThat(format.path("json_schema").path("name").stringValue()).isEqualTo("color");
        assertThat(format.path("json_schema").path("strict").booleanValue()).isTrue();
        assertThat(format.path("json_schema").path("schema").path("type").stringValue())
                .isEqualTo("object");
    }

    @Test
    @DisplayName("거절 응답은 CONTENT_FILTER와 빈 답이다")
    void refusal() {
        gms.enqueue("""
                {"choices":[{"message":{"role":"assistant","content":null,"refusal":"no"},"finish_reason":"stop"}]}
                """);

        AiResponse response = client().chat(question("q"));

        assertThat(response.finishReason()).isEqualTo(AiFinishReason.CONTENT_FILTER);
        assertThat(response.text()).isNull();
        assertThat(response.usage()).isEqualTo(AiUsage.NONE);
        assertThat(response.model()).isEqualTo("gpt-4o-mini");
    }

    @Test
    @DisplayName("5xx는 한 번만 다시 보내고 AI_UNAVAILABLE, 두 번째가 성공하면 그 답이다")
    void serverErrorRetriesOnce() {
        gms.always(Reply.of(500, "{}"));
        assertFails(ErrorCode.AI_UNAVAILABLE);
        assertThat(gms.requests()).hasSize(2);

        gms.reset();
        gms.enqueue(Reply.of(503, "{}"));
        gms.enqueue(FakeGmsServer.text("두 번째", 1, 1));
        assertThat(client().chat(question("q")).text()).isEqualTo("두 번째");
        assertThat(gms.requests()).hasSize(2);
    }

    @Test
    @DisplayName("제공처 504는 다시 보내지 않고 AI_TIMEOUT")
    void gatewayTimeoutIsNotRetried() {
        gms.always(Reply.of(504, "{}"));
        assertFails(ErrorCode.AI_TIMEOUT);
        assertThat(gms.requests()).hasSize(1);
    }

    @Test
    @DisplayName("502도 한 번 다시 보내고, 재시도의 504는 AI_TIMEOUT")
    void badGatewayRetriesThenGatewayTimeout() {
        gms.enqueue(Reply.of(502, "{}"));
        gms.enqueue(Reply.of(504, "{}"));
        assertFails(ErrorCode.AI_TIMEOUT);
        assertThat(gms.requests()).hasSize(2);
    }

    @Test
    @DisplayName("글도 도구 호출도 없는 Assistant 메시지는 만들 수 없다")
    void emptyAssistantMessageIsRejected() {
        assertThatThrownBy(() -> new AiMessage.Assistant(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AiMessage.Assistant(null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AiMessage.Assistant(null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("JSON 객체가 아닌 스키마는 응답 형식·도구 정의를 만들 때 거부한다")
    void invalidSchemaIsRejectedAtConstruction() {
        for (String schema : Arrays.asList(null, "", "not json", "[]", "\"text\"", "{} {}", "{\"type\":")) {
            assertThatThrownBy(() -> new AiResponseFormat("name", schema))
                    .as("format %s", schema)
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new AiToolDefinition("lookup", "d", schema))
                    .as("tool %s", schema)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("제공처 429·4xx·redirect·읽을 수 없는 응답은 다시 보내지 않고 AI_UNAVAILABLE")
    void noRetryOutside5xx() {
        for (Reply reply : List.of(
                Reply.of(429, "{}"),
                Reply.of(400, "{}"),
                Reply.of(401, "{}"),
                Reply.of(302, ""),
                Reply.of(200, "not-json"),
                Reply.of(200, "{\"choices\":[]}"))) {
            gms.reset();
            gms.always(reply);
            assertThatThrownBy(() -> client().chat(question("q")))
                    .as("status %s", reply.status())
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE);
                        assertThat(e instanceof AiTransientException).isEqualTo(reply.status() == 429);
                    });
            assertThat(gms.requests()).as("status %s", reply.status()).hasSize(1);
        }
    }

    @Test
    @DisplayName("연결 실패는 한 번 다시 시도하고 AI_UNAVAILABLE")
    void connectionFailure(CapturedOutput output) throws IOException {
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        OpenAiCompatibleAiClient client =
                new OpenAiCompatibleAiClient(settings.build("http://127.0.0.1:" + closed + "/v1"));

        assertCode(() -> client.chat(question("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(output.getAll()).contains("status=CONNECT attempt=1").contains("status=CONNECT attempt=2");
    }

    @Test
    @DisplayName("응답 시간 초과(헤더 전·본문 중)는 다시 보내지 않고 AI_TIMEOUT")
    void timeout() {
        settings.timeout = Duration.ofMillis(400);
        gms.always(new Reply(200, FakeGmsServer.text("늦음", 1, 1), Duration.ofSeconds(3), Duration.ZERO));
        assertFails(ErrorCode.AI_TIMEOUT);
        assertThat(gms.requests()).hasSize(1);

        gms.reset();
        gms.always(new Reply(200, FakeGmsServer.text("늦음", 1, 1), Duration.ZERO, Duration.ofSeconds(3)));
        assertFails(ErrorCode.AI_TIMEOUT);
        assertThat(gms.requests()).hasSize(1);
    }

    @Test
    @DisplayName("전체 스위치·용도 스위치가 꺼져 있거나 키가 없으면 요청 없이 AI_UNAVAILABLE")
    void switchedOffOrNoKey() {
        settings.enabled = false;
        assertFails(ErrorCode.AI_UNAVAILABLE);

        settings.enabled = true;
        settings.profileEnabled = false;
        assertFails(ErrorCode.AI_UNAVAILABLE);

        settings.profileEnabled = true;
        settings.apiKey = "  ";
        assertFails(ErrorCode.AI_UNAVAILABLE);

        assertThat(gms.requests()).isEmpty();
    }

    @Test
    @DisplayName("호출의 시간 제한은 재시도까지 합쳐 적용한다")
    void timeLimitCoversRetry() {
        settings.timeout = Duration.ofSeconds(10);
        gms.enqueue(new Reply(500, "{}", Duration.ofMillis(300), Duration.ZERO));
        gms.always(new Reply(200, FakeGmsServer.text("늦음", 1, 1), Duration.ofSeconds(4), Duration.ZERO));
        AiRequest limited =
                new AiRequest(PROFILE, List.of(new AiMessage.User("q")), List.of(), null, Duration.ofMillis(900));
        long started = System.nanoTime();

        assertCode(() -> client().chat(limited), ErrorCode.AI_TIMEOUT);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    @DisplayName("용도에 허용되지 않은 도구 정의와 없는 용도는 보내지 않는다")
    void rejectsUnlistedToolAndUnknownProfile() {
        AiToolDefinition other = new AiToolDefinition("other", "d", "{\"type\":\"object\"}");
        assertThatThrownBy(() ->
                        client().chat(new AiRequest(PROFILE, List.of(new AiMessage.User("q")), List.of(other), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().chat(new AiRequest("nope", List.of(new AiMessage.User("q")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(gms.requests()).isEmpty();
    }

    @Test
    @DisplayName("성공·오류·시간 초과 어느 경로도 키·질문·답·사진·응답 원문을 로그에 남기지 않는다(Spring web DEBUG 포함)")
    void logsCarryNoSecretsOrContent(CapturedOutput output) {
        Logger web = (Logger) LoggerFactory.getLogger("org.springframework.web");
        Level previous = web.getLevel();
        web.setLevel(Level.TRACE);
        try {
            byte[] image = "PHOTO-BYTES-SENTINEL".getBytes(StandardCharsets.UTF_8);
            AiRequest request = new AiRequest(
                    PROFILE, List.of(new AiMessage.User("QUESTION-SENTINEL", new AiImage(image, "image/jpeg"))));
            gms.enqueue(FakeGmsServer.text("ANSWER-SENTINEL", 3, 4));
            client().chat(request);
            for (Reply reply :
                    List.of(Reply.of(500, "ERROR-BODY-SENTINEL"), Reply.of(200, "ERROR-BODY-SENTINEL not json"))) {
                gms.always(reply);
                assertCode(() -> client().chat(request), ErrorCode.AI_UNAVAILABLE);
            }
            settings.apiKey = "BAD\nKEY-SENTINEL";
            assertCode(() -> client().chat(request), ErrorCode.AI_UNAVAILABLE);
            settings.apiKey = KEY;
        } finally {
            web.setLevel(previous);
        }

        assertThat(output.getAll())
                .contains("ai call. profile=ai-test model=gpt-4o-mini-2024-07-18 status=200")
                .contains("inputTokens=3 outputTokens=4")
                .contains("status=HTTP_500")
                .doesNotContain(KEY)
                .doesNotContain("KEY-SENTINEL")
                .doesNotContain("QUESTION-SENTINEL")
                .doesNotContain("ANSWER-SENTINEL")
                .doesNotContain("ERROR-BODY-SENTINEL")
                .doesNotContain(
                        Base64.getEncoder().encodeToString("PHOTO-BYTES-SENTINEL".getBytes(StandardCharsets.UTF_8)));
        assertThat(settings.build(gms.baseUrl()).toString()).doesNotContain(KEY);
    }

    private void assertFails(ErrorCode code) {
        assertCode(() -> client().chat(question("q")), code);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo(code);
            assertThat(e.getCause()).isNull();
        });
    }
}
