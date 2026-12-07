package com.agrihungry.notification.stream;

import static com.agrihungry.notification.stream.SseTestClient.EOF;
import static com.agrihungry.notification.stream.SseTestClient.HEARTBEAT;
import static com.agrihungry.notification.stream.SseTestClient.SIGNAL;
import static com.agrihungry.notification.stream.SseTestClient.STREAM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.member.service.FollowService;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.service.NotificationService;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * N-5를 실제 Tomcat(임의 포트)·실제 로그인·MySQL·Redis로 검증한다. 시간 설정은 운영 기본값이라 확인·만료 상한을 실제 타이머로 잰다. access token 만료만
 * {@link MutableClock}을 움직인다. 프록시는 {@link NotificationStreamProxyIntegrationTest}.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationStreamHttpIntegrationTest {

    private static final Duration PROMPT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(1500);
    /** revalidate 5s + tick 1s + 여유. */
    private static final Duration REVOCATION_BOUND = Duration.ofSeconds(8);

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
    private TransactionTemplate tx;

    @Autowired
    private FollowService follows;

    @Autowired
    private NotificationService notifications;

    @MockitoSpyBean
    private NotificationMapper repository;

    @MockitoSpyBean
    private NotificationStreams streams;

    private SseTestClient client;
    private long alice;
    private long bob;
    private long carol;

    @BeforeEach
    void setUp() {
        SseTestClient.clean(jdbc);
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        clock.reset();
        client = new SseTestClient("http://localhost:" + port);
        alice = SseTestClient.member(jdbc, passwordEncoder, "alice@example.com", "alice1");
        bob = SseTestClient.member(jdbc, passwordEncoder, "bob@example.com", "bob222");
        carol = SseTestClient.member(jdbc, passwordEncoder, "carol@example.com", "carol3");
    }

    @AfterEach
    void tearDown() {
        // 남은 연결을 비운다.
        streams.stop();
        client.close();
        SseTestClient.clean(jdbc);
        streams.start();
    }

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

    private int readOne(String token, long notificationId) throws Exception {
        return client.send("PATCH", "/api/v1/notifications/" + notificationId, token, "{\"read\":true}")
                .statusCode();
    }

    private int readAll(String token) throws Exception {
        return client.send("POST", "/api/v1/notifications/read-all", token, null)
                .statusCode();
    }

    private String unreadCount(String token) throws Exception {
        return client.send("GET", "/api/v1/notifications/unread-count", token, null)
                .body();
    }

    private HttpResponse<String> withdraw(String token, String password) throws Exception {
        return client.send(
                "POST", "/api/v1/members/me/withdrawal", token, "{\"agreed\":true,\"password\":\"" + password + "\"}");
    }

    private String memberStatus(long memberId) {
        return jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, memberId);
    }

    private long notificationCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification", Long.class);
    }

    @Test
    @DisplayName("열기: Bearer 헤더만 받는다. 없음·쿼리 token·불량·만료는 401 ProblemDetail")
    void openRequiresBearerHeader() throws Exception {
        String token = client.login("alice@example.com");

        for (SseTestClient.Stream rejected : List.of(
                client.open(null),
                client.open(STREAM + "?access_token=" + token, null),
                client.open(STREAM + "?token=" + token, null),
                client.open("not-a-token"))) {
            assertThat(rejected.response.statusCode()).isEqualTo(401);
            assertThat(rejected.response.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
            assertThat(rejected.next(PROMPT)).contains("\"code\":\"AUTH_UNAUTHORIZED\"");
        }

        clock.advance(Duration.ofMinutes(31));
        SseTestClient.Stream expired = client.open(token);
        assertThat(expired.response.statusCode()).isEqualTo(401);
        assertThat(expired.next(PROMPT)).contains("\"code\":\"AUTH_TOKEN_EXPIRED\"");
        assertThat(streams.openCount()).isZero();
    }

    @Test
    @DisplayName("열기: 200 text/event-stream, 캐시·버퍼링 금지 헤더, 연결 직후 신호, 15초 안팎의 heartbeat")
    void openHeadersInitialSignalAndHeartbeat() throws Exception {
        SseTestClient.Stream stream = connected(client.login("alice@example.com"));

        assertThat(stream.response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
        assertThat(stream.response.headers().firstValue("Cache-Control")).hasValue("private, no-store");
        assertThat(stream.response.headers().firstValue("X-Accel-Buffering")).hasValue("no");
        assertThat(stream.nextRaw(Duration.ofSeconds(13))).isNull();
        assertThat(stream.nextRaw(Duration.ofSeconds(5))).isEqualTo(HEARTBEAT);
    }

    @Test
    @DisplayName("커밋된 알림은 수신자의 모든 연결에만 신호를 보내며, 그때 N-2에 반영돼 있다")
    void signalsCommittedInsertToRecipientOnly() throws Exception {
        String aliceToken = client.login("alice@example.com");
        String bobToken = client.login("bob@example.com");
        SseTestClient.Stream first = connected(bobToken);
        SseTestClient.Stream second = connected(client.login("bob@example.com"));
        SseTestClient.Stream other = connected(client.login("carol@example.com"));

        assertThat(follow(aliceToken, bob)).isEqualTo(201);

        assertThat(first.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(second.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(client.send("GET", "/api/v1/notifications/unread-count", bobToken, null)
                        .body())
                .isEqualTo("{\"count\":1}");
        assertThat(other.next(QUIET)).isNull();
    }

    @Test
    @DisplayName("커밋 전에는 보내지 않고, 롤백이면 신호가 없다")
    void noSignalBeforeCommitOrAfterRollback() throws Exception {
        SseTestClient.Stream stream = connected(client.login("bob@example.com"));

        tx.executeWithoutResult(status -> {
            follows.follow(alice, bob);
            assertQuiet(stream);
            status.setRollbackOnly();
        });
        assertQuiet(stream);
        assertThat(notificationCount()).isZero();

        tx.executeWithoutResult(status -> {
            follows.follow(alice, bob);
            assertQuiet(stream);
        });
        assertThat(stream.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(notificationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("알림 저장이 실패한 요청(500)은 신호가 없다")
    void noSignalWhenInsertFails() throws Exception {
        String aliceToken = client.login("alice@example.com");
        SseTestClient.Stream stream = connected(client.login("bob@example.com"));
        doThrow(new DataAccessResourceFailureException("boom")).when(repository).insertAll(any(), any());

        assertThat(follow(aliceToken, bob)).isEqualTo(500);

        assertQuiet(stream);
        assertThat(notificationCount()).isZero();
    }

    @Test
    @DisplayName("신호 전달 실패는 커밋된 쓰기와 응답에 영향이 없다")
    void deliveryFailureDoesNotBreakWrite() throws Exception {
        String aliceToken = client.login("alice@example.com");
        doThrow(new IllegalStateException("delivery")).when(streams).signal(anyList());

        assertThat(follow(aliceToken, bob)).isEqualTo(201);

        verify(streams, atLeastOnce()).signal(List.of(bob));
        assertThat(notificationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("읽음 처리(N-3·N-4)로 미읽음이 바뀌면 그 회원의 모든 연결에만 커밋 뒤 신호, 변경 0건이면 없다")
    void readSignalsMemberStreamsOnlyWhenChanged() throws Exception {
        String bobToken = client.login("bob@example.com");
        assertThat(follow(client.login("alice@example.com"), bob)).isEqualTo(201);
        assertThat(follow(client.login("carol@example.com"), bob)).isEqualTo(201);
        long first = jdbc.queryForObject("SELECT MIN(id) FROM notification", Long.class);
        SseTestClient.Stream acting = connected(bobToken);
        SseTestClient.Stream otherDevice = connected(client.login("bob@example.com"));
        SseTestClient.Stream otherMember = connected(client.login("alice@example.com"));

        assertThat(readOne(bobToken, first)).isEqualTo(200);
        assertThat(acting.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(otherDevice.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(unreadCount(bobToken)).isEqualTo("{\"count\":1}");

        assertThat(readOne(bobToken, first)).isEqualTo(200);
        assertQuiet(otherDevice);

        assertThat(readAll(bobToken)).isEqualTo(204);
        assertThat(acting.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(otherDevice.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(unreadCount(bobToken)).isEqualTo("{\"count\":0}");

        assertThat(readAll(bobToken)).isEqualTo(204);
        assertQuiet(otherDevice);
        assertQuiet(otherMember);
    }

    @Test
    @DisplayName("읽음 처리도 커밋 전에는 보내지 않고, 롤백이면 신호가 없다")
    void noReadSignalBeforeCommitOrAfterRollback() throws Exception {
        assertThat(follow(client.login("alice@example.com"), bob)).isEqualTo(201);
        long id = jdbc.queryForObject("SELECT id FROM notification", Long.class);
        SseTestClient.Stream stream = connected(client.login("bob@example.com"));

        for (Runnable read :
                List.<Runnable>of(() -> notifications.markRead(bob, id), () -> notifications.markAllRead(bob))) {
            tx.executeWithoutResult(status -> {
                read.run();
                assertQuiet(stream);
                status.setRollbackOnly();
            });
            assertQuiet(stream);
        }

        tx.executeWithoutResult(status -> {
            notifications.markRead(bob, id);
            assertQuiet(stream);
        });
        assertThat(stream.next(PROMPT)).isEqualTo(SIGNAL);
    }

    @Test
    @DisplayName("신호 전달이 실패해도 읽음 처리는 성공하고 커밋된다")
    void deliveryFailureDoesNotBreakRead() throws Exception {
        String bobToken = client.login("bob@example.com");
        assertThat(follow(client.login("alice@example.com"), bob)).isEqualTo(201);
        assertThat(follow(client.login("carol@example.com"), bob)).isEqualTo(201);
        long first = jdbc.queryForObject("SELECT MIN(id) FROM notification", Long.class);
        clearInvocations(streams);
        doThrow(new IllegalStateException("delivery")).when(streams).signal(anyList());

        assertThat(readOne(bobToken, first)).isEqualTo(200);
        assertThat(readAll(bobToken)).isEqualTo(204);

        verify(streams, times(2)).signal(List.of(bob));
        assertThat(unreadCount(bobToken)).isEqualTo("{\"count\":0}");
    }

    @Test
    @DisplayName("같은 기기 로그아웃: 그 세션의 스트림만 닫히고 같은 회원의 다른 세션·다른 회원은 유지된다")
    void logoutClosesOnlyThatSession() throws Exception {
        String leaving = client.login("bob@example.com");
        SseTestClient.Stream closed = connected(leaving);
        SseTestClient.Stream sameMember = connected(client.login("bob@example.com"));
        SseTestClient.Stream otherMember = connected(client.login("carol@example.com"));

        assertThat(client.send("POST", "/api/v1/auth/logout", leaving, "{}").statusCode())
                .isEqualTo(204);

        assertThat(closed.next(REVOCATION_BOUND)).isEqualTo(EOF);
        assertThat(follow(client.login("alice@example.com"), bob)).isEqualTo(201);
        assertThat(sameMember.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(otherMember.next(QUIET)).isNull();
        assertThat(client.open(leaving).response.statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("비밀번호 변경(authVersion 증가): 이전 버전 token의 스트림은 모두 닫힌다")
    void authVersionChangeCloses() throws Exception {
        String changing = client.login("bob@example.com");
        SseTestClient.Stream current = connected(changing);
        SseTestClient.Stream otherDevice = connected(client.login("bob@example.com"));
        SseTestClient.Stream otherMember = connected(client.login("carol@example.com"));
        String body = "{\"currentPassword\":\"" + SseTestClient.PASSWORD + "\",\"newPassword\":\"changed-horse-2\"}";

        assertThat(client.send("PATCH", "/api/v1/members/me/password", changing, body)
                        .statusCode())
                .isEqualTo(200);

        assertThat(current.next(REVOCATION_BOUND)).isEqualTo(EOF);
        assertThat(otherDevice.next(REVOCATION_BOUND)).isEqualTo(EOF);
        assertThat(otherMember.next(QUIET)).isNull();
    }

    @Test
    @DisplayName("M-6 비밀번호 탈퇴(실제 API): 틀린 비밀번호는 400이고 유지, 성공 204 뒤 그 회원의 두 세션 스트림은 확인 주기 안에 닫히고 다른 회원은 유지된다")
    void passwordWithdrawalClosesAllMemberStreams() throws Exception {
        String acting = client.login("bob@example.com");
        String otherSession = client.login("bob@example.com");
        String aliceToken = client.login("alice@example.com");
        SseTestClient.Stream current = connected(acting);
        SseTestClient.Stream otherDevice = connected(otherSession);
        SseTestClient.Stream otherMember = connected(client.login("carol@example.com"));

        HttpResponse<String> wrong = withdraw(acting, "wrong-password-1");
        assertThat(wrong.statusCode()).isEqualTo(400);
        assertThat(wrong.body()).contains("\"code\":\"INVALID_CURRENT_PASSWORD\"");
        assertThat(memberStatus(bob)).isEqualTo("ACTIVE");
        // 쓰기 직전 확인을 통과해 신호가 온다 = 두 세션 모두 아직 유효하다. 이 신호를 소비해 이후 블록이 탈퇴 결과만 남게 한다.
        assertThat(follow(aliceToken, bob)).isEqualTo(201);
        assertThat(current.next(PROMPT)).isEqualTo(SIGNAL);
        assertThat(otherDevice.next(PROMPT)).isEqualTo(SIGNAL);

        long invokedAt = System.nanoTime();
        assertThat(withdraw(acting, SseTestClient.PASSWORD).statusCode()).isEqualTo(204);
        // 204는 커밋 뒤에만 나간다.
        assertThat(memberStatus(bob)).isEqualTo("WITHDRAWN");

        // 같은 요청 안의 즉시 종료가 아니라 다음 주기 확인(5s + tick 1s)에서의 논리적 종료가 계약이다. 하한은 두지 않는다.
        assertThat(current.next(REVOCATION_BOUND)).isEqualTo(EOF);
        Duration currentClosed = Duration.ofNanos(System.nanoTime() - invokedAt);
        assertThat(otherDevice.next(REVOCATION_BOUND)).isEqualTo(EOF);
        Duration otherDeviceClosed = Duration.ofNanos(System.nanoTime() - invokedAt);
        assertThat(currentClosed).isLessThanOrEqualTo(REVOCATION_BOUND);
        assertThat(otherDeviceClosed).isLessThanOrEqualTo(REVOCATION_BOUND);

        assertThat(follow(aliceToken, carol)).isEqualTo(201);
        assertThat(otherMember.next(PROMPT)).isEqualTo(SIGNAL);
        for (String revoked : List.of(acting, otherSession)) {
            SseTestClient.Stream reopened = client.open(revoked);
            assertThat(reopened.response.statusCode()).isEqualTo(401);
            assertThat(reopened.next(PROMPT)).contains("\"code\":\"AUTH_UNAUTHORIZED\"");
        }
    }

    @Test
    @DisplayName("access token 만료: 만료 시각부터 tick(1s) 안에 닫히고, 늦게 발급한 token의 스트림은 유지된다")
    void tokenExpiryCloses() throws Exception {
        SseTestClient.Stream early = connected(client.login("bob@example.com"));
        clock.advance(Duration.ofMinutes(20));
        SseTestClient.Stream late = connected(client.login("bob@example.com"));

        clock.advance(Duration.ofMinutes(10));

        assertThat(early.next(Duration.ofMillis(2500))).isEqualTo(EOF);
        assertThat(late.next(QUIET)).isNull();
    }

    @Test
    @DisplayName("회원당 5개를 넘으면 429와 Retry-After")
    void perMemberLimit() throws Exception {
        String token = client.login("bob@example.com");
        for (int i = 0; i < 5; i++) {
            connected(token);
        }

        SseTestClient.Stream sixth = client.open(token);

        assertThat(sixth.response.statusCode()).isEqualTo(429);
        assertThat(sixth.response.headers().firstValue("Retry-After")).hasValue("5");
        assertThat(sixth.next(PROMPT)).contains("\"code\":\"TOO_MANY_REQUESTS\"");
        connected(client.login("carol@example.com"));
    }

    @Test
    @DisplayName("클라이언트가 끊으면 다음 쓰기에서 정리되고 오류 로그가 없다. 다시 연결하면 즉시 신호")
    void clientDisconnectIsCleanedUp(CapturedOutput output) throws Exception {
        String token = client.login("bob@example.com");
        SseTestClient.Stream stream = connected(token);

        stream.close();
        await().atMost(Duration.ofSeconds(40))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> {
                    streams.signal(List.of(bob));
                    return streams.openCount() == 0;
                });
        // 비동기 오류 dispatch가 끝날 시간
        Thread.sleep(1000);

        assertThat(output.getAll()).doesNotContain("unhandled exception", "spring mvc error", " ERROR ");
        connected(token);
    }

    @Test
    @DisplayName("서버가 닫은 스트림의 비동기 재dispatch에 오류 로그가 없다")
    void serverCloseLeavesNoErrors(CapturedOutput output) throws Exception {
        String token = client.login("bob@example.com");
        SseTestClient.Stream stream = connected(token);
        client.send("POST", "/api/v1/auth/logout", token, "{}");

        assertThat(stream.next(REVOCATION_BOUND)).isEqualTo(EOF);
        Thread.sleep(1000);

        assertThat(output.getAll()).doesNotContain("unhandled exception", "spring mvc error", " ERROR ");
    }

    private static void assertQuiet(SseTestClient.Stream stream) {
        try {
            assertThat(stream.next(QUIET)).isNull();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
