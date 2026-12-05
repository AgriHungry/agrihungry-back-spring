package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.dto.FollowResponses.FollowResult;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.FollowMapper.Direction;
import com.agrihungry.member.service.FollowService;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 팔로우 API(M-10~M-13)를 실제 MySQL·Redis와 W08 로그인으로 검증한다. 회원·관계는 테스트가 직접 넣고 전후로 비운다(Testcontainers 전용 DB, 팀 DB 미사용).
 *
 * <p>탈퇴 서비스(W13)는 아직 없으므로 탈퇴와의 경합은 {@code docs/db/follow.md} §5의 잠금 규칙을 그대로 따르는 독립 트랜잭션({@link #withdraw})으로 재현한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class FollowApiIntegrationTest {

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
    private FollowService followService;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private DeadlockRetryTransaction deadlockRetry;

    @MockitoSpyBean
    private AuthSessionStore sessionStore;

    @MockitoSpyBean
    private FollowMapper followRepository;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(3).truncatedTo(ChronoUnit.SECONDS);

    private long alice;
    private long bob;
    private long carol;
    private String aliceToken;
    private String bobToken;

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
    // M-11 팔로워 · M-10 팔로잉 목록
    // =====================================================================================

    @Test
    @DisplayName("팔로워 목록: 게스트는 isFollowing·isMe가 false이고 응답은 MemberListItem 형식이다")
    void followers_guestFlagsAreFalse() throws Exception {
        relation(bob, alice, base);
        relation(alice, bob, base); // 맞팔로우여도 게스트에게는 false

        fetch(followers(alice), null)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].memberId").value((int) bob))
                .andExpect(jsonPath("$.content[0].nickname").value("bob222"))
                .andExpect(jsonPath("$.content[0].bio").value(nullValue()))
                .andExpect(jsonPath("$.content[0].profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.content[0].isFollowing").value(false))
                .andExpect(jsonPath("$.content[0].isMe").value(false))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    @DisplayName("팔로워 목록: 회원은 자기 기준 isFollowing·isMe를 받는다")
    void followers_memberFlags() throws Exception {
        relation(bob, carol, base.plusSeconds(2));
        relation(alice, carol, base.plusSeconds(1));
        relation(alice, bob, base); // alice는 bob을 팔로우, carol은 팔로우하지 않음

        fetch(followers(carol), aliceToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].memberId", contains((int) bob, (int) alice)))
                .andExpect(jsonPath("$.content[0].isFollowing").value(true))
                .andExpect(jsonPath("$.content[0].isMe").value(false))
                .andExpect(jsonPath("$.content[1].isFollowing").value(false))
                .andExpect(jsonPath("$.content[1].isMe").value(true));
    }

    @Test
    @DisplayName("빈 목록: 관계가 없으면 content는 []이고 nextCursor는 null이다")
    void emptyLists() throws Exception {
        for (String url : List.of(followers(alice), followings(alice))) {
            fetch(url, aliceToken)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").isArray())
                    .andExpect(jsonPath("$.content").isEmpty())
                    .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        }
    }

    @Test
    @DisplayName("커서: created_at DESC, id DESC이며 같은 시각은 id로 갈라 페이지 경계에서 누락·중복이 없다")
    void followers_cursorPagingWithSameTimestampBoundary() throws Exception {
        List<Long> fans = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            fans.add(member("fan" + i + "@example.com", "fan" + i + "xx", "ACTIVE"));
        }
        // fan0 가장 오래됨, fan1~fan3은 같은 시각(id로만 구분), fan4 가장 최신
        long r0 = relation(fans.get(0), alice, base.minusMinutes(1));
        long r1 = relation(fans.get(1), alice, base);
        long r2 = relation(fans.get(2), alice, base);
        long r3 = relation(fans.get(3), alice, base);
        long r4 = relation(fans.get(4), alice, base.plusMinutes(1));
        assertThat(List.of(r0, r1, r2, r3, r4)).isSorted();

        List<Long> seen = new ArrayList<>();
        String body = body(fetch(followers(alice) + "?size=2", null).andExpect(status().isOk()));
        seen.addAll(memberIds(body));
        String next = JsonPath.read(body, "$.nextCursor");
        assertThat(next).isNotNull();
        // 첫 페이지와 둘째 페이지 경계가 같은 시각(base) 묶음 한가운데다: fan4, fan3 | fan2, fan1 | fan0
        assertThat(seen).containsExactly(fans.get(4), fans.get(3));

        // 페이지 사이에 새로 생긴 관계는 커서 앞(더 최신)이므로 이후 페이지에 끼어들지 않는다.
        relation(bob, alice, base.plusMinutes(2));

        body = body(fetch(followers(alice) + "?size=2&cursor=" + next, null).andExpect(status().isOk()));
        assertThat(memberIds(body)).containsExactly(fans.get(2), fans.get(1));
        seen.addAll(memberIds(body));
        next = JsonPath.read(body, "$.nextCursor");
        assertThat(next).isNotNull();

        body = body(fetch(followers(alice) + "?size=2&cursor=" + next, null).andExpect(status().isOk()));
        assertThat(memberIds(body)).containsExactly(fans.get(0));
        assertThat((String) JsonPath.read(body, "$.nextCursor")).isNull();
        seen.addAll(memberIds(body));
        assertThat(seen).doesNotHaveDuplicates().hasSize(5);
    }

    @Test
    @DisplayName("커서: 정확히 size개가 남으면 마지막 페이지이며 nextCursor는 null이다")
    void cursor_exactSizeIsLastPage() throws Exception {
        relation(bob, alice, base);
        relation(carol, alice, base.plusSeconds(1));

        fetch(followers(alice) + "?size=2", null)
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    @DisplayName("팔로잉 목록: 같은 커서 계약(관계 생성 순서, id tie-break)으로 대상이 팔로우한 회원을 돌려준다")
    void followings_cursorPaging() throws Exception {
        long dave = member("dave@example.com", "dave44", "ACTIVE");
        relation(alice, bob, base);
        relation(alice, carol, base);
        relation(alice, dave, base.minusSeconds(1));
        relation(bob, alice, base); // 다른 방향은 섞이지 않는다

        String body = body(fetch(followings(alice) + "?size=2", bobToken).andExpect(status().isOk()));
        assertThat(memberIds(body)).containsExactly(carol, bob);
        assertThat((Boolean) JsonPath.read(body, "$.content[1].isMe")).isTrue();
        assertThat((Boolean) JsonPath.read(body, "$.content[0].isFollowing")).isFalse();
        String next = JsonPath.read(body, "$.nextCursor");

        body = body(
                fetch(followings(alice) + "?size=2&cursor=" + next, bobToken).andExpect(status().isOk()));
        assertThat(memberIds(body)).containsExactly(dave);
        assertThat((String) JsonPath.read(body, "$.nextCursor")).isNull();
    }

    @Test
    @DisplayName("비활성 회원: 목록에서 빠지고 커서 페이지 크기는 활성 회원 기준으로 채워진다")
    void lists_excludeInactiveMembers() throws Exception {
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        relation(bob, alice, base.plusSeconds(3));
        relation(gone, alice, base.plusSeconds(2)); // 탈퇴 처리에서 지워졌어야 할 잔존 관계를 가정
        relation(carol, alice, base.plusSeconds(1));
        relation(alice, gone, base);

        fetch(followers(alice) + "?size=2", null)
                .andExpect(jsonPath("$.content[*].memberId", contains((int) bob, (int) carol)))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        fetch(followings(alice), null).andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    @DisplayName("없는 대상·탈퇴 대상의 목록은 404 MEMBER_NOT_FOUND ProblemDetail이다")
    void lists_missingOrWithdrawnTarget() throws Exception {
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        for (long target : new long[] {gone, 999_999_999L, 0L, -1L}) {
            for (String url : List.of(followers(target), followings(target))) {
                fetch(url, null)
                        .andExpect(status().isNotFound())
                        .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                        .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"))
                        .andExpect(jsonPath("$.status").value(404))
                        .andExpect(jsonPath("$.instance").value(url));
            }
        }
        fetch("/api/v1/members/abc/followers", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("잘못된 커서: 형식 오류·다른 목록·다른 대상·범위 밖·정밀도 위조는 400 INVALID_CURSOR, 빈 커서는 첫 페이지")
    void invalidCursors() throws Exception {
        relation(bob, alice, base);
        relation(carol, alice, base.plusSeconds(1));
        relation(alice, bob, base);
        Instant at = base.atZone(JpaAuditingConfig.KST).toInstant();

        List<String> invalid = List.of(
                "garbage!!",
                "dGhpcy1pcy1ub3QtYS1jdXJzb3I",
                CursorCodec.encode("followings", Long.toString(alice), new Cursor(at, 1)), // 다른 목록 종류
                CursorCodec.encode("followers", Long.toString(bob), new Cursor(at, 1)), // 다른 대상
                CursorCodec.encode("notifications", null, new Cursor(at, 1)),
                CursorCodec.encode(
                        "followers", Long.toString(alice), new Cursor(Instant.parse("0900-01-01T00:00:00Z"), 1)),
                CursorCodec.encode(
                        "followers", Long.toString(alice), new Cursor(Instant.parse("+10000-01-01T00:00:00Z"), 1)),
                CursorCodec.encode("followers", Long.toString(alice), new Cursor(at.plusNanos(1), 1)));
        for (String cursor : invalid) {
            mockMvc.perform(get(followers(alice)).param("cursor", cursor))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }
        mockMvc.perform(get(followers(alice)).param("cursor", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));
        mockMvc.perform(get(followers(alice)).param("cursor", ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));

        // 팔로워 목록의 커서를 같은 회원의 팔로잉 목록에 보내도 거부한다.
        String followerCursor = JsonPath.read(body(fetch(followers(alice) + "?size=1", null)), "$.nextCursor");
        mockMvc.perform(get(followings(alice)).param("cursor", followerCursor))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    @DisplayName("size: 생략 시 20, 1~100 밖이거나 숫자가 아니면 400 INVALID_INPUT")
    void sizeValidation() throws Exception {
        for (int i = 0; i < 21; i++) {
            relation(member("s" + i + "@example.com", "size" + i + "x", "ACTIVE"), alice, base.plusSeconds(i));
        }
        fetch(followers(alice), null)
                .andExpect(jsonPath("$.content.length()").value(20))
                .andExpect(jsonPath("$.nextCursor").value(not(nullValue())));
        fetch(followers(alice) + "?size=100", null)
                .andExpect(jsonPath("$.content.length()").value(21));
        for (String size : List.of("0", "-1", "101", "abc")) {
            fetch(followings(alice) + "?size=" + size, null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("선택 인증: 불량·만료·Basic·Redis 장애 토큰은 공통 인증 오류이고, 헤더가 없으면 게스트 응답이다")
    void lists_optionalAuthentication() throws Exception {
        relation(bob, alice, base);

        fetch(followers(alice), "garbage.token.value")
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(get(followings(alice)).header("Authorization", "Basic dXNlcjpwdw=="))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .find(anyString());
        fetch(followers(alice), aliceToken)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"));
        fetch(followers(alice), null).andExpect(status().isOk());
    }

    @Test
    @DisplayName("선택 인증: 만료된 access token은 401 AUTH_TOKEN_EXPIRED, 탈퇴한 회원의 토큰은 401 AUTH_UNAUTHORIZED")
    void lists_expiredAndWithdrawnTokens() throws Exception {
        clock.advance(Duration.ofMinutes(31));
        fetch(followings(bob), aliceToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_EXPIRED"));
        clock.reset();

        markWithdrawn(bob);
        fetch(followings(alice), bobToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("쿼리: 목록은 대상 기준 (회원, created_at, id) 인덱스를 역순 범위 조회하고 filesort를 쓰지 않는다")
    void listQueries_useRelationIndexes() {
        for (int i = 0; i < 30; i++) {
            long m = member("q" + i + "@example.com", "qry" + i + "x", "ACTIVE");
            relation(m, alice, base.plusSeconds(i));
            relation(alice, m, base.plusSeconds(i));
        }
        jdbc.execute("ANALYZE TABLE follow, member");
        assertPlan(Direction.FOLLOWERS, false, "idx_follow_following_id_created_at_id");
        assertPlan(Direction.FOLLOWERS, true, "idx_follow_following_id_created_at_id");
        assertPlan(Direction.FOLLOWINGS, false, "idx_follow_follower_id_created_at_id");
        assertPlan(Direction.FOLLOWINGS, true, "idx_follow_follower_id_created_at_id");
    }

    // =====================================================================================
    // M-12 팔로우
    // =====================================================================================

    @Test
    @DisplayName("팔로우: 201, Location /members/{target}/followers/{viewer}, 본문 {memberId,isFollowing,followerCount}")
    void follow_created() throws Exception {
        relation(carol, bob, base);

        send(post(followers(bob)), aliceToken)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/members/" + bob + "/followers/" + alice))
                .andExpect(jsonPath("$.memberId").value((int) bob))
                .andExpect(jsonPath("$.isFollowing").value(true))
                .andExpect(jsonPath("$.followerCount").value(2));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT created_at, updated_at FROM follow WHERE follower_id = ? AND following_id = ?", alice, bob);
        assertThat(row.get("created_at")).isEqualTo(row.get("updated_at"));
        fetch(followers(bob), aliceToken)
                .andExpect(jsonPath("$.content[0].isMe").value(true));
        // Location이 가리키는 관계 단건 조회는 명세에 없다.
        fetch("/api/v1/members/" + bob + "/followers/" + alice, aliceToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        fetch(followings(alice), bobToken)
                .andExpect(jsonPath("$.content[0].memberId").value((int) bob))
                .andExpect(jsonPath("$.content[0].isMe").value(true));
    }

    @Test
    @DisplayName("팔로우: followerCount는 D32 유효 관계 수(활성 팔로워)이며 목록과 같은 기준이다")
    void follow_countIsValidRelations() throws Exception {
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        relation(gone, bob, base); // 비활성 잔존 관계는 세지 않는다
        relation(carol, bob, base);

        send(post(followers(bob)), aliceToken)
                .andExpect(jsonPath("$.followerCount").value(2));
        String body = body(fetch(followers(bob), null));
        assertThat(memberIds(body)).hasSize(2);
    }

    @Test
    @DisplayName("팔로우: 자기 자신 400 CANNOT_FOLLOW_SELF, 중복 409 ALREADY_FOLLOWING, 없는·탈퇴 대상 404 MEMBER_NOT_FOUND")
    void follow_errors() throws Exception {
        send(post(followers(alice)), aliceToken)
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").exists())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").exists())
                .andExpect(jsonPath("$.instance").value(followers(alice)))
                .andExpect(jsonPath("$.code").value("CANNOT_FOLLOW_SELF"));

        send(post(followers(bob)), aliceToken).andExpect(status().isCreated());
        send(post(followers(bob)), aliceToken)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_FOLLOWING"));

        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        for (long target : new long[] {gone, 999_999_999L}) {
            send(post(followers(target)), aliceToken)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(1);
    }

    @Test
    @DisplayName("인가: 토큰 없는 팔로우·해제는 401 AUTH_UNAUTHORIZED이고 관계는 바뀌지 않는다")
    void writes_requireAuthentication() throws Exception {
        relation(bob, alice, base);

        send(post(followers(alice)), null)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        send(delete(followers(alice)), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        send(post(followers(bob)), "garbage.token.value").andExpect(status().isUnauthorized());
        clock.advance(Duration.ofMinutes(31));
        send(post(followers(bob)), aliceToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_EXPIRED"));
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(1);
    }

    // =====================================================================================
    // M-13 해제
    // =====================================================================================

    @Test
    @DisplayName("해제: 204 후 관계가 물리 삭제되고, 다시 해제하면 404 NOT_FOLLOWING, 재팔로우는 새 행이다")
    void unfollow() throws Exception {
        long first = relation(alice, bob, base);

        send(delete(followers(bob)), aliceToken).andExpect(status().isNoContent());
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
        send(delete(followers(bob)), aliceToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOLLOWING"));
        send(delete(followers(alice)), aliceToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOLLOWING"));

        send(post(followers(bob)), aliceToken)
                .andExpect(jsonPath("$.followerCount").value(1));
        assertThat(jdbc.queryForObject("SELECT id FROM follow", Long.class)).isGreaterThan(first);
    }

    @Test
    @DisplayName("해제: 없는·탈퇴 대상은 404 MEMBER_NOT_FOUND")
    void unfollow_missingTarget() throws Exception {
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        relation(alice, gone, base);
        for (long target : new long[] {gone, 999_999_999L}) {
            send(delete(followers(target)), aliceToken)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        }
    }

    // =====================================================================================
    // 동시성 · 탈퇴 경계(M-6)
    // =====================================================================================

    @Test
    @DisplayName("동시 팔로우: 같은 관계를 동시에 요청하면 하나만 생성되고 나머지는 ALREADY_FOLLOWING이다")
    void concurrentFollow_onlyOneSucceeds() throws Exception {
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ErrorCode>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        followService.follow(alice, bob);
                        return null;
                    } catch (BusinessException e) {
                        return e.getErrorCode();
                    }
                }));
            }
            start.countDown();
            List<ErrorCode> codes = new ArrayList<>();
            for (Future<ErrorCode> result : results) {
                codes.add(result.get(30, TimeUnit.SECONDS));
            }
            assertThat(codes.stream().filter(c -> c == null)).hasSize(1);
            assertThat(codes.stream().filter(c -> c == ErrorCode.ALREADY_FOLLOWING))
                    .hasSize(threads - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 맞팔로우: 두 회원이 서로를 동시에 팔로우해도 교착 없이 두 관계가 모두 생긴다")
    void concurrentMutualFollow_noDeadlock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<FollowResult> ab = pool.submit(() -> {
                start.await();
                return followService.follow(alice, bob);
            });
            Future<FollowResult> ba = pool.submit(() -> {
                start.await();
                return followService.follow(bob, alice);
            });
            start.countDown();
            assertThat(ab.get(30, TimeUnit.SECONDS).followerCount()).isEqualTo(1);
            assertThat(ba.get(30, TimeUnit.SECONDS).followerCount()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(2);
    }

    @Test
    @DisplayName("탈퇴 경합 ①: 탈퇴가 대상 행을 먼저 잠그면 팔로우는 커밋까지 기다렸다가 MEMBER_NOT_FOUND이고 관계가 남지 않는다")
    void withdrawalFirst_blocksFollowOfTarget() throws Exception {
        relation(carol, bob, base);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> withdrawal = pool.submit(() -> withdraw(bob, locked, release));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<ErrorCode> follow = pool.submit(() -> codeOf(() -> followService.follow(alice, bob)));

            assertBlocked(follow);
            release.countDown();
            withdrawal.get(30, TimeUnit.SECONDS);
            assertThat(follow.get(30, TimeUnit.SECONDS)).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow WHERE follower_id = " + bob + " OR following_id = " + bob))
                .isZero();
    }

    @Test
    @DisplayName("탈퇴 경합 ②: 요청 회원이 탈퇴 중이면 팔로우는 기다렸다가 AUTH_UNAUTHORIZED이고 관계가 남지 않는다")
    void withdrawalFirst_blocksFollowByViewer() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> withdrawal = pool.submit(() -> withdraw(alice, locked, release));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<ErrorCode> follow = pool.submit(() -> codeOf(() -> followService.follow(alice, bob)));

            assertBlocked(follow);
            release.countDown();
            withdrawal.get(30, TimeUnit.SECONDS);
            assertThat(follow.get(30, TimeUnit.SECONDS)).isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
    }

    @Test
    @DisplayName("탈퇴 경합 ③: 팔로우가 먼저 회원 행을 잡으면 탈퇴는 그 커밋을 기다렸다가 새 관계까지 지운다")
    void followFirst_withdrawalDeletesNewRelation() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch followed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<FollowResult> follow = pool.submit(() -> tx.execute(status -> {
                FollowResult result = followService.follow(alice, bob); // 바깥 트랜잭션에 참여해 잠금을 유지한다
                followed.countDown();
                await(release);
                return result;
            }));
            assertThat(followed.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> withdrawal = pool.submit(() -> withdraw(bob, null, null));

            assertBlocked(withdrawal);
            release.countDown();
            assertThat(follow.get(30, TimeUnit.SECONDS).followerCount()).isEqualTo(1);
            withdrawal.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, bob))
                .isEqualTo("WITHDRAWN");
    }

    @Test
    @DisplayName("탈퇴 롤백: 탈퇴 트랜잭션이 롤백되면 관계와 회원 상태가 그대로다")
    void withdrawalRollback_keepsRelations() {
        relation(alice, bob, base);
        relation(bob, carol, base);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    withdrawStatements(bob);
                    throw new IllegalStateException("cleanup record failed");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("SELECT COUNT(*) FROM follow")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, bob))
                .isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("탈퇴 모사: 맞팔로우한 두 회원이 §7.4 순서로 동시에 탈퇴하면 교착이 나고, 교착 재시도 트랜잭션이면 둘 다 끝나며 관계가 남지 않는다")
    void mutualWithdrawal_deadlocksAndCompletesWithRetry() throws Exception {
        relation(alice, bob, base);
        relation(bob, alice, base);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        // 두 트랜잭션이 각자 첫 DELETE까지 마친 뒤 두 번째 DELETE를 시작한다. 재시도에서는 이미 열린 상태라 기다리지 않는다.
        CountDownLatch ownRelationsDeleted = new CountDownLatch(2);
        AtomicInteger attempts = new AtomicInteger();
        try {
            List<Future<?>> withdrawals = new ArrayList<>();
            for (long member : List.of(alice, bob)) {
                withdrawals.add(pool.submit(() -> deadlockRetry.run("withdrawal-simulation", () -> {
                    attempts.incrementAndGet();
                    jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, member);
                    jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, member);
                    jdbc.update("DELETE FROM follow WHERE follower_id = ?", member);
                    ownRelationsDeleted.countDown();
                    await(ownRelationsDeleted);
                    jdbc.update("DELETE FROM follow WHERE following_id = ?", member);
                })));
            }
            for (Future<?> withdrawal : withdrawals) {
                withdrawal.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(attempts).as("한 쪽이 교착 희생 뒤 한 번 더 실행됐다").hasValue(3);
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero();
        assertThat(count("SELECT COUNT(*) FROM member WHERE status = 'WITHDRAWN'"))
                .isEqualTo(2);
    }

    // =====================================================================================
    // DB 오류
    // =====================================================================================

    @Test
    @DisplayName("DB 오류: 목록·팔로우 중 DB 장애는 500 INTERNAL_ERROR이며 내부 메시지를 노출하지 않고 쓰기는 롤백된다")
    void databaseFailures() throws Exception {
        doThrow(new DataAccessResourceFailureException("db down: secret-host:3306"))
                .when(followRepository)
                .selectPage(any(), anyLong(), any(), any(), any(), anyInt());
        fetch(followers(alice), null)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value(not(org.hamcrest.Matchers.containsString("secret-host"))));

        doThrow(new DataAccessResourceFailureException("db down: secret-host:3306"))
                .when(followRepository)
                .countActiveFollowers(anyLong());
        send(post(followers(bob)), aliceToken)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
        assertThat(count("SELECT COUNT(*) FROM follow")).isZero(); // INSERT 뒤 실패도 롤백
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /**
     * {@code docs/db/follow.md} §5의 탈퇴 규칙을 그대로 따르는 독립 트랜잭션. 자기 회원 행을 배타 잠금한 뒤({@code locked} 신호) 상태 변경·양방향 관계 삭제를 하고,
     * {@code release}까지 커밋을 미룬다.
     */
    private void withdraw(long memberId, CountDownLatch locked, CountDownLatch release) {
        tx.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, memberId);
            if (locked != null) {
                locked.countDown();
            }
            withdrawStatements(memberId);
            if (release != null) {
                await(release);
            }
        });
    }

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

    private static ErrorCode codeOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    /** 잠금 대기 중인지: 잠시 기다려도 끝나지 않아야 한다. */
    private static void assertBlocked(Future<?> future) throws InterruptedException {
        Thread.sleep(500);
        assertThat(future.isDone()).as("잠금을 기다려야 한다").isFalse();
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

    private void assertPlan(Direction direction, boolean hasCursor, String expectedIndex) {
        Map<String, Object> params = new HashMap<>();
        params.put("direction", direction);
        params.put("ownerId", alice);
        params.put("viewerId", bob);
        params.put("afterCreatedAt", hasCursor ? base.plusSeconds(20) : null);
        params.put("afterId", hasCursor ? Long.MAX_VALUE : null);
        params.put("limit", 21);
        BoundSql bound = sqlSessionFactory
                .getConfiguration()
                .getMappedStatement(FollowMapper.class.getName() + ".selectPage")
                .getBoundSql(params);
        Object[] args = bound.getParameterMappings().stream()
                .map(mapping -> params.get(mapping.getProperty()))
                .toArray();
        List<Map<String, Object>> plan = jdbc.queryForList("EXPLAIN " + bound.getSql(), args);
        Map<String, Object> followRow = plan.stream()
                .filter(row -> "f".equals(row.get("table")))
                .findFirst()
                .orElseThrow();
        assertThat(followRow.get("key")).as(direction + " cursor=" + hasCursor).isEqualTo(expectedIndex);
        assertThat(String.valueOf(followRow.get("Extra"))).doesNotContain("filesort");
        Map<String, Object> memberRow = plan.stream()
                .filter(row -> "m".equals(row.get("table")))
                .findFirst()
                .orElseThrow();
        assertThat(memberRow.get("key")).isEqualTo("PRIMARY");
    }

    private static String followers(long memberId) {
        return "/api/v1/members/" + memberId + "/followers";
    }

    private static String followings(long memberId) {
        return "/api/v1/members/" + memberId + "/followings";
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

    private static List<Long> memberIds(String body) {
        List<Integer> ids = JsonPath.read(body, "$.content[*].memberId");
        return ids.stream().map(Integer::longValue).toList();
    }

    private long count(String sql) {
        Long total = jdbc.queryForObject(sql, Long.class);
        return total == null ? 0 : total;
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
