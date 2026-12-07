package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.member.domain.SocialProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 제공자 폐기 요청 형식과 응답 분류를 loopback 가짜 제공자로만 확인한다. 실제 Google·네이버에 접속하지 않는다. */
@ExtendWith(OutputCaptureExtension.class)
class ProviderRevocationClientTest {

    private static final String CLIENT_ID = "naver-client-" + UUID.randomUUID();
    private static final String CLIENT_SECRET = "naver-secret-" + UUID.randomUUID();
    // form 인코딩이 필요한 글자를 섞는다.
    private static final String TOKEN = "ya29.a+b/c=d&e-" + UUID.randomUUID();
    private static final OAuthProperties.Client NAVER = new OAuthProperties.Client(true, CLIENT_ID, CLIENT_SECRET);

    private HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger redirectTargetHits = new AtomicInteger();
    private volatile int status;
    private volatile String body;
    private volatile String location;
    private volatile long delayMillis;

    record Recorded(String method, String path, String query, String contentType, String authorization, String body) {}

    @BeforeEach
    void start() throws IOException {
        status = 200;
        body = "";
        location = null;
        delayMillis = 0;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/revoke", this::handle);
        server.createContext("/oauth2/revoke", this::handle);
        server.createContext("/elsewhere", exchange -> {
            redirectTargetHits.incrementAndGet();
            respond(exchange, 200, "");
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    @DisplayName("운영 주소는 제공자별 고정 https 값이다(네이버는 OIDC /oauth2/revoke, /oauth2.0 아님)")
    void fixedProductionEndpoints() {
        assertThat(ProviderRevocationClient.Endpoints.FIXED.google())
                .isEqualTo(URI.create("https://oauth2.googleapis.com/revoke"));
        assertThat(ProviderRevocationClient.Endpoints.FIXED.naver())
                .isEqualTo(URI.create("https://nid.naver.com/oauth2/revoke"));
        assertThat(ProviderRevocationClient.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(3));
        assertThat(ProviderRevocationClient.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("Google: POST /revoke, form token 하나만, query·Authorization 없음. 200 빈 본문은 REVOKED")
    void googleRequestShape() {
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN)).isEqualTo(ProviderRevocationOutcome.REVOKED);

        assertThat(requests).hasSize(1);
        Recorded request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/revoke");
        assertThat(request.query()).isNull();
        assertThat(request.authorization()).isNull();
        assertThat(request.contentType()).startsWith("application/x-www-form-urlencoded");
        assertThat(request.body()).isEqualTo("token=" + encoded(TOKEN));
    }

    @Test
    @DisplayName(
            "네이버: POST /oauth2/revoke, form client_id·client_secret·token·token_type_hint=access_token. 200 빈 본문은 REVOKED")
    void naverRequestShape() {
        assertThat(client().revoke(SocialProvider.NAVER, TOKEN)).isEqualTo(ProviderRevocationOutcome.REVOKED);

        assertThat(requests).hasSize(1);
        Recorded request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/oauth2/revoke");
        assertThat(request.query()).isNull();
        assertThat(request.authorization()).isNull();
        assertThat(request.contentType()).startsWith("application/x-www-form-urlencoded");
        assertThat(request.body())
                .isEqualTo("client_id=" + encoded(CLIENT_ID) + "&client_secret=" + encoded(CLIENT_SECRET) + "&token="
                        + encoded(TOKEN) + "&token_type_hint=access_token");
    }

    @Test
    @DisplayName("429·5xx는 RETRYABLE")
    void retryableStatuses() {
        for (SocialProvider provider : SocialProvider.values()) {
            for (int code : new int[] {429, 500, 502, 503, 504}) {
                status = code;
                body = "{\"error\":\"server_error\"}";
                assertThat(client().revoke(provider, TOKEN))
                        .as("%s %d", provider, code)
                        .isEqualTo(ProviderRevocationOutcome.RETRYABLE);
            }
        }
    }

    @Test
    @DisplayName("읽기 시간 초과·연결 거부는 RETRYABLE")
    void transportFailuresAreRetryable() throws IOException {
        delayMillis = 1_500;
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN)).isEqualTo(ProviderRevocationOutcome.RETRYABLE);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }
        URI closed = URI.create("http://127.0.0.1:" + closedPort + "/revoke");
        ProviderRevocationClient refused = new ProviderRevocationClient(
                NAVER, new ProviderRevocationClient.Endpoints(closed, closed), Duration.ofMillis(300));
        assertThat(refused.revoke(SocialProvider.NAVER, TOKEN)).isEqualTo(ProviderRevocationOutcome.RETRYABLE);
    }

    @Test
    @DisplayName("Google 400 invalid_token은 TERMINAL_UNCONFIRMED, 그 밖의 Google 4xx는 TERMINAL_CONFIG")
    void googleClientErrors() {
        status = 400;
        body = "{\"error\":\"invalid_token\",\"error_description\":\"Token expired or revoked\"}";
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN))
                .isEqualTo(ProviderRevocationOutcome.TERMINAL_UNCONFIRMED);

        body = "{\"error\":\"invalid_request\"}";
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN)).isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);

        body = "not json";
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN)).isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);

        status = 401;
        body = "{\"error\":\"invalid_token\"}";
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN)).isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
    }

    @Test
    @DisplayName("네이버 invalid_client(4xx 또는 200 본문)·그 밖의 4xx는 TERMINAL_CONFIG, invalid_token도 UNCONFIRMED로 보지 않는다")
    void naverClientErrors() {
        for (int code : new int[] {400, 401, 403, 404}) {
            status = code;
            body = "{\"error\":\"invalid_client\"}";
            assertThat(client().revoke(SocialProvider.NAVER, TOKEN))
                    .as("%d", code)
                    .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
        }
        status = 200;
        body = "{\"error\":\"invalid_client\",\"error_description\":\"client authentication failed\"}";
        assertThat(client().revoke(SocialProvider.NAVER, TOKEN)).isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);

        status = 400;
        body = "{\"error\":\"invalid_token\"}";
        assertThat(client().revoke(SocialProvider.NAVER, TOKEN)).isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
    }

    @Test
    @DisplayName("redirect는 따라가지 않는다: 302·307에 대상 호출 0회, TERMINAL_CONFIG")
    void redirectsNotFollowed() {
        for (int code : new int[] {301, 302, 303, 307, 308}) {
            status = code;
            location = uri("/elsewhere").toString();
            for (SocialProvider provider : SocialProvider.values()) {
                assertThat(client().revoke(provider, TOKEN))
                        .as("%s %d", provider, code)
                        .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
            }
        }
        assertThat(redirectTargetHits).hasValue(0);
    }

    @Test
    @DisplayName("네이버 자격 증명이 비어 있으면 호출 없이 TERMINAL_CONFIG. Google은 자격 증명 없이 호출한다")
    void missingNaverCredentials() {
        for (OAuthProperties.Client empty : new OAuthProperties.Client[] {
            new OAuthProperties.Client(false, "", ""),
            new OAuthProperties.Client(true, CLIENT_ID, " "),
            new OAuthProperties.Client(true, "", CLIENT_SECRET)
        }) {
            assertThat(client(empty).revoke(SocialProvider.NAVER, TOKEN))
                    .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
        }
        assertThat(requests).isEmpty();

        assertThat(client(new OAuthProperties.Client(false, "", "")).revoke(SocialProvider.GOOGLE, TOKEN))
                .isEqualTo(ProviderRevocationOutcome.REVOKED);
        assertThat(requests).hasSize(1);
    }

    @Test
    @DisplayName("빈 token·제공자 null은 호출 없이 거부하고 메시지에 값이 없다")
    void rejectsBlankInput() {
        for (String bad : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> client().revoke(SocialProvider.GOOGLE, bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> client().revoke(null, TOKEN))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain(TOKEN);
        assertThat(requests).isEmpty();
    }

    @Test
    @DisplayName("200 성공은 빈 본문·공백만·error 없는 JSON 객체뿐이다(4096바이트 경계 포함)")
    void strictSuccessBodies() {
        String exactlyMax = jsonObjectOfSize(ProviderRevocationClient.MAX_BODY_BYTES);
        for (String accepted :
                new String[] {"", " ", "\r\n\t ", "{}", " {} \n", "{\"result\":\"success\"}", exactlyMax}) {
            body = accepted;
            for (SocialProvider provider : SocialProvider.values()) {
                assertThat(client().revoke(provider, TOKEN))
                        .as("%s %s", provider, accepted.length() > 40 ? "max-size" : accepted)
                        .isEqualTo(ProviderRevocationOutcome.REVOKED);
            }
        }
    }

    @Test
    @DisplayName("200이라도 JSON 아님·배열·null·뒤에 남는 내용·error(null·객체·배열·문자열)·4096바이트 초과는 성공이 아니다")
    void malformedSuccessBodiesAreNotRevoked() {
        for (String rejected : new String[] {
            "<html>maintenance</html>",
            "{",
            "{} trailing",
            "{}{}",
            "[]",
            "[{}]",
            "null",
            "\"ok\"",
            "true",
            "1",
            "{\"error\":null}",
            "{\"error\":{}}",
            "{\"error\":{\"code\":1}}",
            "{\"error\":[\"invalid_token\"]}",
            "{\"error\":\"\"}",
            "{\"error\":\"invalid_token\"}",
            "{\"error\":\"invalid_client\"}",
            " ",
            jsonObjectOfSize(ProviderRevocationClient.MAX_BODY_BYTES + 1)
        }) {
            body = rejected;
            for (SocialProvider provider : SocialProvider.values()) {
                assertThat(client().revoke(provider, TOKEN))
                        .as("%s %s", provider, rejected.length() > 40 ? "oversized" : rejected)
                        .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
            }
        }
    }

    @Test
    @DisplayName("200이 아닌 2xx(201·202·204)는 빈 본문이라도 성공이 아니다")
    void non200SuccessStatusesAreNotRevoked() {
        for (int code : new int[] {201, 202, 204}) {
            status = code;
            body = "";
            for (SocialProvider provider : SocialProvider.values()) {
                assertThat(client().revoke(provider, TOKEN))
                        .as("%s %d", provider, code)
                        .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
            }
        }
    }

    @Test
    @DisplayName("Google 400 invalid_token만 UNCONFIRMED: 오류 값이 문자열이 아니거나 본문이 깨졌거나 너무 길면 TERMINAL_CONFIG")
    void googleInvalidTokenRecognizedStrictly() {
        status = 400;
        body = " {\"error\":\"invalid_token\",\"error_description\":\"Token expired or revoked\"} ";
        assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN))
                .isEqualTo(ProviderRevocationOutcome.TERMINAL_UNCONFIRMED);

        for (String other : new String[] {
            "{\"error\":[\"invalid_token\"]}",
            "{\"error\":null}",
            "{\"error\":\"INVALID_TOKEN\"}",
            "{\"error\":\"invalid_token\"} trailing",
            "",
            "{\"error\":\"invalid_token\",\"pad\":\"" + "x".repeat(ProviderRevocationClient.MAX_BODY_BYTES) + "\"}"
        }) {
            body = other;
            assertThat(client().revoke(SocialProvider.GOOGLE, TOKEN))
                    .as(other.length() > 60 ? "oversized" : other)
                    .isEqualTo(ProviderRevocationOutcome.TERMINAL_CONFIG);
        }
    }

    @Test
    @DisplayName("응답 기록은 고정 분류만 담는다: toString에 제공자 오류 문자열이 없다")
    void responseHoldsOnlyFixedKinds() {
        String marker = "provider-error-" + UUID.randomUUID();
        ProviderRevocationClient.BodyKind kind =
                ProviderRevocationClient.bodyKind(("{\"error\":\"" + marker + "\"}").getBytes(StandardCharsets.UTF_8));

        assertThat(kind).isEqualTo(ProviderRevocationClient.BodyKind.OTHER_ERROR);
        assertThat(new ProviderRevocationClient.Response(400, kind).toString()).doesNotContain(marker);
    }

    @Test
    @DisplayName("비노출: 모든 분류 경로의 로그·toString에 token·client secret·client id·응답 본문이 없다")
    void noSensitiveOutput(CapturedOutput output) throws IOException {
        String marker = "provider-body-" + UUID.randomUUID();
        for (int code : new int[] {200, 400, 401, 429, 500, 302}) {
            status = code;
            body = "{\"error\":\"invalid_client\",\"error_description\":\"" + marker + "\"}";
            location = code == 302 ? uri("/elsewhere").toString() : null;
            for (SocialProvider provider : SocialProvider.values()) {
                client().revoke(provider, TOKEN);
            }
        }
        status = 200;
        location = null;
        delayMillis = 1_500;
        client().revoke(SocialProvider.NAVER, TOKEN);
        delayMillis = 0;
        client(new OAuthProperties.Client(true, CLIENT_ID, "")).revoke(SocialProvider.NAVER, TOKEN);

        ProviderRevocationClient client = client();
        assertThat(client.toString()).isEqualTo("ProviderRevocationClient[]");
        assertThat(output.getAll())
                .contains("provider revocation")
                .doesNotContain(TOKEN, encoded(TOKEN), CLIENT_SECRET, CLIENT_ID, marker);
    }

    private ProviderRevocationClient client() {
        return client(NAVER);
    }

    private ProviderRevocationClient client(OAuthProperties.Client naver) {
        return new ProviderRevocationClient(
                naver,
                new ProviderRevocationClient.Endpoints(uri("/revoke"), uri("/oauth2/revoke")),
                Duration.ofMillis(500));
    }

    private URI uri(String path) {
        String host = server.getAddress().getAddress().getHostAddress();
        if (host.contains(":")) {
            host = "[" + host + "]";
        }
        return URI.create("http://" + host + ":" + server.getAddress().getPort() + path);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.add(new Recorded(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("Authorization"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        if (delayMillis > 0) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (location != null) {
            exchange.getResponseHeaders().add("Location", location);
        }
        respond(exchange, status, body);
    }

    private static void respond(HttpExchange exchange, int code, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        try {
            exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        } catch (IOException e) {
            // 클라이언트가 시간 초과로 먼저 끊은 경우. 테스트 결과에는 영향이 없다.
        } finally {
            exchange.close();
        }
    }

    /** 정확히 {@code size}바이트인 올바른 JSON 객체({@code error} 없음). */
    private static String jsonObjectOfSize(int size) {
        String prefix = "{\"pad\":\"";
        String suffix = "\"}";
        return prefix + "x".repeat(size - prefix.length() - suffix.length()) + suffix;
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
