package com.agrihungry.auth.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.support.AuthTestController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 시연 서버를 임의 포트에 띄워 가짜 인가 화면을 거친 Google 최초 로그인 → A-9를 HTTP로 본다. */
@Testcontainers(disabledWithoutDocker = true)
class OAuthDemoServerIntegrationTest {

    private static final String FE = "http://localhost:5173";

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
