package com.agrihungry.notification.stream;

import static com.agrihungry.notification.stream.SseTestClient.EOF;
import static com.agrihungry.notification.stream.SseTestClient.SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.oauth.OAuthConfig;
import com.agrihungry.auth.oauth.ProviderEndpoints;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.token.AccessTokenService;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-27 소셜 탈퇴(M-15 → M-16 → M-17 → M-6 {@code reauthToken})가 기존 N-5 주기 재확인으로 그 회원의 모든 세션 스트림을
 * 닫는지 실제 Tomcat(임의 포트)·실제 TCP·MySQL·Redis(Testcontainers)로 검증한다. 제공자만 loopback 가짜
 * ({@link FakeOidcProvider}, 실제 RS256 서명·JWKS 검증)이고 아래 자격 증명은 가짜다. 실제 Google·네이버에는 접속하지 않는다.
 * 거부·재사용 경로는 {@code WithdrawalReauthIntegrationTest}(MockMvc)가 맡는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    MutableClockConfig.class,
    SocialWithdrawalStreamIntegrationTest.Providers.class
})
@ActiveProfiles("test")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.oauth.fe-callback-url=https://app.example.test/oauth/callback",
            "app.oauth.callback-base-url=http://localhost:8080",
            "app.oauth.google.enabled=true",
            "app.oauth.google.client-id=fake-google-client",
            "app.oauth.google.client-secret=fake-google-secret",
            "app.oauth.withdrawal-reauth.enabled=true",
            "app.oauth.withdrawal-reauth.fe-callback-url=https://app.example.test/withdrawal/reauth"
        })
class SocialWithdrawalStreamIntegrationTest {

    private static final FakeOidcProvider FAKE = new FakeOidcProvider();
    private static final String ISSUER = "https://issuer.example.test";
    private static final String CLIENT_ID = "fake-google-client";
    private static final String CODE = "fake-authorization-code";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String SUBJECT = "google-sub-sse";
    private static final Duration PROMPT = Duration.ofSeconds(5);
    /** N-5 revalidate 5s + tick 1s + 여유. {@code NotificationStreamHttpIntegrationTest}와 같은 상한. */
    private static final Duration REVOCATION_BOUND = Duration.ofSeconds(8);

    @TestConfiguration(proxyBeanMethods = false)
    static class Providers {

        @Bean
        @Primary
        OAuthConfig.Endpoints fakeEndpoints() {
            ProviderEndpoints google = new ProviderEndpoints(
                    FAKE.uri("/authorize"), FAKE.uri("/token"), FAKE.uri("/jwks"), null, Set.of(ISSUER));
            ProviderEndpoints naver = new ProviderEndpoints(
                    FAKE.uri("/authorize"),
                    FAKE.uri("/token"),
                    FAKE.uri("/jwks"),
                    FAKE.uri("/userinfo"),
                    Set.of(ISSUER));
            return new OAuthConfig.Endpoints(google, naver);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    @Autowired
    private NotificationStreams streams;

    @Autowired
    private ApplicationContext context;

    /** 쿠키·Origin을 직접 다루는 OAuth·재인증용 클라이언트. 리다이렉트는 따라가지 않는다(기본값 NEVER). */
    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private SseTestClient client;

    @AfterAll
    static void stopProvider() {
        FAKE.close();
    }

    @BeforeEach
    void setUp() {
        FAKE.reset();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
        client = new SseTestClient("http://localhost:" + port);
    }

    @AfterEach
    void tearDown() {
        // 남은 연결을 비운다.
        streams.stop();
        client.close();
        http.shutdownNow();
        deleteRows();
        streams.start();
    }

    @Test
    @DisplayName("소셜 전용 회원이 Google 재인증으로 M-6 204: 같은 회원 두 세션의 N-5가 상한 안에 모두 닫히고 두 token 재연결은 401, 다른 회원 스트림은 유지·신호 수신")
    void socialWithdrawalClosesEverySessionStream() throws Exception {
        long farmer = socialMember("farmer@example.com", "farmer1");
        long carol = SseTestClient.member(jdbc, passwordEncoder, "carol@example.com", "carol3");
        SseTestClient.member(jdbc, passwordEncoder, "alice@example.com", "alice1");

        String sessionA = loginGoogle();
        String sessionB = loginGoogle();
        assertThat(sid(sessionA)).isNotBlank().isNotEqualTo(sid(sessionB));
        SseTestClient.Stream streamA = connected(sessionA);
        SseTestClient.Stream streamB = connected(sessionB);
        SseTestClient.Stream control = connected(client.login("carol@example.com"));

        String reauthToken = reauthenticate(sessionA);
        HttpResponse<String> withdrawn = client.send(
                "POST",
                "/api/v1/members/me/withdrawal",
                sessionA,
                "{\"agreed\":true,\"reauthToken\":\"" + reauthToken + "\"}");
        long deadline = System.nanoTime() + REVOCATION_BOUND.toNanos();

        assertThat(withdrawn.statusCode()).as(withdrawn.body()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, farmer))
                .isEqualTo("WITHDRAWN");
        // SCRUM-27 3단계 기본 꺼짐: 실제 HTTP 재인증·탈퇴에서도 token을 보관하지 않고(암호화 빈 없음) 폐기 기록을 만들지 않는다.
        assertThat(context.getBeanProvider(ProviderTokenCipher.class).getIfAvailable())
                .isNull();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", Long.class, farmer))
                .isZero();
        // 두 세션 모두 M-6 응답 시각부터 같은 상한 안에 닫힌다(즉시 종료가 아니라 주기 재확인).
        assertThat(streamA.next(remaining(deadline))).isEqualTo(EOF);
        assertThat(streamB.next(remaining(deadline))).isEqualTo(EOF);
        // 두 번째 next가 이미 쌓인 EOF를 Duration.ZERO로 꺼냈더라도 상한을 넘겼다면 실패한다.
        assertThat(System.nanoTime()).isLessThanOrEqualTo(deadline);

        assertThat(follow(client.login("alice@example.com"), carol)).isEqualTo(201);
        assertThat(control.next(PROMPT)).isEqualTo(SIGNAL);

        for (String revoked : List.of(sessionA, sessionB)) {
            SseTestClient.Stream reconnect = client.open(revoked);
            assertThat(reconnect.response.statusCode()).isEqualTo(401);
            assertThat(reconnect.response.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
            assertThat(reconnect.next(PROMPT)).contains("\"code\":\"AUTH_UNAUTHORIZED\"");
        }
    }

    // ---- 도우미 ----

    private SseTestClient.Stream connected(String token) throws Exception {
        SseTestClient.Stream stream = client.open(token);
        assertThat(stream.response.statusCode()).isEqualTo(200);
        assertThat(stream.next(PROMPT)).isEqualTo(SIGNAL);
        return stream;
    }

    private int follow(String token, long target) throws Exception {
        return client.send("POST", "/api/v1/members/" + target + "/followers", token, null)
                .statusCode();
    }

    /** A-7 → A-8 SUCCESS → A-5. 호출마다 새 세션(sid)이다. */
    private String loginGoogle() throws Exception {
        HttpResponse<String> started =
                exchange(request("/api/v1/auth/oauth2/google").GET());
        assertThat(started.statusCode()).isEqualTo(302);
        Map<String, String> query =
                query(started.headers().firstValue("Location").orElseThrow());
        FAKE.respondIdToken(FAKE.sign(idToken(query.get("nonce")).build()));

        String path = "/api/v1/auth/oauth2/google/callback?code=" + CODE + "&state=" + query.get("state");
        HttpResponse<String> callback = exchange(request(path)
                .header("Cookie", cookie(started, "oauth_state_google"))
                .GET());
        assertThat(callback.statusCode()).isEqualTo(302);
        assertThat(callback.headers().firstValue("Location"))
                .hasValue("https://app.example.test/oauth/callback?status=SUCCESS");

        HttpResponse<String> refreshed = exchange(request("/api/v1/auth/refresh")
                .header("Cookie", cookie(callback, "refresh_token"))
                .header("Origin", ORIGIN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")));
        assertThat(refreshed.statusCode()).as(refreshed.body()).isEqualTo(200);
        return JsonPath.read(refreshed.body(), "$.accessToken");
    }

    /** M-15 → (가짜 Google, 새 auth_time) → M-16 SUCCESS → M-17 {}. 반환값은 M-17 응답의 reauthToken. */
    private String reauthenticate(String token) throws Exception {
        HttpResponse<String> started = exchange(request("/api/v1/auth/oauth2/google/reauth")
                .header("Authorization", "Bearer " + token)
                .header("Origin", ORIGIN)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(started.statusCode()).as(started.body()).isEqualTo(200);
        String authorizationUrl = JsonPath.read(started.body(), "$.authorizationUrl");
        assertThat(authorizationUrl).startsWith(FAKE.uri("/authorize").toString());
        Map<String, String> query = query(authorizationUrl);
        assertThat(query).containsEntry("max_age", "0");

        // 새 로그인: 시작 초를 지나도록 시계를 1초 움직인 뒤 그 현재 초를 auth_time으로 쓴다.
        clock.advance(Duration.ofSeconds(1));
        FAKE.respondIdToken(FAKE.sign(idToken(query.get("nonce"))
                .claim("auth_time", clock.instant().getEpochSecond())
                .build()));
        String path = "/api/v1/auth/oauth2/google/reauth/callback?code=" + CODE + "&state=" + query.get("state");
        HttpResponse<String> callback = exchange(request(path)
                .header("Cookie", cookie(started, "withdrawal_reauth_state_google"))
                .GET());
        assertThat(callback.statusCode()).isEqualTo(302);
        assertThat(callback.headers().firstValue("Location"))
                .hasValue("https://app.example.test/withdrawal/reauth?status=SUCCESS");
        assertNoTokenFields("auth:withdrawal-reauth:pending:*");

        HttpResponse<String> verified = exchange(request("/api/v1/members/me/withdrawal-verifications")
                .header("Authorization", "Bearer " + token)
                .header("Origin", ORIGIN)
                .header("Cookie", cookie(callback, "withdrawal_reauth"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")));
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.body(), "$.reauthToken");
        assertThat(reauthToken).hasSize(43);
        assertNoTokenFields("auth:withdrawal-reauth:proof:*");
        return reauthToken;
    }

    /** 폐기 캡처가 꺼져 있으면(기본) 확인 기록·증명에 token 필드가 없다(이전과 같은 모양). */
    private void assertNoTokenFields(String pattern) {
        assertThat(redis.keys(pattern))
                .isNotEmpty()
                .allSatisfy(key -> assertThat(redis.opsForHash().keys(key))
                        .contains("member", "provider", "subject")
                        .doesNotContain("tokenCipher", "tokenReceivedAt"));
    }

    private HttpRequest.Builder request(String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .timeout(Duration.ofSeconds(45));
    }

    private HttpResponse<String> exchange(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** URL에 있는 그대로(인코딩된 채)의 query 값. 다시 query에 붙일 때 재인코딩하지 않는다. */
    private static Map<String, String> query(String url) {
        return UriComponentsBuilder.fromUriString(url)
                .build(true)
                .getQueryParams()
                .toSingleValueMap();
    }

    /** 응답이 심은 쿠키를 {@code name=value}로. 삭제 쿠키(Max-Age=0)는 받지 않는다. */
    private static String cookie(HttpResponse<?> response, String name) {
        String header = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Set-Cookie " + name + " 없음"));
        assertThat(header).doesNotContain("Max-Age=0");
        return header.split(";", 2)[0];
    }

    private JWTClaimsSet.Builder idToken(String nonce) {
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(CLIENT_ID)
                .subject(SUBJECT)
                .issueTime(Date.from(clock.instant()))
                .expirationTime(Date.from(clock.instant().plus(Duration.ofMinutes(5))))
                .claim("nonce", nonce);
    }

    private static String sid(String accessToken) throws Exception {
        return SignedJWT.parse(accessToken).getJWTClaimsSet().getStringClaim(AccessTokenService.CLAIM_SID);
    }

    private static Duration remaining(long deadlineNanos) {
        return Duration.ofNanos(Math.max(0, deadlineNanos - System.nanoTime()));
    }

    /** 비밀번호 없는 Google 연결 회원. */
    private long socialMember(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                nickname);
        long id = jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, created_at, updated_at)"
                        + " VALUES (?, 'GOOGLE', ?, NOW(6), NOW(6))",
                id,
                SUBJECT);
        return id;
    }

    private void deleteRows() {
        for (String table : List.of(
                "notification",
                "post_like",
                "follow",
                "member_signup_consent",
                "social_account",
                "profile_image_cleanup",
                "auth_session_cleanup",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }
}
