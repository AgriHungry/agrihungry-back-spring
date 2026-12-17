package com.agrihungry.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.NewNotification;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 2026-12-04 요청자 결정(15 D15·API v2 §6) 중 두 항목을 실제 API·MySQL로 검증한다. 보관 90일은 {@code NotificationRetentionIntegrationTest}.
 *
 * <ul>
 *   <li>삭제된 글·댓글: 알림은 목록·미읽음 수에 남고 {@code target}만 {@code null}. 글이 삭제되면 그 아래 살아 있는 댓글의 알림도 {@code null}, 다른 글·살아 있는
 *       댓글의 알림은 그대로다. 목록과 N-3 단건 응답의 target이 같다.
 *   <li>N-4: 서버가 처리를 시작한 기준 시각까지(같은 시각 포함) 생성된 알림만 읽음. 1마이크로초 뒤 생성분은 미읽음. 처리 중 동시에 생성된 알림도 생성 시각 기준으로 갈린다.
 * </ul>
 *
 * 그 밖의 D15 항목(탈퇴 actor 표시, N-3 반복, 댓글·언급 병합)은 현재 가안을 바꾸지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class NotificationApprovedPolicyIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String URL = "/api/v1/notifications";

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
    private TransactionTemplate tx;

    @Autowired
    private NotificationMapper notifications;

    private final LocalDateTime base =
            LocalDateTime.now(ClockConfig.KST).minusDays(3).truncatedTo(ChronoUnit.SECONDS);

    private long alice;
    private long bob;
    private long carol;
    private String aliceToken;
    private String bobToken;
    private String carolToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        alice = member("d15-alice@example.com", "d15alice");
        bob = member("d15-bob@example.com", "d15bob");
        carol = member("d15-carol@example.com", "d15carol");
        aliceToken = login("d15-alice@example.com");
        bobToken = login("d15-bob@example.com");
        carolToken = login("d15-carol@example.com");
    }

    @AfterEach
    void clean() {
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
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    // =====================================================================================
    // (1) 삭제된 글·댓글 → target:null
    // =====================================================================================

    @Test
    @DisplayName(
            "삭제 경계(2026-12-17): 댓글만 삭제되면 그 알림은 글 target+commentDeleted, 글이 삭제되면 그 아래 살아 있는 댓글 알림까지 null, 다른 알림은 유지. 목록과 N-3 일치")
    void deletedTargets_onlyAffectedNotificationsLoseTarget() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        long keptPost = createPost(aliceToken);
        long deletedPost = createPost(aliceToken);
        long deletedComment = createComment(keptPost, bobToken, "@d15carol 지운 댓글", List.of(carol));
        long liveComment = createComment(keptPost, carolToken, "살아 있는 댓글", List.of());
        long commentUnderDeletedPost = createComment(deletedPost, bobToken, "@d15carol 글이 지워질 댓글", List.of(carol));
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(8);

        // 삭제 전: 모든 게시글·댓글 대상 알림에 target이 있다.
        assertThat(targets(bobToken))
                .containsOnly(
                        Map.of("type", "POST", "postId", (int) deletedPost),
                        Map.of("type", "POST", "postId", (int) keptPost));

        send(delete("/api/v1/posts/" + keptPost + "/comments/" + deletedComment), bobToken, null)
                .andExpect(status().isNoContent());
        send(delete("/api/v1/posts/" + deletedPost), aliceToken, null).andExpect(status().isNoContent());

        // 수신자 alice: COMMENT×3, FOLLOW. 최신순 = 글 삭제 아래 댓글, 살아 있는 댓글, 삭제 댓글, FOLLOW.
        assertThat(entries(aliceToken))
                .containsExactly(
                        entry("COMMENT", null),
                        entry("COMMENT", liveCommentTarget(keptPost, liveComment)),
                        entry("COMMENT", deletedCommentTarget(keptPost)),
                        entry("FOLLOW", Map.of("type", "MEMBER", "memberId", (int) bob)));
        // 수신자 bob: 지워진 글의 FOLLOWING_POST만 null.
        assertThat(entries(bobToken))
                .containsExactly(
                        entry("FOLLOWING_POST", null),
                        entry("FOLLOWING_POST", Map.of("type", "POST", "postId", (int) keptPost)));
        // 수신자 carol: 지워진 글 아래(댓글은 살아 있음)의 MENTION은 null, 댓글만 지워진 MENTION은 글 target+commentDeleted.
        assertThat(entries(carolToken))
                .containsExactly(entry("MENTION", null), entry("MENTION", deletedCommentTarget(keptPost)));
        assertThat(jdbc.queryForObject(
                        "SELECT deleted_at IS NULL FROM comment WHERE id = ?", Boolean.class, commentUnderDeletedPost))
                .isTrue();

        // 미읽음 수는 삭제와 무관하게 전부 센다.
        unread(aliceToken, 4);
        unread(bobToken, 2);
        unread(carolToken, 2);

        // N-3 단건 읽음 응답도 목록과 같은 target이다(COMMENT·MENTION 모두).
        assertSingleReadsMatchList(aliceToken);
        assertSingleReadsMatchList(carolToken);
    }

    @Test
    @DisplayName("일관성: 목록의 각 알림과 같은 알림의 N-3 응답은 target·actor·문구가 같다(삭제·탈퇴 actor 포함), 커서로 끝까지 읽어도 누락 없음")
    void listAndSingleReadAgree() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        send(post("/api/v1/members/" + alice + "/followers"), carolToken, null).andExpect(status().isCreated());
        long livePost = createPost(aliceToken);
        long goingPost = createPost(aliceToken);
        createComment(livePost, bobToken, "살아 있음", List.of());
        long goneComment = createComment(livePost, carolToken, "지움", List.of());
        createComment(goingPost, carolToken, "글이 지워짐", List.of());
        send(delete("/api/v1/posts/" + livePost + "/comments/" + goneComment), carolToken, null)
                .andExpect(status().isNoContent());
        send(delete("/api/v1/posts/" + goingPost), aliceToken, null).andExpect(status().isNoContent());
        markWithdrawn(carol);

        // 한 건씩 커서로 끝까지 읽는다(삭제 대상이 있어도 페이지에서 빠지지 않는다).
        List<Map<String, Object>> paged = new ArrayList<>();
        String cursor = null;
        do {
            String body = body(fetch(URL + "?size=1" + (cursor == null ? "" : "&cursor=" + cursor), aliceToken)
                    .andExpect(status().isOk()));
            List<Map<String, Object>> content = JsonPath.read(body, "$.content");
            paged.addAll(content);
            cursor = JsonPath.read(body, "$.nextCursor");
        } while (cursor != null);
        List<Map<String, Object>> whole = JsonPath.read(body(fetch(URL, aliceToken)), "$.content");
        assertThat(paged).isEqualTo(whole);
        assertThat(whole).hasSize(5); // FOLLOW×2, COMMENT×3
        // 글이 지워진 댓글 하나만 null. 댓글만 지워진 알림은 글 target(commentDeleted)이다.
        assertThat(whole.stream().filter(n -> n.get("target") == null)).hasSize(1);

        for (Map<String, Object> listed : whole) {
            long id = ((Number) listed.get("notificationId")).longValue();
            String single = body(send(patch(URL + "/" + id), aliceToken, "{\"read\":true}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.read").value(true)));
            Map<String, Object> read = JsonPath.read(single, "$");
            assertThat(read).containsKey("target");
            Map<String, Object> expected = new LinkedHashMap<>(listed);
            expected.put("read", true);
            assertThat(read).as("notification %d", id).isEqualTo(expected);
        }
        unread(aliceToken, 0);
    }

    // =====================================================================================
    // (2) N-4 기준 시각
    // =====================================================================================

    @Test
    @DisplayName("N-4 경계: 기준 시각 T와 같은 시각까지 생성된 알림만 읽음(read_at=T), T+1µs·이후 생성분은 미읽음")
    void readAll_boundaryIsServerReferenceTimeInclusive() throws Exception {
        LocalDateTime t = referenceTime();
        long before = insert(alice, bob, t.minusNanos(1_000));
        long exact = insert(alice, bob, t);
        long after = insert(alice, carol, t.plusNanos(1_000));
        long later = insert(alice, carol, t.plusSeconds(1));
        long others = insert(bob, alice, t.minusSeconds(1));

        send(post(URL + "/read-all"), aliceToken, null).andExpect(status().isNoContent());

        assertThat(readAt(before)).isEqualTo(t);
        assertThat(readAt(exact)).isEqualTo(t);
        assertThat(readAt(after)).isNull();
        assertThat(readAt(later)).isNull();
        assertThat(readAt(others)).isNull();
        unread(aliceToken, 2);
    }

    @Test
    @DisplayName("N-4 동시 생성: 처리 시작 전에 생성돼 커밋을 기다리던 알림은 커밋 후 읽음, 처리 중 기준 시각 뒤로 생성된 알림은 미읽음(교착 없음)")
    void readAll_concurrentCreation() throws Exception {
        LocalDateTime t = referenceTime();
        long committed = insert(alice, bob, t.minusSeconds(5));
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch pendingInserted = new CountDownLatch(1);
        CountDownLatch releasePending = new CountDownLatch(1);
        try {
            // 기준 시각 전에 생성(created_at < T)했지만 아직 커밋하지 않은 알림.
            Future<?> pending = pool.submit(() -> tx.executeWithoutResult(s -> {
                notifications.insertAll(
                        List.of(new NewNotification(alice, carol, NotificationType.FOLLOW, 9_001L, null, null)),
                        t.minusSeconds(1));
                pendingInserted.countDown();
                await(releasePending);
            }));
            await(pendingInserted);

            Future<Integer> readAll = pool.submit(() -> send(post(URL + "/read-all"), aliceToken, null)
                    .andReturn()
                    .getResponse()
                    .getStatus());
            // N-4는 미커밋 행의 잠금을 기다린다(그 행을 건너뛰고 끝나지 않는다).
            assertThatThrownBy(() -> readAll.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

            // N-4 처리 중 기준 시각 뒤로 생성되는 알림.
            Future<?> newer = pool.submit(() -> notifications.insertAll(
                    List.of(new NewNotification(alice, bob, NotificationType.FOLLOW, 9_002L, null, null)),
                    t.plusNanos(1_000)));

            releasePending.countDown();
            pending.get(30, TimeUnit.SECONDS);
            assertThat(readAll.get(30, TimeUnit.SECONDS)).isEqualTo(204);
            newer.get(30, TimeUnit.SECONDS);
        } finally {
            releasePending.countDown();
            pool.shutdownNow();
        }

        assertThat(readAt(committed)).isEqualTo(t);
        assertThat(jdbc.queryForObject("SELECT read_at FROM notification WHERE source_id = 9001", LocalDateTime.class))
                .isEqualTo(t);
        assertThat(jdbc.queryForObject(
                        "SELECT read_at IS NULL FROM notification WHERE source_id = 9002", Boolean.class))
                .isTrue();
        unread(aliceToken, 1);
    }

    @Test
    @DisplayName("N-4는 클라이언트 기준값을 받지 않는다: 본문·쿼리에 시각·ID를 넣어도 서버 기준 시각만 쓴다")
    void readAll_ignoresClientSuppliedBoundary() throws Exception {
        LocalDateTime t = referenceTime();
        long old = insert(alice, bob, t.minusDays(1));
        long future = insert(alice, carol, t.plusSeconds(10));
        send(
                        post(URL + "/read-all?before=" + t.plusDays(1) + "&lastNotificationId=" + future),
                        aliceToken,
                        "{\"before\":\"" + t.plusDays(1) + "\",\"lastNotificationId\":" + future + "}")
                .andExpect(status().isNoContent());
        assertThat(readAt(old)).isEqualTo(t);
        assertThat(readAt(future)).isNull();

        // 시계가 지나면 다음 요청의 기준 시각에 포함된다.
        clock.advance(Duration.ofSeconds(10));
        send(post(URL + "/read-all"), aliceToken, null).andExpect(status().isNoContent());
        assertThat(readAt(future)).isEqualTo(t.plusSeconds(10));
        unread(aliceToken, 0);
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /** 테스트 시계는 흐르지 않으므로 서버의 N-4 기준 시각은 이 값이다(KST, 마이크로초). */
    private LocalDateTime referenceTime() {
        return LocalDateTime.ofInstant(clock.instant(), ClockConfig.KST).truncatedTo(ChronoUnit.MICROS);
    }

    private static Map<String, Object> liveCommentTarget(long postId, long commentId) {
        Map<String, Object> target = new HashMap<>();
        target.put("type", "POST");
        target.put("postId", (int) postId);
        target.put("commentId", (int) commentId);
        target.put("commentDeleted", false);
        return target;
    }

    /** 댓글만 삭제된 알림의 target: 삭제된 댓글의 id는 내리지 않는다(키는 있고 값은 null). */
    private static Map<String, Object> deletedCommentTarget(long postId) {
        Map<String, Object> target = new HashMap<>();
        target.put("type", "POST");
        target.put("postId", (int) postId);
        target.put("commentId", null);
        target.put("commentDeleted", true);
        return target;
    }

    /** 목록의 각 알림을 N-3으로 읽어 target이 목록과 같은지 확인한다(읽음 상태만 바뀐다). */
    private void assertSingleReadsMatchList(String token) throws Exception {
        List<Map<String, Object>> listed =
                JsonPath.read(body(fetch(URL, token).andExpect(status().isOk())), "$.content");
        for (Map<String, Object> item : listed) {
            long id = ((Number) item.get("notificationId")).longValue();
            Map<String, Object> read = JsonPath.read(
                    body(send(patch(URL + "/" + id), token, "{\"read\":true}").andExpect(status().isOk())), "$");
            assertThat(read).as("target of notification %d", id).containsEntry("target", item.get("target"));
        }
    }

    private static Map<String, Object> entry(String type, Map<String, Object> target) {
        Map<String, Object> entry = new HashMap<>();
        entry.put("type", type);
        entry.put("target", target);
        return entry;
    }

    private List<Map<String, Object>> entries(String token) throws Exception {
        List<Map<String, Object>> content =
                JsonPath.read(body(fetch(URL, token).andExpect(status().isOk())), "$.content");
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : content) {
            assertThat(item).containsKey("target");
            result.add(entry((String) item.get("type"), asMap(item.get("target"))));
        }
        return result;
    }

    private List<Map<String, Object>> targets(String token) throws Exception {
        return entries(token).stream().map(e -> asMap(e.get("target"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value == null ? null : new HashMap<>((Map<String, Object>) value);
    }

    private long insertSeq = 5_000;

    private long insert(long recipient, long actor, LocalDateTime createdAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("recipient_id", recipient);
        row.put("actor_id", actor);
        row.put("type", "FOLLOW");
        row.put("source_type", "FOLLOW");
        row.put("source_id", insertSeq++);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("notification")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private LocalDateTime readAt(long id) {
        return jdbc.queryForObject("SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, id);
    }

    private void unread(String token, long expected) throws Exception {
        fetch(URL + "/unread-count", token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value((int) expected));
    }

    private long createPost(String token) throws Exception {
        String body =
                body(send(post("/api/v1/posts"), token, "{\"category\":\"FREE\",\"title\":\"제목\",\"content\":\"본문\"}")
                        .andExpect(status().isCreated()));
        return ((Number) JsonPath.read(body, "$.postId")).longValue();
    }

    private long createComment(long postId, String token, String content, List<Long> mentions) throws Exception {
        String json = "{\"content\":\"" + content + "\",\"mentionMemberIds\":" + mentions + "}";
        String body = body(
                send(post("/api/v1/posts/" + postId + "/comments"), token, json).andExpect(status().isCreated()));
        return ((Number) JsonPath.read(body, "$.commentId")).longValue();
    }

    /** {@code docs/db/follow.md} §7.4 탈퇴 잠금 규칙을 따르는 대역(M-6 탈퇴 API는 아직 없다). */
    private void markWithdrawn(long memberId) {
        tx.executeWithoutResult(status -> {
            LocalDateTime now = LocalDateTime.now(ClockConfig.KST).truncatedTo(ChronoUnit.MICROS);
            jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, memberId);
            jdbc.update(
                    "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ?, updated_at = ? WHERE id = ?",
                    now,
                    now,
                    memberId);
            jdbc.update("DELETE FROM follow WHERE follower_id = ?", memberId);
            jdbc.update("DELETE FROM follow WHERE following_id = ?", memberId);
        });
    }

    private ResultActions fetch(String url, String token) throws Exception {
        return send(get(url), token, null);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, String json) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mockMvc.perform(request);
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private String login(String email) throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private long member(String email, String nickname) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("created_at", base);
        row.put("updated_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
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
}
