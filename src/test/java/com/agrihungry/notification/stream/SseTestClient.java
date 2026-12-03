package com.agrihungry.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;

/** 실제 TCP로 HTTP API와 SSE를 쓰는 테스트 클라이언트. */
final class SseTestClient implements AutoCloseable {

    static final String PASSWORD = "correct-horse-1";
    static final String STREAM = "/api/v1/notifications/stream";
    static final String SIGNAL = "event:notification-change\ndata:{}";
    static final String HEARTBEAT = ":hb";
    static final String EOF = "<EOF>";

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final String base;
    private final List<Stream> streams = new ArrayList<>();

    SseTestClient(String base) {
        this.base = base;
    }

    static long member(JdbcTemplate jdbc, PasswordEncoder encoder, String email, String nickname) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", encoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("created_at", LocalDateTime.now().minusDays(1));
        row.put("updated_at", LocalDateTime.now().minusDays(1));
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    static void clean(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM notification");
        jdbc.update("DELETE FROM follow");
        jdbc.update("DELETE FROM member");
    }

    String login(String email) throws Exception {
        HttpResponse<String> response = send(
                "POST", "/api/v1/auth/login", null, "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
        assertThat(response.statusCode()).isEqualTo(200);
        return JsonPath.read(response.body(), "$.accessToken");
    }

    HttpResponse<String> send(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(45))
                .method(
                        method,
                        json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            request.header("Content-Type", "application/json");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    Stream open(String token) throws Exception {
        return open(STREAM, token);
    }

    /** 스트림 요청을 보내고 응답 헤더까지만 기다린다. */
    Stream open(String path, String token) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(base + path)).header("Accept", "text/event-stream");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        CompletableFuture<HttpResponse<InputStream>> future =
                http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        Stream stream = new Stream(future.get(45, TimeUnit.SECONDS));
        streams.add(stream);
        return stream;
    }

    @Override
    public void close() {
        streams.forEach(Stream::close);
        http.shutdownNow();
    }

    static final class Stream implements AutoCloseable {
        final HttpResponse<InputStream> response;
        private final BlockingQueue<String> blocks = new LinkedBlockingQueue<>();

        private Stream(HttpResponse<InputStream> response) {
            this.response = response;
            Thread.ofVirtual().start(this::read);
        }

        /** 빈 줄로 나뉜 블록을 모은다. SSE가 아닌 본문(ProblemDetail)은 연결이 끝날 때 한 블록이 된다. */
        private void read() {
            StringBuilder block = new StringBuilder();
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    if (!line.isEmpty()) {
                        // "data: {}"와 "data:{}"는 SSE에서 같은 값이다.
                        String normalized = line.replaceFirst("^(event|data): ", "$1:");
                        block.append(block.isEmpty() ? "" : "\n").append(normalized);
                    } else if (!block.isEmpty()) {
                        blocks.add(block.toString());
                        block.setLength(0);
                    }
                }
                if (!block.isEmpty()) {
                    blocks.add(block.toString());
                }
            } catch (IOException ignored) {
                // 연결 종료
            }
            blocks.add(EOF);
        }

        /** heartbeat를 건너뛴 다음 블록. 시간 안에 없으면 {@code null}. */
        String next(Duration wait) throws InterruptedException {
            long deadline = System.nanoTime() + wait.toNanos();
            while (true) {
                String block = blocks.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (!HEARTBEAT.equals(block)) {
                    return block;
                }
            }
        }

        /** heartbeat를 포함한 다음 블록. */
        String nextRaw(Duration wait) throws InterruptedException {
            return blocks.poll(wait.toNanos(), TimeUnit.NANOSECONDS);
        }

        @Override
        public void close() {
            try {
                response.body().close();
            } catch (IOException ignored) {
                // 이미 닫힘
            }
        }
    }
}
