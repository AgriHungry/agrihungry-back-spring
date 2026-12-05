package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.auth.mapper.SessionCleanupMapper;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.session.WithdrawnSessionCleanup;
import com.agrihungry.auth.support.RedisFaultProxy;
import com.agrihungry.auth.support.RedisFaultProxy.Fault;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-27: 탈퇴 뒤 Redis 세션 정리({@link WithdrawnSessionCleanup})를 실제 MySQL·Redis로 검증한다. 앱은 장애 중계({@link RedisFaultProxy})를 거쳐 Redis에
 * 접속한다. M-6 HTTP가 없으므로 {@link MemberWithdrawalService}를 직접 호출한다. 스케줄러는 꺼 두고 작업을 직접 부른다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(RefreshRedisOutageIntegrationTest.ProxiedStores.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class WithdrawnSessionCleanupIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String COOKIE = "refresh_token";

    /** 세션 생성·정리 스크립트의 키에만 있는 표식. 로그인이 없는 구간에서는 정리 스크립트만 가리킨다. */
    private static final String PURGE_MARKER = ":closed";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RedisFaultProxy proxy;

    @Autowired
    private LettuceConnectionFactory connectionFactory;

    @Autowired
    private MemberWithdrawalService withdrawals;

    @Autowired
    private WithdrawnSessionCleanup cleanup;

    @MockitoSpyBean
    private AuthSessionStore sessions;

    @MockitoSpyBean
    private SessionCleanupMapper queue;

    @MockitoSpyBean
    private FollowMapper follows;

    private long alice;
    private long bob;

    @BeforeEach
    void setUp() throws Exception {
        proxy.restore();
        awaitRedis();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
        alice = member("alice@example.com", "alice1");
        bob = member("bob@example.com", "bob222");
    }

    @AfterEach
    void tearDown() throws Exception {
        proxy.restore();
        awaitRedis();
        reset(sessions, queue, follows);
        deleteRows();
    }

    @Test
    @DisplayName("성공: 커밋 직후 탈퇴 회원의 세션·:used·낡은 인덱스 항목만 지우고 남의 세션과 같은 이메일로 재가입한 새 계정은 남긴다")
    void purgesOnlyWithdrawnMemberSessions() throws Exception {
        Tokens first = login("alice@example.com");
        Tokens rotated = refresh(login("alice@example.com"));
        Tokens other = refresh(login("bob@example.com"));
        assertThat(redis.hasKey(used(rotated.sid()))).isTrue();
        // 만료로 세션이 사라진 항목(:used만 남음)과, 다른 회원의 세션을 가리키는 잘못된 항목.
        String stale = UUID.randomUUID().toString();
        redis.opsForSet().add(index(alice), stale, other.sid());
        redis.opsForSet().add(used(stale), "orphan");

        withdrawals.withdraw(alice);

        assertThat(redis.hasKey(session(first.sid()))).isFalse();
        assertThat(redis.hasKey(session(rotated.sid()))).isFalse();
        assertThat(redis.hasKey(used(rotated.sid()))).isFalse();
        assertThat(redis.hasKey(used(stale))).isFalse();
        assertThat(redis.hasKey(index(alice))).isFalse();
        assertThat(redis.getExpire(closed(alice)))
                .isBetween(1L, Duration.ofHours(24).toSeconds());
        assertThat(jobs()).isEmpty();
        assertThat(redis.hasKey(session(other.sid()))).isTrue();
        assertThat(redis.hasKey(used(other.sid()))).isTrue();
        assertThat(redis.opsForSet().members(index(bob))).containsExactly(other.sid());
        assertThat(redis.hasKey(closed(bob))).isFalse();
        assertThat(send(refreshRequest(rotated)).getStatus()).isEqualTo(401);
        refresh(other);

        long rejoined = member("alice@example.com", "alice1");
        assertThat(rejoined).isNotEqualTo(alice);
        Tokens fresh = login("alice@example.com");
        assertThat(cleanup.processDue(10)).isZero();
        cleanup.purgeNow(alice);
        assertThat(redis.opsForSet().members(index(rejoined))).containsExactly(fresh.sid());
        refresh(fresh);
    }

    @Test
    @DisplayName("원자성: 정리 의도를 기록한 뒤 탈퇴 트랜잭션이 실패하면 기록도 탈퇴도 없고 세션은 그대로다")
    void laterFailureRollsBackJobAndWithdrawal() throws Exception {
        Tokens tokens = login("alice@example.com");
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw new IllegalStateException("injected failure");
                })
                .when(follows)
                .deleteAllByFollowing(alice);

        assertThatThrownBy(() -> withdrawals.withdraw(alice)).hasMessageContaining("injected failure");

        verify(queue).enqueue(eq(alice), any());
        assertNothingHappened(tokens);
    }

    @Test
    @DisplayName("원자성: 정리 의도를 기록하지 못하면 탈퇴도 커밋되지 않는다")
    void jobInsertFailureRollsBackWithdrawal() throws Exception {
        Tokens tokens = login("alice@example.com");
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw new IllegalStateException("injected enqueue failure");
                })
                .when(queue)
                .enqueue(anyLong(), any());

        assertThatThrownBy(() -> withdrawals.withdraw(alice)).hasMessageContaining("injected enqueue failure");

        assertNothingHappened(tokens);
    }

    @Test
    @DisplayName("장애: Redis가 내려가도 탈퇴는 커밋되어 인증이 막히고, 실패한 정리는 백오프로 남았다가 복구 뒤 늦게 생긴 세션까지 지운다")
    void outageKeepsDurableJobUntilRecovery() throws Exception {
        Tokens tokens = login("alice@example.com");
        Tokens other = login("bob@example.com");
        long carol = member("carol@example.com", "carol3");

        proxy.down();
        withdrawals.withdraw(alice);
        withdrawals.withdraw(carol);

        assertThat(status(alice)).isEqualTo("WITHDRAWN");
        assertThat(job(alice).get("attempts")).isEqualTo(1);
        assertThat((String) job(alice).get("last_error")).isNotBlank().doesNotContain("auth:");
        assertThat((LocalDateTime) job(alice).get("next_attempt_at"))
                .isAfter(((LocalDateTime) job(alice).get("created_at")).plusMinutes(1));
        // 백오프 중에는 가져가지 않는다.
        assertThat(cleanup.processDue(10)).isZero();
        assertThat(job(alice).get("attempts")).isEqualTo(1);
        // 장애 중의 한 실행은 첫 실패에서 멈춘다.
        makeDue();
        assertThat(cleanup.processDue(10)).isZero();
        assertThat(jobs()).extracting(row -> row.get("attempts")).containsExactlyInAnyOrder(1, 2);

        proxy.restore();
        awaitRedis();
        assertThat(redis.hasKey(session(tokens.sid()))).isTrue();
        // 키가 남아 있어도 커밋된 WITHDRAWN이 막는다.
        assertThat(send(get("/api/v1/members/me").header("Authorization", "Bearer " + tokens.access()))
                        .getStatus())
                .isEqualTo(401);
        // 탈퇴 전에 활성 확인을 통과했고 정리가 실행되기 전에 저장된 로그인 세션도 인덱스에 있으므로 함께 지워진다.
        String late = UUID.randomUUID().toString();
        assertThat(sessions.create(late, alice, 0, "hash", Instant.now(), Duration.ofDays(14)))
                .isTrue();

        makeDue();
        assertThat(cleanup.processDue(10)).isEqualTo(2);

        assertThat(jobs()).isEmpty();
        assertThat(redis.hasKey(session(tokens.sid()))).isFalse();
        assertThat(redis.hasKey(session(late))).isFalse();
        assertThat(redis.hasKey(index(alice))).isFalse();
        assertThat(redis.hasKey(session(other.sid()))).isTrue();
        assertThat(cleanup.processDue(10)).isZero();
    }

    @Test
    @DisplayName("묶음: 한 번에 100개만 지우고, 다음 묶음이 실패하면 남은 세션과 기록을 유지했다가 복구 뒤 이어서 끝낸다")
    void boundedBatchesResumeAfterFailure() throws Exception {
        for (int i = 0; i < 250; i++) {
            sessions.create(UUID.randomUUID().toString(), alice, 0, "hash" + i, Instant.now(), Duration.ofDays(14));
        }

        withdrawals.withdraw(alice);

        assertThat(redis.opsForSet().size(index(alice))).isEqualTo(150);
        assertThat(sessionKeys()).hasSize(150);
        assertThat(job(alice).get("attempts")).isEqualTo(0);
        assertThat(job(alice).get("last_error")).isNull();

        proxy.down();
        assertThat(cleanup.processDue(10)).isZero();
        assertThat(job(alice).get("attempts")).isEqualTo(1);
        proxy.restore();
        awaitRedis();
        assertThat(sessionKeys()).hasSize(150);

        makeDue();
        assertThat(cleanup.processDue(1)).isZero();
        assertThat(sessionKeys()).hasSize(50);
        assertThat(job(alice).get("attempts")).isEqualTo(0);
        assertThat(job(alice).get("last_error")).isNull();
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(sessionKeys()).isEmpty();
        assertThat(jobs()).isEmpty();
    }

    @Test
    @DisplayName("응답 유실: 정리가 실행됐지만 응답이 없으면 기록을 남기고, 다시 처리해도 같은 결과로 끝난다")
    void lostReplyKeepsJobAndRepeatIsSafe() throws Exception {
        Tokens tokens = login("alice@example.com");
        Tokens other = login("bob@example.com");
        warmUpPurgeScript();

        Fault fault = proxy.holdReply(PURGE_MARKER);
        withdrawals.withdraw(alice);

        assertThat(fault.awaitReply()).isEqualTo(":0\r\n");
        assertThat(job(alice).get("attempts")).isEqualTo(1);
        proxy.restore();
        awaitRedis();
        assertThat(redis.hasKey(session(tokens.sid()))).isFalse();

        makeDue();
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(jobs()).isEmpty();
        assertThat(redis.hasKey(session(other.sid()))).isTrue();
    }

    @Test
    @DisplayName("재전송: 응답 전에 연결이 끊겨 클라이언트 라이브러리가 정리 명령을 다시 보내도 한 번에 끝난다")
    void retransmittedPurgeCompletes() throws Exception {
        Tokens tokens = login("alice@example.com");
        warmUpPurgeScript();

        Fault fault = proxy.dropReplyAndDisconnect(PURGE_MARKER);
        withdrawals.withdraw(alice);

        assertThat(fault.awaitReply()).isEqualTo(":0\r\n");
        assertThat(jobs()).isEmpty();
        assertThat(redis.hasKey(session(tokens.sid()))).isFalse();
    }

    @Test
    @DisplayName("진행 중 로그인: 활성 확인 뒤 탈퇴와 정리가 끝나면 세션을 만들지 못하고 로그인 실패가 된다")
    void loginFinishingAfterCleanupCreatesNoSession() throws Exception {
        AtomicBoolean withdrawn = new AtomicBoolean();
        doAnswer(invocation -> {
                    if (withdrawn.compareAndSet(false, true)) {
                        withdrawals.withdraw(alice);
                    }
                    return invocation.callRealMethod();
                })
                .when(sessions)
                .create(anyString(), anyLong(), anyInt(), anyString(), any(), any());

        MockHttpServletResponse response = send(loginRequest("alice@example.com"));

        assertThat(withdrawn).isTrue();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(JsonPath.<String>read(response.getContentAsString(), "$.code"))
                .isEqualTo("AUTH_INVALID_CREDENTIALS");
        assertThat(response.getHeader("Set-Cookie")).isNull();
        assertThat(sessionKeys()).isEmpty();
        assertThat(redis.hasKey(index(alice))).isFalse();
        assertThat(jobs()).isEmpty();
    }

    @Test
    @DisplayName("작업자 경합: 임대 중인 항목은 가져가지 않고, 임대가 끝나 두 작업자가 겹쳐 처리해도 안전하다")
    void leaseExcludesOtherWorkersAndOverlapIsSafe() throws Exception {
        login("alice@example.com");
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
                    if (first.compareAndSet(true, false)) {
                        claimed.countDown();
                        if (!release.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("latch timeout");
                        }
                    }
                    return invocation.callRealMethod();
                })
                .when(sessions)
                .purgeMember(anyLong(), anyInt());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> slow = pool.submit(() -> withdrawals.withdraw(alice));
            assertThat(claimed.await(30, TimeUnit.SECONDS)).isTrue();

            assertThat(cleanup.processDue(10)).isZero();
            assertThat(job(alice).get("attempts")).isEqualTo(1);

            // 첫 작업자가 멈췄거나 죽어 임대가 끝난 상태.
            makeDue();
            assertThat(cleanup.processDue(10)).isEqualTo(1);
            release.countDown();
            slow.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jobs()).isEmpty();
        assertThat(sessionKeys()).isEmpty();
    }

    @Test
    @DisplayName("방어: 활성 회원을 가리키는 기록은 Redis를 건드리지 않고 버린다")
    void activeMemberJobIsDropped() throws Exception {
        Tokens tokens = login("bob@example.com");
        jdbc.update(
                "INSERT INTO auth_session_cleanup (member_id, attempts, next_attempt_at, created_at)"
                        + " VALUES (?, 0, '2000-01-01', '2000-01-01')",
                bob);

        assertThat(cleanup.processDue(10)).isZero();

        assertThat(jobs()).isEmpty();
        verify(sessions, never()).purgeMember(anyLong(), anyInt());
        refresh(tokens);
    }

    // ------------------------------------------------------------------ 도우미

    private record Tokens(String access, String refresh) {
        String sid() {
            return refresh.substring(0, 36);
        }
    }

    private void assertNothingHappened(Tokens tokens) throws Exception {
        assertThat(status(alice)).isEqualTo("ACTIVE");
        assertThat(jobs()).isEmpty();
        verify(sessions, never()).purgeMember(anyLong(), anyInt());
        assertThat(redis.hasKey(closed(alice))).isFalse();
        assertThat(redis.opsForSet().members(index(alice))).containsExactly(tokens.sid());
        refresh(tokens);
    }

    /** 장애를 걸기 전에 스크립트를 Redis에 올려, 표식이 첫 실행의 NOSCRIPT 응답에 걸리지 않게 한다. */
    private void warmUpPurgeScript() {
        sessions.purgeMember(Long.MAX_VALUE, 1);
    }

    private static String session(String sid) {
        return "auth:session:" + sid;
    }

    private static String used(String sid) {
        return "auth:session:" + sid + ":used";
    }

    private static String index(long memberId) {
        return "auth:member:" + memberId + ":sessions";
    }

    private static String closed(long memberId) {
        return "auth:member:" + memberId + ":closed";
    }

    private Set<String> sessionKeys() {
        return redis.keys("auth:session:*");
    }

    private List<Map<String, Object>> jobs() {
        return jdbc.queryForList("SELECT * FROM auth_session_cleanup ORDER BY id");
    }

    private Map<String, Object> job(long memberId) {
        return jdbc.queryForMap("SELECT * FROM auth_session_cleanup WHERE member_id = ?", memberId);
    }

    private void makeDue() {
        jdbc.update("UPDATE auth_session_cleanup SET next_attempt_at = '2000-01-01'");
    }

    private String status(long memberId) {
        return jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, memberId);
    }

    private long member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                passwordEncoder.encode(PASSWORD),
                nickname);
        return jdbc.queryForObject("SELECT id FROM member WHERE active_email = ?", Long.class, email);
    }

    private void deleteRows() {
        for (String table :
                List.of("auth_session_cleanup", "follow", "member_signup_consent", "social_account", "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    private static MockHttpServletRequestBuilder loginRequest(String email) {
        return post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
    }

    private static MockHttpServletRequestBuilder refreshRequest(Tokens tokens) {
        return post("/api/v1/auth/refresh")
                .header("Origin", "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .cookie(new Cookie(COOKIE, tokens.refresh()));
    }

    private Tokens login(String email) throws Exception {
        return tokens(send(loginRequest(email)));
    }

    private Tokens refresh(Tokens tokens) throws Exception {
        return tokens(send(refreshRequest(tokens)));
    }

    private static Tokens tokens(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return new Tokens(
                JsonPath.read(response.getContentAsString(), "$.accessToken"),
                response.getCookie(COOKIE).getValue());
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    /** 장애를 걷은 뒤 앱의 연결이 다시 쓸 수 있을 때까지 기다린다(Lettuce 재연결 간격). */
    private void awaitRedis() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try (var connection = connectionFactory.getConnection()) {
                connection.ping();
                return;
            } catch (RuntimeException e) {
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
    }

    /** 매퍼(JDK 프록시)를 spy로 감싸면 추상 메서드의 실제 호출은 기본 응답(위임)으로 한다(docs/db/mybatis.md 11.8). */
    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }
}
