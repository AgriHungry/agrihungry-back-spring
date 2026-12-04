package com.agrihungry.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-49 인수 교차 검증(docs/verification/SCRUM-49-notification-acceptance.md). 팀 테스트 {@link NotificationApiIntegrationTest}가 SQL로
 * 흉내 낸 경계를 실제 API(M-12·P-4·P-6·R-2·R-3)로 다시 확인한다.
 *
 * <ul>
 *   <li>삭제된 대상(2026-12-04 요청자 결정): 실제 R-3·P-6 삭제 뒤에도 알림·미읽음 수는 그대로이고 목록·N-3 응답의 {@code target}만 {@code null}이다. 삭제된
 *       글은 여전히 404라 링크를 주지 않는다.
 *   <li>타 계정 차단: 실제 이벤트로 만든 알림이 수신자별로 갈리고, 다른 회원의 단건·전체 읽음이 영향을 주지 않는다.
 *   <li>N-3 경로 ID 형식 오류는 400 {@code INVALID_INPUT}, 0·음수는 없는 알림과 같은 404.
 *   <li>탈퇴 actor 알림의 N-3 응답도 공개 표시 규칙으로 가리고, 전체 읽음 뒤 새로 생긴 알림은 미읽음이다.
 * </ul>
 *
 * 이 테스트는 정책을 정하지 않는다. 삭제 대상 {@code target:null}은 2026-12-04 요청자 결정을 따르고, 그 밖의 D15 항목(탈퇴 actor 등)은 현재 가안 동작을 기록할 뿐이다.
 * 동작이 바뀌면 이 테스트와 보고서를 함께 고친다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class NotificationAcceptanceCrossCheckIntegrationTest {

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
        alice = member("n49-alice@example.com", "n49alice");
        bob = member("n49-bob@example.com", "n49bob");
        carol = member("n49-carol@example.com", "n49carol");
        aliceToken = login("n49-alice@example.com");
        bobToken = login("n49-bob@example.com");
        carolToken = login("n49-carol@example.com");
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

    @Test
    @DisplayName("삭제 대상(2026-12-04 결정): 실제 R-3·P-6 삭제 뒤에도 알림·미읽음은 그대로이고 목록·N-3의 target은 null이다")
    void realDeletes_keepNotificationsWithNullTarget() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        long postId = createPost(aliceToken);
        long commentId = createComment(postId, bobToken, "@n49carol 확인해 보세요", List.of(carol));

        // bob: FOLLOWING_POST, alice: FOLLOW·COMMENT, carol: MENTION
        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(4);

        send(delete("/api/v1/posts/" + postId + "/comments/" + commentId), bobToken, null)
                .andExpect(status().isNoContent());
        send(delete("/api/v1/posts/" + postId), aliceToken, null).andExpect(status().isNoContent());

        assertThat(count("SELECT COUNT(*) FROM notification")).isEqualTo(4);
        fetch(URL, aliceToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].type", contains("COMMENT", "FOLLOW")))
                .andExpect(targetIsNull("$.content[0]"))
                // FOLLOW는 게시글·댓글 대상이 아니므로 결정과 무관하게 MEMBER target이 남는다.
                .andExpect(jsonPath("$.content[1].target.type").value("MEMBER"))
                .andExpect(jsonPath("$.content[1].target.memberId").value((int) bob));
        fetch(URL, bobToken)
                .andExpect(jsonPath("$.content[*].type", contains("FOLLOWING_POST")))
                .andExpect(targetIsNull("$.content[0]"));
        String carolBody = body(fetch(URL, carolToken)
                .andExpect(jsonPath("$.content[*].type", contains("MENTION")))
                .andExpect(targetIsNull("$.content[0]")));
        long mentionId = ((Number) JsonPath.read(carolBody, "$.content[0].notificationId")).longValue();
        unread(aliceToken, 2);
        unread(bobToken, 1);
        unread(carolToken, 1);

        // 대상이 삭제돼도 읽음 처리는 되고, N-3 응답도 목록과 같이 target:null이다.
        send(patch(URL + "/" + mentionId), carolToken, "{\"read\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true))
                .andExpect(jsonPath("$.type").value("MENTION"))
                .andExpect(targetIsNull("$"));
        unread(carolToken, 0);
        // DB의 대상 ID는 지우지 않는다(응답에서만 숨김).
        assertThat(count("SELECT COUNT(*) FROM notification WHERE post_id = " + postId))
                .isEqualTo(3);

        // 삭제된 글은 여전히 404다. target:null이므로 FE는 이 링크를 만들지 않는다.
        fetch("/api/v1/posts/" + postId, carolToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
    }

    @Test
    @DisplayName("타 계정 차단: 실제 이벤트 알림은 수신자별로 갈리고 다른 회원의 단건·전체 읽음은 영향이 없다")
    void realEvents_isolatedPerRecipient() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        send(post("/api/v1/members/" + carol + "/followers"), bobToken, null).andExpect(status().isCreated());
        long aliceFollow = onlyNotificationId(aliceToken);
        long carolFollow = onlyNotificationId(carolToken);
        fetch(URL, bobToken).andExpect(jsonPath("$.content").isEmpty());
        unread(bobToken, 0);

        for (long other : List.of(aliceFollow, carolFollow)) {
            send(patch(URL + "/" + other), bobToken, "{\"read\":true}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        }
        send(patch(URL + "/" + carolFollow), aliceToken, "{\"read\":true}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        send(post(URL + "/read-all"), bobToken, null).andExpect(status().isNoContent());
        send(post(URL + "/read-all"), aliceToken, null).andExpect(status().isNoContent());

        unread(aliceToken, 0);
        unread(carolToken, 1);
        assertThat(jdbc.queryForObject(
                        "SELECT read_at IS NULL FROM notification WHERE id = ?", Boolean.class, carolFollow))
                .isTrue();
    }

    @Test
    @DisplayName("N-3 경로 ID: 숫자가 아니거나 long 범위 밖이면 400 INVALID_INPUT, 0·음수는 없는 알림과 같은 404")
    void markRead_pathIdFormat() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());

        for (String bad : List.of("abc", "1.5", "99999999999999999999")) {
            send(patch(URL + "/" + bad), aliceToken, "{\"read\":true}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        for (String missing : List.of("0", "-1")) {
            send(patch(URL + "/" + missing), aliceToken, "{\"read\":true}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        }
        unread(aliceToken, 1);
    }

    @Test
    @DisplayName("탈퇴 actor: N-3 응답도 가리고 응답은 private, no-store. 전체 읽음 뒤 새로 생긴 알림은 미읽음이다")
    void withdrawnActor_markReadMaskedAndLaterEventUnread() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), bobToken, null).andExpect(status().isCreated());
        long followId = onlyNotificationId(aliceToken);
        markWithdrawn(bob);

        fetch(URL, aliceToken)
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(varyIncludesAuthorization());
        send(patch(URL + "/" + followId), aliceToken, "{\"read\":true}")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(varyIncludesAuthorization())
                .andExpect(jsonPath("$.actor.memberId").value(nullValue()))
                .andExpect(jsonPath("$.actor.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.actor.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.actor.withdrawn").value(true))
                .andExpect(jsonPath("$.target.memberId").value(nullValue()))
                .andExpect(jsonPath("$.read").value(true));

        send(post(URL + "/read-all"), aliceToken, null).andExpect(status().isNoContent());
        unread(aliceToken, 0);
        clock.advance(java.time.Duration.ofSeconds(1));
        send(post("/api/v1/members/" + alice + "/followers"), carolToken, null).andExpect(status().isCreated());
        unread(aliceToken, 1);
        fetch(URL, aliceToken)
                .andExpect(jsonPath("$.content[0].actor.memberId").value((int) carol))
                .andExpect(jsonPath("$.content[0].read").value(false))
                .andExpect(jsonPath("$.content[1].read").value(true));
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    private long onlyNotificationId(String token) throws Exception {
        String body =
                body(fetch(URL, token).andExpect(jsonPath("$.content.length()").value(1)));
        return ((Number) JsonPath.read(body, "$.content[0].notificationId")).longValue();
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
            LocalDateTime now = LocalDateTime.now(JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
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

    /** {@code target} 키가 있고 값이 JSON {@code null}이다(키 생략과 구분). */
    static ResultMatcher targetIsNull(String objectPath) {
        return result -> {
            Map<String, Object> object =
                    JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), objectPath);
            assertThat(object).as(objectPath).containsKey("target");
            assertThat(object.get("target")).as(objectPath + ".target").isNull();
        };
    }

    private ResultActions fetch(String url, String token) throws Exception {
        return send(get(url), token, null);
    }

    /**
     * CORS 필터가 Vary에 Origin 등을 먼저 붙이므로 첫 값이 아니라 전체 값(콤마 분리 포함)에 Authorization이 있는지 본다.
     * 사용자별 응답이 공유 캐시에서 토큰 구분 없이 재사용되지 않게 하는 격리 의도 그 자체를 검증한다.
     */
    private static ResultMatcher varyIncludesAuthorization() {
        return result -> assertThat(result.getResponse().getHeaders("Vary").stream()
                        .flatMap(value -> Arrays.stream(value.split(",")))
                        .map(String::trim))
                .as("Vary values %s", result.getResponse().getHeaders("Vary"))
                .anyMatch("Authorization"::equalsIgnoreCase);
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
}
