package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.mapper.MemberPurgeMapper;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.agrihungry.member.service.WithdrawnMemberPurge;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 탈퇴 회원 개인정보 정리(SCRUM-143)를 실제 MySQL·Redis로 검증한다. 탈퇴는 실제 서비스로 하고 탈퇴 시각만 과거로 옮긴다. 데이터는 모두 합성 값이다. 스케줄은 테스트 중에
 * 돌지 않는 cron(1월 1일 0시)으로 두고 작업을 직접 부른다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(
        properties = {
            "app.member.withdrawal-purge.enabled=true",
            "app.member.withdrawal-purge.batch-size=3",
            "app.member.withdrawal-purge.cron=0 0 0 1 1 *"
        })
class WithdrawnMemberPurgeIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final long REGION = 901;
    private static final long ITEM = 902;

    /** 회원에게 딸린 행을 통째로 비교할 때 읽는 문장. 모두 회원 id 하나를 받는다. */
    private static final Map<String, String> MEMBER_ROWS = memberRows();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private Clock clock;

    @Autowired
    private RecordingImageStorage storage;

    @Autowired
    private MemberWithdrawalService withdrawals;

    @Autowired
    private WithdrawnMemberPurge purge;

    @Autowired
    private ScheduledTaskHolder scheduledTasks;

    @MockitoSpyBean
    private MemberPurgeMapper mapper;

    private final LocalDateTime base = LocalDateTime.of(2026, 9, 1, 9, 0);

    private long alice;
    private long bob;
    private long alicePost;
    private long bobPost;

    @BeforeEach
    void setUp() {
        clean();
        storage.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, 'T901', '합성지역', TRUE, ?, ?)",
                REGION,
                base,
                base);
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '200', '902', '01', '04', '1kg', '합성품목', '합성', '상품', TRUE, ?, ?)",
                ITEM,
                base,
                base);
        alice = member("alice@example.com", "alice1");
        bob = member("bob@example.com", "bob222");
        bobPost = writePost(bob);
    }

    @AfterEach
    void clean() {
        reset(mapper);
        for (String table : List.of(
                "subscription_notice",
                "subscription_payment",
                "subscription_consent",
                "subscription",
                "billing_method",
                "watch_item",
                "watch_group",
                "price_item",
                "price_region",
                "ai_usage_log",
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
    @DisplayName("보관 기간이 지난 탈퇴 회원: 식별정보와 귀속 데이터는 지우고 게시물·동의·결제 기록과 조회수는 남긴다")
    void purgesExpiredMember() {
        alicePost = seed(alice, "alice");
        withdraw(alice, 31);
        long views = viewCount(alicePost);
        long bobViews = viewCount(bobPost);

        WithdrawnMemberPurge.Result result = purge.purgeDue();

        assertThat(result.purged()).containsExactly(alice);
        assertThat(result.failed()).isEmpty();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM member WHERE id = ?", alice);
        assertThat(row)
                .containsEntry("email", "withdrawn-" + alice + "@invalid")
                .containsEntry("nickname", "탈퇴한 회원")
                .containsEntry("password_hash", null)
                .containsEntry("bio", null)
                .containsEntry("email_verified_at", null)
                .containsEntry("profile_image_url", null)
                .containsEntry("profile_image_key", null)
                .containsEntry("status", "WITHDRAWN")
                .containsEntry("active_email", null)
                .containsEntry("active_nickname", null);
        assertThat(row.get("purged_at")).isNotNull();
        assertThat(row.get("withdrawn_at")).isNotNull();

        assertThat(count("SELECT COUNT(*) FROM social_account WHERE member_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM notification WHERE recipient_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM watch_group WHERE member_id = ?", alice))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM watch_item")).isZero();
        assertThat(count("SELECT COUNT(*) FROM post_daily_view WHERE member_id = ?", alice))
                .isZero();
        assertThat(viewCount(alicePost)).isEqualTo(views).isOne();
        assertThat(viewCount(bobPost)).isEqualTo(bobViews).isOne();
        assertThat(count("SELECT COUNT(*) FROM post_daily_view WHERE member_id IS NULL AND LENGTH(guest_hash) = 32"))
                .isEqualTo(2);
        assertThat(jdbc.queryForMap(
                        "SELECT question, answer, input_tokens, output_tokens, status FROM ai_usage_log"
                                + " WHERE member_id = ?",
                        alice))
                .containsEntry("question", null)
                .containsEntry("answer", null)
                .containsEntry("input_tokens", 11)
                .containsEntry("output_tokens", 22)
                .containsEntry("status", "SUCCESS");
        assertThat(jdbc.queryForMap(
                        "SELECT card_issuer_code, card_last4, customer_key, billing_key_cipher FROM billing_method"
                                + " WHERE member_id = ?",
                        alice))
                .containsEntry("card_issuer_code", null)
                .containsEntry("card_last4", null)
                .containsEntry("customer_key", "customer-alice")
                .containsEntry("billing_key_cipher", "v1:synthetic:cipher");

        // 남기는 것
        assertThat(count("SELECT COUNT(*) FROM post WHERE member_id = ? AND content = '내용'", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM comment WHERE member_id = ? AND content = '댓글'", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM post_image WHERE member_id = ?", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM comment_mention WHERE mentioned_member_id = ?", alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM notification WHERE actor_id = ? AND recipient_id = ?", alice, bob))
                .isOne();
        assertThat(count(
                        "SELECT COUNT(*) FROM member_signup_consent WHERE member_id = ? AND document_version = 'v2'"
                                + " AND terms_accepted = 1 AND accepted_at = ?",
                        alice,
                        base))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM subscription WHERE member_id = ? AND status = 'EXPIRED'", alice))
                .isOne();
        assertThat(count(
                        "SELECT COUNT(*) FROM subscription_payment p JOIN subscription s ON s.id = p.subscription_id"
                                + " WHERE s.member_id = ? AND p.amount = 990 AND p.status = 'SUCCEEDED'"
                                + " AND p.payment_key = 'payment-alice'",
                        alice))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM subscription_consent WHERE member_id = ?", alice))
                .isOne();
    }

    @Test
    @DisplayName("정리 뒤에도 게시글·댓글·멘션·알림 응답은 '탈퇴한 회원'이고 자리표시 값으로 가입·로그인·재설정·검색이 되지 않는다")
    void responsesAndPlaceholderAccess() throws Exception {
        alicePost = seed(alice, "alice");
        withdraw(alice, 31);
        purge.purgeDue();
        String bobToken = login("bob@example.com");

        mockMvc.perform(get("/api/v1/posts/" + alicePost))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.author.memberId").doesNotExist())
                .andExpect(jsonPath("$.author.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.author.withdrawn").value(true));
        String comments = body(get("/api/v1/posts/" + bobPost + "/comments"));
        assertThat(comments).contains("탈퇴한 회원").doesNotContain("alice1", "alice@example.com", "withdrawn-");
        String notifications = body(get("/api/v1/notifications").header("Authorization", "Bearer " + bobToken));
        assertThat(notifications).contains("탈퇴한 회원").doesNotContain("alice1", "withdrawn-");

        String placeholder = "withdrawn-" + alice + "@invalid";
        send("/api/v1/auth/login", "{\"email\":\"" + placeholder + "\",\"password\":\"" + PASSWORD + "\"}")
                .andExpect(status().is4xxClientError());
        send("/api/v1/auth/password-reset/codes", "{\"email\":\"" + placeholder + "\"}")
                .andExpect(status().isBadRequest());
        send(
                        "/api/v1/members",
                        "{\"email\":\"" + placeholder + "\",\"password\":\"" + PASSWORD
                                + "\",\"nickname\":\"newbie\",\"agreements\":{\"terms\":true,\"privacy\":true}}")
                .andExpect(status().isBadRequest());
        send(
                        "/api/v1/members",
                        "{\"email\":\"new@example.com\",\"password\":\"" + PASSWORD
                                + "\",\"nickname\":\"탈퇴한 회원\",\"agreements\":{\"terms\":true,\"privacy\":true}}")
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/members").param("nickname", "탈퇴").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    @DisplayName("기간 전 탈퇴 회원, 활성 회원, 같은 이메일로 다시 가입한 활성 회원은 바뀌지 않는다")
    void leavesOthersUntouched() {
        seed(alice, "alice");
        withdraw(alice, 31);
        long recent = member("recent@example.com", "recent");
        seed(recent, "recent");
        withdraw(recent, 29);
        long rejoined = member("alice@example.com", "alice1");
        seed(rejoined, "rejoin");
        // alice가 받은 알림은 alice의 것이라 지워진다. 다른 회원 쪽 비교에서는 처음부터 뺀다.
        jdbc.update("DELETE FROM notification WHERE recipient_id = ?", alice);
        Map<String, Object> recentBefore = snapshot(recent);
        Map<String, Object> bobBefore = snapshot(bob);
        Map<String, Object> rejoinedBefore = snapshot(rejoined);

        assertThat(purge.purgeDue().purged()).containsExactly(alice);

        assertThat(snapshot(recent)).isEqualTo(recentBefore);
        assertThat(snapshot(bob)).isEqualTo(bobBefore);
        assertThat(snapshot(rejoined)).isEqualTo(rejoinedBefore);
    }

    @Test
    @DisplayName("두 번 실행해도 결과가 같다")
    void secondRunChangesNothing() {
        seed(alice, "alice");
        withdraw(alice, 31);
        purge.purgeDue();
        Map<String, Object> first = snapshot(alice);

        WithdrawnMemberPurge.Result second = purge.purgeDue();

        assertThat(second.purged()).isEmpty();
        assertThat(second.failed()).isEmpty();
        assertThat(snapshot(alice)).isEqualTo(first);
    }

    @Test
    @DisplayName("한 회원이 실패하면 그 회원만 롤백하고 나머지는 처리하며 다음 실행에서 다시 시도한다. 로그에는 지우는 값이 없다")
    void failureIsIsolatedAndRetried(CapturedOutput output) {
        seed(alice, "alice");
        withdraw(alice, 40);
        long carol = member("carol@example.com", "carol3");
        seed(carol, "carol");
        withdraw(carol, 31);
        Map<String, Object> aliceBefore = snapshot(alice);
        // 마지막 쪽 단계에서 실패시켜 앞의 삭제가 함께 롤백되는지 본다.
        doThrow(new IllegalStateException("injected alice@example.com"))
                .when(mapper)
                .clearCardDisplay(eq(alice), any());

        WithdrawnMemberPurge.Result failed = purge.purgeDue();

        assertThat(failed.purged()).containsExactly(carol);
        assertThat(failed.failed()).containsExactly(alice);
        assertThat(snapshot(alice)).isEqualTo(aliceBefore);
        assertThat(output.getAll())
                .contains("memberId=" + alice)
                .doesNotContain("injected", "alice@example.com", "alice1");

        reset(mapper);
        assertThat(purge.purgeDue().purged()).containsExactly(alice);
        assertThat(count("SELECT COUNT(*) FROM member WHERE id = ? AND purged_at IS NOT NULL", alice))
                .isOne();
    }

    @Test
    @DisplayName("한 번 실행에서는 batch-size(3)명까지 오래된 순으로 처리하고 남은 회원은 다음 실행에서 처리한다")
    void limitsOneRun() {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            long id = member("m" + i + "@example.com", "member" + i);
            withdraw(id, 60 - i);
            ids.add(id);
        }

        assertThat(purge.purgeDue().purged()).containsExactlyElementsOf(ids.subList(0, 3));
        assertThat(purge.purgeDue().purged()).containsExactly(ids.get(3));
    }

    @Test
    @DisplayName("동시에 두 번 실행해도 회원마다 한 번만 정리한다")
    void concurrentRuns() throws Exception {
        seed(alice, "alice");
        withdraw(alice, 31);
        long carol = member("carol@example.com", "carol3");
        seed(carol, "carol");
        withdraw(carol, 31);
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<WithdrawnMemberPurge.Result>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                runs.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return purge.purgeDue();
                }));
            }
            List<Long> purged = new ArrayList<>();
            for (Future<WithdrawnMemberPurge.Result> run : runs) {
                WithdrawnMemberPurge.Result result = run.get(60, TimeUnit.SECONDS);
                assertThat(result.failed()).isEmpty();
                purged.addAll(result.purged());
            }
            assertThat(purged).containsExactlyInAnyOrder(alice, carol);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("프로필 이미지 값이 남아 있으면 삭제 기록 경로로 지운다")
    void deletesRemainingProfileImage() {
        withdraw(alice, 31);
        String key = ProfileImageUrls.ownedPrefix(alice) + "synthetic.png";
        jdbc.update("UPDATE member SET profile_image_key = ? WHERE id = ?", key, alice);

        purge.purgeDue();

        assertThat(storage.deleted).containsExactly(key);
        assertThat(count("SELECT COUNT(*) FROM profile_image_cleanup")).isZero();
        assertThat(count("SELECT COUNT(*) FROM member WHERE id = ? AND profile_image_key IS NULL", alice))
                .isOne();
    }

    @Test
    @DisplayName("켜면 설정한 cron의 예약 작업이 등록된다")
    void registersCronTask() {
        assertThat(scheduledTasks.getScheduledTasks())
                .extracting(task -> task.getTask())
                .filteredOn(CronTask.class::isInstance)
                .extracting(task -> ((CronTask) task).getExpression())
                .contains("0 0 0 1 1 *");
    }

    /**
     * 회원에게 정리 대상·보존 대상 데이터를 한 벌씩 붙인다.
     *
     * @return 이 회원이 쓴 게시글
     */
    private long seed(long id, String tag) {
        jdbc.update("UPDATE member SET bio = '합성 자기소개', email_verified_at = ? WHERE id = ?", base, id);
        insert(
                "social_account",
                row(
                        "member_id",
                        id,
                        "provider",
                        "GOOGLE",
                        "subject",
                        "subject-" + tag,
                        "provider_email",
                        tag + "@provider.example.com",
                        "created_at",
                        base,
                        "updated_at",
                        base));
        jdbc.update(
                "INSERT INTO member_signup_consent (member_id, terms_accepted, privacy_accepted, marketing_accepted,"
                        + " document_version, accepted_at, created_at, updated_at) VALUES (?, 1, 1, 0, 'v2', ?, ?, ?)",
                id,
                base,
                base,
                base);
        long own = writePost(id);
        insert(
                "post_image",
                row("post_id", own, "member_id", id, "position", 1, "object_key", "post/" + tag, "created_at", base));
        long comment = comment(id, "댓글");
        long bobComment = comment(bob, "멘션");
        jdbc.update(
                "INSERT INTO comment_mention (comment_id, mentioned_member_id, created_at) VALUES (?, ?, ?)",
                bobComment,
                id,
                base);
        notification(bob, id, comment);
        notification(id, bob, bobComment);
        jdbc.update(
                "INSERT INTO post_daily_view (post_id, view_date, member_id, created_at)"
                        + " VALUES (?, ?, ?, ?), (?, ?, ?, ?)",
                own,
                base.toLocalDate(),
                id,
                base,
                bobPost,
                base.toLocalDate(),
                id,
                base);
        jdbc.update(
                "INSERT INTO ai_usage_log (member_id, profile, model, input_tokens, output_tokens, status,"
                        + " duration_ms, question, answer, created_at)"
                        + " VALUES (?, 'price-chat', 'synthetic', 11, 22, 'SUCCESS', 5, '합성 질문', '합성 답', ?)",
                id,
                base);
        jdbc.update(
                "INSERT INTO provider_revocation_outbox (member_id, provider, subject, status, attempts, created_at,"
                        + " updated_at) VALUES (?, 'GOOGLE', ?, 'NEEDS_REAUTH', 0, ?, ?)",
                id,
                "subject-" + tag,
                base,
                base);
        long group = insert("watch_group", row("member_id", id, "name", "관찰", "created_at", base, "updated_at", base));
        insert(
                "watch_item",
                row(
                        "group_id", group,
                        "region_id", REGION,
                        "item_id", ITEM,
                        "ship_date", base.toLocalDate(),
                        "created_at", base,
                        "updated_at", base));
        long billing = insert(
                "billing_method",
                row(
                        "member_id",
                        id,
                        "customer_key",
                        "customer-" + tag,
                        "billing_key_cipher",
                        "v1:synthetic:cipher",
                        "card_issuer_code",
                        "11",
                        "card_last4",
                        "1234",
                        "delete_attempts",
                        0,
                        "created_at",
                        base,
                        "updated_at",
                        base));
        long subscription = insert(
                "subscription",
                row(
                        "member_id",
                        id,
                        "plan_code",
                        "plus-monthly",
                        "status",
                        "EXPIRED",
                        "billing_method_id",
                        billing,
                        "cancel_scheduled",
                        false,
                        "billing_anchor_sequence",
                        0,
                        "retry_count",
                        0,
                        "end_reason",
                        "WITHDRAWN",
                        "created_at",
                        base,
                        "updated_at",
                        base));
        insert(
                "subscription_payment",
                row(
                        "subscription_id",
                        subscription,
                        "sequence_no",
                        1,
                        "attempt_no",
                        1,
                        "order_no",
                        "order-" + tag,
                        "amount",
                        990,
                        "status",
                        "SUCCEEDED",
                        "payment_key",
                        "payment-" + tag,
                        "requested_at",
                        base,
                        "refund_attempts",
                        0,
                        "created_at",
                        base,
                        "updated_at",
                        base));
        jdbc.update(
                "INSERT INTO subscription_consent (member_id, terms_version, agreed_at) VALUES (?, 'synthetic-v1', ?)",
                id,
                base);
        return own;
    }

    private void notification(long recipient, long actor, long commentId) {
        if (recipient == actor) {
            return;
        }
        insert(
                "notification",
                row(
                        "recipient_id", recipient,
                        "actor_id", actor,
                        "type", "COMMENT",
                        "source_type", "COMMENT",
                        "source_id", commentId,
                        "post_id", bobPost,
                        "comment_id", commentId,
                        "created_at", base,
                        "updated_at", base));
    }

    private static Map<String, String> memberRows() {
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put("member", "SELECT * FROM member WHERE id = ?");
        rows.put("social_account", "SELECT * FROM social_account WHERE member_id = ? ORDER BY id");
        rows.put("consent", "SELECT * FROM member_signup_consent WHERE member_id = ?");
        rows.put("outbox", "SELECT * FROM provider_revocation_outbox WHERE member_id = ? ORDER BY id");
        rows.put("received", "SELECT * FROM notification WHERE recipient_id = ? ORDER BY id");
        rows.put("acted", "SELECT * FROM notification WHERE actor_id = ? ORDER BY id");
        rows.put("watch_group", "SELECT * FROM watch_group WHERE member_id = ? ORDER BY id");
        rows.put(
                "watch_item",
                "SELECT i.* FROM watch_item i JOIN watch_group g ON g.id = i.group_id WHERE g.member_id = ?"
                        + " ORDER BY i.id");
        rows.put("views", "SELECT id, post_id, member_id FROM post_daily_view WHERE member_id = ? ORDER BY id");
        rows.put("ai", "SELECT * FROM ai_usage_log WHERE member_id = ? ORDER BY id");
        rows.put("billing", "SELECT * FROM billing_method WHERE member_id = ? ORDER BY id");
        rows.put("post", "SELECT * FROM post WHERE member_id = ? ORDER BY id");
        rows.put("comment", "SELECT * FROM comment WHERE member_id = ? ORDER BY id");
        rows.put("post_image", "SELECT * FROM post_image WHERE member_id = ? ORDER BY id");
        return rows;
    }

    private Map<String, Object> snapshot(long id) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        MEMBER_ROWS.forEach((name, sql) -> snapshot.put(
                name, jdbc.queryForList(sql, id).stream().map(Object::toString).toList()));
        return snapshot;
    }

    private void withdraw(long id, int daysAgo) {
        withdrawals.withdraw(id);
        jdbc.update(
                "UPDATE member SET withdrawn_at = ? WHERE id = ?",
                LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS).minusDays(daysAgo),
                id);
    }

    private long member(String email, String nickname) {
        return insert(
                "member",
                row(
                        "email",
                        email,
                        "password_hash",
                        passwordEncoder.encode(PASSWORD),
                        "nickname",
                        nickname,
                        "role",
                        "USER",
                        "status",
                        "ACTIVE",
                        "auth_version",
                        0,
                        "created_at",
                        base,
                        "updated_at",
                        base));
    }

    private long writePost(long memberId) {
        return insert(
                "post",
                row(
                        "member_id",
                        memberId,
                        "category",
                        "FREE",
                        "title",
                        "제목",
                        "content",
                        "내용",
                        "created_at",
                        base,
                        "updated_at",
                        base));
    }

    private long comment(long memberId, String content) {
        return insert(
                "comment",
                row(
                        "post_id", bobPost,
                        "member_id", memberId,
                        "content", content,
                        "created_at", base,
                        "updated_at", base));
    }

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put((String) pairs[i], pairs[i + 1]);
        }
        return row;
    }

    /** 생성 키가 없는 표({@code member_signup_consent})에는 쓰지 않는다. */
    private long insert(String table, Map<String, Object> values) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(values.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(values)
                .longValue();
    }

    private long viewCount(long postId) {
        return count("SELECT COUNT(*) FROM post_daily_view WHERE post_id = ?", postId);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private ResultActions send(String path, String json) throws Exception {
        return mockMvc.perform(
                post(path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private String body(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private String login(String email) throws Exception {
        String body = send("/api/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }
}
