package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.oauth.OAuthConfig;
import com.agrihungry.auth.oauth.ProviderEndpoints;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W11(SCRUM-25) A-7·A-8 HTTP 흐름을 실제 MySQL·Redis(Testcontainers)와 loopback 가짜 제공자로 검증한다. ID 토큰은 실제 RS256 서명·JWKS 검증을 거친다. 실제 제공자에는
 * 접속하지 않으며 아래 자격 증명은 가짜다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class, OAuthCallbackIntegrationTest.Providers.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(
        properties = {
            "app.oauth.fe-callback-url=https://app.example.test/oauth/callback",
            "app.oauth.callback-base-url=http://localhost:8080",
            "app.oauth.google.enabled=true",
            "app.oauth.google.client-id=fake-google-client",
            "app.oauth.google.client-secret=fake-google-secret",
            "app.oauth.naver.enabled=true",
            "app.oauth.naver.client-id=fake-naver-client",
            "app.oauth.naver.client-secret=fake-naver-secret"
        })
class OAuthCallbackIntegrationTest {

    private static final FakeOidcProvider FAKE = new FakeOidcProvider();
    private static final String ISSUER = "https://issuer.example.test";
    private static final String SCHEMELESS_ISSUER = "issuer.example.test";
    private static final String FE = "https://app.example.test/oauth/callback?status=";
    private static final String CODE = "fake-authorization-code";

    @TestConfiguration(proxyBeanMethods = false)
    static class Providers {

        @Bean
        @Primary
        OAuthConfig.Endpoints fakeEndpoints() {
            ProviderEndpoints google = new ProviderEndpoints(
                    FAKE.uri("/authorize"),
                    FAKE.uri("/token"),
                    FAKE.uri("/jwks"),
                    null,
                    Set.of(ISSUER, SCHEMELESS_ISSUER));
            ProviderEndpoints naver = new ProviderEndpoints(
                    FAKE.uri("/authorize"),
                    FAKE.uri("/token"),
                    FAKE.uri("/jwks"),
                    FAKE.uri("/userinfo"),
                    Set.of(ISSUER));
            return new OAuthConfig.Endpoints(google, naver);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MutableClock clock;

    @Autowired
    private SocialSignupProofStore proofs;

    @MockitoSpyBean
    private OAuthStateStore states;

    @AfterAll
    static void stopProvider() {
        FAKE.close();
    }

    @BeforeEach
    void setUp() {
        clock.reset();
        FAKE.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
    }

    @AfterEach
    void tearDown() {
        reset(states);
        deleteRows();
    }

    // ---- A-7 ----

    @Test
    @DisplayName("A-7: 시도마다 새 state·nonce·PKCE로 제공자에 302하고 브라우저 쿠키를 심는다")
    void startRedirectsWithFreshValues() throws Exception {
        Flow first = start("google");
        Flow second = start("google");

        assertThat(first.query)
                .containsEntry("response_type", "code")
                .containsEntry("client_id", "fake-google-client")
                .containsEntry("scope", "openid%20email")
                .containsEntry("code_challenge_method", "S256");
        assertThat(first.query.get("redirect_uri"))
                .contains("localhost")
                .contains("google")
                .endsWith("callback");
        for (String name : List.of("state", "nonce", "code_challenge")) {
            assertThat(first.query.get(name)).hasSize(43).isNotEqualTo(second.query.get(name));
        }
        assertThat(first.response.getHeader("Cache-Control")).contains("no-store");
        assertThat(first.response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(first.response.getHeaders("Set-Cookie"))
                .singleElement()
                .asString()
                .startsWith("oauth_state_google=")
                .contains("HttpOnly", "SameSite=Lax", "Path=/", "Max-Age=600")
                .doesNotContain("Domain", first.query.get("state"));
        assertThat(start("naver").query).containsEntry("scope", "openid");
    }

    @Test
    @DisplayName("A-7·A-8: 지원하지 않는 제공자는 400 UNSUPPORTED_PROVIDER다")
    void unknownProvider() throws Exception {
        for (String path : List.of("kakao", "Google", "kakao/callback?state=x&code=y")) {
            MockHttpServletResponse response = send(get("/api/v1/auth/oauth2/" + path));

            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(response.getContentAsString()).contains("\"code\":\"UNSUPPORTED_PROVIDER\"");
        }
        assertThat(redis.keys("auth:oauth:*")).isEmpty();
    }

    @Test
    @DisplayName("A-7: IP당 분당 30회를 넘으면 429이고 시도를 더 만들지 않는다")
    void startIsRateLimited() throws Exception {
        for (int i = 0; i < AuthRateLimiter.OAUTH_START_IP_LIMIT; i++) {
            start("google");
        }

        MockHttpServletResponse response = send(get("/api/v1/auth/oauth2/google"));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isNotBlank();
        assertThat(redis.keys("auth:oauth:state:*")).hasSize(AuthRateLimiter.OAUTH_START_IP_LIMIT);
    }

    // ---- A-8: 분기 ----

    @Test
    @DisplayName("A-8 Google SUCCESS: PKCE·secret으로 교환하고 refresh 쿠키만 주며 A-5가 이어진다")
    void googleSuccess(CapturedOutput output) throws Exception {
        link(member("farmer@example.com", "farmer1"), SocialProvider.GOOGLE, "google-sub-1");
        Flow flow = start("google");
        String idToken = FAKE.sign(claims(flow, "fake-google-client", "google-sub-1"));
        FAKE.respondIdToken(idToken);

        MockHttpServletResponse response = callback(flow);

        assertRedirect(response, "SUCCESS");
        Map<String, String> sent = FAKE.tokenRequests.getFirst();
        assertThat(sent)
                .containsEntry("grant_type", "authorization_code")
                .containsEntry("code", CODE)
                .containsEntry("client_id", "fake-google-client")
                .containsEntry("client_secret", "fake-google-secret")
                .containsEntry("redirect_uri", "http://localhost:8080/api/v1/auth/oauth2/google/callback");
        assertThat(OAuthStateStore.codeChallenge(sent.get("code_verifier")))
                .isEqualTo(flow.query.get("code_challenge"));
        Cookie refresh = response.getCookie("refresh_token");
        assertThat(refresh.getValue()).isNotBlank();
        assertThat(refresh.getPath()).isEqualTo("/api/v1/auth");
        assertThat(refresh.isHttpOnly()).isTrue();
        assertThat(response.getCookie("oauth_state_google").getMaxAge()).isZero();
        assertThat(response.getCookie("signup_proof").getMaxAge()).isZero();
        assertThat(response.getContentAsString()).isEmpty();
        assertThat(send(post("/api/v1/auth/refresh")
                                .cookie(refresh)
                                .header("Origin", "http://localhost:5173")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .getStatus())
                .isEqualTo(200);
        assertThat(output.getAll())
                .doesNotContain(CODE, idToken, "fake-google-secret", "fake-access-token", refresh.getValue())
                .doesNotContain(flow.query.get("state"), sent.get("code_verifier"));
    }

    @Test
    @DisplayName("A-8 Google: 검증 이메일은 NEED_PROFILE(증명 쿠키), 미검증은 NEED_EMAIL_VERIFICATION, 같은 이메일은 EMAIL_CONFLICT")
    void googleBranches() throws Exception {
        Flow fresh = start("google");
        MockHttpServletResponse needProfile =
                complete(fresh, c -> c.claim("email", "new@example.com").claim("email_verified", true));

        assertRedirect(needProfile, "NEED_PROFILE");
        Cookie proof = needProfile.getCookie("signup_proof");
        assertThat(proof.isHttpOnly()).isTrue();
        assertThat(proof.getMaxAge()).isEqualTo(600);
        assertThat(needProfile.getRedirectedUrl()).doesNotContain(proof.getValue());
        assertThat(needProfile.getCookie("refresh_token")).isNull();
        assertThat(proofs.consume(proof.getValue())).hasValueSatisfying(found -> {
            assertThat(found.provider()).isEqualTo(SocialProvider.GOOGLE);
            assertThat(found.subject()).isEqualTo("subject-1");
            assertThat(found.email()).isEqualTo("new@example.com");
        });

        for (Object unverified : new Object[] {false, "false", null, 1}) {
            MockHttpServletResponse response = complete(
                    start("google"), c -> c.claim("email", "new@example.com").claim("email_verified", unverified));
            assertRedirect(response, "NEED_EMAIL_VERIFICATION");
        }

        // Google 문서가 인정하는 scheme 없는 iss도 검증을 통과한다.
        assertRedirect(complete(start("google"), c -> c.issuer(SCHEMELESS_ISSUER)), "NEED_EMAIL_VERIFICATION");

        member("taken@example.com", "taken1");
        MockHttpServletResponse conflict = complete(
                start("google"), c -> c.claim("email", "taken@example.com").claim("email_verified", true));
        assertRedirect(conflict, "EMAIL_CONFLICT");
        assertThat(conflict.getCookie("refresh_token")).isNull();
        assertThat(conflict.getCookie("signup_proof").getMaxAge()).isZero();
        assertThat(count("social_account")).isZero();
    }

    @Test
    @DisplayName("A-8 Naver: 식별자는 프로필 API의 id이고 이메일은 항상 미검증이다")
    void naverUsesUserInfo() throws Exception {
        link(member("naver@example.com", "naver1"), SocialProvider.NAVER, "naver-profile-id");
        FAKE.respondUserInfo(profile("00", "naver-profile-id", "naver@example.com"));
        Flow linked = start("naver");
        FAKE.respondIdToken(FAKE.sign(claims(linked, "fake-naver-client", "different-oidc-sub")));

        assertRedirect(callback(linked), "SUCCESS");
        assertThat(FAKE.userInfoAuthorizations).containsExactly("Bearer fake-access-token");

        FAKE.respondUserInfo(profile("00", "unknown-id", "someone@example.com"));
        Flow unknown = start("naver");
        FAKE.respondIdToken(FAKE.sign(claims(unknown, "fake-naver-client", "different-oidc-sub")));
        MockHttpServletResponse response = callback(unknown);
        assertRedirect(response, "NEED_EMAIL_VERIFICATION");
        assertThat(response.getCookie("signup_proof").getMaxAge()).isZero();

        for (Map<String, Object> bad : List.of(
                profile("024", "naver-profile-id", null),
                Map.<String, Object>of("resultcode", "00"),
                Map.<String, Object>of("resultcode", "00", "response", Map.of("id", 12345)))) {
            FAKE.respondUserInfo(bad);
            Flow flow = start("naver");
            FAKE.respondIdToken(FAKE.sign(claims(flow, "fake-naver-client", "different-oidc-sub")));
            assertRedirect(callback(flow), "FAILED");
        }
    }

    // ---- A-8: 거부 ----

    @Test
    @DisplayName("A-8 state: 불일치·누락·중복은 교환 전에 FAILED이고, 남의 요청은 진행 중인 시도를 태우지 않는다")
    void stateIsBoundAndSingleUse() throws Exception {
        link(member("farmer@example.com", "farmer1"), SocialProvider.GOOGLE, "subject-1");
        Flow flow = start("google");
        Flow other = start("google");
        FAKE.respondIdToken(FAKE.sign(claims(flow, "fake-google-client", "subject-1")));
        String state = flow.query.get("state");
        String path = "/api/v1/auth/oauth2/google/callback";

        List<MockHttpServletRequestBuilder> rejected = List.of(
                get(path).param("code", CODE).cookie(flow.cookie),
                get(path).param("code", CODE).param("state", "x".repeat(43)).cookie(flow.cookie),
                get(path).param("code", CODE).param("state", state),
                get(path).param("code", CODE).param("state", state).cookie(other.cookie),
                get(path).param("code", CODE).param("state", state).cookie(flow.cookie, other.cookie),
                get(path).param("code", CODE).param("state", state, state).cookie(flow.cookie),
                get(path).param("code", CODE, CODE).param("state", state).cookie(flow.cookie),
                get(path)
                        .param("code", CODE)
                        .param("state", state)
                        .param("x", "1", "2")
                        .cookie(flow.cookie),
                // 다른 제공자의 콜백에 같은 값을 그 제공자의 쿠키 이름으로 보내도 거부한다.
                get("/api/v1/auth/oauth2/naver/callback")
                        .param("code", CODE)
                        .param("state", state)
                        .cookie(new Cookie("oauth_state_naver", flow.cookie.getValue())));
        for (MockHttpServletRequestBuilder request : rejected) {
            MockHttpServletResponse response = send(request);
            assertRedirect(response, "FAILED");
            assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        }
        assertThat(FAKE.tokenRequests).isEmpty();

        assertRedirect(callback(flow), "SUCCESS");
        assertRedirect(callback(flow), "FAILED");
        assertThat(FAKE.tokenRequests).hasSize(1);
    }

    @Test
    @DisplayName("A-8: 만료한 시도, 취소, code 없음, 다른 iss는 교환하지 않는다. 소비한 시도는 다시 쓸 수 없다")
    void expiredCancelledAndMalformed() throws Exception {
        Flow expired = start("google");
        clock.advance(OAuthStateStore.STATE_TTL);
        assertRedirect(callback(expired), "FAILED");

        Flow cancelled = start("google");
        MockHttpServletResponse response = send(callbackRequest(cancelled).param("error", "access_denied"));
        assertRedirect(response, "FAILED");
        assertThat(response.getCookie("oauth_state_google").getMaxAge()).isZero();
        assertRedirect(callback(cancelled), "FAILED");

        Flow noCode = start("google");
        assertRedirect(
                send(get("/api/v1/auth/oauth2/google/callback")
                        .param("state", noCode.query.get("state"))
                        .cookie(noCode.cookie)),
                "FAILED");

        Flow wrongIssuer = start("google");
        assertRedirect(send(callbackRequest(wrongIssuer).param("iss", "https://evil.example.test")), "FAILED");
        assertThat(FAKE.tokenRequests).isEmpty();
    }

    @Test
    @DisplayName("A-8 ID 토큰: 서명·iss·aud·azp·exp·nonce·sub가 틀리면 FAILED이고 세션·증명이 없다")
    void invalidIdTokens() throws Exception {
        link(member("farmer@example.com", "farmer1"), SocialProvider.GOOGLE, "subject-1");
        List<Consumer<JWTClaimsSet.Builder>> broken = List.of(
                c -> c.issuer("https://evil.example.test"),
                c -> c.audience("someone-else"),
                c -> c.audience(List.of("fake-google-client", "someone-else")),
                c -> c.claim("azp", "someone-else"),
                c -> c.expirationTime(Date.from(clock.instant().minusSeconds(120))),
                c -> c.expirationTime(null),
                c -> c.claim("nonce", "another-nonce"),
                c -> c.claim("nonce", null),
                c -> c.subject(null));
        for (Consumer<JWTClaimsSet.Builder> change : broken) {
            assertRejectedToken(complete(start("google"), change));
        }

        Flow forged = start("google");
        FAKE.respondIdToken(FAKE.signWithUnknownKey(claims(forged, "fake-google-client", "subject-1")));
        assertRejectedToken(callback(forged));
        assertThat(redis.keys("auth:social-signup:*")).isEmpty();
    }

    @Test
    @DisplayName("A-8: 토큰 endpoint 오류·redirect·형식 오류와 state 저장소 장애는 FAILED다")
    void providerAndStoreFailures() throws Exception {
        for (int status : new int[] {302, 400, 500}) {
            Flow flow = start("google");
            FAKE.respondToken(status, Map.of("error", "invalid_grant"));
            assertRedirect(callback(flow), "FAILED");
        }
        for (Map<String, Object> body : List.of(
                Map.<String, Object>of("error", "invalid_request"),
                Map.<String, Object>of("access_token", "a"),
                Map.<String, Object>of("access_token", "a", "id_token", "not-a-jwt"))) {
            Flow flow = start("google");
            FAKE.respondToken(200, body);
            assertRedirect(callback(flow), "FAILED");
        }
        assertThat(FAKE.userInfoAuthorizations).isEmpty();

        Flow flow = start("google");
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(states)
                .consume(any(), any(), any());
        MockHttpServletResponse response = callback(flow);
        assertRedirect(response, "FAILED");
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
    }

    // ---- 도우미 ----

    private record Flow(MockHttpServletResponse response, String provider, Map<String, String> query, Cookie cookie) {}

    private Flow start(String provider) throws Exception {
        MockHttpServletResponse response = send(get("/api/v1/auth/oauth2/" + provider));
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl())
                .startsWith(FAKE.uri("/authorize").toString());
        Map<String, String> query = new LinkedHashMap<>(UriComponentsBuilder.fromUriString(response.getRedirectedUrl())
                .build(true)
                .getQueryParams()
                .toSingleValueMap());
        return new Flow(response, provider, query, response.getCookie("oauth_state_" + provider));
    }

    private MockHttpServletRequestBuilder callbackRequest(Flow flow) {
        return get("/api/v1/auth/oauth2/" + flow.provider + "/callback")
                .param("code", CODE)
                .param("state", flow.query.get("state"))
                .cookie(flow.cookie);
    }

    private MockHttpServletResponse callback(Flow flow) throws Exception {
        return send(callbackRequest(flow));
    }

    private MockHttpServletResponse complete(Flow flow, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder(claims(flow, "fake-google-client", "subject-1"));
        change.accept(builder);
        FAKE.respondIdToken(FAKE.sign(builder.build()));
        return callback(flow);
    }

    private JWTClaimsSet claims(Flow flow, String audience, String subject) {
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(audience)
                .subject(subject)
                .issueTime(Date.from(clock.instant()))
                .expirationTime(Date.from(clock.instant().plus(Duration.ofMinutes(5))))
                .claim("nonce", flow.query.get("nonce"))
                .build();
    }

    private static Map<String, Object> profile(String resultCode, String id, String email) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        if (email != null) {
            response.put("email", email);
        }
        return Map.of("resultcode", resultCode, "message", "success", "response", response);
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static void assertRedirect(MockHttpServletResponse response, String status) {
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).isEqualTo(FE + status);
    }

    private static void assertRejectedToken(MockHttpServletResponse response) {
        assertRedirect(response, "FAILED");
        assertThat(response.getCookie("refresh_token")).isNull();
    }

    private long member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                nickname);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
    }

    private void link(long memberId, SocialProvider provider, String subject) {
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, NOW(6), NOW(6))",
                memberId,
                provider.name(),
                subject);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM member");
    }
}
