package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mail.PasswordResetMailer.NotDeliveredException;
import com.agrihungry.auth.oauth.OAuthConfig;
import com.agrihungry.auth.oauth.ProviderEndpoints;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.session.SocialSignupProofStore.CodeIssue;
import com.agrihungry.auth.session.SocialSignupProofStore.Verification;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.CapturingPasswordResetMailer.Mail;
import com.agrihungry.auth.support.CapturingPasswordResetMailerConfig;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.Cookie;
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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W11(SCRUM-25) A-8 {@code NEED_EMAIL_VERIFICATION} → A-13 → A-14 → A-9를 실제 MySQL·Redis(Testcontainers), loopback 가짜 제공자, 메모리 발송
 * 대역으로 검증한다. 실제 제공자·SMTP에는 접속하지 않으며 자격 증명은 가짜다. 코드·한도 값은 팀 확인 전 잠정 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    MutableClockConfig.class,
    CapturingPasswordResetMailerConfig.class,
    SocialSignupEmailIntegrationTest.Providers.class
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
            "app.oauth.signup-email.enabled=true"
        })
class SocialSignupEmailIntegrationTest {

    private static final FakeOidcProvider FAKE = new FakeOidcProvider();
    private static final String ISSUER = "https://issuer.example.test";
    private static final String FE = "https://app.example.test/oauth/callback?status=";
    private static final String CODE = "fake-authorization-code";
    private static final String CODES = "/api/v1/auth/oauth2/signup-email/codes";
    private static final String VERIFY = "/api/v1/auth/oauth2/signup-email/verifications";
    private static final String SIGNUP = "/api/v1/auth/oauth2/signup";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String BODY = "{\"nickname\":\"newbie1\",\"agreements\":{\"terms\":true,\"privacy\":true}}";
    private static final String PROOF_PREFIX = "auth:social-signup:proof:";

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
    private SocialSignupProofStore proofs;

    @Autowired
    private MemberPasswordMapper reauth;

    @AfterAll
    static void stopProvider() {
        FAKE.close();
    }

    @BeforeEach
    void setUp() {
        // 시간 창 경계를 피하도록 정시 직후에서 시작한다.
        clock.setTo(Instant.now().truncatedTo(ChronoUnit.HOURS).plusSeconds(60));
        FAKE.reset();
        mailer.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
    }

    @AfterEach
    void tearDown() {
        mailer.reset();
        deleteRows();
    }

    // ---- A-8 ----

    @Test
    @DisplayName("A-8 Naver 신규: NEED_EMAIL_VERIFICATION에 같은 증명 쿠키를 심고 URL에는 status만 있다. 제공자 이메일은 저장하지 않는다")
    void naverPendingIssuesProofCookie() throws Exception {
        MockHttpServletResponse response = naverCallback("naver-id-1", "provider-mail@example.com");

        assertRedirect(response, "NEED_EMAIL_VERIFICATION");
        Cookie proof = response.getCookie("signup_proof");
        assertThat(proof.getValue()).hasSize(43);
        assertThat(proof.isHttpOnly()).isTrue();
        assertThat(proof.getMaxAge()).isEqualTo(600);
        assertThat(response.getRedirectedUrl()).doesNotContain(proof.getValue(), "provider-mail");
        assertThat(response.getCookie("refresh_token")).isNull();
        Map<Object, Object> stored = redis.opsForHash().entries(proofKey(proof));
        assertThat(stored)
                .containsEntry("provider", "NAVER")
                .containsEntry("subject", "naver-id-1")
                .containsEntry("email", "")
                .containsEntry("emailCheck", "1");
        assertThat(stored.values()).noneMatch(value -> value.toString().contains("provider-mail"));
    }

    @Test
    @DisplayName("A-8 Google: 미검증 이메일은 확인 대기 증명(이메일 미신뢰), 검증 이메일·기존 연결 흐름은 그대로다")
    void googleFlowsUnchangedAndUnverifiedNeedsCheck() throws Exception {
        MockHttpServletResponse unverified =
                google("g-sub-1", c -> c.claim("email", "claimed@example.com").claim("email_verified", false));
        assertRedirect(unverified, "NEED_EMAIL_VERIFICATION");
        Cookie pending = unverified.getCookie("signup_proof");
        // 제공자가 준 미검증 이메일로는 가입할 수 없다.
        assertProblem(send(signup(BODY, pending)), 400, "EMAIL_VERIFICATION_REQUIRED");
        assertThat(count("member")).isZero();

        // 검증 이메일은 기존 NEED_PROFILE 그대로다. 이 증명에는 A-13을 쓸 수 없다.
        MockHttpServletResponse verified =
                google("g-sub-2", c -> c.claim("email", "trusted@example.com").claim("email_verified", true));
        assertRedirect(verified, "NEED_PROFILE");
        Cookie profile = verified.getCookie("signup_proof");
        assertProblem(send(codes("{\"email\":\"other@example.com\"}", profile)), 400, "SIGNUP_TOKEN_INVALID");
        assertProblem(send(verify("{\"code\":\"123456\"}", profile)), 400, "SIGNUP_TOKEN_INVALID");
        assertThat(mailer.awaitSignup(200)).isNull();
        assertThat(send(signup(BODY, profile)).getStatus()).isEqualTo(201);
        assertThat(jdbc.queryForMap("SELECT * FROM social_account WHERE subject = 'g-sub-2'"))
                .containsEntry("provider_email", "trusted@example.com");
        // 제공자의 email_verified 주장만으로는 서비스 소유 확인이 아니다(M-18 대상 아님).
        assertThat(emailVerifiedAt("trusted@example.com")).isNull();
        assertThat(reauthEmailVerified("trusted@example.com")).isFalse();

        // 연결된 식별자는 이메일과 무관하게 SUCCESS이고 증명이 없다.
        MockHttpServletResponse login = google("g-sub-2", c -> c.claim("email_verified", false));
        assertRedirect(login, "SUCCESS");
        assertThat(login.getCookie("signup_proof").getMaxAge()).isZero();
    }

    // ---- A-13 → A-14 → A-9 ----

    @Test
    @DisplayName("A-13→A-14→A-9: 정규화한 주소로 가입 전용 메일, 204 뒤 같은 증명으로 201 가입·한 번만 소비, 다시 로그인하면 SUCCESS")
    void happyPath(CapturedOutput output) throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        assertProblem(send(signup(BODY, proof)), 400, "EMAIL_VERIFICATION_REQUIRED");
        // 코드를 받기 전 A-14는 코드 없음이다.
        assertProblem(send(verify("{\"code\":\"123456\"}", proof)), 400, "EMAIL_CODE_INVALID");

        MockHttpServletResponse requested = send(codes("{\"email\":\"  New.User@Example.COM \"}", proof));

        assertThat(requested.getStatus()).isEqualTo(202);
        assertThat(requested.getContentAsString()).isEqualTo("{\"expiresIn\":300}");
        assertThat(requested.getHeader("Cache-Control")).contains("no-store");
        assertThat(requested.getHeaders("Set-Cookie")).isEmpty();
        Mail mail = mailer.awaitSignup(5000);
        assertThat(mail.email()).isEqualTo("new.user@example.com");
        assertThat(mail.code()).matches("[0-9]{6}");
        assertThat(mailer.await(100)).as("재설정 문구로 보내지 않는다").isNull();
        assertThat(redis.opsForHash().entries(proofKey(proof)).values())
                .noneMatch(value -> value.toString().equals(mail.code()));

        Instant verifiedAt = clock.instant();
        MockHttpServletResponse verified = send(verify(codeBody(mail.code()), proof));
        assertThat(verified.getStatus()).isEqualTo(204);
        assertThat(verified.getContentAsString()).isEmpty();
        assertThat(verified.getHeaders("Set-Cookie")).isEmpty();
        assertThat(verified.getHeader("Cache-Control")).contains("no-store");
        // 확인 뒤에는 같은 코드·새 코드 요청을 받지 않는다(가입 이메일이 바뀌지 않는다).
        assertProblem(send(verify(codeBody(mail.code()), proof)), 400, "EMAIL_CODE_INVALID");
        assertProblem(send(codes("{\"email\":\"other@example.com\"}", proof)), 400, "SIGNUP_TOKEN_INVALID");

        MockHttpServletResponse created = send(signup(BODY, proof));
        assertThat(created.getStatus()).isEqualTo(201);
        long id = jdbc.queryForObject("SELECT id FROM member WHERE email = 'new.user@example.com'", Long.class);
        assertThat(created.getHeader("Location")).isEqualTo("/api/v1/members/" + id);
        assertThat(created.getContentAsString()).contains("\"email\":\"new.user@example.com\"");
        assertThat(created.getHeaders("Set-Cookie"))
                .singleElement()
                .asString()
                .startsWith("signup_proof=;")
                .contains("Max-Age=0");
        assertThat(jdbc.queryForMap("SELECT * FROM member WHERE id = ?", id)).containsEntry("password_hash", null);
        assertThat(emailVerifiedAt("new.user@example.com")).isEqualTo(kst(verifiedAt));
        assertThat(reauthEmailVerified("new.user@example.com")).isTrue();
        assertThat(jdbc.queryForMap("SELECT * FROM social_account WHERE member_id = ?", id))
                .containsEntry("provider", "NAVER")
                .containsEntry("subject", "naver-id-1")
                .containsEntry("provider_email", null);
        assertThat(redis.keys(PROOF_PREFIX + "*")).isEmpty();
        assertProblem(send(signup(BODY, proof)), 400, "SIGNUP_TOKEN_INVALID");
        assertThat(count("member")).isEqualTo(1);

        assertRedirect(naverCallback("naver-id-1", null), "SUCCESS");
        assertThat(output.getAll())
                .doesNotContain(proof.getValue(), "new.user@example.com", "New.User", "code=" + mail.code());
    }

    @Test
    @DisplayName("A-14: 코드 5분 만료는 EMAIL_CODE_EXPIRED, 60초 안 재요청은 429, 재발송하면 이전 코드는 무효다")
    void expiryAndResend() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
        Mail first = mailer.awaitSignup(5000);

        MockHttpServletResponse tooSoon = send(codes(emailBody("a@example.com"), proof));
        assertProblem(tooSoon, 429, "TOO_MANY_REQUESTS");
        assertThat(Long.parseLong(tooSoon.getHeader("Retry-After"))).isBetween(1L, 60L);
        assertThat(mailer.awaitSignup(200)).isNull();

        clock.advance(SocialSignupProofStore.CODE_TTL);
        assertProblem(send(verify(codeBody(first.code()), proof)), 400, "EMAIL_CODE_EXPIRED");
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt")).isNull();

        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
        Mail second = mailer.awaitSignup(5000);
        if (!second.code().equals(first.code())) {
            assertProblem(send(verify(codeBody(first.code()), proof)), 400, "EMAIL_CODE_INVALID");
        }
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt")).isNull();
        clock.advance(Duration.ofSeconds(7));
        Instant verifiedAt = clock.instant();
        assertThat(send(verify(codeBody(second.code()), proof)).getStatus()).isEqualTo(204);
        // 재발송·만료가 아니라 실제로 확인에 성공한 순간이다.
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt"))
                .isEqualTo(Long.toString(verifiedAt.toEpochMilli()));
    }

    @Test
    @DisplayName("email_verified_at: A-14 성공 시각이 증명에 한 번만 기록되고, 재시도·재발송 요청·늦은 A-9가 바꾸지 않으며 회원에는 그 시각(KST)이 저장된다")
    void verifiedAtIsA14InstantAfterDelayedSignup() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
        Mail mail = mailer.awaitSignup(5000);
        clock.advance(Duration.ofSeconds(42));
        Instant verifiedAt = clock.instant();
        assertThat(send(verify(codeBody(mail.code()), proof)).getStatus()).isEqualTo(204);
        String stored = Long.toString(verifiedAt.toEpochMilli());
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt")).isEqualTo(stored);

        clock.advance(SocialSignupProofStore.RESEND_INTERVAL);
        assertProblem(send(verify(codeBody(mail.code()), proof)), 400, "EMAIL_CODE_INVALID");
        assertProblem(send(codes(emailBody("b@example.com"), proof)), 400, "SIGNUP_TOKEN_INVALID");
        // A-9 사전 검사 실패(증명 비소비) 뒤에도 같은 시각이다.
        assertProblem(
                send(signup("{\"nickname\":\"newbie1\",\"agreements\":{\"terms\":true,\"privacy\":false}}", proof)),
                400,
                "TERMS_REQUIRED");
        clock.advance(Duration.ofMinutes(3));
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt")).isEqualTo(stored);

        MockHttpServletResponse created = send(signup(BODY, proof));

        assertThat(created.getStatus()).isEqualTo(201);
        assertThat(emailVerifiedAt("a@example.com")).isEqualTo(kst(verifiedAt));
        String createdAt = "SELECT created_at FROM member WHERE email = 'a@example.com'";
        assertThat(jdbc.queryForObject(createdAt, LocalDateTime.class))
                .isEqualTo(kst(clock.instant()))
                .isAfter(kst(verifiedAt));
        assertThat(reauthEmailVerified("a@example.com")).isTrue();
    }

    @Test
    @DisplayName("email_verified_at: 시각 필드가 없는 확인된 증명(배포 전 확인)·값이 잘못된 증명은 그대로 가입되고 NULL이다. 제공자 검증 증명은 필드가 있어도 쓰지 않는다")
    void legacyOrMalformedVerifiedAtStaysNull() throws Exception {
        Cookie legacy = verifiedNaver("naver-id-1", "legacy@example.com");
        redis.opsForHash().delete(proofKey(legacy), "emailVerifiedAt");
        assertThat(send(signup(BODY, legacy)).getStatus()).isEqualTo(201);
        assertThat(emailVerifiedAt("legacy@example.com")).isNull();

        Cookie malformed = verifiedNaver("naver-id-2", "malformed@example.com");
        redis.opsForHash().put(proofKey(malformed), "emailVerifiedAt", "not-a-time");
        assertThat(proofs.find(malformed.getValue()).orElseThrow().emailVerifiedAt())
                .isNull();
        String body = "{\"nickname\":\"newbie2\",\"agreements\":{\"terms\":true,\"privacy\":true}}";
        assertThat(send(signup(body, malformed)).getStatus()).isEqualTo(201);
        assertThat(emailVerifiedAt("malformed@example.com")).isNull();

        String provider = proofs.issue(SocialProvider.GOOGLE, "g-sub-1", "trusted@example.com");
        String providerKey = PROOF_PREFIX + RefreshTokenCodec.hash(provider);
        redis.opsForHash().put(providerKey, "emailVerifiedAt", Long.toString(clock.millis()));
        assertThat(proofs.find(provider).orElseThrow().emailVerifiedAt()).isNull();
    }

    @Test
    @DisplayName(
            "A-14: 발급 하나당 4회까지 틀리면 400, 5번째 실패부터 429(Retry-After=다음 발급까지)이고 맞는 코드도 거부된다. 형식 오류는 세지 않으며 재발송하면 새 코드로 확인된다")
    void attemptsPerIssuance() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        send(codes(emailBody("a@example.com"), proof));
        Mail mail = mailer.awaitSignup(5000);
        String wrong = mail.code().equals("000000") ? "111111" : "000000";

        for (String malformed : List.of("{\"code\":\"12345\"}", "{\"code\":\"abcdef\"}", "{}", "{\"code\":123456}")) {
            assertProblem(send(verify(malformed, proof)), 400, "INVALID_INPUT");
        }
        for (int i = 1; i < SocialSignupProofStore.MAX_CODE_FAILURES; i++) {
            assertProblem(send(verify(codeBody(wrong), proof)), 400, "EMAIL_CODE_INVALID");
        }
        MockHttpServletResponse exhausted = send(verify(codeBody(wrong), proof));
        assertProblem(exhausted, 429, "TOO_MANY_REQUESTS");
        assertThat(Long.parseLong(exhausted.getHeader("Retry-After"))).isBetween(1L, 60L);
        MockHttpServletResponse locked = send(verify(codeBody(mail.code()), proof));
        assertProblem(locked, 429, "TOO_MANY_REQUESTS");
        assertThat(Long.parseLong(locked.getHeader("Retry-After"))).isPositive();
        assertThat(redis.opsForHash().get(proofKey(proof), "emailVerifiedAt")).isNull();
        assertProblem(send(signup(BODY, proof)), 400, "EMAIL_VERIFICATION_REQUIRED");

        clock.advance(SocialSignupProofStore.RESEND_INTERVAL);
        send(codes(emailBody("a@example.com"), proof));
        Mail again = mailer.awaitSignup(5000);
        assertThat(send(verify(codeBody(again.code()), proof)).getStatus()).isEqualTo(204);
    }

    @Test
    @DisplayName("코드는 가입 시도·수신 주소에 묶인다. 다른 주소로 다시 보내면 그 주소가 가입 이메일이다")
    void codeIsBoundToAttemptAndAddress() throws Exception {
        Cookie first = pendingNaver("naver-id-1");
        Cookie second = pendingNaver("naver-id-2");
        send(codes(emailBody("a@example.com"), first));
        Mail forFirst = mailer.awaitSignup(5000);
        send(codes(emailBody("a@example.com"), second));
        Mail forSecond = mailer.awaitSignup(5000);
        if (!forFirst.code().equals(forSecond.code())) {
            assertProblem(send(verify(codeBody(forFirst.code()), second)), 400, "EMAIL_CODE_INVALID");
        }

        clock.advance(SocialSignupProofStore.RESEND_INTERVAL);
        send(codes(emailBody("b@example.com"), first));
        Mail changed = mailer.awaitSignup(5000);
        assertThat(changed.email()).isEqualTo("b@example.com");
        if (!changed.code().equals(forFirst.code())) {
            assertProblem(send(verify(codeBody(forFirst.code()), first)), 400, "EMAIL_CODE_INVALID");
        }
        assertThat(send(verify(codeBody(changed.code()), first)).getStatus()).isEqualTo(204);
        assertThat(send(signup(BODY, first)).getStatus()).isEqualTo(201);
        assertThat(count("member WHERE email = 'b@example.com'")).isEqualTo(1);
    }

    @Test
    @DisplayName("증명 10분은 연장되지 않는다. 만료 뒤 A-13·A-14·A-9는 SIGNUP_TOKEN_INVALID이다")
    void proofLifetimeIsNotExtended() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        long ttl = redis.getExpire(proofKey(proof));
        clock.advance(SocialSignupProofStore.PROOF_TTL.minusMinutes(1));

        // 9분째 발급: 코드는 증명 만료(남은 60초)를 넘지 않는다.
        MockHttpServletResponse requested = send(codes(emailBody("a@example.com"), proof));
        assertThat(requested.getStatus()).isEqualTo(202);
        assertThat(requested.getContentAsString()).isEqualTo("{\"expiresIn\":60}");
        assertThat(redis.opsForHash().get(proofKey(proof), "codeExpiresAt"))
                .isEqualTo(redis.opsForHash().get(proofKey(proof), "expiresAt"));
        Mail mail = mailer.awaitSignup(5000);
        assertThat(send(verify(codeBody(mail.code()), proof)).getStatus()).isEqualTo(204);
        assertThat(redis.getExpire(proofKey(proof))).isLessThanOrEqualTo(ttl);

        clock.advance(Duration.ofMinutes(1));
        assertProblem(send(signup(BODY, proof)), 400, "SIGNUP_TOKEN_INVALID");
        assertProblem(send(codes(emailBody("a@example.com"), proof)), 400, "SIGNUP_TOKEN_INVALID");
        assertProblem(send(verify(codeBody(mail.code()), proof)), 400, "SIGNUP_TOKEN_INVALID");
        assertThat(count("member")).isZero();
    }

    // ---- 저장소: 발급 식별자 ----

    @Test
    @DisplayName("저장소: 확인·미전달 무효화는 발급 식별자가 지금 발급과 같을 때만 상태를 바꾼다. 이전 발급의 늦은 콜백은 새 발급을 건드리지 않는다")
    void storeComparesIssuanceId() {
        String token = proofs.issuePendingEmail(SocialProvider.NAVER, "store-sub");
        String key = PROOF_PREFIX + RefreshTokenCodec.hash(token);
        assertThat(proofs.saveCode(token, "issue-1", "mac-1", "a@example.com").outcome())
                .isEqualTo(CodeIssue.Outcome.SAVED);
        clock.advance(SocialSignupProofStore.RESEND_INTERVAL);
        CodeIssue second = proofs.saveCode(token, "issue-2", "mac-2", "b@example.com");
        assertThat(second.outcome()).isEqualTo(CodeIssue.Outcome.SAVED);
        assertThat(second.expiresInSeconds()).isEqualTo(SocialSignupProofStore.CODE_TTL.toSeconds());
        Map<Object, Object> before = redis.opsForHash().entries(key);

        // 이전 발급의 미전달 콜백·확인은 새 발급을 바꾸지 않는다(같은 MAC이어도, 실패 횟수도 그대로).
        proofs.revokeCode(token, "issue-1");
        assertThat(proofs.verifyCode(token, "issue-1", "mac-2").verification()).isEqualTo(Verification.INVALID);
        assertThat(proofs.verifyCode(token, "issue-1", "mac-1").verification()).isEqualTo(Verification.INVALID);
        assertThat(redis.opsForHash().entries(key)).isEqualTo(before);

        assertThat(proofs.verifyCode(token, "issue-2", "wrong").verification()).isEqualTo(Verification.INVALID);
        assertThat(redis.opsForHash().get(key, "failCount")).isEqualTo("1");

        // 지금 발급의 미전달은 그 발급만 무효로 하고 재발송 간격을 푼다. 증명은 남는다.
        proofs.revokeCode(token, "issue-2");
        assertThat(redis.opsForHash().get(key, "codeMac")).isEqualTo("revoked");
        assertThat(proofs.verifyCode(token, "issue-2", "mac-2").verification()).isEqualTo(Verification.INVALID);
        assertThat(proofs.saveCode(token, "issue-3", "mac-3", "c@example.com").outcome())
                .isEqualTo(CodeIssue.Outcome.SAVED);
        assertThat(proofs.verifyCode(token, "issue-3", "mac-3").verification()).isEqualTo(Verification.VERIFIED);

        // 확인 뒤 늦은 콜백은 확인 결과를 바꾸지 않는다.
        proofs.revokeCode(token, "issue-3");
        assertThat(proofs.find(token)).hasValueSatisfying(found -> {
            assertThat(found.email()).isEqualTo("c@example.com");
            assertThat(found.pendingCodeId()).isEmpty();
            assertThat(found.emailVerifiedAt()).isEqualTo(clock.instant().truncatedTo(ChronoUnit.MILLIS));
        });
        assertThat(redis.opsForHash().get(key, "codeMac")).isNull();
    }

    // ---- 발송 실패 ----

    @Test
    @DisplayName("확실한 미전달은 그 코드만 무효화하고 증명은 남기며 바로 다시 요청할 수 있다. 결과 불명이면 코드가 남는다")
    void deliveryFailures() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        mailer.onSend(sent -> {
            throw new NotDeliveredException();
        });
        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
        Mail undelivered = mailer.awaitSignup(5000);
        awaitField(proofKey(proof), "codeMac", "revoked");
        assertProblem(send(verify(codeBody(undelivered.code()), proof)), 400, "EMAIL_CODE_INVALID");

        mailer.onSend(sent -> {
            throw new IllegalStateException("timeout");
        });
        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
        Mail unknown = mailer.awaitSignup(5000);
        mailer.reset();
        assertThat(send(verify(codeBody(unknown.code()), proof)).getStatus()).isEqualTo(204);
        assertThat(send(signup(BODY, proof)).getStatus()).isEqualTo(201);
    }

    // ---- 요청 제한 ----

    @Test
    @DisplayName("A-13 한도: 같은 수신 주소 5회/시간, 같은 IP 20회/시간을 넘으면 429이고 코드·메일을 만들지 않는다")
    void sendLimits() throws Exception {
        for (int i = 0; i < AuthRateLimiter.SIGNUP_EMAIL_RECIPIENT_LIMIT; i++) {
            assertThat(send(codes(emailBody("target@example.com"), pendingNaver("r-" + i)))
                            .getStatus())
                    .isEqualTo(202);
        }
        Cookie over = pendingNaver("r-over");
        MockHttpServletResponse limited = send(codes(emailBody("target@example.com"), over));
        assertProblem(limited, 429, "TOO_MANY_REQUESTS");
        assertThat(limited.getHeader("Retry-After")).isNotBlank();
        assertThat(redis.opsForHash().get(proofKey(over), "codeMac")).isNull();

        for (int i = AuthRateLimiter.SIGNUP_EMAIL_RECIPIENT_LIMIT; i < AuthRateLimiter.SIGNUP_EMAIL_IP_LIMIT; i++) {
            assertThat(send(codes(emailBody("user" + i + "@example.com"), pendingNaver("i-" + i)))
                            .getStatus())
                    .isEqualTo(202);
        }
        assertProblem(send(codes(emailBody("fresh@example.com"), over)), 429, "TOO_MANY_REQUESTS");
        int sent = 0;
        while (mailer.awaitSignup(500) != null) {
            sent++;
        }
        assertThat(sent).isEqualTo(AuthRateLimiter.SIGNUP_EMAIL_IP_LIMIT);
    }

    // ---- 요청 검사 ----

    @Test
    @DisplayName("A-13·A-14: Origin 오류는 403, JSON 아님 415, 본문 오류 400이고 증명을 바꾸지 않는다. 쿠키 없음·중복은 SIGNUP_TOKEN_INVALID")
    void requestGuards() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        for (String path : List.of(CODES, VERIFY)) {
            String body = path.equals(CODES) ? emailBody("a@example.com") : codeBody("123456");
            for (String origin : new String[] {null, "https://evil.example.test", "null"}) {
                MockHttpServletRequestBuilder request = post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .cookie(proof);
                if (origin != null) {
                    request.header("Origin", origin);
                }
                assertProblem(send(request), 403, "AUTH_FORBIDDEN");
            }
            assertProblem(
                    send(post(path)
                            .header("Origin", ORIGIN, "https://app.example.test")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body)
                            .cookie(proof)),
                    403,
                    "AUTH_FORBIDDEN");
            assertProblem(
                    send(post(path)
                            .header("Origin", ORIGIN)
                            .contentType(MediaType.TEXT_PLAIN)
                            .content(body)
                            .cookie(proof)),
                    415,
                    "UNSUPPORTED_MEDIA_TYPE");
            assertProblem(send(json(path, body)), 400, "SIGNUP_TOKEN_INVALID");
            assertProblem(
                    send(json(path, body, proof, new Cookie("signup_proof", proof.getValue()))),
                    400,
                    "SIGNUP_TOKEN_INVALID");
            assertProblem(
                    send(json(path, body, new Cookie("signup_proof", "not-a-proof"))), 400, "SIGNUP_TOKEN_INVALID");
        }
        for (String bad : List.of("", "{", "{}", "{\"email\":\"not-an-email\"}", "{\"email\":[]}")) {
            assertProblem(send(codes(bad, proof)), 400, "INVALID_INPUT");
        }
        assertThat(redis.opsForHash().get(proofKey(proof), "codeMac")).isNull();
        assertThat(redis.keys("auth:rl:signup-email:*")).isEmpty();
        assertThat(mailer.awaitSignup(200)).isNull();
        assertThat(send(codes(emailBody("a@example.com"), proof)).getStatus()).isEqualTo(202);
    }

    // ---- 충돌·동시성 ----

    @Test
    @DisplayName("확인한 주소의 활성 계정이 있으면 A-13은 드러내지 않고 A-9가 409 SOCIAL_EMAIL_CONFLICT이며 자동 연결하지 않는다")
    void verifiedEmailConflictDoesNotLink() throws Exception {
        member("owner@example.com", "owner1");
        Cookie proof = pendingNaver("naver-id-1");
        assertThat(send(codes(emailBody("OWNER@example.com"), proof)).getStatus())
                .isEqualTo(202);
        Mail mail = mailer.awaitSignup(5000);
        assertThat(send(verify(codeBody(mail.code()), proof)).getStatus()).isEqualTo(204);

        MockHttpServletResponse response = send(signup(BODY, proof));

        assertProblem(response, 409, "SOCIAL_EMAIL_CONFLICT");
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        assertThat(count("social_account")).isZero();
        assertThat(count("member")).isEqualTo(1);
        assertThat(redis.keys(PROOF_PREFIX + "*")).hasSize(1);
    }

    @Test
    @DisplayName("동시 요청: 맞는 코드 두 번은 하나만 204, 확인된 증명의 A-9 두 번은 하나만 201이다")
    void concurrentVerifyAndSignupSpendOnce() throws Exception {
        Cookie proof = pendingNaver("naver-id-1");
        send(codes(emailBody("a@example.com"), proof));
        Mail mail = mailer.awaitSignup(5000);

        assertThat(race(() -> send(verify(codeBody(mail.code()), proof)).getStatus()))
                .containsExactlyInAnyOrder(204, 400);
        assertThat(race(() -> send(signup(BODY, proof)).getStatus())).containsExactlyInAnyOrder(201, 400);
        assertThat(count("member")).isEqualTo(1);
        assertThat(count("social_account")).isEqualTo(1);
    }

    // ---- 도우미 ----

    private interface Call {
        int status() throws Exception;
    }

    private static List<Integer> race(Call call) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return call.status();
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitField(String key, String field, String expected) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (expected.equals(redis.opsForHash().get(key, field))) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(redis.opsForHash().get(key, field)).isEqualTo(expected);
    }

    private static String proofKey(Cookie proof) {
        return PROOF_PREFIX + RefreshTokenCodec.hash(proof.getValue());
    }

    private static String emailBody(String email) {
        return "{\"email\":\"" + email + "\"}";
    }

    private static String codeBody(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private static MockHttpServletRequestBuilder json(String path, String body, Cookie... cookies) {
        MockHttpServletRequestBuilder request = post(path)
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return cookies.length == 0 ? request : request.cookie(cookies);
    }

    private static MockHttpServletRequestBuilder codes(String body, Cookie proof) {
        return json(CODES, body, proof);
    }

    private static MockHttpServletRequestBuilder verify(String body, Cookie proof) {
        return json(VERIFY, body, proof);
    }

    private static MockHttpServletRequestBuilder signup(String body, Cookie proof) {
        return json(SIGNUP, body, proof);
    }

    private static void assertProblem(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(response.getContentAsString()).contains("\"code\":\"" + code + "\"");
    }

    private static void assertRedirect(MockHttpServletResponse response, String status) {
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).isEqualTo(FE + status);
    }

    /** 확인 대기 증명을 받아 A-13·A-14까지 마친다. */
    private Cookie verifiedNaver(String profileId, String email) throws Exception {
        Cookie proof = pendingNaver(profileId);
        assertThat(send(codes(emailBody(email), proof)).getStatus()).isEqualTo(202);
        Mail mail = mailer.awaitSignup(5000);
        assertThat(send(verify(codeBody(mail.code()), proof)).getStatus()).isEqualTo(204);
        return proof;
    }

    private LocalDateTime emailVerifiedAt(String email) {
        return jdbc.queryForObject("SELECT email_verified_at FROM member WHERE email = ?", LocalDateTime.class, email);
    }

    /** M-18 메일 대체 확인 대상 여부(기존 재인증 조회를 그대로 쓴다). */
    private boolean reauthEmailVerified(String email) {
        long id = jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
        return reauth.findReauthTarget(id).orElseThrow().emailVerified();
    }

    /** DB 저장 형식(KST LocalDateTime). 증명에는 epoch ms로 기록되므로 ms로 자른다. */
    private static LocalDateTime kst(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ClockConfig.KST);
    }

    /** A-7→A-8 Naver 신규(항상 미검증)로 확인 대기 증명 쿠키를 받는다. */
    private Cookie pendingNaver(String profileId) throws Exception {
        MockHttpServletResponse response = naverCallback(profileId, "naver-mail@example.com");
        assertRedirect(response, "NEED_EMAIL_VERIFICATION");
        return response.getCookie("signup_proof");
    }

    private MockHttpServletResponse naverCallback(String profileId, String email) throws Exception {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", profileId);
        if (email != null) {
            profile.put("email", email);
        }
        FAKE.respondUserInfo(Map.of("resultcode", "00", "message", "success", "response", profile));
        Flow flow = start("naver");
        FAKE.respondIdToken(FAKE.sign(claims(flow, "fake-naver-client", "naver-oidc-sub")));
        return callback(flow);
    }

    private MockHttpServletResponse google(String subject, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        Flow flow = start("google");
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder(claims(flow, "fake-google-client", subject));
        change.accept(builder);
        FAKE.respondIdToken(FAKE.sign(builder.build()));
        return callback(flow);
    }

    private record Flow(String provider, Map<String, String> query, Cookie cookie) {}

    private Flow start(String provider) throws Exception {
        MockHttpServletResponse response = send(get("/api/v1/auth/oauth2/" + provider));
        assertThat(response.getStatus()).isEqualTo(302);
        Map<String, String> query = new LinkedHashMap<>(UriComponentsBuilder.fromUriString(response.getRedirectedUrl())
                .build(true)
                .getQueryParams()
                .toSingleValueMap());
        return new Flow(provider, query, response.getCookie("oauth_state_" + provider));
    }

    private MockHttpServletResponse callback(Flow flow) throws Exception {
        return send(get("/api/v1/auth/oauth2/" + flow.provider + "/callback")
                .param("code", CODE)
                .param("state", flow.query.get("state"))
                .cookie(flow.cookie));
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

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private void member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                nickname);
    }

    private long count(String tableAndWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + tableAndWhere, Long.class);
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM member");
    }
}
