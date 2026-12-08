package com.agrihungry.auth.oauth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * loopback 가짜 Google·네이버 폐기 endpoint. 실제 제공자에 접속하지 않는다. 응답은 미리 넣은 순서대로, 없으면 {@link #defaultStatus}(200 빈 본문)다. 응답에 문을 달면
 * 요청을 받은 채 열릴 때까지 기다린다(임대 경합 재현용). 탈퇴 흐름 통합 테스트(다른 패키지)도 쓰므로 생성·클라이언트·요청 목록은 공개한다.
 */
public final class FakeRevocationServer implements AutoCloseable {

    public record Request(String path, Map<String, String> form) {

        public String token() {
            return form.get("token");
        }
    }

    /** {@code gate}가 있으면 요청이 왔음을 {@code arrived}로 알리고 {@code gate}가 열릴 때까지 기다린 뒤 응답한다. */
    record Reply(int status, String body, CountDownLatch arrived, CountDownLatch gate) {

        static Reply of(int status) {
            return new Reply(status, "", null, null);
        }

        static Reply gated(int status, CountDownLatch arrived, CountDownLatch gate) {
            return new Reply(status, "", arrived, gate);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Reply> replies = new LinkedBlockingQueue<>();
    volatile int defaultStatus = 200;
    volatile long delayMillis;

    public FakeRevocationServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/revoke", this::handle);
        server.createContext("/oauth2/revoke", this::handle);
        server.start();
    }

    /** 이 서버를 가리키는 실제 폐기 클라이언트. 네이버 자격 증명은 가짜 값이다. */
    public ProviderRevocationClient client(OAuthProperties.Client naver) {
        String base = "http://" + server.getAddress().getHostString() + ":"
                + server.getAddress().getPort();
        ProviderRevocationClient.Endpoints endpoints = new ProviderRevocationClient.Endpoints(
                URI.create(base + "/revoke"), URI.create(base + "/oauth2/revoke"));
        return new ProviderRevocationClient(
                naver,
                endpoints,
                // 문을 단 응답이 다른 작업자를 기다리는 동안 시간 초과로 바뀌지 않게 운영(5초)보다 길게 둔다.
                Duration.ofSeconds(25));
    }

    void enqueue(Reply... next) {
        replies.addAll(Arrays.asList(next));
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    long count(String token) {
        return requests.stream().filter(r -> token.equals(r.token())).count();
    }

    void reset() {
        requests.clear();
        replies.clear();
        defaultStatus = 200;
        delayMillis = 0;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.US_ASCII);
        requests.add(new Request(exchange.getRequestURI().getPath(), form(body)));
        Reply reply = replies.poll();
        if (reply == null) {
            reply = Reply.of(defaultStatus);
        }
        try {
            if (delayMillis > 0) {
                Thread.sleep(delayMillis);
            }
            if (reply.arrived() != null) {
                reply.arrived().countDown();
            }
            if (reply.gate() != null && !reply.gate().await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("gate not opened");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, String> form(String body) {
        if (body.isEmpty()) {
            return Map.of();
        }
        return Arrays.stream(body.split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(
                        kv -> URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        kv -> kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : ""));
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
