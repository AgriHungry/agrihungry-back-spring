package com.agrihungry.auth.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.agrihungry.auth.oauth.FakeRevocationServer;
import com.agrihungry.auth.oauth.ProviderRevocationWorker;
import com.agrihungry.auth.oauth.ProviderRevocationWorkerScheduler;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.support.AuthTestController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

/**
 * 시연 서버를 임의 포트에 띄워 가짜 인가 화면을 거친 흐름을 HTTP로 본다. 폐기 끔: Google 최초 로그인 → A-9, 폐기 제어는 호출 없이 거부. 폐기 켬(SCRUM-27): 가입·로그인 →
 * A-5 → M-15 → 가짜 인가 → M-16 → M-17 → M-6 → 수동 실행이 loopback 가짜 폐기 endpoint만 부른다.
 */
@Testcontainers(disabledWithoutDocker = true)
class OAuthDemoServerIntegrationTest {

    private static final String FE = "http://localhost:5173";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("loopback에서 가짜 인가 화면 → A-8 NEED_PROFILE → A-9 201, 일회용 컨테이너는 loopback에만 열렸다가 사라진다")
    void signsUpThroughTheFakeAuthorizationScreenAndCleansUp() throws Exception {
        String runId;
        try (OAuthDemoServer server = OAuthDemoServer.start(new OAuthDemoServer.Options(0, 0, FE, false))) {
            runId = server.runId();
            assertThat(server.banner(new OAuthDemoServer.Options(0, 0, FE, false)))
                    .contains("?kind=signup|withdrawal|reset", "label " + OAuthDemoServer.RUN_LABEL + "=" + runId);
            assertThat(server.url()).startsWith("http://127.0.0.1:");
            assertThat(server.context().getBeanNamesForType(AuthTestController.class))
                    .as("테스트 클래스는 컴포넌트 스캔에서 빠진다")
                    .isEmpty();

            HttpResponse<String> started = get(URI.create(server.url() + "/api/v1/auth/oauth2/google"), null);
            assertThat(started.statusCode()).isEqualTo(302);
            URI authorize = location(started);
            assertThat(authorize.toString())
                    .startsWith(server.provider().uri("/authorize").toString());
            assertThat(get(authorize, null).body()).contains("action=\"/decide\"");

            Map<String, String> query = UriComponentsBuilder.fromUri(authorize)
                    .build(true)
                    .getQueryParams()
                    .toSingleValueMap();
            URI decided = location(get(
                    server.provider()
                            .uri("/decide?action=approve&sub=demo-sub&email=demo%40example.test&verified=true"
                                    + "&client_id=" + query.get("client_id") + "&redirect_uri="
                                    + query.get("redirect_uri") + "&state=" + query.get("state") + "&nonce="
                                    + query.get("nonce")),
                    null));
            // 브라우저에서는 FE 개발 프록시를 지나는 주소다. 여기서는 BE로 바로 보낸다.
            assertThat(decided.toString()).startsWith(FE + "/api/v1/auth/oauth2/google/callback?");
            HttpResponse<String> callback = get(
                    URI.create(server.url() + decided.getRawPath() + "?" + decided.getRawQuery()),
                    cookie(started, "oauth_state_google"));
            assertThat(location(callback)).hasToString(FE + "/auth/oauth/callback?status=NEED_PROFILE");

            HttpResponse<String> signedUp = http.send(
                    HttpRequest.newBuilder(URI.create(server.url() + "/api/v1/auth/oauth2/signup"))
                            .header("Origin", FE)
                            .header("Cookie", cookie(callback, "signup_proof"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"nickname\":\"demo1\",\"agreements\":{\"terms\":true,\"privacy\":true}}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(signedUp.statusCode()).as(signedUp.body()).isEqualTo(201);

            // 폐기 끔: 암호화·작업자 빈이 없고, 제어는 호출 없이 고정 응답이다.
            assertThat(server.context().getBeanNamesForType(ProviderTokenCipher.class))
                    .isEmpty();
            assertThat(server.context().getBeanNamesForType(ProviderRevocationWorker.class))
                    .isEmpty();
            assertThat(revocationStatus(server)).containsEntry("enabled", false).containsEntry("requestCount", 0);
            assertThat(control(server, "POST", "/revocation/run").statusCode()).isEqualTo(503);
            assertThat(control(server, "GET", "/revocation/run").statusCode()).isEqualTo(405);
            assertThat(server.revocationRequests()).isEmpty();

            var containers = DockerClientFactory.instance()
                    .client()
                    .listContainersCmd()
                    .withLabelFilter(Map.of(OAuthDemoServer.RUN_LABEL, runId))
                    .exec();
            assertThat(containers)
                    .hasSize(2)
                    .allSatisfy(container -> assertThat(List.of(container.getPorts()))
                            .filteredOn(port -> port.getPublicPort() != null)
                            .isNotEmpty()
                            .allSatisfy(port -> assertThat(port.getIp()).isEqualTo("127.0.0.1")));
        }

        assertThat(DockerClientFactory.instance()
                        .client()
                        .listContainersCmd()
                        .withShowAll(true)
                        .withLabelFilter(Map.of(OAuthDemoServer.RUN_LABEL, runId))
                        .exec())
                .isEmpty();
    }

    @Test
    @DisplayName(
            "폐기 켬: 가입·로그인 → A-5 → M-15 → 가짜 인가 → M-16 → M-17 → M-6 PENDING, 수동 실행이 가짜 endpoint로 정확한 token을 보내 DONE, 다시 실행 0")
    void revokesThroughTheFakeEndpointAfterSocialWithdrawal() throws Exception {
        String runId;
        try (OAuthDemoServer server = OAuthDemoServer.start(new OAuthDemoServer.Options(0, 0, FE, true))) {
            runId = server.runId();
            JdbcTemplate jdbc = server.context().getBean(JdbcTemplate.class);
            ProviderRevocationWorker fake =
                    server.context().getBean(OAuthDemoServer.FAKE_REVOCATION_WORKER, ProviderRevocationWorker.class);
            assertThat(ReflectionTestUtils.getField(
                            server.context().getBean(ProviderRevocationWorkerScheduler.class), "worker"))
                    .as("스케줄러도 가짜 endpoint 작업자를 쓴다")
                    .isSameAs(fake);
            assertThat(server.context().getEnvironment().getProperty("app.oauth.revocation.worker.interval"))
                    .isEqualTo("PT24H");

            Map<String, String> jar = new LinkedHashMap<>();
            assertThat(login(server, jar)).hasToString(FE + "/auth/oauth/callback?status=NEED_PROFILE");
            HttpResponse<String> signedUp = post(
                    server,
                    "/api/v1/auth/oauth2/signup",
                    null,
                    "{\"nickname\":\"demo1\",\"agreements\":{\"terms\":true,\"privacy\":true}}",
                    jar);
            assertThat(signedUp.statusCode()).as(signedUp.body()).isEqualTo(201);
            assertThat(login(server, jar)).hasToString(FE + "/auth/oauth/callback?status=SUCCESS");

            HttpResponse<String> refreshed = post(server, "/api/v1/auth/refresh", null, "{}", jar); // A-5
            assertThat(refreshed.statusCode()).as(refreshed.body()).isEqualTo(200);
            String bearer = (String) JSON.readValue(refreshed.body(), Map.class).get("accessToken");

            HttpResponse<String> started = post(server, "/api/v1/auth/oauth2/google/reauth", bearer, null, jar); // M-15
            assertThat(started.statusCode()).as(started.body()).isEqualTo(200);
            URI authorize = URI.create(
                    (String) JSON.readValue(started.body(), Map.class).get("authorizationUrl"));
            URI decided = approve(server, authorize);
            String accessToken = server.provider().lastAccessToken();
            assertThat(decided.toString()).startsWith(FE + "/api/v1/auth/oauth2/google/reauth/callback?");
            HttpResponse<String> returned = send(HttpRequest.newBuilder(backend(server, decided)), jar); // M-16
            assertThat(location(returned)).hasToString(FE + "/auth/oauth/reauth?status=SUCCESS");

            HttpResponse<String> verified =
                    post(server, "/api/v1/members/me/withdrawal-verifications", bearer, "{}", jar); // M-17
            assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
            String reauthToken =
                    (String) JSON.readValue(verified.body(), Map.class).get("reauthToken");

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM provider_revocation_outbox", Integer.class))
                    .as("M-6 전에는 outbox 행이 없다")
                    .isZero();
            assertThat(server.revocationRequests()).isEmpty();

            HttpResponse<String> withdrawn = post(
                    server,
                    "/api/v1/members/me/withdrawal",
                    bearer,
                    "{\"agreed\":true,\"reauthToken\":\"" + reauthToken + "\"}",
                    jar); // M-6
            assertThat(withdrawn.statusCode()).as(withdrawn.body()).isEqualTo(204);

            assertThat(jdbc.queryForObject("SELECT status FROM member", String.class))
                    .isEqualTo("WITHDRAWN");
            Map<String, Object> pending = outboxRow(jdbc);
            assertThat(pending)
                    .containsEntry("provider", "GOOGLE")
                    .containsEntry("status", "PENDING")
                    .containsEntry("attempts", 0);
            assertThat((String) pending.get("token_ciphertext")).isNotNull().doesNotContain(accessToken);

            // 상태 조회와 GET 실행 요청은 호출하지 않는다. 상태에는 token·form이 없다.
            HttpResponse<String> status = control(server, "GET", "/revocation");
            assertThat(status.body()).doesNotContain(accessToken, "token");
            assertThat(JSON.readValue(status.body(), Map.class))
                    .containsOnlyKeys("enabled", "requestCount", "paths")
                    .containsEntry("enabled", true)
                    .containsEntry("requestCount", 0);
            assertThat(control(server, "GET", "/revocation/run").statusCode()).isEqualTo(405);
            assertThat(control(server, "POST", "/revocation").statusCode()).isEqualTo(405);
            assertThat(server.revocationRequests()).isEmpty();

            HttpResponse<String> run = control(server, "POST", "/revocation/run");
            assertThat(run.statusCode()).as(run.body()).isEqualTo(200);
            assertThat(JSON.readValue(run.body(), Map.class))
                    .containsEntry("claimed", 1)
                    .containsEntry("requestCount", 1);
            assertThat(server.revocationRequests())
                    .extracting(FakeRevocationServer.Request::path, FakeRevocationServer.Request::form)
                    .containsExactly(tuple("/revoke", Map.of("token", accessToken)));
            assertThat(outboxRow(jdbc))
                    .containsEntry("status", "DONE")
                    .containsEntry("attempts", 1)
                    .containsEntry("token_ciphertext", null)
                    .containsEntry("key_version", null);
            assertThat(revocationStatus(server))
                    .containsEntry("requestCount", 1)
                    .containsEntry("paths", List.of("/revoke"));
            assertThat(control(server, "GET", "/db").body()).doesNotContain(accessToken);

            HttpResponse<String> again = control(server, "POST", "/revocation/run");
            assertThat(JSON.readValue(again.body(), Map.class)).containsEntry("claimed", 0);
            assertThat(server.revocationRequests()).hasSize(1);
        }

        assertThat(DockerClientFactory.instance()
                        .client()
                        .listContainersCmd()
                        .withShowAll(true)
                        .withLabelFilter(Map.of(OAuthDemoServer.RUN_LABEL, runId))
                        .exec())
                .isEmpty();
    }

    /** A-7 → 가짜 인가 승인 → A-8(BE로 바로). 돌아갈 FE 주소를 돌려준다. */
    private URI login(OAuthDemoServer server, Map<String, String> jar) throws Exception {
        HttpResponse<String> started =
                send(HttpRequest.newBuilder(URI.create(server.url() + "/api/v1/auth/oauth2/google")), jar);
        assertThat(started.statusCode()).isEqualTo(302);
        URI decided = approve(server, location(started));
        return location(send(HttpRequest.newBuilder(backend(server, decided)), jar));
    }

    /** 가짜 인가 화면의 "계속"(같은 계정, 검증 이메일, 방금 로그인). 화면을 연 초를 넘겨 auth_time이 M-15보다 늦다. */
    private URI approve(OAuthDemoServer server, URI authorize) throws Exception {
        assertThat(authorize.toString())
                .startsWith(server.provider().uri("/authorize").toString());
        Map<String, String> query = UriComponentsBuilder.fromUri(authorize)
                .build(true)
                .getQueryParams()
                .toSingleValueMap();
        long shownAt = server.provider().clock().instant().getEpochSecond();
        return location(get(
                server.provider()
                        .uri("/decide?action=approve&sub=demo-sub&email=demo%40example.test&verified=true"
                                + "&auth_time=fresh&shown_at=" + shownAt
                                + "&client_id=" + query.get("client_id") + "&redirect_uri="
                                + query.get("redirect_uri") + "&state=" + query.get("state") + "&nonce="
                                + query.get("nonce")),
                null));
    }

    /** 브라우저에서는 FE 개발 프록시를 지나는 콜백 주소를 BE로 바로 보낸다. */
    private static URI backend(OAuthDemoServer server, URI viaFe) {
        return URI.create(server.url() + viaFe.getRawPath() + "?" + viaFe.getRawQuery());
    }

    private HttpResponse<String> post(
            OAuthDemoServer server, String path, String bearer, String json, Map<String, String> jar) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server.url() + path))
                .header("Origin", FE)
                .POST(json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (json != null) {
            request.header("Content-Type", "application/json");
        }
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return send(request, jar);
    }

    /** 쿠키 상자: 받은 Set-Cookie를 이름별로 모아(Max-Age=0이면 뺀다) 다음 요청에 싣는다. 경로·도메인은 따지지 않는다. */
    private HttpResponse<String> send(HttpRequest.Builder request, Map<String, String> jar) throws Exception {
        if (!jar.isEmpty()) {
            request.header("Cookie", String.join("; ", jar.values()));
        }
        HttpResponse<String> response =
                http.send(request.timeout(REQUEST_TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
        for (String header : response.headers().allValues("Set-Cookie")) {
            String pair = header.split(";", 2)[0];
            String name = pair.split("=", 2)[0];
            if (header.contains("Max-Age=0")) {
                jar.remove(name);
            } else {
                jar.put(name, pair);
            }
        }
        return response;
    }

    private HttpResponse<String> control(OAuthDemoServer server, String method, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(server.provider().uri(path))
                        .timeout(REQUEST_TIMEOUT)
                        .method(method, HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> revocationStatus(OAuthDemoServer server) throws Exception {
        HttpResponse<String> status = control(server, "GET", "/revocation");
        assertThat(status.statusCode()).isEqualTo(200);
        return JSON.readValue(status.body(), Map.class);
    }

    private static Map<String, Object> outboxRow(JdbcTemplate jdbc) {
        return jdbc.queryForMap("SELECT provider, status, attempts, token_ciphertext, key_version"
                + " FROM provider_revocation_outbox");
    }

    private HttpResponse<String> get(URI uri, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET();
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI location(HttpResponse<?> response) {
        return URI.create(response.headers().firstValue("Location").orElseThrow());
    }

    private static String cookie(HttpResponse<?> response, String name) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .findFirst()
                .orElseThrow()
                .split(";", 2)[0];
    }
}
