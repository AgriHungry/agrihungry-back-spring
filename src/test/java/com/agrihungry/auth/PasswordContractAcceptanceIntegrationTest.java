package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.CapturingPasswordResetMailerConfig;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.jayway.jsonpath.JsonPath;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

/**
 * SCRUM-26 계약 대조(docs/verification/SCRUM-26-contract-acceptance.md)에서 기존 테스트가 HTTP 수준으로 확인하지 않던 항목: M-5의 두 503과
 * 명시적 재시도 결과, A-11이 실패 한도 뒤에 내는 응답.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, CapturingPasswordResetMailerConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PasswordContractAcceptanceIntegrationTest {

    private static final String EMAIL = "contract@example.com";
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
    private CapturingPasswordResetMailer mailer;

    @MockitoSpyBean
    private MemberPasswordMapper passwords;

    @MockitoSpyBean
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, '계약확인', 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                EMAIL,
                passwordEncoder.encode(OLD));
        mailer.reset();
    }

    @Test
    @DisplayName("M-5 커밋 전 실패: 503 AUTH_STATE_UNAVAILABLE, 쿠키·버전 유지, 같은 토큰의 명시적 재시도는 성공한다")
    void changeFailureBeforeCommit_canBeRetried() throws Exception {
        String access = access(login(OLD));
        doThrow(new IllegalStateException("injected"))
                .when(passwords)
                .replacePassword(anyLong(), anyInt(), anyString(), any());

        MockHttpServletResponse failed = change(access);

        assertFailure(failed, "AUTH_STATE_UNAVAILABLE");
        assertThat(authVersion()).isZero();

        Mockito.reset(passwords);
        assertThat(change(access).getStatus()).isEqualTo(200);
        assertThat(authVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("M-5 커밋 결과 불명(실제 적용됨): 503 PASSWORD_CHANGE_OUTCOME_UNKNOWN, 쿠키 유지, 같은 토큰 재시도는 401이고 이중 적용이 없다")
    void changeOutcomeUnknownButApplied() throws Exception {
        String access = access(login(OLD));
        failCommitAfterUpdate(true);

        assertFailure(change(access), "PASSWORD_CHANGE_OUTCOME_UNKNOWN");

        Mockito.reset(passwords, transactionManager);
        assertThat(authVersion()).isEqualTo(1);
        MockHttpServletResponse retried = change(access);
        assertThat(retried.getStatus()).isEqualTo(401);
        assertThat(code(retried)).isEqualTo("AUTH_UNAUTHORIZED");
        assertThat(authVersion()).isEqualTo(1);
        assertThat(login(NEW).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("M-5 커밋 결과 불명(실제 미적용): 응답은 적용된 경우와 같고, 이전 비밀번호가 그대로다")
    void changeOutcomeUnknownAndNotApplied() throws Exception {
        String access = access(login(OLD));
        failCommitAfterUpdate(false);

        assertFailure(change(access), "PASSWORD_CHANGE_OUTCOME_UNKNOWN");

        Mockito.reset(passwords, transactionManager);
        assertThat(authVersion()).isZero();
        assertThat(login(NEW).getStatus()).isEqualTo(401);
        assertThat(login(OLD).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("A-11은 429를 내지 않는다: 5회 실패로 코드를 폐기한 뒤의 시도와 코드가 없는 이메일은 계속 400 RESET_CODE_INVALID다")
    void verificationNeverRateLimits() throws Exception {
        assertThat(requestCode().getStatus()).isEqualTo(202);
        String code = mailer.await(5000).code();
        String wrong = "%06d".formatted((Integer.parseInt(code) + 1) % 1_000_000);

        for (int i = 0; i < 40; i++) {
            MockHttpServletResponse response = verify(EMAIL, wrong);
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(code(response)).isEqualTo("RESET_CODE_INVALID");
            assertThat(response.getHeader("Retry-After")).isNull();
        }
        assertThat(code(verify(EMAIL, code))).isEqualTo("RESET_CODE_INVALID");
        assertThat(code(verify("never-requested@example.com", wrong))).isEqualTo("RESET_CODE_INVALID");
    }

    /** 비밀번호 UPDATE 뒤의 커밋 한 번만 실패시킨다. 그 앞의 인증·조회 트랜잭션은 그대로 둔다. */
    private void failCommitAfterUpdate(boolean applied) {
        AtomicBoolean updated = new AtomicBoolean();
        doAnswer(invocation -> {
                    Object rows = callMapper(invocation);
                    updated.set(true);
                    return rows;
                })
                .when(passwords)
                .replacePassword(anyLong(), anyInt(), anyString(), any());
        doAnswer(invocation -> {
                    if (!updated.compareAndSet(true, false)) {
                        return invocation.callRealMethod();
                    }
                    if (applied) {
                        invocation.callRealMethod();
                    } else {
                        transactionManager.rollback(invocation.getArgument(0));
                    }
                    throw new TransactionSystemException("injected");
                })
                .when(transactionManager)
                .commit(any(TransactionStatus.class));
    }

    /** M-5의 503 두 가지는 모두 refresh 쿠키를 건드리지 않는다. */
    private static void assertFailure(MockHttpServletResponse response, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(code(response)).isEqualTo(code);
        assertThat(response.getHeader("Set-Cookie")).isNull();
    }

    private int authVersion() {
        return jdbc.queryForObject("SELECT auth_version FROM member WHERE email = ?", Integer.class, EMAIL);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn()
                .getResponse();
    }

    private MockHttpServletResponse login(String password) throws Exception {
        return perform(post("/api/v1/auth/login"), "{\"email\":\"" + EMAIL + "\",\"password\":\"" + password + "\"}");
    }

    private MockHttpServletResponse change(String access) throws Exception {
        return perform(
                patch("/api/v1/members/me/password").header("Authorization", "Bearer " + access),
                "{\"currentPassword\":\"" + OLD + "\",\"newPassword\":\"" + NEW + "\"}");
    }

    private MockHttpServletResponse requestCode() throws Exception {
        return perform(post("/api/v1/auth/password-reset/codes"), "{\"email\":\"" + EMAIL + "\"}");
    }

    private MockHttpServletResponse verify(String email, String code) throws Exception {
        return perform(
                post("/api/v1/auth/password-reset/verifications"),
                "{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
    }

    private static String access(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return JsonPath.read(response.getContentAsString(), "$.accessToken");
    }

    private static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }

    /** 매퍼(JDK 프록시)를 spy로 감싸면 추상 메서드의 실제 호출은 기본 응답(위임)으로 한다(docs/db/mybatis.md 11.8). */
    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }
}
