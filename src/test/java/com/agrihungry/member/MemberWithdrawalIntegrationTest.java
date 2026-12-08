package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.agrihungry.member.service.ProfileImageCleanup;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 탈퇴 DB 트랜잭션({@link MemberWithdrawalService})과 M-6 비밀번호 경로를 실제 MySQL·Redis로 검증한다. 트랜잭션 성질은 서비스를 직접 호출하고, 탈퇴 뒤의 차단·재사용은 API로
 * 확인한다. 이미지 저장소는 메모리 가짜다.
 *
 * <p>repository spy는 DB 문장 앞뒤에 실패·대기를 넣거나 호출을 확인하는 데만 쓴다. SQL은 실제로 실행한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class MemberWithdrawalIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RecordingImageStorage storage;

    @Autowired
    private ProfileImageCleanup cleanup;

    @Autowired
    private MemberWithdrawalService withdrawals;

    @Autowired
    private TransactionTemplate tx;

    @MockitoSpyBean
    private FollowMapper follows;

    @MockitoSpyBean
    private ProfileMapper profiles;

    @MockitoSpyBean
    private MemberPasswordMapper passwords;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);

    private long alice;
    private long bob;
    private long carol;

    @BeforeEach
    void setUp() {
        clean();
        storage.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        alice = member("alice@example.com", "alice1");
        bob = member("bob@example.com", "bob222");
        carol = member("carol@example.com", "carol3");
    }

    @AfterEach
    void clean() {
        reset(follows, profiles, passwords);
        for (String table : List.of(
                "provider_revocation_outbox",
                "notification",
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
                "post_image",
                "post",
                "follow",
                "member_signup_consent",
                "social_account",
                "profile_image_cleanup",
                "auth_session_cleanup",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("성공: 탈퇴 상태·유일성 해제·소셜 해제·좋아요와 양방향 팔로우 삭제·이미지 해제를 커밋하고 게시글·댓글과 남의 관계는 남긴다")
    void withdrawsAndKeepsAuthoredContent() throws Exception {
        String aliceKey = image(alice, "a");
        String bobKey = image(bob, "b");
        social(alice, "google-alice");
        social(bob, "google-bob");
        long alicePost = postBy(alice);
        long bobPost = postBy(bob);
        comment(bobPost, alice);
        like(bobPost, alice);
        like(alicePost, alice);
        like(alicePost, bob);
        follow(alice, bob);
        follow(bob, alice);
        follow(carol, alice);
        follow(bob, carol);
        String aliceToken = login("alice@example.com");
        String bobToken = login("bob@example.com");

        withdrawals.withdraw(alice);

        assertThat(memberStatus(alice)).isEqualTo("WITHDRAWN");
        assertThat(count(
                        "SELECT COUNT(*) FROM member WHERE id = ? AND withdrawn_at IS NOT NULL"
                                + " AND active_email IS NULL AND active_nickname IS NULL"
                                + " AND profile_image_key IS NULL AND profile_image_url IS NULL",
                        alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_like WHERE member_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_like WHERE member_id = ?", bob))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM follow WHERE follower_id = ? OR following_id = ?", alice, alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM follow")).isOne();
        assertThat(count("SELECT COUNT(*) FROM post WHERE deleted_at IS NULL")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM comment WHERE member_id = ? AND deleted_at IS NULL", alice))
                .isOne();
        // 커밋 뒤 이전 객체만 지운다.
        assertThat(storage.deleted).containsExactly(aliceKey);
        assertThat(storage.objects).containsOnlyKeys(bobKey);
        assertThat(pendingKeys()).isEmpty();
        assertThat(count(
                        "SELECT COUNT(*) FROM member WHERE id = ? AND status = 'ACTIVE'"
                                + " AND profile_image_key IS NOT NULL",
                        bob))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", bob))
                .isOne();
        // SCRUM-27 3단계 기본 꺼짐(app.oauth.revocation.worker.enabled=false): 소셜 연결이 있어도 폐기 기록을 만들지 않고 연결 목록도 읽지 않는다.
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", alice))
                .isZero();
        verify(passwords, never()).findActiveSocialLinks(anyLong());

        // 기존 인증·조회·팔로우 경로가 탈퇴 상태를 따른다.
        send(get("/api/v1/members/me"), aliceToken).andExpect(status().isUnauthorized());
        loginRequest("alice@example.com").andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/members/" + alice)).andExpect(status().isNotFound());
        send(post("/api/v1/members/" + alice + "/followers"), bobToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/members/" + bob + "/followers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    @DisplayName("식별자 재사용: 커밋 직후 같은 이메일·닉네임·소셜 subject로 새 회원을 만들 수 있고 이전 콘텐츠·관계는 이어지지 않는다")
    void identifiersAreReusableAfterCommit() throws Exception {
        social(alice, "google-alice");
        postBy(alice);
        follow(bob, alice);

        withdrawals.withdraw(alice);

        mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"password\":\"" + PASSWORD + "\","
                                + "\"nickname\":\"alice1\",\"agreements\":{\"terms\":true,\"privacy\":true}}"))
                .andExpect(status().isCreated());
        long rejoined =
                jdbc.queryForObject("SELECT id FROM member WHERE active_email = 'alice@example.com'", Long.class);
        assertThat(rejoined).isNotEqualTo(alice);
        social(rejoined, "google-alice");
        assertThat(count("SELECT COUNT(*) FROM post WHERE member_id = ?", rejoined))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
    }

    @Test
    @DisplayName("롤백: 마지막 문장 뒤 실패하면 상태·소셜·좋아요·팔로우·이미지·대기열이 모두 그대로고 저장소를 건드리지 않는다")
    void failureRollsBackEverything() {
        String key = image(alice, "a");
        social(alice, "google-alice");
        like(postBy(bob), alice);
        follow(alice, bob);
        follow(bob, alice);
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw new IllegalStateException("injected failure");
                })
                .when(follows)
                .deleteAllByFollowing(alice);

        // 예외 형식은 @Repository 프록시의 변환을 따르므로 메시지로 확인한다.
        assertThatThrownBy(() -> withdrawals.withdraw(alice)).hasMessageContaining("injected failure");

        assertUntouched(key);
        assertThatThrownBy(() -> member("alice@example.com", "other9")).hasMessageContaining("uk_member_active_email");
        assertThatThrownBy(() -> social(carol, "google-alice"))
                .hasMessageContaining("uk_social_account_provider_active_subject");
        verify(follows, times(1)).deleteAllByFollowing(alice);
    }

    @Test
    @DisplayName("교착 재시도: 매번 교착이면 최대 횟수 뒤 예외이고 커밋·객체 삭제가 없다")
    void exhaustedDeadlockRetriesCommitNothing() {
        String key = image(alice, "a");
        social(alice, "google-alice");
        like(postBy(bob), alice);
        follow(alice, bob);
        follow(bob, alice);
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw new CannotAcquireLockException(
                            "injected deadlock", new SQLException("Deadlock found", "40001", 1213));
                })
                .when(follows)
                .deleteAllByFollowing(alice);

        assertThatThrownBy(() -> withdrawals.withdraw(alice)).isInstanceOf(PessimisticLockingFailureException.class);

        assertUntouched(key);
        verify(follows, times(3)).deleteAllByFollowing(alice);
    }

    @Test
    @DisplayName("바깥 트랜잭션 안에서는 호출을 거부한다(커밋 전 객체 삭제 방지)")
    void refusesOuterTransaction() {
        String key = image(alice, "a");

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> withdrawals.withdraw(alice)))
                .isInstanceOf(IllegalTransactionStateException.class);

        assertThat(memberStatus(alice)).isEqualTo("ACTIVE");
        assertThat(storage.objects).containsOnlyKeys(key);
    }

    @Test
    @DisplayName("이미지 정리: 삭제 실패면 탈퇴는 성공하고 현재·이전 객체의 기록이 남아 재시도로 지워지며 남이 쓰는 객체는 보존한다")
    void imageCleanupRetriesAfterWithdrawal() {
        String previous = ownedKey(alice, "old");
        storage.put(previous, new byte[] {1}, "image/png");
        tx.executeWithoutResult(status -> cleanup.record(alice, previous));
        String current = image(alice, "current");
        String bobKey = image(bob, "b");
        storage.failDelete = true;

        withdrawals.withdraw(alice);

        assertThat(memberStatus(alice)).isEqualTo("WITHDRAWN");
        assertThat(pendingKeys()).containsExactlyInAnyOrder(previous, current);
        assertThat(storage.objects).containsOnlyKeys(previous, current, bobKey);

        storage.failDelete = false;
        jdbc.update("UPDATE profile_image_cleanup SET next_attempt_at = ?", base);
        assertThat(cleanup.processDue(10)).isEqualTo(2);

        assertThat(pendingKeys()).isEmpty();
        assertThat(storage.objects).containsOnlyKeys(bobKey);
    }

    @Test
    @DisplayName("소유 키가 없는 이전 URL은 해제만 하고 삭제를 예약하지 않는다")
    void legacyImageUrlIsOnlyDetached() {
        jdbc.update("UPDATE member SET profile_image_url = 'https://legacy.example.test/a.png' WHERE id = ?", alice);

        withdrawals.withdraw(alice);

        assertThat(count("SELECT COUNT(*) FROM member WHERE id = ? AND profile_image_url IS NULL", alice))
                .isOne();
        assertThat(pendingKeys()).isEmpty();
        assertThat(storage.deleted).isEmpty();
    }

    @Test
    @DisplayName("중복·동시 탈퇴: 한 번만 성공하고 나머지는 401이며 탈퇴 시각·삭제 기록이 바뀌지 않는다")
    void duplicateWithdrawalsSucceedOnce() throws Exception {
        image(alice, "a");
        storage.failDelete = true;
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int succeeded = 0;
        try {
            List<Future<?>> attempts = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                attempts.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    withdrawals.withdraw(alice);
                    return null;
                }));
            }
            for (Future<?> attempt : attempts) {
                try {
                    attempt.get(60, TimeUnit.SECONDS);
                    succeeded++;
                } catch (ExecutionException e) {
                    assertUnauthorized(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(succeeded).isOne();
        LocalDateTime withdrawnAt = withdrawnAt(alice);

        assertThatThrownBy(() -> withdrawals.withdraw(alice)).satisfies(this::assertUnauthorized);

        assertThat(withdrawnAt(alice)).isEqualTo(withdrawnAt);
        assertThat(pendingKeys()).hasSize(1);
    }

    @Test
    @DisplayName("팔로우 경합: 커밋 전 탈퇴 중인 회원을 팔로우하는 요청은 기다렸다가 404이고 관계가 남지 않는다")
    void followDuringWithdrawalWaitsAndIsRejected() throws Exception {
        String bobToken = login("bob@example.com");
        CountDownLatch deleted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
                    callMapper(invocation);
                    deleted.countDown();
                    await(release);
                    return null;
                })
                .when(follows)
                .deleteAllByFollowing(alice);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> withdrawal = pool.submit(() -> withdrawals.withdraw(alice));
            await(deleted);
            Future<Integer> following =
                    pool.submit(() -> send(post("/api/v1/members/" + alice + "/followers"), bobToken)
                            .andReturn()
                            .getResponse()
                            .getStatus());
            assertThatThrownBy(() -> following.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            withdrawal.get(30, TimeUnit.SECONDS);
            assertThat(following.get(30, TimeUnit.SECONDS)).isEqualTo(404);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
    }

    @Test
    @DisplayName("맞팔로우 동시 탈퇴: 실제 InnoDB 교착이 나도 전체 트랜잭션 재시도로 둘 다 탈퇴하고 관계·좋아요가 남지 않으며 이미지는 한 번씩 지운다")
    void mutualWithdrawalRetriesWholeTransaction() throws Exception {
        String aliceKey = image(alice, "a");
        String bobKey = image(bob, "b");
        follow(alice, bob);
        follow(bob, alice);
        long carolPost = postBy(carol);
        like(carolPost, alice);
        like(carolPost, bob);
        // 두 트랜잭션이 각자 첫 방향 DELETE를 마친 뒤 반대 방향을 지우게 한다. 재시도에서는 이미 열려 있어 기다리지 않는다.
        CountDownLatch ownFollowingsDeleted = new CountDownLatch(2);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
                    attempts.incrementAndGet();
                    callMapper(invocation);
                    ownFollowingsDeleted.countDown();
                    await(ownFollowingsDeleted);
                    return null;
                })
                .when(follows)
                .deleteAllByFollower(anyLong());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> both = List.of(
                    pool.submit(() -> withdrawals.withdraw(alice)), pool.submit(() -> withdrawals.withdraw(bob)));
            for (Future<?> withdrawal : both) {
                withdrawal.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(attempts).as("한 쪽이 교착 희생 뒤 처음부터 다시 실행됐다").hasValue(3);
        assertThat(count("SELECT COUNT(*) FROM member WHERE status = 'WITHDRAWN'"))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
        assertThat(count("SELECT COUNT(*) FROM post_like")).isZero();
        assertThat(storage.deleted).containsExactlyInAnyOrder(aliceKey, bobKey);
        assertThat(pendingKeys()).isEmpty();
    }

    // ------------------------------------------------------------------ M-6 HTTP

    @Test
    @DisplayName("M-6 성공: 204·쿠키 삭제 뒤 DB 탈퇴, 모든 기기의 Redis 세션 삭제, 이미지 객체 삭제까지 끝나고 이전 access·refresh는 401이다")
    void endpointRunsWholeLifecycle() throws Exception {
        String key = image(alice, "a");
        social(alice, "google-alice");
        like(postBy(bob), alice);
        follow(alice, bob);
        follow(bob, alice);
        MockHttpServletResponse first = loginRequest("alice@example.com")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse();
        String token = JsonPath.read(first.getContentAsString(), "$.accessToken");
        Cookie refresh = first.getCookies()[0];
        String otherDevice = login("alice@example.com");
        String bobToken = login("bob@example.com");
        assertThat(redis.keys("auth:session:*")).hasSize(3);

        withdrawRequest(token, passwordBody(PASSWORD))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(cookie().value(refresh.getName(), ""))
                .andExpect(cookie().maxAge(refresh.getName(), 0))
                .andExpect(cookie().path(refresh.getName(), "/api/v1/auth"))
                .andExpect(cookie().httpOnly(refresh.getName(), true))
                .andExpect(cookie().sameSite(refresh.getName(), "Lax"));

        assertThat(memberStatus(alice)).isEqualTo("WITHDRAWN");
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_like WHERE member_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
        assertThat(redis.keys("auth:session:*")).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM auth_session_cleanup")).isZero();
        assertThat(storage.deleted).containsExactly(key);
        assertThat(pendingKeys()).isEmpty();
        for (String stale : List.of(token, otherDevice)) {
            send(get("/api/v1/members/me"), stale).andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refresh)
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        send(get("/api/v1/members/me"), bobToken).andExpect(status().isOk());
        withdrawRequest(token, passwordBody(PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("M-6 인증: Bearer가 없거나 불량이면 401이고 아무것도 바뀌지 않는다")
    void endpointRequiresAuthentication() throws Exception {
        String key = prepareUntouched();

        mockMvc.perform(post("/api/v1/members/me/withdrawal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(passwordBody(PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        withdrawRequest("not-a-token", passwordBody(PASSWORD)).andExpect(status().isUnauthorized());

        assertUntouched(key);
    }

    @Test
    @DisplayName("M-6 형식: 동의가 JSON true가 아니거나 증명이 정확히 하나가 아니면 400 INVALID_INPUT이고 비밀번호 시도로 세지 않는다")
    void endpointRejectsInvalidShapes() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        String password = "\"password\":\"" + PASSWORD + "\"";

        for (String body : List.of(
                "{}",
                "{" + password + "}",
                "{\"agreed\":false," + password + "}",
                "{\"agreed\":null," + password + "}",
                "{\"agreed\":\"true\"," + password + "}",
                "{\"agreed\":1," + password + "}",
                "{\"agreed\":true}",
                "{\"agreed\":true,\"password\":null}",
                "{\"agreed\":true,\"password\":\"\"}",
                "{\"agreed\":true,\"password\":12345678901}",
                "{\"agreed\":true,\"reauthToken\":\"\"}",
                "{\"agreed\":true,\"reauthToken\":true}",
                "{\"agreed\":true," + password + ",\"reauthToken\":\"proof\"}",
                "{\"agreed\":true,\"password\":\"" + "a".repeat(1001) + "\"}",
                "[]",
                "{")) {
            withdrawRequest(token, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        }
        send(
                        post("/api/v1/members/me/withdrawal")
                                .contentType(MediaType.TEXT_PLAIN)
                                .content("x"),
                        token)
                .andExpect(status().isUnsupportedMediaType());

        assertUntouched(key);
        assertThat(redis.keys("auth:rl:password:*")).isEmpty();
    }

    @Test
    @DisplayName("M-6 증명 거부: 틀린 비밀번호, 발급 경로가 없는 reauthToken, 비밀번호 없는 계정은 각 계약 코드로 닫힌다")
    void endpointRejectsUnusableProofs() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        String tokenProof = "{\"agreed\":true,\"reauthToken\":\"unissued-proof\"}";

        for (String wrong : List.of("wrong-password-1", " " + PASSWORD, "a".repeat(73))) {
            rejected(token, passwordBody(wrong), "INVALID_CURRENT_PASSWORD");
        }
        rejected(token, tokenProof, "REAUTH_TOKEN_INVALID");
        jdbc.update("UPDATE member SET password_hash = NULL WHERE id = ?", alice);
        rejected(token, passwordBody(PASSWORD), "REAUTH_REQUIRED");
        rejected(token, tokenProof, "REAUTH_TOKEN_INVALID");

        assertUntouched(key);
        send(get("/api/v1/members/me"), token).andExpect(status().isOk());
    }

    @Test
    @DisplayName(
            "M-15~M-18 기본 꺼짐: M-15·M-18은 503 REAUTH_UNAVAILABLE, M-16은 503, M-17은 REAUTH_REQUIRED이며 아무 기록·쿠키도 만들지 않는다")
    void socialReauthDisabledByDefault() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        String origin = "http://localhost:5173";

        for (String provider : List.of("google", "naver")) {
            send(post("/api/v1/auth/oauth2/" + provider + "/reauth").header("Origin", origin), token)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("REAUTH_UNAVAILABLE"))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
            mockMvc.perform(get("/api/v1/auth/oauth2/" + provider + "/reauth/callback")
                            .param("state", "s")
                            .param("code", "c"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("REAUTH_UNAVAILABLE"));
        }
        send(
                        post("/api/v1/members/me/withdrawal-verifications")
                                .header("Origin", origin)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"),
                        token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REAUTH_REQUIRED"));
        send(
                        post("/api/v1/members/me/withdrawal-verifications/email-codes")
                                .header("Origin", origin)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"),
                        token)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("REAUTH_UNAVAILABLE"));
        // 지원하지 않는 제공자는 꺼짐보다 먼저 400이다.
        send(post("/api/v1/auth/oauth2/kakao/reauth").header("Origin", origin), token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_PROVIDER"));

        assertThat(redis.keys("auth:withdrawal-reauth:*")).isEmpty();
        assertUntouched(key);
    }

    @Test
    @DisplayName("M-6 시도 제한: M-5와 같은 카운터로 5회 실패하면 맞는 비밀번호도 429와 Retry-After다")
    void endpointIsRateLimited() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        for (int i = 0; i < AuthRateLimiter.LOGIN_EMAIL_LIMIT; i++) {
            rejected(token, passwordBody("wrong-password-1"), "INVALID_CURRENT_PASSWORD");
        }

        withdrawRequest(token, passwordBody(PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        send(
                        patch("/api/v1/members/me/password")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"currentPassword\":\"" + PASSWORD
                                        + "\",\"newPassword\":\"another-horse-2\"}"),
                        token)
                .andExpect(status().isTooManyRequests());

        assertUntouched(key);
    }

    @Test
    @DisplayName("M-6 경합: 대조 뒤 커밋 전인 비밀번호 변경은 행 잠금에서 기다렸다가 낡은 증명을 401로 거부한다")
    void concurrentPasswordChangeInvalidatesProof() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> change = pool.submit(() -> tx.executeWithoutResult(status -> {
                assertThat(passwords.replacePassword(alice, 0, passwordEncoder.encode("another-horse-2"), base))
                        .isOne();
                changed.countDown();
                await(release);
            }));
            await(changed);
            // 커밋 전이므로 요청의 인증·대조는 이전 버전을 읽고 통과한다.
            Future<MockHttpServletResponse> withdrawal = pool.submit(() ->
                    withdrawRequest(token, passwordBody(PASSWORD)).andReturn().getResponse());
            assertThatThrownBy(() -> withdrawal.get(3, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            verify(passwords).findActive(alice);
            verify(profiles).lockProfileImage(alice);
            release.countDown();
            change.get(30, TimeUnit.SECONDS);
            MockHttpServletResponse response = withdrawal.get(30, TimeUnit.SECONDS);
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertUntouched(key);
    }

    @Test
    @DisplayName("M-6 재시도: 교착 뒤의 새 시도도 auth_version을 다시 확인해, 그 사이 바뀌었으면 401이다")
    void everyAttemptRechecksAuthVersion() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
                    Object locked = callMapper(invocation);
                    if (attempts.incrementAndGet() == 2) {
                        // 두 번째 시도의 트랜잭션 안에서 버전을 올려, 첫 시도 뒤에 바뀐 상황을 만든다(거부되면 함께 롤백된다).
                        jdbc.update("UPDATE member SET auth_version = auth_version + 1 WHERE id = ?", alice);
                    }
                    return locked;
                })
                .when(profiles)
                .lockProfileImage(alice);
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(follows)
                .deleteAllByFollowing(alice);

        withdrawRequest(token, passwordBody(PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));

        assertThat(attempts).hasValue(2);
        verify(follows, times(1)).deleteAllByFollowing(alice);
        assertUntouched(key);
    }

    @Test
    @DisplayName("M-6 저장소 실패: 교착 재시도를 소진하면 503 AUTH_STATE_UNAVAILABLE이고 쿠키·데이터가 그대로다")
    void endpointReportsUnavailableState() throws Exception {
        String key = prepareUntouched();
        String token = login("alice@example.com");
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(follows)
                .deleteAllByFollowing(alice);

        withdrawRequest(token, passwordBody(PASSWORD))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        assertUntouched(key);
        send(get("/api/v1/members/me"), token).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 도우미

    /** {@link #assertUntouched}가 확인하는 상태를 만든다. */
    private String prepareUntouched() {
        String key = image(alice, "a");
        social(alice, "google-alice");
        like(postBy(bob), alice);
        follow(alice, bob);
        follow(bob, alice);
        return key;
    }

    private static String passwordBody(String password) {
        return "{\"agreed\":true,\"password\":\"" + password + "\"}";
    }

    private ResultActions withdrawRequest(String token, String body) throws Exception {
        return send(
                post("/api/v1/members/me/withdrawal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body),
                token);
    }

    private void rejected(String token, String body, String code) throws Exception {
        withdrawRequest(token, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    private static CannotAcquireLockException deadlock() {
        return new CannotAcquireLockException("injected deadlock", new SQLException("Deadlock found", "40001", 1213));
    }

    private void assertUntouched(String imageKey) {
        assertThat(memberStatus(alice)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT profile_image_key FROM member WHERE id = ?", String.class, alice))
                .isEqualTo(imageKey);
        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM post_like WHERE member_id = ?", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(2);
        assertThat(pendingKeys()).isEmpty();
        assertThat(storage.deleted).isEmpty();
    }

    private void assertUnauthorized(Throwable thrown) {
        assertThat(thrown)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_UNAUTHORIZED));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String ownedKey(long memberId, String name) {
        return "profile-images/" + memberId + "/" + name + ".png";
    }

    private String image(long memberId, String name) {
        String key = ownedKey(memberId, name);
        storage.put(key, new byte[] {1}, "image/png");
        jdbc.update(
                "UPDATE member SET profile_image_key = ?, profile_image_url = ? WHERE id = ?",
                key,
                "https://img.example.test/" + key,
                memberId);
        return key;
    }

    private List<String> pendingKeys() {
        return jdbc.queryForList("SELECT object_key FROM profile_image_cleanup", String.class);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private String memberStatus(long memberId) {
        return jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, memberId);
    }

    private LocalDateTime withdrawnAt(long memberId) {
        return jdbc.queryForObject("SELECT withdrawn_at FROM member WHERE id = ?", LocalDateTime.class, memberId);
    }

    private long member(String email, String nickname) {
        Map<String, Object> values = new HashMap<>();
        values.put("email", email);
        values.put("password_hash", passwordEncoder.encode(PASSWORD));
        values.put("nickname", nickname);
        values.put("role", "USER");
        values.put("status", "ACTIVE");
        values.put("auth_version", 0);
        values.put("created_at", base);
        values.put("updated_at", base);
        return insert("member", values);
    }

    private void social(long memberId, String subject) {
        insert(
                "social_account",
                Map.of(
                        "member_id", memberId,
                        "provider", "GOOGLE",
                        "subject", subject,
                        "created_at", base,
                        "updated_at", base));
    }

    private long postBy(long memberId) {
        return insert(
                "post",
                Map.of(
                        "member_id",
                        memberId,
                        "category",
                        "FREE",
                        "title",
                        "title",
                        "content",
                        "content",
                        "created_at",
                        base,
                        "updated_at",
                        base));
    }

    private void comment(long postId, long memberId) {
        insert(
                "comment",
                Map.of(
                        "post_id", postId,
                        "member_id", memberId,
                        "content", "comment",
                        "created_at", base,
                        "updated_at", base));
    }

    private void like(long postId, long memberId) {
        insert("post_like", Map.of("post_id", postId, "member_id", memberId, "created_at", base));
    }

    private void follow(long followerId, long followingId) {
        insert(
                "follow",
                Map.of(
                        "follower_id", followerId,
                        "following_id", followingId,
                        "created_at", base,
                        "updated_at", base));
    }

    private long insert(String table, Map<String, Object> values) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(values.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(values)
                .longValue();
    }

    private ResultActions loginRequest(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private String login(String email) throws Exception {
        String body = loginRequest(email)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private ResultActions send(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    /** 매퍼(JDK 프록시)를 spy로 감싸면 추상 메서드의 실제 호출은 기본 응답(위임)으로 한다(docs/db/mybatis.md 11.8). */
    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }
}
