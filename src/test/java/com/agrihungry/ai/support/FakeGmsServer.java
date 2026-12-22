package com.agrihungry.ai.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** loopback 가짜 GMS(OpenAI Chat Completions 모양). 실제 제공처에 접속하지 않는다. 넣은 순서대로 응답하고, 없으면 마지막 기본 응답을 쓴다. */
public final class FakeGmsServer implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Request(String path, String authorization, String contentType, String body) {

        public JsonNode json() {
            return JSON.readTree(body);
        }
    }

    /** @param beforeHeaders 상태 줄을 보내기 전 지연, @param beforeBody 헤더를 보낸 뒤 본문 전 지연 */
    public record Reply(int status, String body, Duration beforeHeaders, Duration beforeBody) {

        public static Reply of(int status, String body) {
            return new Reply(status, body, Duration.ZERO, Duration.ZERO);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Reply> replies = new LinkedBlockingQueue<>();
    private volatile Reply fallback = Reply.of(200, text("기본 답", 1, 1));

    public FakeGmsServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    public void enqueue(Reply reply) {
        replies.add(reply);
    }

    public void enqueue(String okBody) {
        replies.add(Reply.of(200, okBody));
    }

    public void always(Reply reply) {
        fallback = reply;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public void reset() {
        requests.clear();
        replies.clear();
        fallback = Reply.of(200, text("기본 답", 1, 1));
    }

    public static String text(String content, int inputTokens, int outputTokens) {
        return """
                {"id":"c1","model":"gpt-4o-mini-2024-07-18",
                 "choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":%d,"completion_tokens":%d,"total_tokens":%d}}
                """.formatted(JSON.writeValueAsString(content), inputTokens, outputTokens, inputTokens + outputTokens);
    }

    public static String toolCall(String id, String name, String arguments, int inputTokens, int outputTokens) {
        return """
                {"id":"c2","model":"gpt-4o-mini-2024-07-18",
                 "choices":[{"index":0,"message":{"role":"assistant","content":null,
                   "tool_calls":[{"id":"%s","type":"function","function":{"name":"%s","arguments":%s}}]},
                   "finish_reason":"tool_calls"}],
                 "usage":{"prompt_tokens":%d,"completion_tokens":%d}}
                """.formatted(id, name, JSON.writeValueAsString(arguments), inputTokens, outputTokens);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.add(new Request(
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        Reply reply = replies.poll();
        if (reply == null) {
            reply = fallback;
        }
        try {
            Thread.sleep(reply.beforeHeaders().toMillis());
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (reply.status() >= 300 && reply.status() < 400) {
                exchange.getResponseHeaders().set("Location", "/elsewhere");
            }
            exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.flush();
                Thread.sleep(reply.beforeBody().toMillis());
                out.write(bytes);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
