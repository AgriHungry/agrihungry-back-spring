package com.agrihungry.ai.openai;

import com.agrihungry.ai.AiClient;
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
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenAI Chat Completions 호환 제공처(SSAFY GMS) 구현.
 *
 * <ul>
 *   <li><b>재시도</b>: 연결 실패와 504가 아닌 5xx만 {@code provider.max-retries}(기본 1)번. 504는 {@code AI_TIMEOUT}이다. 응답 시간 초과는 제공처가 처리 중일 수 있어 다시 보내지 않고(대기 시간·과금이 두 배),
 *       429도 다시 보내지 않는다. 연결 뒤의 다른 I/O 오류도 요청이 전달됐을 수 있어 다시 보내지 않는다.
 *   <li><b>로그</b>: 용도·모델·상태·토큰 수·소요 시간만. 키, 요청·응답 본문, 사진, 예외 메시지(본문 조각이 섞일 수 있음)는 남기지 않고 예외에 원인으로 싣지도 않는다. 본문은
 *       {@code byte[]}로 넘겨 {@code RestClient}의 DEBUG 로그에도 내용이 찍히지 않게 한다.
 *   <li><b>일시 장애</b>({@link AiTransientException}): 응답 시간 초과·504, 연결 실패, 5xx, 429. 그 밖의 4xx·redirect·읽을 수 없는 응답·다른 I/O 오류는 일시 장애로 보지 않는다. 재시도했으면
 *       마지막 시도로 정한다.
 *   <li><b>시간 제한</b>: {@link AiRequest#timeLimit()}이 있으면 재시도까지 합쳐 그 안에서 끝낸다. 시도마다의 응답 제한은 {@code provider.timeout}과 남은 시간 중 작은 값이다.
 *   <li>redirect는 따라가지 않는다(키가 다른 주소로 가지 않게).
 * </ul>
 */
@Slf4j
public class OpenAiCompatibleAiClient implements AiClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int TOO_MANY_REQUESTS = 429;
    private static final int GATEWAY_TIMEOUT = 504;

    private final AiProperties properties;
    private final URI endpoint;
    private final HttpClient transport;
    private final RestClient http;

    public OpenAiCompatibleAiClient(AiProperties properties) {
        this.properties = properties;
        AiProperties.Provider provider = properties.provider();
        this.endpoint = URI.create(provider.baseUrl().replaceAll("/+$", "") + "/chat/completions");
        this.transport = HttpClient.newBuilder()
                .connectTimeout(provider.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.http = restClient(provider.timeout());
    }

    private RestClient restClient(Duration readTimeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public AiResponse chat(AiRequest request) {
        AiProperties.Profile profile = properties.profile(request.profile());
        for (AiToolDefinition tool : request.tools()) {
            if (!profile.tools().contains(tool.name())) {
                throw new IllegalArgumentException("tool not allowed for profile " + request.profile());
            }
        }
        if (!properties.available(request.profile())) {
            throw unavailable();
        }
        byte[] body = JSON.writeValueAsBytes(body(request, profile));

        long requested = System.nanoTime();
        for (int attempt = 0; ; attempt++) {
            long started = System.nanoTime();
            Duration timeout = properties.provider().timeout();
            RestClient client = http;
            if (request.timeLimit() != null) {
                Duration remaining = request.timeLimit().minusNanos(started - requested);
                if (remaining.toMillis() <= 0) {
                    throw AiTransientException.timeout();
                }
                if (remaining.compareTo(timeout) < 0) {
                    // 연결(HttpClient)은 함께 쓰고 응답 제한만 줄인다.
                    timeout = remaining;
                    client = restClient(remaining);
                }
            }
            String failure;
            boolean retryable;
            boolean transientFailure;
            boolean timedOut = false;
            try {
                Reply reply = send(client, body);
                if (reply.status() >= 200 && reply.status() < 300) {
                    AiResponse response = parse(reply.body(), profile.model());
                    log.info(
                            "ai call. profile={} model={} status={} inputTokens={} outputTokens={} ms={}",
                            request.profile(),
                            response.model(),
                            reply.status(),
                            response.usage().inputTokens(),
                            response.usage().outputTokens(),
                            millisSince(started));
                    return response;
                }
                failure = "HTTP_" + reply.status();
                // 504는 중계가 제공처를 기다리다 끊은 것이다. 우리 쪽 시간 초과처럼 다시 보내지 않는다.
                timedOut = reply.status() == GATEWAY_TIMEOUT;
                retryable = reply.status() >= 500;
                transientFailure = retryable || reply.status() == TOO_MANY_REQUESTS;
            } catch (RuntimeException e) {
                Failure kind = classify(e, millisSince(started), timeout);
                if (kind == Failure.TIMEOUT) {
                    logFailure(request.profile(), profile.model(), kind.name(), started, attempt);
                    throw AiTransientException.timeout();
                }
                failure = kind == Failure.OTHER ? e.getClass().getSimpleName() : kind.name();
                retryable = kind == Failure.CONNECT;
                transientFailure = retryable;
            }
            logFailure(request.profile(), profile.model(), failure, started, attempt);
            if (timedOut) {
                throw AiTransientException.timeout();
            }
            if (!retryable || attempt >= properties.provider().maxRetries()) {
                throw transientFailure ? AiTransientException.unavailable() : unavailable();
            }
        }
    }

    private Reply send(RestClient client, byte[] body) {
        return client.post()
                .uri(endpoint)
                .headers(headers -> headers.setBearerAuth(properties.provider().apiKey()))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((sent, response) -> {
                    int status = response.getStatusCode().value();
                    // 오류 본문은 읽지 않는다. 요청 내용이 되돌아올 수 있다.
                    byte[] received =
                            status >= 200 && status < 300 ? response.getBody().readAllBytes() : new byte[0];
                    return new Reply(status, received);
                });
    }

    private static ObjectNode body(AiRequest request, AiProperties.Profile profile) {
        ObjectNode root = JSON.createObjectNode();
        root.put("model", profile.model());
        root.put("max_completion_tokens", profile.maxOutputTokens());
        ArrayNode messages = root.putArray("messages");
        request.messages().forEach(message -> write(messages.addObject(), message));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = root.putArray("tools");
            for (AiToolDefinition tool : request.tools()) {
                ObjectNode node = tools.addObject();
                node.put("type", "function");
                ObjectNode function = node.putObject("function");
                function.put("name", tool.name());
                function.put("description", tool.description());
                function.set("parameters", JSON.readTree(tool.parametersSchema()));
            }
        }
        AiResponseFormat format = request.responseFormat();
        if (format != null) {
            ObjectNode node = root.putObject("response_format");
            node.put("type", "json_schema");
            ObjectNode schema = node.putObject("json_schema");
            schema.put("name", format.name());
            schema.put("strict", true);
            schema.set("schema", JSON.readTree(format.jsonSchema()));
        }
        return root;
    }

    private static void write(ObjectNode node, AiMessage message) {
        switch (message) {
            case AiMessage.Instruction instruction -> {
                node.put("role", "developer");
                node.put("content", instruction.text());
            }
            case AiMessage.User user -> {
                node.put("role", "user");
                if (user.image() == null) {
                    node.put("content", user.text());
                } else {
                    ArrayNode content = node.putArray("content");
                    if (!user.text().isEmpty()) {
                        content.addObject().put("type", "text").put("text", user.text());
                    }
                    ObjectNode image = content.addObject();
                    image.put("type", "image_url");
                    ObjectNode url = image.putObject("image_url").put("url", dataUrl(user.image()));
                    if (user.image().detail() != null) {
                        url.put("detail", user.image().detail().name().toLowerCase(Locale.ROOT));
                    }
                }
            }
            case AiMessage.Assistant assistant -> {
                node.put("role", "assistant");
                node.put("content", assistant.text());
                if (!assistant.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("tool_calls");
                    for (AiToolCall call : assistant.toolCalls()) {
                        ObjectNode item = calls.addObject();
                        item.put("id", call.id());
                        item.put("type", "function");
                        item.putObject("function").put("name", call.name()).put("arguments", call.argumentsJson());
                    }
                }
            }
            case AiMessage.ToolResult result -> {
                node.put("role", "tool");
                node.put("tool_call_id", result.toolCallId());
                node.put("content", result.content());
            }
        }
    }

    private static String dataUrl(AiImage image) {
        return "data:" + image.mimeType() + ";base64," + Base64.getEncoder().encodeToString(image.data());
    }

    private static AiResponse parse(byte[] body, String configuredModel) {
        JsonNode root = JSON.readTree(body);
        JsonNode choice = root.path("choices").path(0);
        JsonNode message = choice.path("message");
        if (!message.isObject()) {
            throw new IllegalStateException("no message in response");
        }
        List<AiToolCall> calls = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            String id = text(call.path("id"));
            String name = text(call.path("function").path("name"));
            String arguments = text(call.path("function").path("arguments"));
            if (id == null || name == null) {
                throw new IllegalStateException("incomplete tool call");
            }
            calls.add(new AiToolCall(id, name, arguments == null ? "{}" : arguments));
        }
        String content = text(message.path("content"));
        boolean refused = text(message.path("refusal")) != null;
        AiFinishReason finish = refused ? AiFinishReason.CONTENT_FILTER : finishReason(choice.path("finish_reason"));
        if (content == null && calls.isEmpty() && finish == AiFinishReason.OTHER) {
            throw new IllegalStateException("empty response");
        }
        JsonNode usage = root.path("usage");
        String model = text(root.path("model"));
        return new AiResponse(
                content,
                calls,
                finish,
                new AiUsage(
                        usage.path("prompt_tokens").asInt(0),
                        usage.path("completion_tokens").asInt(0)),
                model == null ? configuredModel : model);
    }

    private static AiFinishReason finishReason(JsonNode node) {
        String value = text(node);
        return switch (value == null ? "" : value) {
            case "stop" -> AiFinishReason.STOP;
            case "tool_calls" -> AiFinishReason.TOOL_CALLS;
            case "length" -> AiFinishReason.LENGTH;
            case "content_filter" -> AiFinishReason.CONTENT_FILTER;
            default -> AiFinishReason.OTHER;
        };
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.stringValue() : null;
    }

    private static Failure classify(Throwable error, long elapsedMillis, Duration timeout) {
        boolean io = false;
        for (Throwable t = error; t != null; t = t.getCause()) {
            // HttpConnectTimeoutException은 HttpTimeoutException의 하위 타입이라 먼저 본다.
            if (t instanceof HttpConnectTimeoutException || t instanceof ConnectException) {
                return Failure.CONNECT;
            }
            if (t instanceof HttpTimeoutException
                    || t instanceof SocketTimeoutException
                    || t instanceof TimeoutException) {
                return Failure.TIMEOUT;
            }
            io |= t instanceof IOException;
        }
        // 본문을 읽는 중의 시간 제한은 스트림이 닫힌 I/O 오류로 올 수 있다.
        if (io && elapsedMillis >= timeout.toMillis()) {
            return Failure.TIMEOUT;
        }
        return Failure.OTHER;
    }

    private static void logFailure(String profile, String model, String failure, long started, int attempt) {
        log.warn(
                "ai call failed. profile={} model={} status={} attempt={} ms={}",
                profile,
                model,
                failure,
                attempt + 1,
                millisSince(started));
    }

    private static long millisSince(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.AI_UNAVAILABLE);
    }

    private enum Failure {
        CONNECT,
        TIMEOUT,
        OTHER
    }

    private record Reply(int status, byte[] body) {}
}
