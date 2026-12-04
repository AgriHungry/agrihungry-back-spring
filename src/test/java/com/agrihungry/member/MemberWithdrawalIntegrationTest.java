package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.repository.FollowJdbcRepository;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.agrihungry.member.service.ProfileImageCleanup;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 탈퇴 DB 트랜잭션({@link MemberWithdrawalService})을 실제 MySQL·Redis로 검증한다. M-6 HTTP와 재인증은 아직 없으므로 서비스를 직접 호출하고, 탈퇴 뒤의 차단·재사용은
 * 기존 API로 확인한다. 이미지 저장소는 메모리 가짜다.
 *
 * <p>{@link FollowJdbcRepository} spy는 마지막 DB 문장({@code deleteAllByFollowing}) 앞뒤에 실패·대기를 넣는 데만 쓴다. SQL은 실제로 실행한다.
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
    private FollowJdbcRepository follows;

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
        reset(follows);
        for (String table : List.of(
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
                    invocation.callRealMethod();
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
                    invocation.callRealMethod();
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
                    invocation.callRealMethod();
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
                    invocation.callRealMethod();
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

    // ------------------------------------------------------------------ 도우미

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
}
