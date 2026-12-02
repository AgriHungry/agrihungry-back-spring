package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-37 인수 검토의 독립 교차 검증. 팀 {@code FollowApiIntegrationTest}(26건)가 다루지 않은 조건만 추가한다.
 *
 * <ul>
 *   <li>커서 안정성: 페이지 사이에 <b>경계 행(커서가 가리키는 관계)</b>이 해제되거나 그 회원이 탈퇴해도 다음 페이지가 누락·중복 없이 이어지는지
 *   <li>이미 본 회원이 페이지 사이에 해제 후 재팔로우하면 새 관계(커서보다 최신)라 이후 페이지에 다시 나오지 않는지
 *   <li>조회자 플래그: 자기 목록 조회(팔로잉=모두 isFollowing, 팔로워=맞팔로우만)와 M-12·M-13 직후 같은 목록에서 즉시 바뀌는지
 *   <li>M-12 {@code followerCount}·M-7 {@code followerCount}·M-11 목록 개수가 탈퇴 회원 잔존 관계가 있어도 같은 값인지(D32)
 * </ul>
 *
 * 탈퇴 서비스(W13)가 아직 없으므로 탈퇴는 {@code docs/db/follow.md} §7.4 규칙대로 독립 트랜잭션으로 재현한다. D14(팔로잉 탭 방식)는 고정하지 않으며, 팔로잉
 * 목록은 현재 구현(API v2 가안 커서)의 동작만 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class FollowAcceptanceCrossCheckIntegrationTest {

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

    @Autowired
    private TransactionTemplate tx;

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(5).truncatedTo(ChronoUnit.SECONDS);

    private long owner;
    private long viewer;

    @BeforeEach
    void setUp() {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        owner = member("f-owner@example.com", "fowner", "ACTIVE");
        viewer = member("f-viewer@example.com", "fviewer", "ACTIVE");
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
    // 커서 안정성
    // =====================================================================================

    @Test
    @DisplayName("커서: 경계 관계가 페이지 사이에 해제돼도 다음 페이지는 그 뒤 항목부터 누락·중복 없이 이어진다")
    void followersCursor_boundaryRelationDeletedBetweenPages() throws Exception {
        List<Long> fans = fans(6, owner); // fans[5]가 가장 최신, 같은 시각 묶음 포함

        String body = list(followers(owner) + "?size=2", null);
        assertThat(ids(body)).containsExactly(fans.get(5), fans.get(4));
        String next = JsonPath.read(body, "$.nextCursor");

        // 커서가 가리키는 마지막 항목(fans[4])의 관계를 지운다(M-13과 같은 hard delete).
        jdbc.update("DELETE FROM follow WHERE follower_id = ? AND following_id = ?", fans.get(4), owner);

        List<Long> rest = drain(followers(owner), 2, next, null);
        assertThat(rest).containsExactly(fans.get(3), fans.get(2), fans.get(1), fans.get(0));
    }

    @Test
    @DisplayName("커서: 경계 회원이 페이지 사이에 탈퇴(§7.4 양방향 삭제)해도 다음 페이지가 이어지고 탈퇴 회원은 다시 나오지 않는다")
    void followingsCursor_boundaryMemberWithdrawsBetweenPages() throws Exception {
        List<Long> targets = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            long m = member("f-t" + i + "@example.com", "ftgt" + i, "ACTIVE");
            targets.add(m);
            relation(owner, m, i < 2 ? base : base.plusSeconds(i)); // t0·t1 같은 시각
        }

        String body = list(followings(owner) + "?size=2", null);
        assertThat(ids(body)).containsExactly(targets.get(4), targets.get(3));
        String next = JsonPath.read(body, "$.nextCursor");

        withdraw(targets.get(3)); // 경계 회원 탈퇴

        List<Long> rest = drain(followings(owner), 2, next, null);
        assertThat(rest).containsExactly(targets.get(2), targets.get(1), targets.get(0));
    }

    @Test
    @DisplayName("커서: 이미 본 회원이 페이지 사이에 해제 후 재팔로우하면 새 관계는 커서보다 최신이라 이후 페이지에 다시 나오지 않는다")
    void followersCursor_refollowBetweenPagesIsNotRepeated() throws Exception {
        List<Long> fans = fans(4, owner);
        String fanToken = login("f-fan3@example.com");

        String body = list(followers(owner) + "?size=2", null);
        List<Long> seen = new ArrayList<>(ids(body));
        assertThat(seen).containsExactly(fans.get(3), fans.get(2));
        String next = JsonPath.read(body, "$.nextCursor");

        assertThat(send(delete(followers(owner)), fanToken).getStatus()).isEqualTo(204);
        assertThat(send(post(followers(owner)), fanToken).getStatus()).isEqualTo(201);

        seen.addAll(drain(followers(owner), 2, next, null));
        assertThat(seen).containsExactly(fans.get(3), fans.get(2), fans.get(1), fans.get(0));

        // 처음부터 다시 읽으면 재팔로우한 회원이 맨 앞(가장 최신 관계)이다.
        assertThat(ids(list(followers(owner) + "?size=1", null))).containsExactly(fans.get(3));
    }

    // =====================================================================================
    // 조회자 플래그
    // =====================================================================================

    @Test
    @DisplayName("플래그: 자기 팔로잉 목록은 모두 isFollowing=true·isMe=false, 자기 팔로워 목록은 맞팔로우만 isFollowing=true")
    void ownLists_viewerFlags() throws Exception {
        long a = member("f-a@example.com", "fmema", "ACTIVE");
        long b = member("f-b@example.com", "fmemb", "ACTIVE");
        relation(owner, a, base.plusSeconds(2));
        relation(owner, b, base.plusSeconds(1));
        relation(a, owner, base.plusSeconds(1)); // a는 맞팔로우
        relation(viewer, owner, base); // viewer는 owner만 팔로우(맞팔로우 아님)
        String ownerToken = login("f-owner@example.com");

        String followings = list(followings(owner), ownerToken);
        assertThat(ids(followings)).containsExactly(a, b);
        assertThat(flags(followings, "isFollowing")).containsExactly(true, true);
        assertThat(flags(followings, "isMe")).containsExactly(false, false);

        String followers = list(followers(owner), ownerToken);
        assertThat(ids(followers)).containsExactly(a, viewer);
        assertThat(flags(followers, "isFollowing")).containsExactly(true, false);
        assertThat(flags(followers, "isMe")).containsExactly(false, false);
    }

    @Test
    @DisplayName("플래그: M-12·M-13 직후 같은 조회자의 목록에서 isFollowing이 즉시 바뀐다(캐시 없음)")
    void viewerFlag_flipsImmediatelyAfterFollowAndUnfollow() throws Exception {
        long a = member("f-a@example.com", "fmema", "ACTIVE");
        relation(a, owner, base);
        String viewerToken = login("f-viewer@example.com");

        assertThat(flags(list(followers(owner), viewerToken), "isFollowing")).containsExactly(false);
        assertThat(send(post(followers(a)), viewerToken).getStatus()).isEqualTo(201);
        assertThat(flags(list(followers(owner), viewerToken), "isFollowing")).containsExactly(true);
        assertThat(send(delete(followers(a)), viewerToken).getStatus()).isEqualTo(204);
        assertThat(flags(list(followers(owner), viewerToken), "isFollowing")).containsExactly(false);
    }

    // =====================================================================================
    // D32 집계 교차 확인
    // =====================================================================================

    @Test
    @DisplayName("D32: 탈퇴 회원 잔존 관계가 있어도 M-12 followerCount = M-7 followerCount = M-11 목록 개수다")
    void followerCount_agreesAcrossFollowProfileAndList() throws Exception {
        long gone = member("f-gone@example.com", "fgone", "WITHDRAWN");
        relation(gone, owner, base); // W13 이전 잔존 관계 가정
        fans(3, owner);
        String viewerToken = login("f-viewer@example.com");

        MockHttpServletResponse followed = send(post(followers(owner)), viewerToken);
        assertThat(followed.getStatus()).isEqualTo(201);
        int fromFollow = JsonPath.read(followed.getContentAsString(), "$.followerCount");
        int fromProfile = JsonPath.read(list("/api/v1/members/" + owner, null), "$.followerCount");
        List<Long> listed = drain(followers(owner), 100, null, null);

        assertThat(fromFollow).isEqualTo(4);
        assertThat(fromProfile).isEqualTo(fromFollow);
        assertThat(listed).hasSize(fromFollow).doesNotContain(gone);
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /** {@code n}명의 팬이 {@code target}을 팔로우한다. 인덱스가 클수록 최신이며 1·2번은 같은 시각(id로만 구분)이다. */
    private List<Long> fans(int n, long target) {
        List<Long> fans = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long fan = member("f-fan" + i + "@example.com", "ffan" + i, "ACTIVE");
            fans.add(fan);
            LocalDateTime at = (i == 1 || i == 2) ? base.plusSeconds(1) : base.plusSeconds(i);
            relation(fan, target, at);
        }
        return fans;
    }

    /** 커서를 따라 끝까지 읽는다. 무한 반복을 막기 위해 50쪽에서 멈춘다. */
    private List<Long> drain(String url, int size, String cursor, String token) throws Exception {
        List<Long> all = new ArrayList<>();
        String next = cursor;
        for (int page = 0; page < 50; page++) {
            String query = url + "?size=" + size + (next == null ? "" : "&cursor=" + next);
            String body = list(query, token);
            all.addAll(ids(body));
            next = JsonPath.read(body, "$.nextCursor");
            if (next == null) {
                return all;
            }
        }
        throw new AssertionError("cursor did not terminate");
    }

    /** §7.4 규칙대로 자기 회원 행을 배타 잠금한 뒤 상태 변경·양방향 관계 삭제를 한 트랜잭션으로 커밋한다. */
    private void withdraw(long memberId) {
        LocalDateTime now = LocalDateTime.now(JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
        tx.executeWithoutResult(status -> {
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

    private String list(String url, String token) throws Exception {
        MockHttpServletResponse response = send(get(url), token);
        assertThat(response.getStatus())
                .as(url + " " + response.getContentAsString())
                .isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static List<Long> ids(String body) {
        List<Integer> ids = JsonPath.read(body, "$.content[*].memberId");
        return ids.stream().map(Integer::longValue).toList();
    }

    private static List<Boolean> flags(String body, String field) {
        return JsonPath.read(body, "$.content[*]." + field);
    }

    private static String followers(long memberId) {
        return "/api/v1/members/" + memberId + "/followers";
    }

    private static String followings(long memberId) {
        return "/api/v1/members/" + memberId + "/followings";
    }

    private String login(String email) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return JsonPath.read(response.getContentAsString(), "$.accessToken");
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

    private long relation(long follower, long following, LocalDateTime createdAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("follower_id", follower);
        row.put("following_id", following);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("follow")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
