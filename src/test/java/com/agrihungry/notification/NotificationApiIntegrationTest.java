package com.agrihungry.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.comment.service.CommentService;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import com.agrihungry.member.service.FollowService;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.NewNotification;
import com.agrihungry.notification.service.NotificationWriter;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.service.PostCommandService;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 알림(W35, N-1~N-4)과 원천 이벤트(M-12 팔로우·P-4 게시글·R-2 댓글)의 알림 저장을 실제 MySQL·Redis·W08 로그인으로 검증한다. 팀 DB를 쓰지 않고 테스트가 회원·행을
 * 직접 넣고 전후로 비운다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class NotificationApiIntegrationTest {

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
    private FollowService followService;

    @Autowired
    private PostCommandService postService;

    @Autowired
    private CommentService commentService;

    @Autowired
    private NotificationWriter writer;

    @MockitoSpyBean
    private NotificationMapper notificationRepository;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(3).truncatedTo(ChronoUnit.SECONDS);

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
        alice = member("alice@example.com", "alice1", "ACTIVE");
        bob = member("bob@example.com", "bob222", "ACTIVE");
        carol = member("carol@example.com", "carol3", "ACTIVE");
        aliceToken = login("alice@example.com");
        bobToken = login("bob@example.com");
        carolToken = login("carol@example.com");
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
    // 이벤트 저장: FOLLOW · FOLLOWING_POST · COMMENT · MENTION
    // =====================================================================================

    @Test
    @DisplayName("FOLLOW: 팔로우하면 대상에게 한 건, Notification 형식과 MEMBER target")
    void follow_createsNotificationForTarget() throws Exception {
        send(post("/api/v1/members/" + bob + "/followers"), aliceToken, null).andExpect(status().isCreated());

        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(1);
        fetch(URL, bobToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].notificationId").isNumber())
                .andExpect(jsonPath("$.content[0].type").value("FOLLOW"))
                .andExpect(jsonPath("$.content[0].actor.memberId").value((int) alice))
                .andExpect(jsonPath("$.content[0].actor.nickname").value("alice1"))
                .andExpect(jsonPath("$.content[0].actor.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.content[0].actor.withdrawn").value(false))
                .andExpect(jsonPath("$.content[0].target.type").value("MEMBER"))
                .andExpect(jsonPath("$.content[0].target.memberId").value((int) alice))
                .andExpect(jsonPath("$.content[0].message").value("alice1님이 회원님을 팔로우했어요."))
                .andExpect(jsonPath("$.content[0].read").value(false))
                .andExpect(jsonPath("$.content[0].createdAt").value(org.hamcrest.Matchers.endsWith("+09:00")))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        // 팔로우한 쪽에는 없다.
        fetch(URL, aliceToken).andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    @DisplayName("FOLLOW: 해제 후 다시 팔로우하면 새 관계이므로 새 알림이다(가안), 중복 팔로우(409)는 알림을 남기지 않는다")
    void follow_refollowAndDuplicate() throws Exception {
        send(post("/api/v1/members/" + bob + "/followers"), aliceToken, null).andExpect(status().isCreated());
        send(post("/api/v1/members/" + bob + "/followers"), aliceToken, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_FOLLOWING"));
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(1);

        send(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(
                                "/api/v1/members/" + bob + "/followers"),
                        aliceToken,
                        null)
                .andExpect(status().isNoContent());
        send(post("/api/v1/members/" + bob + "/followers"), aliceToken, null).andExpect(status().isCreated());
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + bob))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("FOLLOWING_POST: 작성자의 활성 팔로워에게만 한 건씩, 작성자 본인·탈퇴 팔로워·비팔로워 제외")
    void post_notifiesActiveFollowers() throws Exception {
        long dave = member("dave@example.com", "dave44", "ACTIVE");
        relation(bob, alice);
        relation(carol, alice);
        relation(dave, alice);
        markWithdrawn(dave);

        long postId = createPost(aliceToken);

        assertThat(jdbc.queryForList(
                        "SELECT recipient_id FROM notification WHERE type = 'FOLLOWING_POST' ORDER BY recipient_id",
                        Long.class))
                .containsExactly(Math.min(bob, carol), Math.max(bob, carol));
        fetch(URL, bobToken)
                .andExpect(jsonPath("$.content[0].type").value("FOLLOWING_POST"))
                .andExpect(jsonPath("$.content[0].target.type").value("POST"))
                .andExpect(jsonPath("$.content[0].target.postId").value((int) postId))
                .andExpect(jsonPath("$.content[0].target.commentId").doesNotExist())
                .andExpect(jsonPath("$.content[0].message").value("alice1님이 새 게시글을 작성했어요."));
    }

    @Test
    @DisplayName("COMMENT: 다른 회원이 내 글에 댓글을 달면 작성자에게 한 건, 내 글에 내가 단 댓글은 없음")
    void comment_notifiesPostAuthor() throws Exception {
        long postId = insertPost(alice);
        long commentId = createComment(postId, bobToken, "좋아요", List.of());
        createComment(postId, aliceToken, "감사합니다", List.of());

        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(1);
        fetch(URL, aliceToken)
                .andExpect(jsonPath("$.content[0].type").value("COMMENT"))
                .andExpect(jsonPath("$.content[0].actor.memberId").value((int) bob))
                .andExpect(jsonPath("$.content[0].target.type").value("POST"))
                .andExpect(jsonPath("$.content[0].target.postId").value((int) postId))
                .andExpect(jsonPath("$.content[0].target.commentId").value((int) commentId));
    }

    @Test
    @DisplayName("MENTION: 언급 회원에게 한 건씩, 작성자가 언급되면 COMMENT 대신 MENTION 한 건, 자기 언급·중복 언급은 한 번/없음")
    void mention_mergesWithCommentForSameRecipient() throws Exception {
        long postId = insertPost(alice);
        long commentId = createComment(postId, bobToken, "@alice1 @carol3", List.of(alice, carol, carol, bob));

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT recipient_id, type, post_id, comment_id FROM notification ORDER BY recipient_id");
        assertThat(rows).hasSize(2);
        for (Map<String, Object> row : rows) {
            assertThat(row.get("type")).isEqualTo("MENTION");
            assertThat(((Number) row.get("comment_id")).longValue()).isEqualTo(commentId);
            assertThat(((Number) row.get("post_id")).longValue()).isEqualTo(postId);
        }
        assertThat(rows.stream().map(r -> ((Number) r.get("recipient_id")).longValue()))
                .containsExactlyInAnyOrder(alice, carol);
        fetch(URL, carolToken).andExpect(jsonPath("$.content[0].message").value("bob222님이 댓글에서 회원님을 언급했어요."));
    }

    @Test
    @DisplayName("탈퇴한 게시글 작성자에게는 COMMENT 알림을 만들지 않는다")
    void comment_withdrawnAuthorGetsNothing() throws Exception {
        long postId = insertPost(alice);
        markWithdrawn(alice);
        createComment(postId, bobToken, "아무도 없나요", List.of());
        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
    }

    // =====================================================================================
    // 트랜잭션 경계: 원천과 알림은 함께 커밋·롤백된다
    // =====================================================================================

    @Test
    @DisplayName("롤백: 팔로우·게시글·댓글을 쓴 트랜잭션이 이후에 실패하면 원천과 알림이 모두 남지 않는다")
    void sourceRollback_leavesNoNotification() {
        long postId = insertPost(alice);
        relation(bob, alice);
        long before = count("SELECT COUNT(*) FROM follow");

        assertRolledBack(() -> followService.follow(carol, alice));
        assertRolledBack(
                () -> postService.create(alice, new PostCreateCommand(PostCategory.FREE, "제목", "본문", null, List.of())));
        assertRolledBack(() -> commentService.create(carol, postId, "댓글", List.of(bob)));

        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment")).isZero();
        assertThat(count("SELECT COUNT(*) FROM comment_mention")).isZero();
    }

    @Test
    @DisplayName("롤백: 알림 저장이 실패하면 팔로우·게시글·댓글도 커밋되지 않고 500이다")
    void notificationFailure_rollsBackSource() throws Exception {
        long postId = insertPost(alice);
        relation(bob, alice);
        doThrow(new IllegalStateException("injected"))
                .when(notificationRepository)
                .insertAll(any(), any());

        send(post("/api/v1/members/" + alice + "/followers"), carolToken, null)
                .andExpect(status().isInternalServerError());
        send(post("/api/v1/posts"), aliceToken, "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\"}")
                .andExpect(status().isInternalServerError());
        send(post("/api/v1/posts/" + postId + "/comments"), bobToken, "{\"content\":\"c\"}")
                .andExpect(status().isInternalServerError());

        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment")).isZero();
        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
    }

    @Test
    @DisplayName("롤백: 알림의 중복 키는 DuplicateKeyException 그대로 호출자에게 전해지고(409로 바뀌지 않는다) 팔로우·게시글·댓글까지 롤백된다")
    void notificationDuplicateKey_rollsBackSource() throws Exception {
        long postId = insertPost(alice);
        relation(bob, alice);
        // 같은 알림을 두 번 저장해 실제 유일 키를 위반시킨다. 두 호출 모두 실제 매퍼다(docs/db/mybatis.md 11.8).
        doAnswer(invocation -> {
                    Answer<?> real = mockingDetails(notificationRepository)
                            .getMockCreationSettings()
                            .getDefaultAnswer();
                    real.answer(invocation);
                    return real.answer(invocation);
                })
                .when(notificationRepository)
                .insertAll(any(), any());

        assertThatThrownBy(() -> followService.follow(carol, alice)).isExactlyInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() ->
                        postService.create(alice, new PostCreateCommand(PostCategory.FREE, "t", "c", null, List.of())))
                .isExactlyInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> commentService.create(bob, postId, "c", List.of()))
                .isExactlyInstanceOf(DuplicateKeyException.class);
        send(post("/api/v1/members/" + alice + "/followers"), carolToken, null)
                .andExpect(status().isInternalServerError());

        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment")).isZero();
        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
    }

    @Test
    @DisplayName("NotificationWriter는 트랜잭션 밖에서 호출할 수 없다(MANDATORY)")
    void writerRequiresTransaction() {
        assertThatThrownBy(() -> writer.followed(alice, bob, 1L, base))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
    }

    // =====================================================================================
    // 중복·동시성
    // =====================================================================================

    @Test
    @DisplayName("스키마: 같은 수신자·원천은 한 건(유일 키), 자기 알림·종류/원천 불일치는 CHECK로 거부")
    void schemaConstraints() {
        insertNotification(bob, alice, base, null);
        long followSource = jdbc.queryForObject("SELECT source_id FROM notification", Long.class);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> notificationRepository.insertAll(
                        List.of(new NewNotification(bob, alice, NotificationType.FOLLOW, followSource, null, null)),
                        base)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> notificationRepository.insertAll(
                        List.of(new NewNotification(bob, bob, NotificationType.FOLLOW, 7L, null, null)), base)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_notification_not_self");
        long postId = insertPost(alice);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> notificationRepository.insertAll(
                        List.of(new NewNotification(
                                bob, alice, NotificationType.FOLLOWING_POST, postId + 1, postId, null)),
                        base)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_notification_type_source");
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(1);
    }

    @Test
    @DisplayName("스키마: 종류별 필수 target이 NULL이거나 sourceId와 다르면 CHECK로 거부(UNKNOWN 통과 방지)")
    void schemaTypeSourceCheck_rejectsNullOrMismatchedTarget() {
        long postId = insertPost(alice);
        long otherPostId = insertPost(alice);
        long commentId = insertRawComment(postId, alice);
        long otherCommentId = insertRawComment(otherPostId, alice);

        // 정상 조합은 각 타입 모두 저장된다(원천이 겹치지 않도록 매번 지운다).
        insertRaw("FOLLOW", "FOLLOW", 77L, null, null);
        insertRaw("FOLLOWING_POST", "POST", postId, postId, null);
        insertRaw("COMMENT", "COMMENT", commentId, postId, commentId);
        insertRaw("MENTION", "COMMENT", commentId, postId, commentId);

        // FOLLOW: post·comment는 NULL이어야 한다(기존 규칙 유지).
        assertTypeSourceRejected("FOLLOW", "FOLLOW", 77L, postId, null);
        assertTypeSourceRejected("FOLLOW", "FOLLOW", 77L, null, commentId);
        // FOLLOWING_POST: post_id는 NOT NULL이며 source_id와 같아야 하고 comment_id는 NULL.
        assertTypeSourceRejected("FOLLOWING_POST", "POST", postId, null, null);
        assertTypeSourceRejected("FOLLOWING_POST", "POST", postId, otherPostId, null);
        assertTypeSourceRejected("FOLLOWING_POST", "POST", postId, postId, commentId);
        assertTypeSourceRejected("FOLLOWING_POST", "COMMENT", postId, postId, null);
        // COMMENT·MENTION: comment_id는 NOT NULL이며 source_id와 같아야 하고 post_id는 NOT NULL.
        for (String type : List.of("COMMENT", "MENTION")) {
            assertTypeSourceRejected(type, "COMMENT", commentId, postId, null);
            assertTypeSourceRejected(type, "COMMENT", commentId, otherPostId, otherCommentId);
            assertTypeSourceRejected(type, "COMMENT", commentId, null, commentId);
            assertTypeSourceRejected(type, "POST", commentId, postId, commentId);
        }
        // 알 수 없는 종류·대소문자 다른 값.
        assertTypeSourceRejected("follow", "FOLLOW", 77L, null, null);
        assertTypeSourceRejected("LIKE", "POST", postId, postId, null);

        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
    }

    private void insertRaw(String type, String sourceType, Long sourceId, Long postId, Long commentId) {
        jdbc.update(
                "INSERT INTO notification (recipient_id, actor_id, type, source_type, source_id, post_id, comment_id,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                bob,
                alice,
                type,
                sourceType,
                sourceId,
                postId,
                commentId,
                base,
                base);
        jdbc.update("DELETE FROM notification");
    }

    private void assertTypeSourceRejected(String type, String sourceType, Long sourceId, Long postId, Long commentId) {
        assertThatThrownBy(() -> insertRaw(type, sourceType, sourceId, postId, commentId))
                .as("%s/%s source=%s post=%s comment=%s", type, sourceType, sourceId, postId, commentId)
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_notification_type_source");
    }

    private long insertRawComment(long postId, long memberId) {
        Map<String, Object> row = new HashMap<>();
        row.put("post_id", postId);
        row.put("member_id", memberId);
        row.put("content", "댓글");
        row.put("created_at", base);
        row.put("updated_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("comment")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    @Test
    @DisplayName("동시성: 같은 수신자·원천을 두 트랜잭션이 동시에 넣으면 하나만 커밋된다")
    void concurrentDuplicateInsert_onlyOneCommits() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        List<NewNotification> same = List.of(new NewNotification(bob, alice, NotificationType.FOLLOW, 42L, null, null));
        try {
            Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
                notificationRepository.insertAll(same, base);
                firstInserted.countDown();
                await(releaseFirst);
            }));
            await(firstInserted);
            Future<?> second =
                    pool.submit(() -> tx.executeWithoutResult(s -> notificationRepository.insertAll(same, base)));
            // 두 번째는 첫 트랜잭션의 유일 키 잠금에서 기다린다.
            assertThatThrownBy(() -> second.get(500, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            releaseFirst.countDown();
            first.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(DuplicateKeyException.class);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시성: 같은 팔로우를 동시에 요청하면 관계 하나·알림 하나")
    void concurrentFollow_singleNotification() throws Exception {
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return send(post("/api/v1/members/" + bob + "/followers"), aliceToken, null)
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get(30, TimeUnit.SECONDS));
            }
            assertThat(statuses.stream().filter(s -> s == 201)).hasSize(1);
            assertThat(statuses.stream().filter(s -> s == 409)).hasSize(threads - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + bob))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("동시성: 여러 회원이 동시에 작성자를 언급하며 댓글을 달면 댓글마다 MENTION 한 건, COMMENT는 없다")
    void concurrentComments_oneNotificationPerComment() throws Exception {
        long postId = insertPost(alice);
        List<Long> commenters = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            commenters.add(member("c" + i + "@example.com", "commenter" + i, "ACTIVE"));
        }
        ExecutorService pool = Executors.newFixedThreadPool(commenters.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (long commenter : commenters) {
                results.add(pool.submit(() -> {
                    start.await();
                    return commentService.create(commenter, postId, "질문", List.of(alice, bob));
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + alice + " AND type = 'MENTION'"))
                .isEqualTo(commenters.size());
        assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'COMMENT'"))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + bob))
                .isEqualTo(commenters.size());
        assertThat(count("SELECT COUNT(DISTINCT recipient_id, source_id) FROM notification"))
                .isEqualTo(count("SELECT COUNT(*) FROM notification"));
    }

    @Test
    @DisplayName("동시성: 팔로워 탈퇴(회원 행 배타 잠금·관계 삭제)와 게시글 작성이 겹쳐도 교착 없이 둘 다 커밋된다")
    void withdrawalDuringPostFanOut_noDeadlock() throws Exception {
        relation(bob, alice);
        relation(carol, alice);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> withdrawal = pool.submit(() -> tx.executeWithoutResult(s -> {
                withdrawStatements(bob);
                locked.countDown();
                await(release);
            }));
            await(locked);
            Future<?> created = pool.submit(() ->
                    postService.create(alice, new PostCreateCommand(PostCategory.FREE, "제목", "본문", null, List.of())));
            Thread.sleep(300);
            release.countDown();
            withdrawal.get(30, TimeUnit.SECONDS);
            created.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + carol))
                .isEqualTo(1);
        // 탈퇴 커밋 전에 스냅샷으로 읽힌 탈퇴 회원에게 한 건이 남을 수 있다(로그인할 수 없으므로 노출되지 않음). 정리는 W13·D15/D25 범위다.
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + bob))
                .isBetween(0L, 1L);
    }

    @Test
    @DisplayName("동시성: 같은 알림의 단건 읽음과 전체 읽음이 겹쳐도 모두 성공하고 처음 읽은 시각 하나만 남는다")
    void concurrentReads_consistent() throws Exception {
        long id = insertNotification(alice, bob, base, null);
        for (int i = 1; i <= 4; i++) {
            insertNotification(alice, bob, base.plusSeconds(i), null);
        }
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                boolean all = i % 2 == 0;
                results.add(pool.submit(() -> {
                    start.await();
                    MockHttpServletRequestBuilder request = all ? post(URL + "/read-all") : patch(URL + "/" + id);
                    return send(request, aliceToken, all ? null : "{\"read\":true}")
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isIn(200, 204);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE read_at IS NULL"))
                .isZero();
        fetch(URL + "/unread-count", aliceToken).andExpect(jsonPath("$.count").value(0));
    }

    // =====================================================================================
    // N-1 커서 목록
    // =====================================================================================

    @Test
    @DisplayName("커서: createdAt DESC, id DESC. 같은 시각 포함 페이지 경계에서 누락·중복이 없고 마지막 페이지는 nextCursor null")
    void cursor_pagesWithoutGapsOrDuplicates() throws Exception {
        List<Long> expected = new ArrayList<>();
        long a = insertNotification(alice, bob, base, null);
        long b = insertNotification(alice, carol, base.plusSeconds(1), null);
        long c = insertNotification(alice, bob, base.plusSeconds(1), null); // b와 같은 시각
        long d = insertNotification(alice, carol, base.plusSeconds(1), null); // 같은 시각
        long e = insertNotification(alice, bob, base.plusSeconds(2), null);
        insertNotification(bob, alice, base.plusSeconds(3), null); // 다른 수신자
        expected.addAll(List.of(e, d, c, b, a));

        for (int size : List.of(1, 2, 3, 5)) {
            List<Long> seen = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                String body =
                        body(fetch(URL + "?size=" + size + (cursor == null ? "" : "&cursor=" + cursor), aliceToken)
                                .andExpect(status().isOk()));
                List<Number> ids = JsonPath.read(body, "$.content[*].notificationId");
                ids.forEach(id -> seen.add(id.longValue()));
                cursor = JsonPath.read(body, "$.nextCursor");
                pages++;
                assertThat(ids.size()).isLessThanOrEqualTo(size);
                if (cursor != null) {
                    assertThat(ids).hasSize(size);
                }
            } while (cursor != null && pages < 10);
            assertThat(seen).as("size=" + size).containsExactlyElementsOf(expected);
            assertThat(pages).as("size=" + size).isEqualTo((expected.size() + size - 1) / size);
        }
    }

    @Test
    @DisplayName("커서: 첫 페이지 이후 더 새로운 알림이 생겨도 다음 페이지는 커서 위치보다 오래된 항목만 이어서 준다")
    void cursor_stableWhenNewItemsArrive() throws Exception {
        long older = insertNotification(alice, bob, base, null);
        long newer = insertNotification(alice, bob, base.plusSeconds(1), null);
        String body = body(fetch(URL + "?size=1", aliceToken));
        assertThat(((Number) JsonPath.read(body, "$.content[0].notificationId")).longValue())
                .isEqualTo(newer);
        String cursor = JsonPath.read(body, "$.nextCursor");

        insertNotification(alice, carol, base.plusSeconds(5), null);
        fetch(URL + "?size=1&cursor=" + cursor, aliceToken)
                .andExpect(jsonPath("$.content[*].notificationId", contains((int) older)))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    @DisplayName("커서 오류: 다른 회원·다른 목록·위조·형식 오류는 400 INVALID_CURSOR, 공백 커서는 첫 페이지")
    void cursor_invalid() throws Exception {
        insertNotification(alice, bob, base, null);
        insertNotification(bob, alice, base, null);
        insertNotification(bob, carol, base.plusSeconds(1), null);
        String bobCursor = JsonPath.read(body(fetch(URL + "?size=1", bobToken)), "$.nextCursor");
        assertThat(bobCursor).isNotNull();

        List<String> invalid = List.of(
                bobCursor, // 다른 수신자
                CursorCodec.encode("followers", Long.toString(alice), new Cursor(Instant.now(), 1)), // 다른 목록
                CursorCodec.encode("notifications", Long.toString(alice), new Cursor(Instant.ofEpochSecond(0, 1), 1)),
                CursorCodec.encode(
                        "notifications", Long.toString(alice), new Cursor(Instant.parse("+10000-01-01T00:00:00Z"), 1)),
                "not-a-cursor",
                "djF8bm90aWZpY2F0aW9uc3wx"); // 필드 수 부족
        for (String cursor : invalid) {
            fetch(URL + "?cursor=" + cursor, aliceToken)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }
        send(get(URL).param("cursor", "  "), aliceToken, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    @DisplayName("size: 기본 20·최대 100, 0·101·숫자 아님은 400 INVALID_INPUT")
    void size_bounds() throws Exception {
        for (int i = 0; i < 21; i++) {
            insertNotification(alice, bob, base.plusSeconds(i), null);
        }
        fetch(URL, aliceToken)
                .andExpect(jsonPath("$.content.length()").value(20))
                .andExpect(jsonPath("$.nextCursor").isString());
        fetch(URL + "?size=100", aliceToken)
                .andExpect(jsonPath("$.content.length()").value(21))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        for (String bad : List.of("0", "101", "-1", "abc")) {
            fetch(URL + "?size=" + bad, aliceToken)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("목록 SQL은 수신자·생성순 인덱스를 범위로 읽고 filesort가 없으며 actor·게시글·댓글은 PK eq_ref다")
    void listPlan_usesIndex() {
        for (int i = 0; i < 30; i++) {
            insertNotification(i % 2 == 0 ? alice : bob, carol, base.plusSeconds(i), null);
        }
        jdbc.execute("ANALYZE TABLE notification");
        for (boolean hasCursor : List.of(false, true)) {
            Map<String, Object> parameters = new HashMap<>();
            parameters.put("recipientId", alice);
            parameters.put("afterCreatedAt", hasCursor ? base.plusSeconds(20) : null);
            parameters.put("afterId", hasCursor ? Long.MAX_VALUE : null);
            parameters.put("limit", 21);
            // 매퍼가 실제로 실행하는 SQL(? 자리표시자)과 그 순서의 인자.
            BoundSql bound = sqlSessionFactory
                    .getConfiguration()
                    .getMappedStatement(NotificationMapper.class.getName() + ".selectPage")
                    .getBoundSql(parameters);
            List<Map<String, Object>> plan = jdbc.queryForList(
                    "EXPLAIN " + bound.getSql(),
                    bound.getParameterMappings().stream()
                            .map(mapping -> parameters.get(mapping.getProperty()))
                            .toArray());
            Map<String, Object> row = plan.stream()
                    .filter(r -> "n".equals(r.get("table")))
                    .findFirst()
                    .orElseThrow();
            assertThat(row.get("key"))
                    .as("cursor=" + hasCursor)
                    .isEqualTo("idx_notification_recipient_id_created_at_id");
            assertThat(String.valueOf(row.get("Extra")))
                    .doesNotContain("filesort")
                    .doesNotContain("temporary");
            Map<String, Object> actor = plan.stream()
                    .filter(r -> "m".equals(r.get("table")))
                    .findFirst()
                    .orElseThrow();
            assertThat(actor.get("key")).isEqualTo("PRIMARY");
            assertThat(actor.get("type")).isEqualTo("eq_ref");
            // 삭제 대상 판단(target:null)용 게시글·댓글도 행마다 PK 한 건씩만 찾는다(페이지당 쿼리 하나, N+1 없음).
            for (String joined : List.of("p", "c")) {
                Map<String, Object> target = plan.stream()
                        .filter(r -> joined.equals(r.get("table")))
                        .findFirst()
                        .orElseThrow();
                assertThat(target.get("key"))
                        .as(joined + " cursor=" + hasCursor)
                        .isEqualTo("PRIMARY");
                assertThat(target.get("type"))
                        .as(joined + " cursor=" + hasCursor)
                        .isEqualTo("eq_ref");
            }
        }
    }

    @Test
    @DisplayName("탈퇴한 actor는 공개 표시 규칙으로 가리고 FOLLOW target의 memberId도 null(D15 가안), 삭제된 대상은 target:null(2026-12-04 결정)")
    void withdrawnActorAndDeletedTarget() throws Exception {
        long postId = insertPost(alice);
        createComment(postId, bobToken, "@alice1", List.of(alice));
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        jdbc.update("UPDATE post SET deleted_at = updated_at WHERE id = ?", postId);
        markWithdrawn(bob);

        fetch(URL, aliceToken)
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[*].type", contains("FOLLOW", "MENTION")))
                .andExpect(jsonPath("$.content[0].actor.memberId").value(nullValue()))
                .andExpect(jsonPath("$.content[0].actor.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.content[0].actor.withdrawn").value(true))
                .andExpect(jsonPath("$.content[0].target.type").value("MEMBER"))
                .andExpect(jsonPath("$.content[0].target.memberId").value(nullValue()))
                .andExpect(NotificationAcceptanceCrossCheckIntegrationTest.targetIsNull("$.content[1]"))
                .andExpect(jsonPath("$.content[1].message").value("탈퇴한 회원님이 댓글에서 회원님을 언급했어요."));
        fetch(URL + "/unread-count", aliceToken).andExpect(jsonPath("$.count").value(2));
    }

    // =====================================================================================
    // N-2 미읽음 · N-3 단건 읽음 · N-4 전체 읽음 · 권한
    // =====================================================================================

    @Test
    @DisplayName("N-3: 본인 알림을 읽음으로 바꾸고 반복 요청도 200이며 처음 읽은 시각을 유지한다")
    void markRead_idempotent() throws Exception {
        long id = insertNotification(alice, bob, base, null);
        insertNotification(alice, carol, base.plusSeconds(1), null);
        fetch(URL + "/unread-count", aliceToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.count").value(2));

        send(patch(URL + "/" + id), aliceToken, "{\"read\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationId").value((int) id))
                .andExpect(jsonPath("$.type").value("FOLLOW"))
                .andExpect(jsonPath("$.read").value(true));
        LocalDateTime firstRead =
                jdbc.queryForObject("SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, id);

        clock.advance(java.time.Duration.ofMinutes(5));
        send(patch(URL + "/" + id), aliceToken, "{\"read\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true));
        assertThat(jdbc.queryForObject("SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, id))
                .isEqualTo(firstRead);
        fetch(URL + "/unread-count", aliceToken).andExpect(jsonPath("$.count").value(1));
    }

    @Test
    @DisplayName("N-3: 타인 알림과 없는 알림은 같은 404 NOTIFICATION_NOT_FOUND이며 타인 알림은 바뀌지 않는다")
    void markRead_otherMembersNotificationIsNotFound() throws Exception {
        long bobs = insertNotification(bob, alice, base, null);
        for (long id : List.of(bobs, 999_999_999L)) {
            send(patch(URL + "/" + id), aliceToken, "{\"read\":true}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE read_at IS NULL"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("N-3: 본문은 {read:true}만 허용(false·문자열·누락·빈 본문·JSON 아님은 400)")
    void markRead_invalidBody() throws Exception {
        long id = insertNotification(alice, bob, base, null);
        for (String body :
                List.of("{\"read\":false}", "{\"read\":\"true\"}", "{\"read\":1}", "{}", "{\"read\":null}")) {
            send(patch(URL + "/" + id), aliceToken, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("read"));
        }
        for (String body : List.of("", "true", "[", "[true]")) {
            send(patch(URL + "/" + id), aliceToken, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE read_at IS NULL"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("N-4: 처리 시각까지의 본인 미읽음만 읽음 처리하고 204, 타인·이미 읽은 알림은 그대로")
    void markAllRead_onlyOwnUnread() throws Exception {
        long alreadyRead = insertNotification(alice, bob, base, base.plusSeconds(10));
        LocalDateTime keptReadAt =
                jdbc.queryForObject("SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, alreadyRead);
        insertNotification(alice, bob, base.plusSeconds(1), null);
        insertNotification(alice, carol, base.plusSeconds(2), null);
        long future = insertNotification(
                alice, carol, LocalDateTime.now(JpaAuditingConfig.KST).plusDays(1), null);
        long bobs = insertNotification(bob, alice, base, null);

        send(post(URL + "/read-all"), aliceToken, null).andExpect(status().isNoContent());

        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = " + alice + " AND read_at IS NULL"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT read_at IS NULL FROM notification WHERE id = ?", Boolean.class, future))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT read_at IS NULL FROM notification WHERE id = ?", Boolean.class, bobs))
                .isTrue();
        assertThat(jdbc.queryForObject(
                        "SELECT read_at FROM notification WHERE id = ?", LocalDateTime.class, alreadyRead))
                .isEqualTo(keptReadAt);
        // 미읽음이 없어도 204.
        send(post(URL + "/read-all"), bobToken, null).andExpect(status().isNoContent());
        send(post(URL + "/read-all"), bobToken, null).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("인증: 토큰이 없거나 잘못되면 N-1~N-4 모두 401이고 아무것도 바뀌지 않는다")
    void requiresAuthentication() throws Exception {
        long id = insertNotification(alice, bob, base, null);
        List<MockHttpServletRequestBuilder> requests =
                List.of(get(URL), get(URL + "/unread-count"), patch(URL + "/" + id), post(URL + "/read-all"));
        for (String token : java.util.Arrays.asList(null, "not-a-jwt")) {
            for (MockHttpServletRequestBuilder request : requests) {
                send(request, token, "{\"read\":true}")
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
            }
        }
        assertThat(count("SELECT COUNT(*) FROM notification WHERE read_at IS NULL"))
                .isEqualTo(1);
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /** 원천 쓰기를 바깥 트랜잭션에서 실행한 뒤 실패시켜, 원천과 알림이 함께 롤백되는지 본다. */
    private void assertRolledBack(Runnable write) {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    write.run();
                    assertThat(count("SELECT COUNT(*) FROM notification")).isPositive(); // 같은 트랜잭션에서는 보인다
                    throw new IllegalStateException("rollback after write");
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("rollback after write");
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

    private long insertPost(long memberId) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "제목");
        row.put("content", "본문");
        row.put("created_at", base);
        row.put("updated_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("post")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private long sourceSeq = 1_000;

    /** FOLLOW 알림을 직접 넣는다(원천 follow는 FK가 없으므로 임의의 고유 source_id). */
    private long insertNotification(long recipient, long actor, LocalDateTime createdAt, LocalDateTime readAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("recipient_id", recipient);
        row.put("actor_id", actor);
        row.put("type", "FOLLOW");
        row.put("source_type", "FOLLOW");
        row.put("source_id", sourceSeq++);
        row.put("read_at", readAt);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("notification")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private void relation(long follower, long following) {
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                follower,
                following,
                base,
                base);
    }

    /** {@code docs/db/follow.md} §7.4 탈퇴 잠금 규칙을 따르는 대역(W13 탈퇴 서비스는 아직 없다). */
    private void withdrawStatements(long memberId) {
        LocalDateTime now = LocalDateTime.now(JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
        jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, memberId);
        jdbc.update(
                "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ?, updated_at = ? WHERE id = ?",
                now,
                now,
                memberId);
        jdbc.update("DELETE FROM follow WHERE follower_id = ?", memberId);
        jdbc.update("DELETE FROM follow WHERE following_id = ?", memberId);
    }

    private void markWithdrawn(long memberId) {
        tx.executeWithoutResult(status -> withdrawStatements(memberId));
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
        return result.andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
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

    private long member(String email, String nickname, String status) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", status);
        row.put("auth_version", 0);
        row.put("withdrawn_at", "WITHDRAWN".equals(status) ? base : null);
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
