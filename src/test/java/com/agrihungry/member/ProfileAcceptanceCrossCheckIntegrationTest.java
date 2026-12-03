package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-36(W22) 독립 인수 교차 검증. 팀 {@code ProfileApiIntegrationTest}는 좋아요·팔로우 행을 직접 넣는다(SCRUM-63·SCRUM-37 병합 전 작성). 이
 * 테스트는 같은 상태를 실제 API(P-6 삭제, P-7·P-8 좋아요, M-12·M-13 팔로우)로 만들고 프로필 응답이 즉시 따라오는지만 본다.
 *
 * <ul>
 *   <li>P-7·P-8·재좋아요·P-6 삭제 뒤 M-1/M-7 {@code postCount}·{@code receivedLikeCount}, M-8 {@code totalElements}, P-1
 *       {@code likeCount} 합, 각 좋아요한 회원의 M-9 목록이 같은 상태를 가리킨다
 *   <li>M-12·M-13 직후 M-7 {@code isFollowing}·{@code followerCount}, 조회자 M-1 {@code followingCount}, M-12 응답의
 *       {@code followerCount}가 일치하고 게스트에게는 {@code isFollowing}이 새지 않는다
 *   <li>M-9 소유권: 타인의 좋아요 목록 경로는 없고(404), 쿼리 파라미터로 소유자를 바꿀 수 없다
 * </ul>
 *
 * 탈퇴(M-6, W13 미구현)와의 실제 연결은 검증하지 않는다. 자기소개(D13)·목록 방식(D14)·자기 글 좋아요(미결)는 이 교차 검증에서 고정하지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class ProfileAcceptanceCrossCheckIntegrationTest {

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
    private MutableClock clock;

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
        alice = member("pa-alice@example.com", "paalice");
        bob = member("pa-bob@example.com", "pabob1");
        carol = member("pa-carol@example.com", "pacarol");
        aliceToken = login("pa-alice@example.com");
        bobToken = login("pa-bob@example.com");
        carolToken = login("pa-carol@example.com");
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
    // 좋아요·삭제 → 통계·M-9
    // =====================================================================================

    @Test
    @DisplayName("P-7·P-8·재좋아요·P-6 삭제가 M-1/M-7 통계, M-8·P-1 개수, 좋아요한 회원의 M-9 목록에 즉시 같은 값으로 반영된다")
    void likeUnlikeDelete_profileFollowsRealApis() throws Exception {
        long p1 = writePost(alice, base);
        long p2 = writePost(alice, base.plusMinutes(1));

        send(post("/api/v1/posts/" + p1 + "/likes"), bobToken).andExpect(status().isCreated());
        send(post("/api/v1/posts/" + p1 + "/likes"), carolToken).andExpect(status().isCreated());
        send(post("/api/v1/posts/" + p2 + "/likes"), carolToken).andExpect(status().isCreated());
        assertAliceStats(2, 3);
        assertThat(likedIds(bobToken)).containsExactly(p1);
        assertThat(likedIds(carolToken)).containsExactly(p2, p1);

        send(delete("/api/v1/posts/" + p1 + "/likes"), bobToken).andExpect(status().isNoContent());
        assertAliceStats(2, 2);
        assertThat(likedIds(bobToken)).isEmpty();

        send(post("/api/v1/posts/" + p1 + "/likes"), bobToken).andExpect(status().isCreated());
        assertAliceStats(2, 3);
        assertThat(likedIds(bobToken)).containsExactly(p1);

        send(delete("/api/v1/posts/" + p1), aliceToken).andExpect(status().isNoContent());
        assertAliceStats(1, 1);
        assertThat(likedIds(bobToken)).isEmpty();
        assertThat(likedIds(carolToken)).containsExactly(p2);
        String bobLiked = body(fetch("/api/v1/members/me/liked-posts", bobToken));
        assertThat((Integer) JsonPath.read(bobLiked, "$.totalElements")).isZero();
    }

    // =====================================================================================
    // 팔로우 → M-7 플래그·팔로우 통계
    // =====================================================================================

    @Test
    @DisplayName(
            "M-12·M-13 직후 M-7 isFollowing·followerCount, 조회자 M-1 followingCount, M-12 응답 followerCount가 일치하고 게스트는 false")
    void followUnfollow_profileFlagsAndCountsFollowRealApis() throws Exception {
        send(post("/api/v1/members/" + alice + "/followers"), carolToken).andExpect(status().isCreated());
        String followed = body(
                send(post("/api/v1/members/" + alice + "/followers"), bobToken).andExpect(status().isCreated()));
        int m12FollowerCount = JsonPath.read(followed, "$.followerCount");
        assertThat(m12FollowerCount).isEqualTo(2);

        fetch("/api/v1/members/" + alice, bobToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isFollowing").value(true))
                .andExpect(jsonPath("$.isMe").value(false))
                .andExpect(jsonPath("$.followerCount").value(m12FollowerCount));
        fetch("/api/v1/members/" + alice, null)
                .andExpect(jsonPath("$.isFollowing").value(false))
                .andExpect(jsonPath("$.followerCount").value(m12FollowerCount));
        fetch("/api/v1/members/" + alice, aliceToken)
                .andExpect(jsonPath("$.isMe").value(true))
                .andExpect(jsonPath("$.isFollowing").value(false));
        fetch("/api/v1/members/me", aliceToken)
                .andExpect(jsonPath("$.followerCount").value(m12FollowerCount));
        fetch("/api/v1/members/me", bobToken)
                .andExpect(jsonPath("$.followingCount").value(1));
        fetch("/api/v1/members/" + bob, null)
                .andExpect(jsonPath("$.followingCount").value(1));

        send(delete("/api/v1/members/" + alice + "/followers"), bobToken).andExpect(status().isNoContent());

        fetch("/api/v1/members/" + alice, bobToken)
                .andExpect(jsonPath("$.isFollowing").value(false))
                .andExpect(jsonPath("$.followerCount").value(1));
        fetch("/api/v1/members/me", bobToken)
                .andExpect(jsonPath("$.followingCount").value(0));
        String followers = body(fetch("/api/v1/members/" + alice + "/followers?size=100", null));
        assertThat((List<?>) JsonPath.read(followers, "$.content")).hasSize(1);
    }

    // =====================================================================================
    // M-9 소유권
    // =====================================================================================

    @Test
    @DisplayName("M-9 소유권: 타인 좋아요 목록 경로는 404 RESOURCE_NOT_FOUND이고, 쿼리 파라미터로 소유자를 바꿀 수 없다")
    void likedPosts_cannotBeReadForAnotherMember() throws Exception {
        long p = writePost(carol, base);
        send(post("/api/v1/posts/" + p + "/likes"), aliceToken).andExpect(status().isCreated());

        for (String token : new String[] {null, bobToken, aliceToken}) {
            String json = body(fetch("/api/v1/members/" + alice + "/liked-posts", token)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND")));
            assertThat(json).doesNotContain("\"postId\"");
        }

        for (String param : List.of("memberId", "ownerId", "member")) {
            String json = body(fetch("/api/v1/members/me/liked-posts?" + param + "=" + alice, bobToken)
                    .andExpect(status().isOk()));
            assertThat((List<?>) JsonPath.read(json, "$.content")).isEmpty();
        }
        assertThat(likedIds(aliceToken)).containsExactly(p);
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    /** M-1·M-7(게스트·회원 조회자)의 두 통계와 M-8 {@code totalElements}·{@code likeCount} 합, P-1의 alice 글 {@code likeCount} 합이 같다. */
    private void assertAliceStats(int postCount, int receivedLikes) throws Exception {
        for (String json : List.of(
                body(fetch("/api/v1/members/me", aliceToken).andExpect(status().isOk())),
                body(fetch("/api/v1/members/" + alice, null).andExpect(status().isOk())),
                body(fetch("/api/v1/members/" + alice, bobToken).andExpect(status().isOk())))) {
            assertThat((Integer) JsonPath.read(json, "$.postCount")).isEqualTo(postCount);
            assertThat((Integer) JsonPath.read(json, "$.receivedLikeCount")).isEqualTo(receivedLikes);
        }
        String m8 =
                body(fetch("/api/v1/members/" + alice + "/posts?size=100", null).andExpect(status().isOk()));
        assertThat((Integer) JsonPath.read(m8, "$.totalElements")).isEqualTo(postCount);
        assertThat(sum(JsonPath.read(m8, "$.content[*].likeCount"))).isEqualTo(receivedLikes);
        String p1 = body(fetch("/api/v1/posts?size=100", null).andExpect(status().isOk()));
        assertThat(sum(JsonPath.read(p1, "$.content[?(@.author.memberId == " + alice + ")].likeCount")))
                .isEqualTo(receivedLikes);
    }

    private static int sum(List<Integer> values) {
        return values.stream().mapToInt(Integer::intValue).sum();
    }

    private List<Long> likedIds(String token) throws Exception {
        String json =
                body(fetch("/api/v1/members/me/liked-posts?size=100", token).andExpect(status().isOk()));
        List<Integer> ids = JsonPath.read(json, "$.content[*].postId");
        return ids.stream().map(Integer::longValue).toList();
    }

    private ResultActions fetch(String url, String token) throws Exception {
        return send(get(url), token);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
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
        return insert("member", row);
    }

    private long writePost(long memberId, LocalDateTime createdAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "제목");
        row.put("content", "본문");
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return insert("post", row);
    }

    private long insert(String table, Map<String, Object> row) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
