package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.oauth.FakeRevocationServer;
import com.agrihungry.auth.oauth.OAuthConfig;
import com.agrihungry.auth.oauth.OAuthProperties;
import com.agrihungry.auth.oauth.ProviderEndpoints;
import com.agrihungry.auth.oauth.ProviderReauthentication;
import com.agrihungry.auth.oauth.ProviderRevocationOutbox;
import com.agrihungry.auth.oauth.ProviderRevocationWorker;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.oauth.ProviderTokenCustody;
import com.agrihungry.auth.service.VerifiedProviderIdentity;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.WithdrawalReauthStore;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.CapturingPasswordResetMailerConfig;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.Cookie;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-27 소셜 탈퇴 재인증 M-15 → M-16 → (M-18) → M-17 → M-6을 실제 MySQL·Redis(Testcontainers)와 loopback 가짜 제공자로 검증한다. ID 토큰은 실제 RS256
 * 서명·JWKS 검증을 거치고 메일은 메모리 대역에만 담긴다. 실제 제공자·메일 서버에는 접속하지 않으며 아래 자격 증명은 가짜다.
 *
 * <p>이 컨텍스트는 폐기 캡처(SCRUM-27 3단계, {@code app.oauth.revocation.worker.enabled=true})를 켠다. 기존 재인증 계약은 켠 상태에서도 그대로여야 하고, 새 테스트는
 * token 캡처 → 확인 기록·증명 → M-6 outbox → (테스트가 만든 loopback 작업자) 폐기를 확인한다. 앱 스케줄러는 첫 실행이 24시간 뒤라 돌지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    MutableClockConfig.class,
    CapturingPasswordResetMailerConfig.class,
    WithdrawalReauthIntegrationTest.Providers.class
})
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
            "app.oauth.naver.client-secret=fake-naver-secret",
            "app.oauth.withdrawal-reauth.enabled=true",
            "app.oauth.withdrawal-reauth.fe-callback-url=https://app.example.test/withdrawal/reauth",
            "app.oauth.signup-email.enabled=true",
            // SCRUM-27 3단계: 폐기 캡처·outbox 기록을 켠 채로 기존 재인증 계약 전체와 새 폐기 경로를 함께 확인한다. 꺼진 기본값은
            // MemberWithdrawalIntegrationTest·SocialWithdrawalStreamIntegrationTest가 확인한다. 키는 테스트 전용 값(ASCII 32바이트, JWT
            // 테스트 키와 다름).
            "app.oauth.revocation.worker.enabled=true",
            "app.oauth.revocation.keys.1=" + WithdrawalReauthIntegrationTest.REVOCATION_TEST_KEY,
            "app.oauth.revocation.active-key-version=1",
            // 앱의 작업자·스케줄러 빈은 만들어지지만(운영 주소 고정) 첫 실행이 간격(24시간) 뒤라 테스트 중 돌지 않는다. 새 설정 키 없이 기존 interval로 끈다.
            // 폐기 호출은 테스트가 같은 암호화 빈과 loopback 클라이언트로 만든 작업자로만 확인한다.
            "app.oauth.revocation.worker.interval=PT24H"
        })
class WithdrawalReauthIntegrationTest {

    /** Base64("0123456789abcdef0123456789abcdef"). 테스트 전용 폐기 키. */
    static final String REVOCATION_TEST_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    private static final FakeOidcProvider FAKE = new FakeOidcProvider();
    private static final String ISSUER = "https://issuer.example.test";
    private static final String FE = "https://app.example.test/withdrawal/reauth?status=";
    private static final String CODE = "fake-authorization-code";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String VERIFY = "/api/v1/members/me/withdrawal-verifications";
    private static final String EMAIL_CODES = "/api/v1/members/me/withdrawal-verifications/email-codes";
    private static final String PENDING = "withdrawal_reauth";
    private static final String PASSWORD = "correct-horse-1";
    private static final String SIGNUP_CODES = "/api/v1/auth/oauth2/signup-email/codes";
    private static final String SIGNUP_VERIFY = "/api/v1/auth/oauth2/signup-email/verifications";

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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MutableClock clock;

    @Autowired
    private CapturingPasswordResetMailer mailer;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MemberPasswordMapper passwords;

    @MockitoSpyBean
    private WithdrawalReauthStore store;

    /** 마지막 A-5 응답의 회전된 refresh 쿠키. */
    private Cookie lastRefreshCookie;

    @MockitoSpyBean
    private MemberWithdrawalService withdrawals;

    @MockitoSpyBean
    private FollowMapper follows;

    /** 폐기 작업자 설정이 만든 유일한 암호화 빈(M-16 캡처와 작업자가 같이 쓴다). */
    @Autowired
    private ProviderTokenCipher tokenCipher;

    @Autowired
    private ProviderRevocationOutboxMapper outboxMapper;

    @Autowired
    private ProviderRevocationOutbox outbox;

    @Autowired
    private TransactionTemplate tx;

    /** loopback 가짜 폐기 endpoint. 실제 Google·네이버에는 접속하지 않는다. */
    private FakeRevocationServer revocationServer;

    @AfterAll
    static void stopProvider() {
        FAKE.close();
    }

    @BeforeEach
    void setUp() throws Exception {
        clock.reset();
        FAKE.reset();
        mailer.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
        revocationServer = new FakeRevocationServer();
    }

    @AfterEach
    void tearDown() {
        reset(store, withdrawals, follows);
        revocationServer.close();
        deleteRows();
    }

    // ---- 끝까지: Google ----

    @Test
    @DisplayName("Google 새 auth_time: M-15 → M-16 SUCCESS → M-17 {} → M-6 204. 증명은 URL·로그에 없고 기록이 남지 않는다")
    void googleFreshAuthTimeEndToEnd(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");

        Reauth flow = startReauth(token, "google");
        assertThat(flow.response.getStatus()).isEqualTo(200);
        assertThat(flow.response.getHeader("Cache-Control")).contains("no-store");
        assertThat(flow.query)
                .containsEntry("max_age", "0")
                .containsEntry("client_id", "fake-google-client")
                .containsEntry("code_challenge_method", "S256")
                .doesNotContainKey("prompt");
        assertThat(flow.query.get("redirect_uri")).endsWith("google%2Freauth%2Fcallback");
        assertThat(flow.response.getHeaders("Set-Cookie"))
                .singleElement()
                .asString()
                .startsWith("withdrawal_reauth_state_google=")
                .contains("HttpOnly", "SameSite=Lax", "Path=/", "Max-Age=600")
                .doesNotContain(flow.query.get("state"));

        MockHttpServletResponse callback = callbackGoogle(flow, "google-sub-1", fresh());

        assertRedirect(callback, "SUCCESS");
        assertThat(FAKE.tokenRequests.getLast())
                .containsEntry("redirect_uri", "http://localhost:8080/api/v1/auth/oauth2/google/reauth/callback");
        assertThat(OAuthStateStore.codeChallenge(FAKE.tokenRequests.getLast().get("code_verifier")))
                .isEqualTo(flow.query.get("code_challenge"));
        assertThat(callback.getCookie("withdrawal_reauth_state_google").getMaxAge())
                .isZero();
        Cookie pending = callback.getCookie(PENDING);
        assertThat(pending.isHttpOnly()).isTrue();
        assertThat(pending.getMaxAge()).isEqualTo(600);
        assertThat(callback.getRedirectedUrl()).doesNotContain(pending.getValue());
        assertThat(callback.getCookie("refresh_token")).isNull();

        MockHttpServletResponse verified = verify(token, "{}", pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        assertThat(verified.getHeader("Cache-Control")).contains("no-store");
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        assertThat(reauthToken).hasSize(43);
        assertThat((Integer) JsonPath.read(verified.getContentAsString(), "$.expiresIn"))
                .isEqualTo(300);
        assertThat(verified.getCookie(PENDING).getMaxAge()).isZero();

        MockHttpServletResponse withdrawn = withdraw(token, reauthToken);
        assertThat(withdrawn.getStatus()).isEqualTo(204);
        assertThat(withdrawn.getCookie("refresh_token").getMaxAge()).isZero();
        assertThat(status(id)).isEqualTo("WITHDRAWN");
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", id))
                .isZero();
        assertThat(redis.keys("auth:withdrawal-reauth:*")).isEmpty();
        assertThat(output.getAll())
                .doesNotContain(CODE, reauthToken, pending.getValue(), flow.query.get("state"))
                .doesNotContain(flow.cookie.getValue(), "google-sub-1", "fake-google-secret");
    }

    @Test
    @DisplayName("Google auth_time 경계(고정 시계): M-15와 같은 초·서버 시각보다 1초 미래는 NEED_EMAIL_CODE, 다음 초이면서 현재 이하만 SUCCESS")
    void googleAuthTimeExactBoundaries() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        long x = clock.instant().getEpochSecond() + 10;

        // M-15가 x초의 마지막 나노초에 시작 → 요청 초는 x. 시계는 움직이지 않는다.
        clock.setTo(java.time.Instant.ofEpochSecond(x, 999_999_999));
        assertRedirect(
                callbackGoogle(startReauth(token, "google"), "google-sub-1", c -> c.claim("auth_time", x)),
                "NEED_EMAIL_CODE");

        // 같은 시작 시각, 서버 시계가 x+1.0초로 넘어간 뒤: x+2(미래)는 거부, x+1은 통과.
        clock.setTo(java.time.Instant.ofEpochSecond(x, 999_999_999));
        Reauth future = startReauth(token, "google");
        clock.setTo(java.time.Instant.ofEpochSecond(x + 1));
        assertRedirect(callbackGoogle(future, "google-sub-1", c -> c.claim("auth_time", x + 2)), "NEED_EMAIL_CODE");

        clock.setTo(java.time.Instant.ofEpochSecond(x, 999_999_999));
        Reauth exact = startReauth(token, "google");
        clock.setTo(java.time.Instant.ofEpochSecond(x + 1));
        assertRedirect(callbackGoogle(exact, "google-sub-1", c -> c.claim("auth_time", x + 1)), "SUCCESS");
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("Google auth_time 없음·같은 초·요청 전·문자열·소수·미래(이전 오차 범위 포함)면 NEED_EMAIL_CODE이고, M-17 {}로는 증명이 나오지 않는다")
    void googleUnusableAuthTimeNeedsEmailCode() throws Exception {
        long id = member("farmer@example.com", "farmer1", true);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        List<Consumer<JWTClaimsSet.Builder>> unusable = List.of(
                c -> {},
                // 시작 뒤 시계가 움직이지 않았다: 같은 초는 M-15 뒤의 인증을 증명하지 못한다.
                c -> c.claim("auth_time", nowSecond()),
                c -> c.claim("auth_time", nowSecond() - 1),
                c -> c.claim("auth_time", nowSecond() + 30),
                c -> c.claim("auth_time", Long.toString(nowSecond())),
                c -> c.claim("auth_time", nowSecond() + 0.5),
                c -> c.claim("auth_time", nowSecond() + 120));
        for (Consumer<JWTClaimsSet.Builder> change : unusable) {
            MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", change);
            assertRedirect(callback, "NEED_EMAIL_CODE");
            Cookie pending = callback.getCookie(PENDING);
            assertProblem(verify(token, "{}", pending), 400, "EMAIL_CODE_INVALID");
        }
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(mailer.awaitWithdrawal(100)).isNull();
    }

    @Test
    @DisplayName("메일 대체: 검증된 회원 이메일에만 6자리 코드, 재발송 60초, 맞는 코드면 증명 → M-6 204")
    void emailFallbackEndToEnd(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", true);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        Cookie pending = needEmailCode(token);

        MockHttpServletResponse issued = emailCode(token, pending);
        assertThat(issued.getStatus()).isEqualTo(202);
        assertThat((Integer) JsonPath.read(issued.getContentAsString(), "$.expiresIn"))
                .isEqualTo(300);
        assertThat(issued.getHeaders("Set-Cookie")).isEmpty();
        CapturingPasswordResetMailer.Mail mail = mailer.awaitWithdrawal(5_000);
        assertThat(mail.email()).isEqualTo("farmer@example.com");
        assertThat(mail.code()).matches("[0-9]{6}");
        assertThat(mailer.await(50)).isNull();
        assertThat(mailer.awaitSignup(50)).isNull();

        MockHttpServletResponse tooSoon = emailCode(token, pending);
        assertProblem(tooSoon, 429, "TOO_MANY_REQUESTS");
        assertThat(tooSoon.getHeader("Retry-After")).isNotBlank();

        assertProblem(verify(token, codeBody(other(mail.code())), pending), 400, "EMAIL_CODE_INVALID");
        MockHttpServletResponse verified = verify(token, codeBody(mail.code()), pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");

        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);
        assertThat(status(id)).isEqualTo("WITHDRAWN");
        assertThat(output.getAll()).doesNotContain(mail.code(), reauthToken, "farmer@example.com");
    }

    @Test
    @DisplayName(
            "SCRUM-25→27: Google 미검증 최초 가입 A-13·A-14·A-9가 남긴 email_verified_at만으로 M-18이 그 주소에 탈퇴 메일을 보내고 M-17 코드 → M-6 204")
    void signupVerifiedEmailEnablesWithdrawalEmailFallback() throws Exception {
        // A-7 → A-8: 제공자 이메일은 미검증 주장이라 서비스 확인을 요구한다.
        MockHttpServletResponse pendingSignup = googleSignupCallback(
                "google-new-sub",
                c -> c.claim("email", "provider-claim@example.com").claim("email_verified", false));
        assertThat(pendingSignup.getStatus()).isEqualTo(302);
        assertThat(pendingSignup.getRedirectedUrl())
                .isEqualTo("https://app.example.test/oauth/callback?status=NEED_EMAIL_VERIFICATION");
        Cookie signupProof = pendingSignup.getCookie("signup_proof");

        // A-13 → A-14 → A-9: DB에 직접 쓰지 않고 실제 API만으로 회원과 확인 시각을 만든다.
        assertThat(send(signupJson(SIGNUP_CODES, "{\"email\":\"  New.User@Example.COM \"}", signupProof))
                        .getStatus())
                .isEqualTo(202);
        CapturingPasswordResetMailer.Mail signupMail = mailer.awaitSignup(5_000);
        assertThat(signupMail.email()).isEqualTo("new.user@example.com");
        clock.advance(Duration.ofSeconds(7));
        java.time.Instant verifiedAt = clock.instant();
        assertThat(send(signupJson(SIGNUP_VERIFY, codeBody(signupMail.code()), signupProof))
                        .getStatus())
                .isEqualTo(204);
        clock.advance(Duration.ofSeconds(30));
        assertThat(send(signupJson(
                                "/api/v1/auth/oauth2/signup",
                                "{\"nickname\":\"newbie1\",\"agreements\":{\"terms\":true,\"privacy\":true}}",
                                signupProof))
                        .getStatus())
                .isEqualTo(201);
        long id = jdbc.queryForObject("SELECT id FROM member WHERE email = 'new.user@example.com'", Long.class);
        java.time.LocalDateTime storedVerifiedAt = emailVerifiedAt(id);
        assertThat(storedVerifiedAt).isEqualTo(kst(verifiedAt));
        assertThat(mailer.awaitWithdrawal(50)).isNull();

        // 로그인(A-7/A-8 SUCCESS → A-5) 뒤 Google 재인증이 오래된·없는 auth_time이면 NEED_EMAIL_CODE.
        String token = loginGoogle("google-new-sub");
        MockHttpServletResponse stale = callbackGoogle(
                startReauth(token, "google"), "google-new-sub", c -> c.claim("auth_time", nowSecond() - 60));
        assertRedirect(stale, "NEED_EMAIL_CODE");
        MockHttpServletResponse missing = callbackGoogle(startReauth(token, "google"), "google-new-sub", c -> {});
        assertRedirect(missing, "NEED_EMAIL_CODE");
        Cookie pending = missing.getCookie(PENDING);

        // M-18: 서비스가 확인한 회원 이메일 정확히 그 주소로, 탈퇴 목적 메일만 나간다(제공자 주장 주소 아님).
        assertThat(emailCode(token, pending).getStatus()).isEqualTo(202);
        CapturingPasswordResetMailer.Mail withdrawalMail = mailer.awaitWithdrawal(5_000);
        assertThat(withdrawalMail.email())
                .isEqualTo(signupMail.email())
                .isEqualTo(jdbc.queryForObject("SELECT email FROM member WHERE id = ?", String.class, id))
                .isNotEqualTo("provider-claim@example.com");
        assertThat(mailer.awaitSignup(50)).isNull();
        assertThat(mailer.await(50)).isNull();

        MockHttpServletResponse verified = verify(token, codeBody(withdrawalMail.code()), pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        MockHttpServletResponse withdrawn = withdraw(token, reauthToken);
        assertThat(withdrawn.getStatus()).isEqualTo(204);
        assertThat(withdrawn.getCookie("refresh_token").getMaxAge()).isZero();
        assertThat(status(id)).isEqualTo("WITHDRAWN");
        // 탈퇴는 확인 시각을 바꾸지 않고, 세션의 refresh는 더 쓸 수 없다.
        assertThat(emailVerifiedAt(id)).isEqualTo(storedVerifiedAt);
        assertThat(send(post("/api/v1/auth/refresh")
                                .cookie(lastRefreshCookie)
                                .header("Origin", ORIGIN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .getStatus())
                .isEqualTo(401);
    }

    @Test
    @DisplayName(
            "메일 대체(2026-12-17): email_verified_at 없이 가입 때 제공자가 검증해 준 주소(provider_email)가 member.email과 같으면 그 주소로 발송, M-17 코드 → M-6 204. 확인 시각은 채우지 않는다")
    void emailFallbackToProviderVerifiedSignupAddress(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        // 저장 규칙이 달라도(대소문자·앞뒤 공백) 정규화 뒤 같으면 같은 주소다. 발송 주소는 항상 member.email이다.
        jdbc.update("UPDATE social_account SET provider_email = ? WHERE member_id = ?", "  Farmer@Example.COM ", id);
        String token = loginGoogle("google-sub-1");
        Cookie pending = needEmailCode(token);

        // 요청 본문의 주소는 받지 않는다.
        assertProblem(
                send(post(EMAIL_CODES)
                        .header("Authorization", "Bearer " + token)
                        .header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"attacker@example.com\"}")
                        .cookie(pending)),
                400,
                "INVALID_INPUT");
        assertThat(mailer.awaitWithdrawal(50)).isNull();

        assertThat(emailCode(token, pending).getStatus()).isEqualTo(202);
        CapturingPasswordResetMailer.Mail mail = mailer.awaitWithdrawal(5_000);
        assertThat(mail.email()).isEqualTo("farmer@example.com");
        assertThat(mail.code()).matches("[0-9]{6}");
        assertThat(mailer.await(50)).isNull();
        assertThat(mailer.awaitSignup(50)).isNull();

        assertProblem(verify(token, codeBody(other(mail.code())), pending), 400, "EMAIL_CODE_INVALID");
        MockHttpServletResponse verified = verify(token, codeBody(mail.code()), pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);
        assertThat(status(id)).isEqualTo("WITHDRAWN");
        assertThat(emailVerifiedAt(id)).isNull();
        assertThat(output.getAll())
                .contains("withdrawal reauth email code sent to provider-verified signup address")
                .doesNotContain(mail.code(), reauthToken, "farmer@example.com", "google-sub-1");
    }

    @Test
    @DisplayName("메일 대체: provider_email이 NULL인 연결(A-14 가입 등)은 503 REAUTH_UNAVAILABLE, 메일·코드 없음")
    void emailFallbackRefusedWhenProviderEmailIsNull() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        assertRefusedWithoutSending(id, "google-sub-1");
    }

    @Test
    @DisplayName("메일 대체: provider_email이 member.email과 다르면 503 REAUTH_UNAVAILABLE, 메일·코드 없음")
    void emailFallbackRefusedWhenProviderEmailDiffers() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        jdbc.update("UPDATE social_account SET provider_email = 'other@example.com' WHERE member_id = ?", id);
        assertRefusedWithoutSending(id, "google-sub-1");
    }

    @Test
    @DisplayName("메일 대체: 확인 기록 뒤 연결이 해제됐으면(unlinked_at) provider_email이 같아도 503 REAUTH_UNAVAILABLE, M-17도 거부")
    void emailFallbackRefusedWhenLinkWasUnlinked() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        jdbc.update("UPDATE social_account SET provider_email = 'farmer@example.com' WHERE member_id = ?", id);
        String token = loginGoogle("google-sub-1");
        Cookie pending = needEmailCode(token);
        jdbc.update("UPDATE social_account SET unlinked_at = NOW(6) WHERE member_id = ?", id);

        assertProblem(emailCode(token, pending), 503, "REAUTH_UNAVAILABLE");
        assertThat(mailer.awaitWithdrawal(200)).isNull();
        assertThat(redis.keys("auth:rl:withdrawal-email:*")).isEmpty();
        assertProblem(verify(token, codeBody("123456"), pending), 400, "EMAIL_CODE_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("메일 대체: 확인 기록의 식별자와 다른 활성 연결의 provider_email은 쓰지 않는다")
    void emailFallbackIgnoresProviderEmailOfOtherLink() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        link(id, SocialProvider.NAVER, "naver-1");
        jdbc.update(
                "UPDATE social_account SET provider_email = 'farmer@example.com' WHERE member_id = ? AND provider = 'NAVER'",
                id);
        assertRefusedWithoutSending(id, "google-sub-1");
    }

    private void assertRefusedWithoutSending(long memberId, String googleSubject) throws Exception {
        String token = loginGoogle(googleSubject);
        Cookie pending = needEmailCode(token);

        assertProblem(emailCode(token, pending), 503, "REAUTH_UNAVAILABLE");
        assertThat(mailer.awaitWithdrawal(200)).isNull();
        assertThat(redis.keys("auth:rl:withdrawal-email:*")).isEmpty();
        assertProblem(verify(token, codeBody("123456"), pending), 400, "EMAIL_CODE_INVALID");
        assertThat(status(memberId)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("메일 코드: 5번째 실패부터 429이고 맞는 코드도 거부한다. 만료 코드는 EMAIL_CODE_EXPIRED, 새 발급 뒤에는 통과한다")
    void emailCodeAttemptsAndExpiry() throws Exception {
        long id = member("farmer@example.com", "farmer1", true);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        Cookie pending = needEmailCode(token);
        assertThat(emailCode(token, pending).getStatus()).isEqualTo(202);
        String code = mailer.awaitWithdrawal(5_000).code();

        for (int i = 1; i < WithdrawalReauthStore.MAX_CODE_FAILURES; i++) {
            assertProblem(verify(token, codeBody(other(code)), pending), 400, "EMAIL_CODE_INVALID");
        }
        assertProblem(verify(token, codeBody(other(code)), pending), 429, "TOO_MANY_REQUESTS");
        assertProblem(verify(token, codeBody(code), pending), 429, "TOO_MANY_REQUESTS");

        clock.advance(WithdrawalReauthStore.RESEND_INTERVAL);
        assertThat(emailCode(token, pending).getStatus()).isEqualTo(202);
        String second = mailer.awaitWithdrawal(5_000).code();
        clock.advance(WithdrawalReauthStore.CODE_TTL);
        assertProblem(verify(token, codeBody(second), pending), 400, "EMAIL_CODE_EXPIRED");
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    // ---- 네이버 ----

    @Test
    @DisplayName("네이버: auth_type=reauthenticate로 시작하고 response.id가 연결과 같을 때만 SUCCESS. 다른 계정(남의 연결 포함)은 FAILED")
    void naverReauthenticateSameIdentity() throws Exception {
        long id = member("naver@example.com", "naver1", false);
        link(id, SocialProvider.NAVER, "naver-id");
        long other = member("other@example.com", "other1", false);
        link(other, SocialProvider.NAVER, "other-naver-id");
        String token = loginNaver("naver-id");

        Reauth flow = startReauth(token, "naver");
        assertThat(flow.query).containsEntry("auth_type", "reauthenticate").containsEntry("scope", "openid");
        assertThat(flow.query).doesNotContainKey("max_age");
        MockHttpServletResponse ok = callbackNaver(flow, "naver-id");
        assertRedirect(ok, "SUCCESS");
        assertThat(verify(token, "{}", ok.getCookie(PENDING)).getStatus()).isEqualTo(200);

        for (String wrong : List.of("other-naver-id", "unknown-naver-id")) {
            MockHttpServletResponse failed = callbackNaver(startReauth(token, "naver"), wrong);
            assertRedirect(failed, "FAILED");
            assertThat(failed.getCookie(PENDING)).isNull();
        }
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(status(other)).isEqualTo("ACTIVE");
    }

    // ---- 거부: 계정·제공자·브라우저·세션 ----

    @Test
    @DisplayName("다른 제공자·다른 Google 계정·쿠키 없음/다름/재사용은 확인 기록을 만들지 않는다")
    void wrongProviderAccountOrBrowser() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        long other = member("other@example.com", "other1", false);
        link(other, SocialProvider.GOOGLE, "google-sub-2");
        String token = loginGoogle("google-sub-1");

        assertProblem(startReauthResponse(token, "naver"), 503, "REAUTH_UNAVAILABLE");
        assertProblem(startReauthResponse(token, "kakao"), 400, "UNSUPPORTED_PROVIDER");

        assertRedirect(callbackGoogle(startReauth(token, "google"), "google-sub-2", fresh()), "FAILED");

        Reauth flow = startReauth(token, "google");
        Reauth another = startReauth(token, "google");
        int exchanges = FAKE.tokenRequests.size();
        String path = "/api/v1/auth/oauth2/google/reauth/callback";
        for (MockHttpServletRequestBuilder request : List.of(
                get(path).param("code", CODE).param("state", flow.query.get("state")),
                get(path)
                        .param("code", CODE)
                        .param("state", flow.query.get("state"))
                        .cookie(another.cookie),
                // 로그인 시도 쿠키 이름으로는 재인증 시도를 쓸 수 없다.
                get(path)
                        .param("code", CODE)
                        .param("state", flow.query.get("state"))
                        .cookie(new Cookie("oauth_state_google", flow.cookie.getValue())),
                // 로그인 콜백은 재인증 state를 모른다.
                get("/api/v1/auth/oauth2/google/callback")
                        .param("code", CODE)
                        .param("state", flow.query.get("state"))
                        .cookie(new Cookie("oauth_state_google", flow.cookie.getValue())))) {
            MockHttpServletResponse response = send(request);
            assertThat(response.getStatus()).isEqualTo(302);
            assertThat(response.getRedirectedUrl()).endsWith("status=FAILED");
            assertThat(response.getCookie(PENDING)).isNull();
        }
        assertThat(FAKE.tokenRequests).hasSize(exchanges);

        assertRedirect(callbackGoogle(flow, "google-sub-1", fresh()), "SUCCESS");
        assertRedirect(callbackGoogle(flow, "google-sub-1", fresh()), "FAILED");
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("다른 세션: 남의 확인 쿠키·증명을 쓸 수 없고 회원 상태는 그대로다. 시작한 세션이 끝나면 콜백은 FAILED다")
    void otherSessionCannotUsePendingOrProof() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        long other = member("other@example.com", "other1", false);
        link(other, SocialProvider.GOOGLE, "google-sub-2");
        String sessionA = loginGoogle("google-sub-1");
        String sessionB = loginGoogle("google-sub-1");
        String stranger = loginGoogle("google-sub-2");

        Cookie pending = callbackGoogle(startReauth(sessionA, "google"), "google-sub-1", fresh())
                .getCookie(PENDING);
        assertProblem(verify(sessionB, "{}", pending), 400, "REAUTH_TOKEN_INVALID");
        assertProblem(verify(stranger, "{}", pending), 400, "REAUTH_TOKEN_INVALID");
        assertProblem(emailCode(sessionB, pending), 400, "REAUTH_REQUIRED");

        String reauthToken = JsonPath.read(verify(sessionA, "{}", pending).getContentAsString(), "$.reauthToken");
        assertProblem(withdraw(sessionB, reauthToken), 400, "REAUTH_TOKEN_INVALID");
        assertProblem(withdraw(stranger, reauthToken), 400, "REAUTH_TOKEN_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(status(other)).isEqualTo("ACTIVE");
        // 거부는 증명을 태우지 않는다.
        assertThat(withdraw(sessionA, reauthToken).getStatus()).isEqualTo(204);

        long third = member("third@example.com", "third1", false);
        link(third, SocialProvider.GOOGLE, "google-sub-3");
        String ended = loginGoogle("google-sub-3");
        Reauth flow = startReauth(ended, "google");
        assertThat(send(post("/api/v1/auth/logout")
                                .header("Authorization", "Bearer " + ended)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .getStatus())
                .isEqualTo(204);
        MockHttpServletResponse late = callbackGoogle(flow, "google-sub-3", fresh());
        assertRedirect(late, "FAILED");
        assertThat(late.getCookie(PENDING)).isNull();
    }

    @Test
    @DisplayName("콜백 이동 뒤 복구: A-5 refresh로 받은 같은 세션의 새 access token으로 M-17·M-6이 이어진다. 응답·URL에 확인 기록·증명이 없다")
    void sameSessionRecoversAccessViaRefresh() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String original = loginGoogle("google-sub-1");
        Cookie refreshCookie = lastRefreshCookie;
        Reauth flow = startReauth(original, "google");
        assertThat(flow.response.getContentAsString()).doesNotContain(flow.cookie.getValue());

        MockHttpServletResponse callback = callbackGoogle(flow, "google-sub-1", fresh());
        assertRedirect(callback, "SUCCESS");
        Cookie pending = callback.getCookie(PENDING);

        // FE가 최상위 이동으로 메모리의 access token을 잃었다: refresh 쿠키(A-5)로 같은 sid의 새 token을 받는다.
        String recovered = refreshWith(refreshCookie);
        MockHttpServletResponse verified = verify(recovered, "{}", pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        assertThat(callback.getRedirectedUrl()).doesNotContain(pending.getValue(), reauthToken);
        assertThat(withdraw(recovered, reauthToken).getStatus()).isEqualTo(204);
        assertThat(status(id)).isEqualTo("WITHDRAWN");
    }

    // ---- 만료·재사용 ----

    @Test
    @DisplayName("만료·재사용: state 10분, 확인 기록 10분, 증명 5분이 지나면 거부하고 M-17·M-6은 한 번만 통과한다")
    void expirationAndReplay() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");

        Reauth expiredState = startReauth(token, "google");
        clock.advance(WithdrawalReauthStore.STATE_TTL);
        assertRedirect(callbackGoogle(expiredState, "google-sub-1", fresh()), "FAILED");

        Cookie stale = successPending(token);
        clock.advance(WithdrawalReauthStore.PENDING_TTL);
        assertProblem(verify(token, "{}", stale), 400, "REAUTH_REQUIRED");

        Cookie pending = successPending(token);
        String reauthToken = JsonPath.read(verify(token, "{}", pending).getContentAsString(), "$.reauthToken");
        assertProblem(verify(token, "{}", pending), 400, "REAUTH_REQUIRED");
        clock.advance(WithdrawalReauthStore.PROOF_TTL);
        assertProblem(withdraw(token, reauthToken), 400, "REAUTH_TOKEN_INVALID");
        assertProblem(withdraw(token, "x".repeat(43)), 400, "REAUTH_TOKEN_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("증명 소비 뒤 연결이 해제됐으면 잠금 안 재확인으로 REAUTH_TOKEN_INVALID이고 회원은 그대로다")
    void unlinkedIdentityIsRecheckedUnderLock() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String reauthToken =
                JsonPath.read(verify(token, "{}", successPending(token)).getContentAsString(), "$.reauthToken");
        jdbc.update("UPDATE social_account SET unlinked_at = NOW(6) WHERE member_id = ?", id);

        assertProblem(withdraw(token, reauthToken), 400, "REAUTH_TOKEN_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM auth_session_cleanup WHERE member_id = ?", id))
                .isZero();
    }

    @Test
    @DisplayName("식별자 비교는 바이트 단위다: PAD SPACE로 같아 보이는 뒤 공백·대소문자 차이는 M-6 잠금 안 재확인에서 REAUTH_TOKEN_INVALID다")
    void subjectComparedByteForByte() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        assertThat(passwords.countActiveSocialLink(id, "GOOGLE", "google-sub-1"))
                .isOne();
        assertThat(passwords.countActiveSocialLink(id, "GOOGLE", "google-sub-1 "))
                .isZero();
        assertThat(passwords.countActiveSocialLink(id, "GOOGLE", "GOOGLE-SUB-1"))
                .isZero();
        assertThat(passwords.countActiveSocialLink(id, "NAVER", "google-sub-1")).isZero();
        String token = loginGoogle("google-sub-1");

        // 합성 상황: 증명 발급 뒤 저장된 식별자가 바이트만 다른 값으로 바뀌었다(콜백은 공백 든 식별자를 받지 않는다).
        for (String stored : List.of("google-sub-1 ", "GOOGLE-SUB-1")) {
            jdbc.update("UPDATE social_account SET subject = 'google-sub-1' WHERE member_id = ?", id);
            String reauthToken =
                    JsonPath.read(verify(token, "{}", successPending(token)).getContentAsString(), "$.reauthToken");
            jdbc.update("UPDATE social_account SET subject = ? WHERE member_id = ?", stored, id);
            assertProblem(withdraw(token, reauthToken), 400, "REAUTH_TOKEN_INVALID");
            assertThat(status(id)).isEqualTo("ACTIVE");
        }
    }

    // ---- 저장소 장애 ----

    @Test
    @DisplayName("저장소 장애: 증명 소비 실패는 503이고 증명이 남는다. 소비 뒤 DB 실패는 503이고 증명은 되살리지 않으며 회원은 그대로다")
    void storageFailuresAreMapped() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String reauthToken =
                JsonPath.read(verify(token, "{}", successPending(token)).getContentAsString(), "$.reauthToken");

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(store)
                .consumeProof(any(), any());
        assertProblem(withdraw(token, reauthToken), 503, "AUTH_STATE_UNAVAILABLE");
        reset(store);
        assertThat(redis.keys("auth:withdrawal-reauth:proof:*")).hasSize(1);

        doThrow(new DataAccessResourceFailureException("db down"))
                .when(withdrawals)
                .withdraw(anyLong(), anyInt(), any(SocialProvider.class), any(), any());
        assertProblem(withdraw(token, reauthToken), 503, "AUTH_STATE_UNAVAILABLE");
        reset(withdrawals);
        assertThat(redis.keys("auth:withdrawal-reauth:proof:*")).isEmpty();
        assertProblem(withdraw(token, reauthToken), 400, "REAUTH_TOKEN_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");

        // 콜백 단계의 저장소 장애는 FAILED이고 확인 쿠키가 없다.
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(store)
                .issuePending(any(), any(), any(), anyBoolean(), any());
        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", fresh());
        assertRedirect(callback, "FAILED");
        assertThat(callback.getCookie(PENDING)).isNull();
    }

    // ---- 입력·요청 경계 ----

    @Test
    @DisplayName("요청 경계: Origin 없음 403, 인증 없음 401, 깨진 본문 400이며 어느 것도 확인 기록을 태우지 않는다")
    void requestGuards() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        Cookie pending = successPending(token);

        for (String path : List.of(VERIFY, EMAIL_CODES, "/api/v1/auth/oauth2/google/reauth")) {
            assertProblem(
                    send(post(path)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}")
                            .cookie(pending)),
                    403,
                    "AUTH_FORBIDDEN");
            assertProblem(
                    send(post(path)
                            .header("Origin", ORIGIN)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}")
                            .cookie(pending)),
                    401,
                    "AUTH_UNAUTHORIZED");
        }
        for (String body : List.of(
                "{\"code\":123456}",
                "{\"code\":\"12345\"}",
                "{\"code\":null}",
                "{\"x\":1}",
                "{\"code\":\"123456\",\"x\":1}",
                "[]",
                "")) {
            assertProblem(verify(token, body, pending), 400, "INVALID_INPUT");
        }
        // OAuth로 확인을 마친 기록에 코드를 보내도 증명이 나오지 않고 기록도 남는다.
        assertProblem(verify(token, codeBody("123456"), pending), 400, "EMAIL_CODE_INVALID");
        assertProblem(emailCode(token, pending), 400, "REAUTH_REQUIRED");
        assertProblem(verify(token, "{}"), 400, "REAUTH_REQUIRED");
        assertProblem(verify(token, "{}", pending, new Cookie(PENDING, "y".repeat(43))), 400, "REAUTH_REQUIRED");
        assertThat(verify(token, "{}", pending).getStatus()).isEqualTo(200);
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("재인증이 켜져 있어도 비밀번호 경로(M-6 password)는 그대로다")
    void passwordPathUnchanged() throws Exception {
        long id = member("pw@example.com", "pwuser", false);
        jdbc.update("UPDATE member SET password_hash = ? WHERE id = ?", passwordEncoder.encode(PASSWORD), id);
        String body = send(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"pw@example.com\",\"password\":\"" + PASSWORD + "\"}"))
                .getContentAsString();
        String token = JsonPath.read(body, "$.accessToken");

        assertProblem(
                send(withdrawRequest(token, "{\"agreed\":true,\"password\":\"wrong-password-1\"}")),
                400,
                "INVALID_CURRENT_PASSWORD");
        assertProblem(startReauthResponse(token, "google"), 503, "REAUTH_UNAVAILABLE");
        assertThat(send(withdrawRequest(token, "{\"agreed\":true,\"password\":\"" + PASSWORD + "\"}"))
                        .getStatus())
                .isEqualTo(204);
        assertThat(status(id)).isEqualTo("WITHDRAWN");
    }

    // ---- SCRUM-27 3단계: token 캡처 → 확인 기록·증명 → M-6 outbox ----

    @Test
    @DisplayName("폐기 캡처(Google): 연결 일치 뒤 access token을 암호화해 확인 기록→증명→M-6 PENDING 행으로 옮긴다. 수령 시각은 M-16 값 그대로이고 원문은"
            + " Redis·DB·로그·전달 객체에 없다")
    void googleCaptureCarriesEncryptedTokenToPendingRow(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String raw = rawToken();

        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", fresh(), raw);
        assertRedirect(callback, "SUCCESS");
        long receivedAt = clock.millis();
        Cookie pending = callback.getCookie(PENDING);
        Map<Object, Object> pendingRecord = redis.<Object, Object>opsForHash().entries(pendingKey(pending));
        String ciphertext = (String) pendingRecord.get("tokenCipher");
        assertThat(ciphertext).startsWith("v1:").doesNotContain(raw);
        assertThat(pendingRecord).containsEntry("tokenReceivedAt", Long.toString(receivedAt));
        assertThat(tokenCipher.decrypt(SocialProvider.GOOGLE, id, ciphertext)).isEqualTo(raw);
        assertThat(redis.getExpire(pendingKey(pending))).isBetween(1L, WithdrawalReauthStore.PENDING_TTL.toSeconds());

        // M-17·M-6을 늦게 해도 수령 시각은 바뀌지 않는다(보관 상한 50분을 다시 세지 않는다).
        clock.advance(Duration.ofMinutes(3));
        MockHttpServletResponse verified = verify(token, "{}", pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        assertThat(redis.hasKey(pendingKey(pending))).isFalse();
        assertThat(redis.<Object, Object>opsForHash().entries(proofKey(reauthToken)))
                .containsEntry("tokenCipher", ciphertext)
                .containsEntry("tokenReceivedAt", Long.toString(receivedAt));
        assertThat(redis.getExpire(proofKey(reauthToken))).isBetween(1L, WithdrawalReauthStore.PROOF_TTL.toSeconds());
        assertNoRawTokenInRedis(raw);

        clock.advance(Duration.ofMinutes(1));
        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);

        OutboxRow row = outboxRow(id, SocialProvider.GOOGLE);
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(row.subject()).isEqualTo("google-sub-1");
        assertThat(row.ciphertext()).isEqualTo(ciphertext);
        assertThat(row.keyVersion()).isEqualTo(1);
        assertThat(row.issuedAt()).isEqualTo(kstMicros(Instant.ofEpochMilli(receivedAt)));
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", id))
                .isOne();
        assertThat(count(
                        "SELECT COUNT(*) FROM provider_revocation_outbox WHERE token_ciphertext LIKE ? OR subject LIKE ?",
                        "%" + raw + "%",
                        "%" + raw + "%"))
                .isZero();
        assertThat(redis.keys("auth:withdrawal-reauth:*")).isEmpty();
        // 응답 시점까지 제공자 호출은 없다(작업자만 부른다).
        assertThat(revocationServer.requests()).isEmpty();

        ProviderTokenCustody custody = new ProviderTokenCustody(ciphertext, Instant.ofEpochMilli(receivedAt));
        assertThat(List.of(
                        new ProviderReauthentication(
                                        new VerifiedProviderIdentity(
                                                SocialProvider.GOOGLE, "google-sub-1", null, false),
                                        null,
                                        raw)
                                .toString(),
                        custody.toString(),
                        new WithdrawalReauthStore.ProvenIdentity(SocialProvider.GOOGLE, "google-sub-1", custody)
                                .toString()))
                .allSatisfy(text -> assertThat(text).doesNotContain(raw, ciphertext));
        assertThat(output.getAll()).doesNotContain(raw, ciphertext);
    }

    @Test
    @DisplayName("폐기 작업자(Google): M-6 트랜잭션 중에는 동시에 돈 작업자도 가져갈 행·호출이 없고, 커밋 뒤 같은 암호화 빈의 loopback 작업자가 원문 token으로 정확히"
            + " 한 번 POST /revoke → DONE·암호문 삭제")
    void googleRevocationRunsOnlyAfterCommit(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String raw = rawToken();
        String reauthToken = googleProof(token, "google-sub-1", raw);
        ProviderRevocationWorker worker = loopbackWorker();

        // 탈퇴 트랜잭션의 마지막 문장 직후(커밋 전): 행은 이 트랜잭션에만 보이고, 다른 스레드의 작업자는 가져가지 못한다.
        List<Long> rowsInTx = new ArrayList<>();
        List<Integer> claimedDuringTx = new ArrayList<>();
        doAnswer(invocation -> {
                    Object result = callMapper(invocation);
                    rowsInTx.add(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", id));
                    claimedDuringTx.add(CompletableFuture.supplyAsync(() -> worker.processDue(10))
                            .get(20, TimeUnit.SECONDS));
                    return result;
                })
                .when(follows)
                .deleteAllByFollowing(id);

        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);
        assertThat(rowsInTx).containsExactly(1L);
        assertThat(claimedDuringTx).containsExactly(0);
        assertThat(revocationServer.requests()).isEmpty();
        assertThat(outboxRow(id, SocialProvider.GOOGLE).status()).isEqualTo("PENDING");

        assertThat(worker.processDue(10)).isOne();
        assertThat(revocationServer.requests())
                .extracting(FakeRevocationServer.Request::path, FakeRevocationServer.Request::form)
                .containsExactly(tuple("/revoke", Map.of("token", raw)));
        OutboxRow done = outboxRow(id, SocialProvider.GOOGLE);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.ciphertext()).isNull();
        assertThat(done.keyVersion()).isNull();
        assertThat(worker.processDue(10)).isZero();
        assertThat(revocationServer.requests()).hasSize(1);
        assertThat(output.getAll()).doesNotContain(raw);
    }

    @Test
    @DisplayName("롤백: M-6 트랜잭션이 outbox 기록 뒤 실패하면 PENDING 행도 함께 사라진다. 503, 회원 ACTIVE·연결 유지, 작업자 호출 0")
    void withdrawalFailureAfterOutboxWriteLeavesNoJob() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String reauthToken = googleProof(token, "google-sub-1", rawToken());
        List<Long> rowsInTx = new ArrayList<>();
        doAnswer(invocation -> {
                    callMapper(invocation);
                    rowsInTx.add(count(
                            "SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ? AND status = 'PENDING'",
                            id));
                    throw new DataAccessResourceFailureException("injected failure after outbox write");
                })
                .when(follows)
                .deleteAllByFollowing(id);

        assertProblem(withdraw(token, reauthToken), 503, "AUTH_STATE_UNAVAILABLE");

        assertThat(rowsInTx).containsExactly(1L);
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox")).isZero();
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", id))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM auth_session_cleanup WHERE member_id = ?", id))
                .isZero();
        assertThat(loopbackWorker().processDue(10)).isZero();
        assertThat(revocationServer.requests()).isEmpty();
    }

    @Test
    @DisplayName("교착 재시도: 첫 시도가 outbox 기록 뒤 교착이면 전체 롤백되고, 재시도는 같은 암호문·M-16 수령 시각으로 PENDING 한 행만 남긴다")
    void deadlockRetryRecordsSingleJobWithCapturedIssuedAt() throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        MockHttpServletResponse callback =
                callbackGoogle(startReauth(token, "google"), "google-sub-1", fresh(), rawToken());
        assertRedirect(callback, "SUCCESS");
        // Redis에는 epoch ms로 남는다.
        Instant receivedAt = Instant.ofEpochMilli(clock.millis());
        String ciphertext = pendingCipher(callback.getCookie(PENDING));
        clock.advance(Duration.ofMinutes(2));
        String reauthToken =
                JsonPath.read(verify(token, "{}", callback.getCookie(PENDING)).getContentAsString(), "$.reauthToken");
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw new CannotAcquireLockException(
                            "injected deadlock", new SQLException("Deadlock found", "40001", 1213));
                })
                .doAnswer(WithdrawalReauthIntegrationTest::callMapper)
                .when(follows)
                .deleteAllByFollowing(id);

        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);

        org.mockito.Mockito.verify(follows, times(2)).deleteAllByFollowing(id);
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", id))
                .isOne();
        OutboxRow row = outboxRow(id, SocialProvider.GOOGLE);
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(row.ciphertext()).isEqualTo(ciphertext);
        assertThat(row.issuedAt()).isEqualTo(kstMicros(receivedAt)).isNotEqualTo(kstMicros(clock.instant()));
        assertThat(status(id)).isEqualTo("WITHDRAWN");
    }

    @Test
    @DisplayName(
            "메일 대체(NEED_EMAIL_CODE): 같은 계정의 token은 M-16에서 보관되고 M-18 발급·틀린 코드를 거쳐 M-17 코드 확인까지 그대로 옮겨져 PENDING 행이 된다")
    void emailFallbackKeepsCapturedTokenThroughVerify() throws Exception {
        long id = member("farmer@example.com", "farmer1", true);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        String token = loginGoogle("google-sub-1");
        String raw = rawToken();
        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", c -> {}, raw);
        assertRedirect(callback, "NEED_EMAIL_CODE");
        Cookie pending = callback.getCookie(PENDING);
        String receivedAt = Long.toString(clock.millis());
        String ciphertext = pendingCipher(pending);

        assertThat(emailCode(token, pending).getStatus()).isEqualTo(202);
        String code = mailer.awaitWithdrawal(5_000).code();
        assertProblem(verify(token, codeBody(other(code)), pending), 400, "EMAIL_CODE_INVALID");
        assertThat(redis.<Object, Object>opsForHash().entries(pendingKey(pending)))
                .containsEntry("tokenCipher", ciphertext)
                .containsEntry("tokenReceivedAt", receivedAt);

        MockHttpServletResponse verified = verify(token, codeBody(code), pending);
        assertThat(verified.getStatus()).isEqualTo(200);
        String reauthToken = JsonPath.read(verified.getContentAsString(), "$.reauthToken");
        assertThat(redis.<Object, Object>opsForHash().entries(proofKey(reauthToken)))
                .containsEntry("tokenCipher", ciphertext)
                .containsEntry("tokenReceivedAt", receivedAt);
        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);

        OutboxRow row = outboxRow(id, SocialProvider.GOOGLE);
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(tokenCipher.decrypt(SocialProvider.GOOGLE, id, row.ciphertext()))
                .isEqualTo(raw);
    }

    @Test
    @DisplayName(
            "네이버: 같은 id 재인증의 access token(프로필 조회에 쓴 그 값)을 PENDING으로 보관하고, 커밋 뒤 loopback 작업자가 client_id·client_secret·"
                    + "token·token_type_hint로 한 번 폐기한다")
    void naverCaptureRevokesWithClientCredentials() throws Exception {
        long id = member("naver@example.com", "naver1", false);
        link(id, SocialProvider.NAVER, "naver-id");
        String token = loginNaver("naver-id");
        String raw = rawToken();

        MockHttpServletResponse callback = callbackNaver(startReauth(token, "naver"), "naver-id", raw);
        assertRedirect(callback, "SUCCESS");
        assertThat(FAKE.userInfoAuthorizations.getLast()).isEqualTo("Bearer " + raw);
        String reauthToken =
                JsonPath.read(verify(token, "{}", callback.getCookie(PENDING)).getContentAsString(), "$.reauthToken");
        assertThat(withdraw(token, reauthToken).getStatus()).isEqualTo(204);
        OutboxRow row = outboxRow(id, SocialProvider.NAVER);
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(row.subject()).isEqualTo("naver-id");
        assertThat(tokenCipher.decrypt(SocialProvider.NAVER, id, row.ciphertext()))
                .isEqualTo(raw);
        assertThat(revocationServer.requests()).isEmpty();

        assertThat(loopbackWorker().processDue(10)).isOne();
        assertThat(revocationServer.requests())
                .extracting(FakeRevocationServer.Request::path, FakeRevocationServer.Request::form)
                .containsExactly(tuple(
                        "/oauth2/revoke",
                        Map.of(
                                "client_id", "fake-naver-client",
                                "client_secret", "fake-naver-secret",
                                "token", raw,
                                "token_type_hint", "access_token")));
        assertThat(outboxRow(id, SocialProvider.NAVER).status()).isEqualTo("DONE");
    }

    @Test
    @DisplayName("진단 기록: Google 재인증 탈퇴의 다른 연결(네이버)과 비밀번호 탈퇴의 소셜 연결은 NEEDS_REAUTH(암호문·수령 시각 없음)이고 작업자는 PENDING 한 건만"
            + " 호출한다")
    void otherLinksAndPasswordWithdrawalRecordNeedsReauth() throws Exception {
        long social = member("farmer@example.com", "farmer1", false);
        link(social, SocialProvider.GOOGLE, "google-sub-1");
        link(social, SocialProvider.NAVER, "naver-id");
        String socialToken = loginGoogle("google-sub-1");
        String raw = rawToken();
        assertThat(withdraw(socialToken, googleProof(socialToken, "google-sub-1", raw))
                        .getStatus())
                .isEqualTo(204);

        long password = member("pw@example.com", "pwuser", false);
        jdbc.update("UPDATE member SET password_hash = ? WHERE id = ?", passwordEncoder.encode(PASSWORD), password);
        link(password, SocialProvider.GOOGLE, "google-pw-sub");
        String passwordToken = JsonPath.read(
                send(post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"pw@example.com\",\"password\":\"" + PASSWORD + "\"}"))
                        .getContentAsString(),
                "$.accessToken");
        assertThat(send(withdrawRequest(passwordToken, "{\"agreed\":true,\"password\":\"" + PASSWORD + "\"}"))
                        .getStatus())
                .isEqualTo(204);

        assertThat(outboxRow(social, SocialProvider.GOOGLE).status()).isEqualTo("PENDING");
        for (OutboxRow row :
                List.of(outboxRow(social, SocialProvider.NAVER), outboxRow(password, SocialProvider.GOOGLE))) {
            assertThat(row.status()).isEqualTo("NEEDS_REAUTH");
            assertThat(row.ciphertext()).isNull();
            assertThat(row.keyVersion()).isNull();
            assertThat(row.issuedAt()).isNull();
        }
        assertThat(outboxRow(password, SocialProvider.GOOGLE).subject()).isEqualTo("google-pw-sub");
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox")).isEqualTo(3);

        assertThat(loopbackWorker().processDue(10)).isOne();
        assertThat(revocationServer.requests())
                .extracting(FakeRevocationServer.Request::form)
                .containsExactly(Map.of("token", raw));
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE status = 'NEEDS_REAUTH'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName(
            "이전 기록 호환: token 필드가 없는 확인 기록·증명(캡처 이전·롤링 배포)도 그대로 통과하고, 그 연결은 NEEDS_REAUTH로 남는다(필드가 되살아나지 않고 호출" + " 없음)")
    void legacyRecordsWithoutTokenFieldsWithdrawAsNeedsReauth() throws Exception {
        long first = member("first@example.com", "first1", false);
        link(first, SocialProvider.GOOGLE, "google-sub-1");
        String firstToken = loginGoogle("google-sub-1");
        MockHttpServletResponse callback =
                callbackGoogle(startReauth(firstToken, "google"), "google-sub-1", fresh(), rawToken());
        Cookie pending = callback.getCookie(PENDING);
        redis.opsForHash().delete(pendingKey(pending), "tokenCipher", "tokenReceivedAt");
        String firstProof = JsonPath.read(verify(firstToken, "{}", pending).getContentAsString(), "$.reauthToken");
        assertThat(redis.<Object, Object>opsForHash().keys(proofKey(firstProof)))
                .isNotEmpty()
                .doesNotContain("tokenCipher", "tokenReceivedAt");
        assertThat(withdraw(firstToken, firstProof).getStatus()).isEqualTo(204);

        long second = member("second@example.com", "second1", false);
        link(second, SocialProvider.GOOGLE, "google-sub-2");
        String secondToken = loginGoogle("google-sub-2");
        String secondProof = googleProof(secondToken, "google-sub-2", rawToken());
        redis.opsForHash().delete(proofKey(secondProof), "tokenCipher", "tokenReceivedAt");
        assertThat(withdraw(secondToken, secondProof).getStatus()).isEqualTo(204);

        for (long memberId : List.of(first, second)) {
            assertThat(status(memberId)).isEqualTo("WITHDRAWN");
            OutboxRow row = outboxRow(memberId, SocialProvider.GOOGLE);
            assertThat(row.status()).isEqualTo("NEEDS_REAUTH");
            assertThat(row.ciphertext()).isNull();
        }
        assertThat(loopbackWorker().processDue(10)).isZero();
        assertThat(revocationServer.requests()).isEmpty();
    }

    @Test
    @DisplayName("불일치: 증명 제공자의 기존 폐기 기록이 다른 식별자면 REAUTH_TOKEN_INVALID로 전체 롤백(회원 ACTIVE·기존 행 그대로). 남의 계정 콜백과 잠금 안에서 해제된"
            + " 연결은 token을 보관·기록하지 않는다")
    void mismatchFailsClosedWithoutStoringOtherToken(CapturedOutput output) throws Exception {
        long id = member("farmer@example.com", "farmer1", false);
        link(id, SocialProvider.GOOGLE, "google-sub-1");
        long other = member("other@example.com", "other1", false);
        link(other, SocialProvider.GOOGLE, "google-sub-2");
        String token = loginGoogle("google-sub-1");

        // 남의 연결로 돌아온 재인증: FAILED이고 그 token은 어디에도 남지 않는다.
        String strangerRaw = rawToken();
        assertRedirect(callbackGoogle(startReauth(token, "google"), "google-sub-2", fresh(), strangerRaw), "FAILED");
        assertThat(redis.keys("auth:withdrawal-reauth:pending:*")).isEmpty();

        // 합성 상황: 같은 회원·제공자에 다른 식별자의 기록이 이미 있다.
        tx.executeWithoutResult(s -> outbox.recordNeedsReauth(id, SocialProvider.GOOGLE, "google-sub-legacy"));
        String raw = rawToken();
        assertProblem(withdraw(token, googleProof(token, "google-sub-1", raw)), 400, "REAUTH_TOKEN_INVALID");
        assertThat(status(id)).isEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", id))
                .isOne();
        OutboxRow kept = outboxRow(id, SocialProvider.GOOGLE);
        assertThat(kept.subject()).isEqualTo("google-sub-legacy");
        assertThat(kept.status()).isEqualTo("NEEDS_REAUTH");
        assertThat(kept.ciphertext()).isNull();
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox")).isOne();

        // 증명 뒤 연결이 해제되면 잠금 안 재확인에서 거부되고 기록도 없다.
        jdbc.update("DELETE FROM provider_revocation_outbox");
        String unlinkedProof = googleProof(token, "google-sub-1", rawToken());
        jdbc.update("UPDATE social_account SET unlinked_at = NOW(6) WHERE member_id = ?", id);
        assertProblem(withdraw(token, unlinkedProof), 400, "REAUTH_TOKEN_INVALID");
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox")).isZero();
        assertThat(status(other)).isEqualTo("ACTIVE");

        assertThat(loopbackWorker().processDue(10)).isZero();
        assertThat(revocationServer.requests()).isEmpty();
        assertThat(output.getAll()).doesNotContain(raw, strangerRaw);
    }

    // ---- 도우미 ----

    /** Google M-15 → M-16(새 auth_time, 이 access token) SUCCESS → M-17 {}. 반환은 reauthToken. */
    private String googleProof(String token, String subject, String accessToken) throws Exception {
        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), subject, fresh(), accessToken);
        assertRedirect(callback, "SUCCESS");
        MockHttpServletResponse verified = verify(token, "{}", callback.getCookie(PENDING));
        assertThat(verified.getStatus()).as(verified.getContentAsString()).isEqualTo(200);
        return JsonPath.read(verified.getContentAsString(), "$.reauthToken");
    }

    /** 앱과 같은 암호화 빈·outbox로, 폐기 요청만 loopback 가짜 endpoint로 보내는 작업자. 네이버 자격 증명은 가짜다. */
    private ProviderRevocationWorker loopbackWorker() {
        return new ProviderRevocationWorker(
                outboxMapper,
                tx,
                clock,
                tokenCipher,
                revocationServer.client(new OAuthProperties.Client(true, "fake-naver-client", "fake-naver-secret")),
                Duration.ofMinutes(1));
    }

    /** 테스트마다 다른 제공자 access token 원문. 로그·저장소에 이 값이 나타나면 안 된다. */
    private static String rawToken() {
        return "ya29.raw-" + UUID.randomUUID();
    }

    private static String pendingKey(Cookie pending) {
        return "auth:withdrawal-reauth:pending:" + RefreshTokenCodec.hash(pending.getValue());
    }

    private static String proofKey(String reauthToken) {
        return "auth:withdrawal-reauth:proof:" + RefreshTokenCodec.hash(reauthToken);
    }

    private String pendingCipher(Cookie pending) {
        Object ciphertext = redis.opsForHash().get(pendingKey(pending), "tokenCipher");
        assertThat(ciphertext).isNotNull();
        return ciphertext.toString();
    }

    /** Redis의 모든 HASH·문자열 값과 키 이름에 원문 token이 없다. */
    private void assertNoRawTokenInRedis(String raw) {
        for (String key : redis.keys("*")) {
            assertThat(key).doesNotContain(raw);
            DataType type = redis.type(key);
            if (type == DataType.HASH) {
                assertThat(redis.opsForHash().values(key))
                        .allSatisfy(value -> assertThat(value.toString()).doesNotContain(raw));
            } else if (type == DataType.STRING) {
                assertThat(String.valueOf(redis.opsForValue().get(key))).doesNotContain(raw);
            }
        }
    }

    private record OutboxRow(
            String status, String subject, String ciphertext, Integer keyVersion, LocalDateTime issuedAt) {}

    private OutboxRow outboxRow(long memberId, SocialProvider provider) {
        return jdbc.queryForObject(
                "SELECT status, subject, token_ciphertext, key_version, token_issued_at"
                        + " FROM provider_revocation_outbox WHERE member_id = ? AND provider = ?",
                (rs, rowNum) -> new OutboxRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getObject(4, Integer.class),
                        rs.getObject(5, LocalDateTime.class)),
                memberId,
                provider.name());
    }

    /** outbox 저장 형식(KST, µs). */
    private static LocalDateTime kstMicros(Instant instant) {
        return LocalDateTime.ofInstant(instant, ClockConfig.KST).truncatedTo(ChronoUnit.MICROS);
    }

    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }

    private record Reauth(
            MockHttpServletResponse response, String provider, Map<String, String> query, Cookie cookie) {}

    /** 실패를 기대하는 M-15. */
    private MockHttpServletResponse startReauthResponse(String token, String provider) throws Exception {
        return send(post("/api/v1/auth/oauth2/" + provider + "/reauth")
                .header("Authorization", "Bearer " + token)
                .header("Origin", ORIGIN));
    }

    /** 성공을 기대하는 M-15. 200이 아니면 여기서 실패해 뒤의 null 쿠키로 번지지 않게 한다. */
    private Reauth startReauth(String token, String provider) throws Exception {
        MockHttpServletResponse response = startReauthResponse(token, provider);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getCookie("withdrawal_reauth_state_" + provider)).isNotNull();
        String url = JsonPath.read(response.getContentAsString(), "$.authorizationUrl");
        assertThat(url).startsWith(FAKE.uri("/authorize").toString());
        Map<String, String> query = new LinkedHashMap<>(UriComponentsBuilder.fromUriString(url)
                .build(true)
                .getQueryParams()
                .toSingleValueMap());
        return new Reauth(response, provider, query, response.getCookie("withdrawal_reauth_state_" + provider));
    }

    private MockHttpServletResponse callbackGoogle(Reauth flow, String subject, Consumer<JWTClaimsSet.Builder> change)
            throws Exception {
        return callbackGoogle(flow, subject, change, "fake-access-token");
    }

    /** 교환 응답의 access token을 정한 Google 콜백(폐기 캡처 추적용). */
    private MockHttpServletResponse callbackGoogle(
            Reauth flow, String subject, Consumer<JWTClaimsSet.Builder> change, String accessToken) throws Exception {
        JWTClaimsSet.Builder builder =
                new JWTClaimsSet.Builder(idToken(flow.query.get("nonce"), "fake-google-client", subject));
        change.accept(builder);
        FAKE.respondIdToken(FAKE.sign(builder.build()), accessToken);
        return send(callbackRequest(flow));
    }

    private MockHttpServletResponse callbackNaver(Reauth flow, String profileId) throws Exception {
        return callbackNaver(flow, profileId, "fake-access-token");
    }

    private MockHttpServletResponse callbackNaver(Reauth flow, String profileId, String accessToken) throws Exception {
        FAKE.respondUserInfo(naverProfile(profileId));
        FAKE.respondIdToken(FAKE.sign(idToken(flow.query.get("nonce"), "fake-naver-client", "oidc-sub")), accessToken);
        return send(callbackRequest(flow));
    }

    private MockHttpServletRequestBuilder callbackRequest(Reauth flow) {
        return get("/api/v1/auth/oauth2/" + flow.provider + "/reauth/callback")
                .param("code", CODE)
                .param("state", flow.query.get("state"))
                .cookie(flow.cookie);
    }

    private Cookie successPending(String token) throws Exception {
        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", fresh());
        assertRedirect(callback, "SUCCESS");
        return callback.getCookie(PENDING);
    }

    private Cookie needEmailCode(String token) throws Exception {
        MockHttpServletResponse callback = callbackGoogle(startReauth(token, "google"), "google-sub-1", c -> {});
        assertRedirect(callback, "NEED_EMAIL_CODE");
        return callback.getCookie(PENDING);
    }

    private MockHttpServletResponse verify(String token, String body, Cookie... cookies) throws Exception {
        MockHttpServletRequestBuilder request = post(VERIFY)
                .header("Authorization", "Bearer " + token)
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return send(cookies.length == 0 ? request : request.cookie(cookies));
    }

    private MockHttpServletResponse emailCode(String token, Cookie pending) throws Exception {
        return send(post(EMAIL_CODES)
                .header("Authorization", "Bearer " + token)
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .cookie(pending));
    }

    private MockHttpServletResponse withdraw(String token, String reauthToken) throws Exception {
        return send(withdrawRequest(token, "{\"agreed\":true,\"reauthToken\":\"" + reauthToken + "\"}"));
    }

    private static MockHttpServletRequestBuilder withdrawRequest(String token, String body) {
        return post("/api/v1/members/me/withdrawal")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static String codeBody(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    /** 같은 자리 수의 다른 코드. */
    private static String other(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    /** A-7 → A-8 SUCCESS → A-5로 access token을 받는다(비밀번호 없는 소셜 회원). */
    private String loginGoogle(String subject) throws Exception {
        MockHttpServletResponse started = send(get("/api/v1/auth/oauth2/google"));
        Map<String, String> query = UriComponentsBuilder.fromUriString(started.getRedirectedUrl())
                .build(true)
                .getQueryParams()
                .toSingleValueMap();
        FAKE.respondIdToken(FAKE.sign(idToken(query.get("nonce"), "fake-google-client", subject)));
        return refresh(send(get("/api/v1/auth/oauth2/google/callback")
                .param("code", CODE)
                .param("state", query.get("state"))
                .cookie(started.getCookie("oauth_state_google"))));
    }

    /** A-7 → A-8 Google, 연결 없는 식별자(최초 가입 분기). */
    private MockHttpServletResponse googleSignupCallback(String subject, Consumer<JWTClaimsSet.Builder> change)
            throws Exception {
        MockHttpServletResponse started = send(get("/api/v1/auth/oauth2/google"));
        Map<String, String> query = UriComponentsBuilder.fromUriString(started.getRedirectedUrl())
                .build(true)
                .getQueryParams()
                .toSingleValueMap();
        JWTClaimsSet.Builder builder =
                new JWTClaimsSet.Builder(idToken(query.get("nonce"), "fake-google-client", subject));
        change.accept(builder);
        FAKE.respondIdToken(FAKE.sign(builder.build()));
        return send(get("/api/v1/auth/oauth2/google/callback")
                .param("code", CODE)
                .param("state", query.get("state"))
                .cookie(started.getCookie("oauth_state_google")));
    }

    /** 가입 증명 쿠키를 싣는 A-13·A-14·A-9 요청. */
    private static MockHttpServletRequestBuilder signupJson(String path, String body, Cookie signupProof) {
        return post(path)
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .cookie(signupProof);
    }

    private java.time.LocalDateTime emailVerifiedAt(long memberId) {
        return jdbc.queryForObject(
                "SELECT email_verified_at FROM member WHERE id = ?", java.time.LocalDateTime.class, memberId);
    }

    /** DB 저장 형식(KST). A-14 시각은 증명에 epoch ms로 기록되므로 ms로 자른다. */
    private static java.time.LocalDateTime kst(java.time.Instant instant) {
        return java.time.LocalDateTime.ofInstant(
                instant.truncatedTo(java.time.temporal.ChronoUnit.MILLIS), ClockConfig.KST);
    }

    private String loginNaver(String profileId) throws Exception {
        MockHttpServletResponse started = send(get("/api/v1/auth/oauth2/naver"));
        Map<String, String> query = UriComponentsBuilder.fromUriString(started.getRedirectedUrl())
                .build(true)
                .getQueryParams()
                .toSingleValueMap();
        FAKE.respondUserInfo(naverProfile(profileId));
        FAKE.respondIdToken(FAKE.sign(idToken(query.get("nonce"), "fake-naver-client", "oidc-sub")));
        return refresh(send(get("/api/v1/auth/oauth2/naver/callback")
                .param("code", CODE)
                .param("state", query.get("state"))
                .cookie(started.getCookie("oauth_state_naver"))));
    }

    private String refresh(MockHttpServletResponse login) throws Exception {
        assertThat(login.getRedirectedUrl()).endsWith("status=SUCCESS");
        return refreshWith(login.getCookie("refresh_token"));
    }

    /** A-5. 같은 세션(sid)의 새 access token을 받고 회전된 refresh 쿠키를 기억한다. */
    private String refreshWith(Cookie refreshCookie) throws Exception {
        MockHttpServletResponse refreshed = send(post("/api/v1/auth/refresh")
                .cookie(refreshCookie)
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
        assertThat(refreshed.getStatus()).isEqualTo(200);
        lastRefreshCookie = refreshed.getCookie("refresh_token");
        return JsonPath.read(refreshed.getContentAsString(), "$.accessToken");
    }

    private JWTClaimsSet idToken(String nonce, String audience, String subject) {
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(audience)
                .subject(subject)
                .issueTime(Date.from(clock.instant()))
                .expirationTime(Date.from(clock.instant().plus(Duration.ofMinutes(5))))
                .claim("nonce", nonce)
                .build();
    }

    /** 새 로그인: 시작 초를 지나도록 시계를 1초 움직인 뒤 그 현재 초를 auth_time으로 쓴다(미래 값을 만들지 않는다). */
    private Consumer<JWTClaimsSet.Builder> fresh() {
        return c -> {
            clock.advance(Duration.ofSeconds(1));
            c.claim("auth_time", nowSecond());
        };
    }

    private long nowSecond() {
        return clock.instant().getEpochSecond();
    }

    private static Map<String, Object> naverProfile(String id) {
        return Map.of("resultcode", "00", "message", "success", "response", Map.of("id", id));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static void assertRedirect(MockHttpServletResponse response, String status) {
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).isEqualTo(FE + status);
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
    }

    private static void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentAsString()).contains("\"code\":\"" + code + "\"");
        if (status != 200) {
            assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        }
    }

    private long member(String email, String nickname, boolean emailVerified) {
        jdbc.update(
                "INSERT INTO member (email, email_verified_at, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                emailVerified ? java.time.LocalDateTime.of(2026, 12, 1, 9, 0) : null,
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

    private String status(long memberId) {
        return jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, memberId);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private void deleteRows() {
        for (String table : List.of(
                "provider_revocation_outbox",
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
