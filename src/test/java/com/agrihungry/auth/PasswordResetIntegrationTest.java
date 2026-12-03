package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mail.PasswordResetMailer.NotDeliveredException;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.CapturingPasswordResetMailer.Mail;
import com.agrihungry.auth.support.CapturingPasswordResetMailerConfig;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.testcontainers.junit.jupiter.Testcontainers;

/** A-10~A-12를 실제 MySQL·Redis로 검증한다: 계정 존재 비노출, 한도·만료 경계, 1회용 상태, 실패 경계, 자격 증명 무효화. */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class, CapturingPasswordResetMailerConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
class PasswordResetIntegrationTest {

    private static final String EMAIL = "resetter@example.com";
    private static final String OLD = "correct-horse-1";
    private static final String NEW = "fresh-battery-2";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    @Autowired
    private CapturingPasswordResetMailer mailer;

    @MockitoSpyBean
    private MemberPasswordJdbcRepository passwords;

    @MockitoSpyBean
    private PlatformTransactionManager transactionManager;

    private long memberId;

    @BeforeEach
    void setUp() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
        memberId = insert(EMAIL, passwordEncoder.encode(OLD), "재설정", "ACTIVE");
        mailer.reset();
        // 고정 창 경계가 결과를 흔들지 않도록 시간 창의 시작에 맞춘다.
        clock.reset();
        clock.advance(Duration.ofSeconds(3600 - clock.instant().getEpochSecond() % 3600));
    }

    @Test
    @DisplayName("성공: 202→200→204. 해시·auth_version이 바뀌고 기존 access·refresh·비밀번호는 거부되며 자동 로그인은 없다")
    void success_invalidatesAllCredentials(CapturedOutput output) throws Exception {
        MockHttpServletResponse first = login(OLD);
        MockHttpServletResponse second = login(OLD);

        MockHttpServletResponse requested = requestCode(" ReSetter@Example.com ");
        assertThat(requested.getStatus()).isEqualTo(202);
        assertThat(requested.getHeader("Cache-Control")).contains("no-store");
        assertThat(JsonPath.<Integer>read(requested.getContentAsString(), "$.expiresIn"))
                .isEqualTo(300);
        Mail mail = mailer.await(5000);
        assertThat(mail.email()).isEqualTo(EMAIL);
        assertThat(mail.code()).matches("[0-9]{6}");
        assertRedisHidesSecrets(mail.code());

        MockHttpServletResponse verified = verify(EMAIL, mail.code());
        assertThat(verified.getStatus()).isEqualTo(200);
        assertThat(verified.getHeader("Cache-Control")).contains("no-store");
        assertThat(JsonPath.<Integer>read(verified.getContentAsString(), "$.expiresIn"))
                .isEqualTo(600);
        String token = token(verified);
        assertThat(token).hasSize(43);
        assertRedisHidesSecrets(token);

        MockHttpServletResponse reset = reset(token, NEW);
        assertThat(reset.getStatus()).isEqualTo(204);
        assertThat(reset.getHeader("Set-Cookie")).isNull();
        assertThat(authVersion()).isEqualTo(1);

        for (MockHttpServletResponse session : List.of(first, second)) {
            assertThat(changePassword(session, OLD, "unused-password-9").getStatus())
                    .isEqualTo(401);
            assertThat(refresh(session).getStatus()).isEqualTo(401);
        }
        assertThat(login(OLD).getStatus()).isEqualTo(401);
        assertThat(login(NEW).getStatus()).isEqualTo(200);
        assertThat(code(reset(token, "another-staple-3"))).isEqualTo("RESET_TOKEN_INVALID");
        assertThat(authVersion()).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain(token, NEW).doesNotContainPattern("\\b" + mail.code() + "\\b");
    }

    @Test
    @DisplayName("없는·탈퇴·비밀번호 없는 이메일도 같은 202·같은 저장 형태·같은 재발급 제한이며 메일은 보내지 않는다")
    void requestDoesNotRevealAccounts() throws Exception {
        insert("social@example.com", null, "소셜", "ACTIVE");
        insert("gone@example.com", "{noop}x", "탈퇴", "WITHDRAWN");
        String expected = requestCode(EMAIL).getContentAsString();
        assertThat(mailer.await(5000)).isNotNull();

        for (String email : new String[] {"nobody@example.com", "social@example.com", "gone@example.com"}) {
            MockHttpServletResponse response = requestCode(email);
            assertThat(response.getStatus()).isEqualTo(202);
            assertThat(response.getContentAsString()).isEqualTo(expected);
            assertThat(requestCode(email).getStatus()).isEqualTo(429);
            assertThat(code(verify(email, "000000"))).isEqualTo("RESET_CODE_INVALID");
        }
        assertThat(mailer.await(300)).isNull();
        assertThat(redis.keys("auth:pwreset:code:*")).hasSize(4);
        assertThat(redis.keys("auth:pwreset:proof:*")).isEmpty();
    }

    @Test
    @DisplayName("전달 여부를 모르는 발송 실패: 대상이 아닌 이메일과 같은 202이고 코드는 유지되며 주소·코드는 로그에 남지 않는다")
    void ambiguousDeliveryFailure(CapturedOutput output) throws Exception {
        mailer.onSend(sent -> {
            throw new IllegalStateException("delivery failed for " + sent.email() + " " + sent.code());
        });

        MockHttpServletResponse failed = requestCode(EMAIL);
        MockHttpServletResponse ineligible = requestCode("nobody@example.com");

        assertSameAccepted(failed, ineligible);
        Mail mail = mailer.await(5000);
        awaitLog(output, "password reset mail failed");
        assertThat(output.getAll()).doesNotContain(EMAIL).doesNotContainPattern("\\b" + mail.code() + "\\b");
        assertThat(verify(EMAIL, mail.code()).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("확실한 미전달: 같은 202, 그 코드는 무효이고 만료 전후 응답이 대상이 아닌 이메일과 같다")
    void definiteDeliveryFailureRevokesCode(CapturedOutput output) throws Exception {
        mailer.onSend(sent -> {
            throw new NotDeliveredException();
        });

        assertSameAccepted(requestCode(EMAIL), requestCode("nobody@example.com"));
        Mail mail = mailer.await(5000);
        awaitRevoked();

        assertThat(code(verify(EMAIL, mail.code()))).isEqualTo("RESET_CODE_INVALID");
        assertThat(code(verify("nobody@example.com", mail.code()))).isEqualTo("RESET_CODE_INVALID");
        clock.advance(Duration.ofMinutes(5));
        assertThat(code(verify(EMAIL, mail.code()))).isEqualTo("RESET_CODE_EXPIRED");
        assertThat(code(verify("nobody@example.com", mail.code()))).isEqualTo("RESET_CODE_EXPIRED");
        assertThat(redis.keys("auth:pwreset:proof:*")).isEmpty();
    }

    @Test
    @DisplayName("늦게 실패한 이전 발송은 그 사이 발급한 새 코드를 무효화하지 않는다")
    void lateFailureKeepsNewerCode(CapturedOutput output) throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        mailer.onSend(sent -> {
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new NotDeliveredException();
        });
        assertThat(requestCode(EMAIL).getStatus()).isEqualTo(202);
        assertThat(mailer.await(5000)).isNotNull();

        mailer.onSend(sent -> {});
        clock.advance(Duration.ofSeconds(60));
        String newer = issue();
        release.countDown();
        awaitLog(output, "cause=not-delivered");

        // 실패 로그 뒤의 무효화 호출이 끝날 시간을 준다. 새 코드는 어느 순서로도 남아야 한다.
        assertThat(mailer.await(500)).isNull();
        assertThat(verify(EMAIL, newer).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("재발급은 60초 뒤부터이며 이전 코드를 무효화한다. 이메일 한도는 3회/15분이다")
    void resendIntervalAndEmailLimit() throws Exception {
        String old = issue();
        clock.advance(Duration.ofSeconds(59));
        MockHttpServletResponse tooSoon = requestCode(EMAIL);
        assertThat(tooSoon.getStatus()).isEqualTo(429);
        assertThat(tooSoon.getHeader("Retry-After")).isEqualTo("1");

        clock.advance(Duration.ofSeconds(1));
        String fresh = issue();
        // 난수가 우연히 같을 수 있으므로(1/10^6) 다를 때만 이전 코드 거부를 확인한다.
        if (!fresh.equals(old)) {
            assertThat(verify(EMAIL, old).getStatus()).isEqualTo(400);
        }
        assertThat(verify(EMAIL, fresh).getStatus()).isEqualTo(200);

        clock.advance(Duration.ofSeconds(60));
        issue();
        clock.advance(Duration.ofSeconds(60));
        MockHttpServletResponse limited = requestCode(EMAIL);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isEqualTo("720");

        clock.advance(Duration.ofSeconds(720));
        assertThat(requestCode(EMAIL).getStatus()).isEqualTo(202);
    }

    @Test
    @DisplayName("IP 한도는 20회/시간이며 이메일이 달라도 합산한다")
    void ipLimit() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(requestCode("ip" + i + "@example.com").getStatus()).isEqualTo(202);
        }
        MockHttpServletResponse limited = requestCode(EMAIL);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isEqualTo("3600");
        assertThat(mailer.await(300)).isNull();

        clock.advance(Duration.ofHours(1));
        assertThat(requestCode(EMAIL).getStatus()).isEqualTo(202);
    }

    @Test
    @DisplayName("실패 4회 뒤에는 성공하고, 5회째 실패는 코드를 폐기한다. 형식 오류는 세지 않는다")
    void failureLimit() throws Exception {
        String code = issue();
        for (int i = 0; i < 4; i++) {
            assertThat(code(verify(EMAIL, wrong(code)))).isEqualTo("RESET_CODE_INVALID");
        }
        assertThat(code(verify(EMAIL, "12345"))).isEqualTo("INVALID_INPUT");
        assertThat(verify(EMAIL, code).getStatus()).isEqualTo(200);
        assertThat(code(verify(EMAIL, code))).isEqualTo("RESET_CODE_INVALID");

        clock.advance(Duration.ofSeconds(60));
        String next = issue();
        for (int i = 0; i < 5; i++) {
            verify(EMAIL, wrong(next));
        }
        assertThat(code(verify(EMAIL, next))).isEqualTo("RESET_CODE_INVALID");
    }

    @Test
    @DisplayName("코드는 5분, 재설정 토큰은 10분에 만료한다")
    void expiry() throws Exception {
        String code = issue();
        clock.advance(Duration.ofMinutes(5));
        assertThat(code(verify(EMAIL, code))).isEqualTo("RESET_CODE_EXPIRED");
        assertThat(code(verify(EMAIL, wrong(code)))).isEqualTo("RESET_CODE_EXPIRED");

        String second = issue();
        clock.advance(Duration.ofMinutes(5).minusMillis(1));
        String token = token(verify(EMAIL, second));
        clock.advance(Duration.ofMinutes(10));
        assertThat(code(reset(token, NEW))).isEqualTo("RESET_TOKEN_INVALID");

        clock.advance(Duration.ofMinutes(15));
        String third = token(verify(EMAIL, issue()));
        clock.advance(Duration.ofMinutes(10).minusMillis(1));
        assertThat(reset(third, NEW).getStatus()).isEqualTo(204);
    }

    @Test
    @DisplayName("새 비밀번호 검증 실패는 재설정 토큰을 소비하지 않는다")
    void invalidPasswordKeepsProof() throws Exception {
        String token = token(verify(EMAIL, issue()));
        for (String invalid : new String[] {"short", "a".repeat(73)}) {
            assertThat(code(reset(token, invalid))).isEqualTo("INVALID_INPUT");
        }
        assertThat(reset(token, NEW).getStatus()).isEqualTo(204);
    }

    @Test
    @DisplayName("동시 검증은 증명 하나만 만들고, 동시 소비는 하나만 성공한다")
    void concurrentUseIsSingle() throws Exception {
        String code = issue();
        List<MockHttpServletResponse> verifications = concurrently(() -> verify(EMAIL, code));
        List<MockHttpServletResponse> won =
                verifications.stream().filter(r -> r.getStatus() == 200).toList();
        assertThat(won).hasSize(1);
        assertThat(redis.keys("auth:pwreset:proof:*")).hasSize(1);
        String token = token(won.getFirst());

        assertThat(concurrently(() -> reset(token, NEW)))
                .filteredOn(r -> r.getStatus() == 204)
                .hasSize(1);
        assertThat(authVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("토큰 발급 뒤 M-5로 비밀번호를 바꾸면 토큰은 그 비밀번호를 덮어쓰지 못한다")
    void passwordChangeAfterIssueWins() throws Exception {
        String token = token(verify(EMAIL, issue()));
        String changed = "changed-by-owner-4";
        assertThat(changePassword(login(OLD), OLD, changed).getStatus()).isEqualTo(200);

        assertThat(code(reset(token, NEW))).isEqualTo("RESET_TOKEN_INVALID");

        assertThat(authVersion()).isEqualTo(1);
        assertThat(login(changed).getStatus()).isEqualTo(200);
        assertThat(login(NEW).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("토큰은 발급 대상 계정에 묶인다. 탈퇴 뒤 같은 이메일로 다시 가입한 계정에는 쓸 수 없다")
    void proofIsBoundToAccount() throws Exception {
        String token = token(verify(EMAIL, issue()));
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);
        long replacement = insert(EMAIL, passwordEncoder.encode(OLD), "새계정", "ACTIVE");

        assertThat(code(reset(token, NEW))).isEqualTo("RESET_TOKEN_INVALID");

        assertThat(jdbc.queryForObject("SELECT auth_version FROM member WHERE id = ?", Integer.class, replacement))
                .isZero();
        assertThat(login(OLD).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("토큰 발급 뒤 버전 증가·비밀번호 제거가 있으면 토큰은 쓸 수 없다")
    void staleProofIsRejected() throws Exception {
        for (String change : new String[] {"auth_version = auth_version + 1", "password_hash = NULL"}) {
            setUp();
            String token = token(verify(EMAIL, issue()));
            jdbc.update("UPDATE member SET " + change + " WHERE id = ?", memberId);
            int version = authVersion();
            assertThat(code(reset(token, NEW))).isEqualTo("RESET_TOKEN_INVALID");
            assertThat(authVersion()).isEqualTo(version);
        }
    }

    @Test
    @DisplayName("커밋 전 실패는 변경이 없고 토큰은 되살아나지 않는다")
    void failureBeforeCommit() throws Exception {
        String token = token(verify(EMAIL, issue()));
        doThrow(new IllegalStateException("injected"))
                .when(passwords)
                .resetPassword(anyLong(), anyInt(), anyString(), any());

        assertThat(code(reset(token, NEW))).isEqualTo("AUTH_STATE_UNAVAILABLE");

        assertThat(authVersion()).isZero();
        assertThat(code(reset(token, NEW))).isEqualTo("RESET_TOKEN_INVALID");
    }

    @Test
    @DisplayName("커밋 결과 불명(실제로는 적용됨): 별도 503이며 그 토큰과 먼저 발급한 다른 토큰 모두 다시 적용되지 않는다")
    void ambiguousCommit() throws Exception {
        String earlier = token(verify(EMAIL, issue()));
        clock.advance(Duration.ofSeconds(60));
        String token = token(verify(EMAIL, issue()));
        doAnswer(invocation -> {
                    invocation.callRealMethod();
                    throw new TransactionSystemException("injected");
                })
                .when(transactionManager)
                .commit(any(TransactionStatus.class));

        assertThat(code(reset(token, NEW))).isEqualTo("PASSWORD_RESET_OUTCOME_UNKNOWN");

        Mockito.reset(transactionManager);
        assertThat(authVersion()).isEqualTo(1);
        for (String spent : new String[] {token, earlier}) {
            assertThat(code(reset(spent, "another-staple-3"))).isEqualTo("RESET_TOKEN_INVALID");
        }
        assertThat(authVersion()).isEqualTo(1);
        assertThat(login(NEW).getStatus()).isEqualTo(200);
    }

    private static void assertSameAccepted(MockHttpServletResponse eligible, MockHttpServletResponse other)
            throws Exception {
        assertThat(eligible.getStatus()).isEqualTo(202);
        assertThat(other.getStatus()).isEqualTo(202);
        assertThat(eligible.getContentAsString()).isEqualTo(other.getContentAsString());
    }

    /** 발송 스레드의 로그를 최대 5초 기다린다. */
    private void awaitLog(CapturedOutput output, String text) throws InterruptedException {
        for (int i = 0; i < 100 && !output.getAll().contains(text); i++) {
            Thread.sleep(50);
        }
        assertThat(output.getAll()).contains(text);
    }

    private void awaitRevoked() throws InterruptedException {
        for (int i = 0; i < 100 && !revoked(); i++) {
            Thread.sleep(50);
        }
        assertThat(revoked()).isTrue();
    }

    private boolean revoked() {
        return redis.keys("auth:pwreset:code:*").stream()
                .anyMatch(key -> "revoked".equals(redis.opsForHash().get(key, "codeMac")));
    }

    private String issue() throws Exception {
        assertThat(requestCode(EMAIL).getStatus()).isEqualTo(202);
        return mailer.await(5000).code();
    }

    private static String wrong(String code) {
        return "%06d".formatted((Integer.parseInt(code) + 1) % 1_000_000);
    }

    private long insert(String email, String hash, String nickname, String status) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, withdrawn_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, 'USER', ?, 0,"
                        + " IF(? = 'WITHDRAWN', NOW(6), NULL), NOW(6), NOW(6))",
                email,
                hash,
                nickname,
                status,
                status);
        return jdbc.queryForObject("SELECT MAX(id) FROM member WHERE email = ?", Long.class, email);
    }

    private int authVersion() {
        return jdbc.queryForObject("SELECT auth_version FROM member WHERE id = ?", Integer.class, memberId);
    }

    private void assertRedisHidesSecrets(String secret) {
        for (String key : redis.keys("auth:pwreset:*")) {
            assertThat(key).doesNotContain(secret, EMAIL);
            assertThat(redis.opsForHash().entries(key).values()).doesNotContain(secret, EMAIL);
            assertThat(redis.getExpire(key)).isBetween(1L, 600L);
        }
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn()
                .getResponse();
    }

    private MockHttpServletResponse requestCode(String email) throws Exception {
        return perform(post("/api/v1/auth/password-reset/codes"), "{\"email\":\"" + email + "\"}");
    }

    private MockHttpServletResponse verify(String email, String code) throws Exception {
        return perform(
                post("/api/v1/auth/password-reset/verifications"),
                "{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
    }

    private MockHttpServletResponse reset(String token, String password) throws Exception {
        return perform(
                patch("/api/v1/auth/password-reset"),
                "{\"resetToken\":\"" + token + "\",\"newPassword\":\"" + password + "\"}");
    }

    private MockHttpServletResponse login(String password) throws Exception {
        return perform(post("/api/v1/auth/login"), "{\"email\":\"" + EMAIL + "\",\"password\":\"" + password + "\"}");
    }

    private MockHttpServletResponse refresh(MockHttpServletResponse session) throws Exception {
        return perform(
                post("/api/v1/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(new Cookie(
                                "refresh_token",
                                session.getCookie("refresh_token").getValue())),
                "{}");
    }

    /** M-5. 이전 버전의 access면 비밀번호 대조 전에 401이다. */
    private MockHttpServletResponse changePassword(MockHttpServletResponse session, String current, String next)
            throws Exception {
        String access = JsonPath.read(session.getContentAsString(), "$.accessToken");
        return perform(
                patch("/api/v1/members/me/password").header("Authorization", "Bearer " + access),
                "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}");
    }

    private static String token(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.resetToken");
    }

    private static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }

    private static List<MockHttpServletResponse> concurrently(Callable<MockHttpServletResponse> action)
            throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(action));
            }
            List<MockHttpServletResponse> responses = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get());
            }
            return responses;
        }
    }
}
