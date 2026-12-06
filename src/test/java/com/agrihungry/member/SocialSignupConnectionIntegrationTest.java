package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.dto.SignupRequest.Agreements;
import com.agrihungry.member.repository.MemberRepository;
import com.agrihungry.member.repository.MemberSignupConsentRepository;
import com.agrihungry.member.repository.SocialAccountRepository;
import com.agrihungry.member.service.SocialSignupService;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.Cookie;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 소셜 최초 가입(A-9, {@link SocialSignupService}의 {@code NEVER} 범위)이 한 스레드에서 풀 커넥션을 몇 개 잡는지 실제 Hikari 풀로 본다
 * ({@code docs/db/mybatis.md} 9.1). 이 경로는 JPA 저장소와 Redis만 쓴다.
 *
 * <p>각 지점의 값은 그 호출이 끝난 직후의 풀 활성 커넥션 수다. 이 테스트 스레드 말고 풀을 쓰는 작업은 없다(스케줄러 꺼짐).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.connection-timeout=3000",
            "app.oauth.fe-callback-url=https://app.example.test/oauth/callback",
            "app.oauth.callback-base-url=http://localhost:8080",
            "app.oauth.google.enabled=true",
            "app.oauth.google.client-id=fake-google-client",
            "app.oauth.google.client-secret=fake-google-secret"
        })
class SocialSignupConnectionIntegrationTest {

    private static final int POOL_SIZE = 3;
    private static final Agreements AGREED = new Agreements(true, true, false, null);

    @Autowired
    private SocialSignupService socialSignup;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private SocialSignupProofStore proofs;

    @MockitoSpyBean
    private MemberRepository members;

    @MockitoSpyBean
    private SocialAccountRepository socialAccounts;

    @MockitoSpyBean
    private MemberSignupConsentRepository consents;

    /** 지점 이름 = 활성 커넥션 수. 호출 순서대로 쌓인다. */
    private final List<String> observed = new ArrayList<>();

    @BeforeEach
    void setUp() {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        observed.clear();
    }

    @AfterEach
    void clean() {
        reset(proofs, members, socialAccounts, consents);
        for (String table : List.of("member_signup_consent", "social_account", "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("대조: 동기화 범위에서 커넥션을 쥔 채 새 트랜잭션을 열면 이 방식으로 2개가 측정된다")
    void controlPathMeasuresTwo() {
        TransactionTemplate never = new TransactionTemplate(transactionManager);
        never.setPropagationBehavior(TransactionDefinition.PROPAGATION_NEVER);
        TransactionTemplate write = new TransactionTemplate(transactionManager);

        never.executeWithoutResult(outer -> {
            Connection bound = DataSourceUtils.getConnection(dataSource);
            observe("control.outsideTx");
            write.executeWithoutResult(inner -> {
                jdbc.queryForObject("SELECT 1", Integer.class);
                observe("control.insideTx");
            });
            DataSourceUtils.releaseConnection(bound, dataSource);
        });
        observe("control.return");

        System.out.println("[connections] control " + observed);
        assertThat(observed).containsExactly("control.outsideTx=1", "control.insideTx=2", "control.return=0");
    }

    @Test
    @DisplayName("A-9 성공(서비스): 어느 지점에서도 커넥션은 최대 1개이고 반환 뒤에는 0이다")
    void signUpHoldsAtMostOneConnection() {
        String token = proof("new@example.com");
        observeSignUp();

        socialSignup.signUp(token, "newbie", AGREED);
        observe("return");

        System.out.println("[connections] service " + observed);
        assertAtMostOne();
        assertAccounts(1);
    }

    @Test
    @DisplayName("A-9 성공(HTTP, OAuthLoginService 경유): 어느 지점에서도 커넥션은 최대 1개이고 응답 뒤에는 0이다")
    void httpSignUpHoldsAtMostOneConnection() throws Exception {
        String token = proof("new@example.com");
        observeSignUp();

        MockHttpServletResponse response = mockMvc.perform(post("/api/v1/auth/oauth2/signup")
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"newbie\",\"agreements\":{\"terms\":true,\"privacy\":true}}")
                        .cookie(new Cookie("signup_proof", token)))
                .andReturn()
                .getResponse();
        observe("return");

        System.out.println("[connections] http " + observed);
        assertThat(response.getStatus()).isEqualTo(201);
        assertAtMostOne();
        assertAccounts(1);
    }

    @Test
    @DisplayName("풀에 커넥션이 하나만 남아도 소셜 최초 가입이 끝난다")
    void signUpCompletesWithOneFreeConnection() throws SQLException {
        String token = proof("new@example.com");
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 0; i < POOL_SIZE - 1; i++) {
                held.add(dataSource.getConnection());
            }
            socialSignup.signUp(token, "newbie", AGREED);
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        assertAccounts(1);
        assertThat(activeConnections()).isZero();
    }

    @Test
    @DisplayName("사전 검사 거부(이메일 충돌·중복 닉네임): 커넥션은 최대 1개이고 끝난 뒤 0이다")
    void rejectedPreChecksReleaseConnections() {
        member("taken@example.com", "taken1");
        String emailTaken = proof("taken@example.com");
        String nicknameTaken = proof("new@example.com");
        observeSignUp();

        assertError(() -> socialSignup.signUp(emailTaken, "newbie", AGREED), ErrorCode.SOCIAL_EMAIL_CONFLICT);
        observe("emailConflict.return");
        assertError(() -> socialSignup.signUp(nicknameTaken, "taken1", AGREED), ErrorCode.NICKNAME_DUPLICATED);
        observe("duplicateNickname.return");

        System.out.println("[connections] pre-check " + observed);
        assertAtMostOne();
        assertThat(observed).contains("emailConflict.return=0", "duplicateNickname.return=0");
    }

    @Test
    @DisplayName("유일 키 위반 변환(검사 뒤 경합): 커넥션은 최대 1개이고 끝난 뒤 0이다")
    void translatedDuplicateKeyReleasesConnections() {
        String token = proof("new@example.com");
        observeSignUp();
        doAnswer(invocation -> {
                    // 이 스레드에서 쓰면 동기화 범위에 커넥션이 묶여 측정을 흐리므로 다른 스레드에서 커밋한다.
                    CompletableFuture.runAsync(() -> member("rival@example.com", "wanted"))
                            .get(10, TimeUnit.SECONDS);
                    Object result = proceed(invocation);
                    observe("proof.consume");
                    return result;
                })
                .when(proofs)
                .consume(anyString());

        assertError(() -> socialSignup.signUp(token, "wanted", AGREED), ErrorCode.NICKNAME_DUPLICATED);
        observe("duplicateKey.return");

        System.out.println("[connections] duplicate-key " + observed);
        assertAtMostOne();
        assertThat(observed).contains("duplicateKey.return=0");
        assertAccounts(0, 1);
    }

    private void observeSignUp() {
        doAnswer(after("proof.find")).when(proofs).find(anyString());
        doAnswer(after("members.findByActiveSocialIdentity"))
                .when(members)
                .findByActiveSocialIdentity(anyString(), anyString());
        doAnswer(after("members.countActiveByEmail")).when(members).countActiveByEmail(anyString());
        doAnswer(after("members.countActiveByNickname")).when(members).countActiveByNickname(anyString());
        doAnswer(after("proof.consume")).when(proofs).consume(anyString());
        doAnswer(after("tx.members.saveAndFlush")).when(members).saveAndFlush(any());
        doAnswer(after("tx.socialAccounts.saveAndFlush")).when(socialAccounts).saveAndFlush(any());
        doAnswer(after("tx.consents.save")).when(consents).save(any());
    }

    private Answer<Object> after(String point) {
        return invocation -> {
            try {
                return proceed(invocation);
            } finally {
                observe(point);
            }
        };
    }

    /** 저장소 spy(프록시)는 {@code callRealMethod()}를 쓸 수 없다({@code docs/db/mybatis.md} 11.8). */
    private static Object proceed(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }

    private void assertAtMostOne() {
        assertThat(observed).allSatisfy(point -> assertThat(point).matches(".*=[01]"));
    }

    private void observe(String point) {
        observed.add(point + "=" + activeConnections());
    }

    private int activeConnections() {
        try {
            return dataSource
                    .unwrap(HikariDataSource.class)
                    .getHikariPoolMXBean()
                    .getActiveConnections();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private String proof(String email) {
        return proofs.issue(SocialProvider.GOOGLE, "sub-" + email, email);
    }

    private void member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', NOW(6), NOW(6))",
                email,
                nickname);
    }

    private void assertAccounts(long expected) {
        assertAccounts(expected, expected);
    }

    private void assertAccounts(long linked, long memberRows) {
        assertThat(count("member")).isEqualTo(memberRows);
        assertThat(count("social_account")).isEqualTo(linked);
        assertThat(count("member_signup_consent")).isEqualTo(linked);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private static void assertError(Runnable call, ErrorCode expected) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }
}
