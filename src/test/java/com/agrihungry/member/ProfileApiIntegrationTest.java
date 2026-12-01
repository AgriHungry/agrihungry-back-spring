package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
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
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.member.service.ProfileService;
import com.agrihungry.member.service.ProfileService.ProfileUpdate;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * 프로필 API(M-1·M-2·M-7~M-9)를 실제 MySQL·Redis와 W08 로그인으로 검증한다. 회원·글·좋아요·팔로우는 테스트가 직접 넣고 전후로 비운다(Testcontainers 전용 DB).
 *
 * <p>좋아요 행은 P-7·P-8(W19 SCRUM-63)을 거치지 않고 직접 넣는다. 탈퇴 서비스(W13)는 아직 없으므로 탈퇴는 {@code docs/db/follow.md}의 잠금 규칙(회원 행 {@code FOR
 * UPDATE} 후 상태 변경)을 따르는 독립 트랜잭션으로 재현한다. 실제 W19·W13 구현과의 연결 검증은 각 작업 완료 후 다시 해야 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class ProfileApiIntegrationTest {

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
    private ProfileService profileService;

    @Autowired
    private TransactionTemplate tx;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 23, 30, 0).truncatedTo(ChronoUnit.SECONDS);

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
    // M-1 내 프로필
    // =====================================================================================

    @Test
    @DisplayName("M-1: 인증 없음·잘못된 토큰은 401 AUTH_UNAUTHORIZED")
    void me_requiresAuthentication() throws Exception {
        fetch("/api/v1/members/me", null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        fetch("/api/v1/members/me", "not-a-token")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("M-1: 본인 정보(이메일·연결된 소셜·비밀번호 여부·권한·가입 시각)와 네 통계를 반환한다")
    void me_returnsPrivateFieldsAndStats() throws Exception {
        social(alice, "NAVER", "n-1", null);
        social(alice, "GOOGLE", "g-1", null);
        social(alice, "GOOGLE", "g-old", base); // 해제된 연결은 제외
        long p1 = writePost(alice, base, null);
        like(p1, bob);
        like(p1, carol);
        relation(alice, bob, base);
        relation(carol, alice, base);

        fetch("/api/v1/members/me", aliceToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.memberId").value((int) alice))
                .andExpect(jsonPath("$.nickname").value("alice1"))
                .andExpect(jsonPath("$.bio").value(nullValue()))
                .andExpect(jsonPath("$.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.postCount").value(1))
                .andExpect(jsonPath("$.receivedLikeCount").value(2))
                .andExpect(jsonPath("$.followingCount").value(1))
                .andExpect(jsonPath("$.followerCount").value(1))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.socialProviders", contains("GOOGLE", "NAVER")))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.createdAt").value("2026-11-20T23:30:00+09:00"))
                .andExpect(jsonPath("$.isMe").doesNotExist())
                .andExpect(jsonPath("$.joinedAt").doesNotExist());
    }

    @Test
    @DisplayName("M-1: 소셜 전용 계정은 hasPassword=false, 소셜 연결이 없으면 socialProviders=[]")
    void me_passwordAndProvidersDefaults() throws Exception {
        fetch("/api/v1/members/me", bobToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.socialProviders").isArray())
                .andExpect(jsonPath("$.socialProviders").isEmpty())
                .andExpect(jsonPath("$.hasPassword").value(true));
        // 로그인 후 비밀번호 해시가 비워진(소셜 전용) 경우를 DB로 재현한다.
        jdbc.update("UPDATE member SET password_hash = NULL WHERE id = ?", bob);
        social(bob, "GOOGLE", "g-bob", null);
        fetch("/api/v1/members/me", bobToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(false))
                .andExpect(jsonPath("$.socialProviders", contains("GOOGLE")));
    }

    // =====================================================================================
    // M-7 공개 프로필
    // =====================================================================================

    @Test
    @DisplayName("M-7: 게스트는 공개 필드만 받고 이메일·소셜·권한·가입 시각은 노출되지 않는다")
    void public_guestHidesPrivateFields() throws Exception {
        social(alice, "GOOGLE", "secret-subject", null);
        jdbc.update("UPDATE member SET bio = ? WHERE id = ?", "배추와 무를 키워요.", alice);

        String json = body(fetch("/api/v1/members/" + alice, null)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.memberId").value((int) alice))
                .andExpect(jsonPath("$.nickname").value("alice1"))
                .andExpect(jsonPath("$.bio").value("배추와 무를 키워요."))
                .andExpect(jsonPath("$.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.joinedAt").value("2026-11-20"))
                .andExpect(jsonPath("$.isMe").value(false))
                .andExpect(jsonPath("$.isFollowing").value(false)));
        Map<String, Object> fields = JsonPath.read(json, "$");
        assertThat(fields)
                .containsOnlyKeys(
                        "memberId",
                        "nickname",
                        "bio",
                        "profileImageUrl",
                        "postCount",
                        "receivedLikeCount",
                        "followingCount",
                        "followerCount",
                        "joinedAt",
                        "isMe",
                        "isFollowing");
        assertThat(json).doesNotContain("alice@example.com").doesNotContain("secret-subject");
    }

    @Test
    @DisplayName("M-7: 회원 조회자는 isFollowing을, 본인은 isMe=true·isFollowing=false를 받는다")
    void public_viewerFlags() throws Exception {
        relation(bob, alice, base);
        fetch("/api/v1/members/" + alice, bobToken)
                .andExpect(jsonPath("$.isMe").value(false))
                .andExpect(jsonPath("$.isFollowing").value(true));
        fetch("/api/v1/members/" + bob, aliceToken)
                .andExpect(jsonPath("$.isMe").value(false))
                .andExpect(jsonPath("$.isFollowing").value(false));
        fetch("/api/v1/members/" + alice, aliceToken)
                .andExpect(jsonPath("$.isMe").value(true))
                .andExpect(jsonPath("$.isFollowing").value(false));
    }

    @Test
    @DisplayName("M-7: 탈퇴·미존재 회원은 404 MEMBER_NOT_FOUND, 거부된 토큰은 게스트로 내리지 않고 401")
    void public_notFoundAndRejectedToken() throws Exception {
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        fetch("/api/v1/members/" + gone, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        fetch("/api/v1/members/" + gone, aliceToken).andExpect(status().isNotFound());
        fetch("/api/v1/members/999999999", null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        fetch("/api/v1/members/" + alice, "not-a-token")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    }

    // =====================================================================================
    // D32 통계 기준
    // =====================================================================================

    @Test
    @DisplayName("D32: M-1과 M-7의 네 통계는 같고, 삭제 글·비활성 상대를 제외하며 목록(M-8·M-11)·P-1 likeCount와 일치한다")
    void stats_sameDefinitionAcrossEndpoints() throws Exception {
        long gone = member("gone@example.com", "gone55", "ACTIVE");
        long dave = member("dave@example.com", "dave44", "ACTIVE");
        long p1 = writePost(alice, base, null);
        long p2 = writePost(alice, base.plusMinutes(1), null);
        long deleted = writePost(alice, base.plusMinutes(2), base.plusMinutes(3));
        long others = writePost(bob, base, null);
        like(p1, bob);
        like(p1, carol);
        like(p2, gone); // 좋아요한 회원이 이후 탈퇴: 관계 삭제는 W13 몫이므로 P-1 likeCount와 같이 센다
        like(p2, alice); // 본인 좋아요도 관계 행이면 센다(허용 여부는 W19 소관)
        like(deleted, bob); // 삭제된 글의 좋아요는 제외
        like(others, alice); // 남의 글 좋아요는 alice의 받은 좋아요가 아니다
        relation(alice, bob, base);
        relation(alice, gone, base); // 비활성 대상 → 팔로잉 수 제외
        relation(carol, alice, base);
        relation(dave, alice, base);
        relation(gone, alice, base.plusSeconds(1)); // 비활성 팔로워 → 팔로워 수 제외
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, gone);

        String mine = body(fetch("/api/v1/members/me", aliceToken).andExpect(status().isOk()));
        String pub = body(fetch("/api/v1/members/" + alice, null).andExpect(status().isOk()));
        for (String json : List.of(mine, pub)) {
            assertThat((Integer) JsonPath.read(json, "$.postCount")).isEqualTo(2);
            assertThat((Integer) JsonPath.read(json, "$.receivedLikeCount")).isEqualTo(4);
            assertThat((Integer) JsonPath.read(json, "$.followingCount")).isEqualTo(1);
            assertThat((Integer) JsonPath.read(json, "$.followerCount")).isEqualTo(2);
        }

        String posts = body(fetch("/api/v1/members/" + alice + "/posts", null).andExpect(status().isOk()));
        List<Integer> likeCounts = JsonPath.read(posts, "$.content[*].likeCount");
        assertThat(likeCounts.stream().mapToInt(Integer::intValue).sum()).isEqualTo(4);
        assertThat((Integer) JsonPath.read(posts, "$.totalElements")).isEqualTo(2);
        String p1Summaries = body(fetch("/api/v1/posts?size=100", null).andExpect(status().isOk()));
        List<Integer> p1AliceLikes =
                JsonPath.read(p1Summaries, "$.content[?(@.author.memberId == " + alice + ")].likeCount");
        assertThat(p1AliceLikes.stream().mapToInt(Integer::intValue).sum()).isEqualTo(4);
        String followers = body(fetch("/api/v1/members/" + alice + "/followers?size=100", null));
        assertThat((List<?>) JsonPath.read(followers, "$.content")).hasSize(2);
        String followings = body(fetch("/api/v1/members/" + alice + "/followings?size=100", null));
        assertThat((List<?>) JsonPath.read(followings, "$.content")).hasSize(1);
    }

    @Test
    @DisplayName("D32: 활동이 없으면 네 통계는 모두 0")
    void stats_zero() throws Exception {
        fetch("/api/v1/members/" + carol, null)
                .andExpect(jsonPath("$.postCount").value(0))
                .andExpect(jsonPath("$.receivedLikeCount").value(0))
                .andExpect(jsonPath("$.followingCount").value(0))
                .andExpect(jsonPath("$.followerCount").value(0));
    }

    // =====================================================================================
    // M-8 작성 글
    // =====================================================================================

    @Test
    @DisplayName("M-8: 작성일·ID 내림차순, 같은 시각은 ID로 정렬하며 페이지 사이에 중복·누락이 없다")
    void memberPosts_orderAndPaging() throws Exception {
        List<Long> expected = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            expected.add(writePost(alice, base.plusMinutes(i), null));
        }
        long tieA = writePost(alice, base.plusMinutes(10), null);
        long tieB = writePost(alice, base.plusMinutes(10), null);
        writePost(bob, base.plusMinutes(20), null);
        writePost(alice, base.plusMinutes(30), base.plusMinutes(31)); // 삭제된 글 제외
        List<Long> order = new ArrayList<>(List.of(tieB, tieA));
        for (int i = expected.size() - 1; i >= 0; i--) {
            order.add(expected.get(i));
        }

        List<Long> seen = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            String json = body(fetch("/api/v1/members/" + alice + "/posts?size=3&page=" + page, null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page").value(page))
                    .andExpect(jsonPath("$.size").value(3))
                    .andExpect(jsonPath("$.totalElements").value(7))
                    .andExpect(jsonPath("$.totalPages").value(3)));
            seen.addAll(postIds(json));
        }
        assertThat(seen).containsExactlyElementsOf(order);
    }

    @Test
    @DisplayName("M-8: 빈 목록·범위 밖 페이지는 200과 빈 content, page=0·size=101은 400")
    void memberPosts_emptyAndInvalidPages() throws Exception {
        fetch("/api/v1/members/" + carol + "/posts", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
        writePost(alice, base, null);
        fetch("/api/v1/members/" + alice + "/posts?page=5", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1));
        fetch("/api/v1/members/" + alice + "/posts?page=0", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        fetch("/api/v1/members/" + alice + "/posts?size=101", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("M-8: 탈퇴·미존재 회원은 404 MEMBER_NOT_FOUND(남아 있는 글도 프로필 경로로는 보이지 않는다)")
    void memberPosts_withdrawnMember() throws Exception {
        writePost(carol, base, null);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, carol);
        fetch("/api/v1/members/" + carol + "/posts", null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        fetch("/api/v1/members/999999999/posts", null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("M-8: 항목은 P-1과 같은 PostSummary 형식이다")
    void memberPosts_summaryShape() throws Exception {
        long id = writePost(alice, base, null);
        like(id, bob);
        fetch("/api/v1/members/" + alice + "/posts", null)
                .andExpect(jsonPath("$.content[0].postId").value((int) id))
                .andExpect(jsonPath("$.content[0].category").value("FREE"))
                .andExpect(jsonPath("$.content[0].item").value(nullValue()))
                .andExpect(jsonPath("$.content[0].excerpt").value("본문"))
                .andExpect(jsonPath("$.content[0].thumbnailUrl").value(nullValue()))
                .andExpect(jsonPath("$.content[0].author.memberId").value((int) alice))
                .andExpect(jsonPath("$.content[0].author.withdrawn").value(false))
                .andExpect(jsonPath("$.content[0].likeCount").value(1))
                .andExpect(jsonPath("$.content[0].commentCount").value(0))
                .andExpect(jsonPath("$.content[0].viewCount").value(0))
                .andExpect(jsonPath("$.content[0].edited").value(false))
                .andExpect(jsonPath("$.content[0].createdAt").value("2026-11-20T23:30:00+09:00"));
    }

    // =====================================================================================
    // M-9 좋아요한 글
    // =====================================================================================

    @Test
    @DisplayName("M-9: 인증이 없거나 토큰이 거부되면 401")
    void liked_requiresAuthentication() throws Exception {
        fetch("/api/v1/members/me/liked-posts", null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        fetch("/api/v1/members/me/liked-posts", "not-a-token").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("M-9: 본인이 좋아요한 글만, 좋아요 시각이 아니라 게시글 작성일·ID 내림차순으로 반환한다")
    void liked_ownOnlyOrderedByPost() throws Exception {
        long older = writePost(bob, base, null);
        long newer = writePost(carol, base.plusHours(1), null);
        long deleted = writePost(bob, base.plusHours(2), base.plusHours(3));
        long bobsOnly = writePost(carol, base.plusHours(4), null);
        like(newer, alice, base.plusDays(1)); // 먼저 좋아요
        like(older, alice, base.plusDays(2)); // 나중에 좋아요
        like(deleted, alice, base.plusDays(3));
        like(bobsOnly, bob, base.plusDays(1));

        String json = body(fetch("/api/v1/members/me/liked-posts", aliceToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.totalElements").value(2)));
        assertThat(postIds(json)).containsExactly(newer, older);

        String bobs = body(fetch("/api/v1/members/me/liked-posts", bobToken));
        assertThat(postIds(bobs)).containsExactly(bobsOnly);
    }

    @Test
    @DisplayName("M-9: 작성자가 탈퇴한 글은 남아 있으면 포함되고 작성자는 ‘탈퇴한 회원’으로 표시된다")
    void liked_withdrawnAuthor() throws Exception {
        long id = writePost(carol, base, null);
        like(id, alice);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, carol);
        fetch("/api/v1/members/me/liked-posts", aliceToken)
                .andExpect(jsonPath("$.content[0].postId").value((int) id))
                .andExpect(jsonPath("$.content[0].author.memberId").value(nullValue()))
                .andExpect(jsonPath("$.content[0].author.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.content[0].author.withdrawn").value(true));
    }

    @Test
    @DisplayName("M-9: 빈 목록·범위 밖 페이지는 200과 빈 content, 페이지가 겹치지 않는다")
    void liked_emptyAndPaging() throws Exception {
        fetch("/api/v1/members/me/liked-posts", aliceToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0));
        Set<Long> all = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            long id = writePost(bob, base.plusMinutes(i / 2), null); // 같은 작성 시각 쌍 포함
            like(id, alice);
            all.add(id);
        }
        List<Long> seen = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            seen.addAll(postIds(body(fetch("/api/v1/members/me/liked-posts?size=2&page=" + page, aliceToken))));
        }
        assertThat(seen).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all);
        fetch("/api/v1/members/me/liked-posts?page=4&size=2", aliceToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(5));
        fetch("/api/v1/members/me/liked-posts?page=0", aliceToken).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("M-9 권한 확장 지점: 서비스는 본인이 아닌 조회자를 403, 게스트를 401로 거부한다")
    void liked_accessPolicyIsOwnerOnly() {
        assertThat(codeOf(() -> profileService.likedPosts(alice, bob, new PageParams(1, 20))))
                .isEqualTo(ErrorCode.AUTH_FORBIDDEN);
        assertThat(codeOf(() -> profileService.likedPosts(alice, null, new PageParams(1, 20))))
                .isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        assertThat(codeOf(() -> profileService.likedPosts(alice, alice, new PageParams(1, 20))))
                .isNull();
    }

    // =====================================================================================
    // M-2 프로필 수정
    // =====================================================================================

    @Test
    @DisplayName("M-2: 인증 없음은 401")
    void update_requiresAuthentication() throws Exception {
        sendPatch(null, "{\"nickname\":\"newnick\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("M-2: 보낸 값만 바꾸고 MyProfile을 반환한다. 생략은 유지, bio:null은 지우기(가안)")
    void update_partial() throws Exception {
        sendPatch(aliceToken, "{\"bio\":\"배추 농사\"}")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.nickname").value("alice1"))
                .andExpect(jsonPath("$.bio").value("배추 농사"))
                .andExpect(jsonPath("$.email").value("alice@example.com"));
        sendPatch(aliceToken, "{\"nickname\":\"앨리스\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("앨리스"))
                .andExpect(jsonPath("$.bio").value("배추 농사"));
        sendPatch(aliceToken, "{\"bio\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("앨리스"))
                .andExpect(jsonPath("$.bio").value(nullValue()));
        sendPatch(aliceToken, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("앨리스"));
        fetch("/api/v1/members/" + alice, null).andExpect(jsonPath("$.nickname").value("앨리스"));
        assertThat(jdbc.queryForObject("SELECT bio FROM member WHERE id = ?", String.class, alice))
                .isNull();
    }

    @Test
    @DisplayName("M-2: 다른 활성 회원의 닉네임(대소문자 무시)은 409, 본인 닉네임의 대소문자만 바꾸는 것은 허용")
    void update_nicknameDuplicates() throws Exception {
        sendPatch(aliceToken, "{\"nickname\":\"BOB222\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATED"));
        sendPatch(aliceToken, "{\"nickname\":\"ALICE1\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("ALICE1"));
        sendPatch(aliceToken, "{\"nickname\":\"ALICE1\"}").andExpect(status().isOk());
        // 탈퇴 회원의 닉네임은 활성 유일성 대상이 아니다.
        long gone = member("gone@example.com", "gone55", "WITHDRAWN");
        assertThat(gone).isPositive();
        sendPatch(bobToken, "{\"nickname\":\"gone55\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("gone55"));
    }

    @Test
    @DisplayName("M-2: 형식 오류는 400 INVALID_INPUT이고 아무것도 바뀌지 않는다")
    void update_validation() throws Exception {
        for (String body : List.of(
                "{\"nickname\":null}",
                "{\"nickname\":\"a\"}",
                "{\"nickname\":\"has space\"}",
                "{\"nickname\":123}",
                "{\"bio\":42}",
                "{\"bio\":\"" + "가".repeat(256) + "\"}",
                "{\"nickname\":\"valid01\",\"bio\":\"\\u0000\"}")) {
            sendPatch(aliceToken, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(jdbc.queryForObject("SELECT nickname FROM member WHERE id = ?", String.class, alice))
                .isEqualTo("alice1");
        // 저장 컬럼 상한(255 코드포인트, 가안)은 4바이트 문자로 채워도 허용된다.
        sendPatch(aliceToken, "{\"bio\":\"" + "🌱".repeat(255) + "\"}").andExpect(status().isOk());
    }

    @Test
    @DisplayName("M-2 경합: 두 회원이 같은 닉네임을 동시에 요청하면 정확히 하나만 성공하고 나머지는 NICKNAME_DUPLICATED")
    void update_concurrentSameNickname() throws Exception {
        for (int round = 0; round < 5; round++) {
            String target = "race" + round;
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try {
                Future<ErrorCode> a = pool.submit(() -> {
                    start.await();
                    return codeOf(() -> profileService.update(alice, new ProfileUpdate(target, false, null)));
                });
                Future<ErrorCode> b = pool.submit(() -> {
                    start.await();
                    return codeOf(() -> profileService.update(bob, new ProfileUpdate(target, false, null)));
                });
                start.countDown();
                List<ErrorCode> results = new ArrayList<>();
                results.add(a.get(30, TimeUnit.SECONDS));
                results.add(b.get(30, TimeUnit.SECONDS));
                assertThat(results).containsExactlyInAnyOrder(null, ErrorCode.NICKNAME_DUPLICATED);
            } finally {
                pool.shutdownNow();
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE active_nickname = ?", Long.class, target))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("M-2 탈퇴 경합: 탈퇴가 회원 행을 먼저 잠그면 수정은 커밋까지 기다렸다가 AUTH_UNAUTHORIZED이고 값이 바뀌지 않는다")
    void update_blockedByWithdrawal() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> withdrawal = pool.submit(() -> tx.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, alice);
                locked.countDown();
                LocalDateTime now = LocalDateTime.now(JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
                jdbc.update(
                        "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ?, updated_at = ? WHERE id = ?",
                        now,
                        now,
                        alice);
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<ErrorCode> update = pool.submit(
                    () -> codeOf(() -> profileService.update(alice, new ProfileUpdate("renamed1", true, "x"))));
            assertBlocked(update);
            release.countDown();
            withdrawal.get(30, TimeUnit.SECONDS);
            assertThat(update.get(30, TimeUnit.SECONDS)).isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        Map<String, Object> row = jdbc.queryForMap("SELECT nickname, bio FROM member WHERE id = ?", alice);
        assertThat(row.get("nickname")).isEqualTo("alice1");
        assertThat(row.get("bio")).isNull();
    }

    @Test
    @DisplayName("본인 경로: 인증 직후 회원이 비활성이면 M-1·M-2는 401(세션 무효와 같은 규칙)")
    void self_inactiveMemberIsUnauthorized() {
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, alice);
        assertThat(codeOf(() -> profileService.myProfile(alice))).isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        assertThat(codeOf(() -> profileService.update(alice, new ProfileUpdate(null, false, null))))
                .isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private static ErrorCode codeOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    private static void assertBlocked(Future<?> future) throws InterruptedException {
        try {
            future.get(500, TimeUnit.MILLISECONDS);
            throw new AssertionError("expected the request to wait for the withdrawal lock");
        } catch (TimeoutException expected) {
            // 잠금 대기 중
        } catch (java.util.concurrent.ExecutionException e) {
            throw new AssertionError("request failed instead of waiting", e);
        }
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

    private ResultActions fetch(String url, String token) throws Exception {
        return send(get(url), token);
    }

    private ResultActions sendPatch(String token, String json) throws Exception {
        return send(
                patch("/api/v1/members/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json),
                token);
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

    private static List<Long> postIds(String json) {
        List<Integer> ids = JsonPath.read(json, "$.content[*].postId");
        return ids.stream().map(Integer::longValue).toList();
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
        return insert("member", row);
    }

    private void social(long memberId, String provider, String subject, LocalDateTime unlinkedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("provider", provider);
        row.put("subject", subject);
        row.put("unlinked_at", unlinkedAt);
        row.put("created_at", base);
        row.put("updated_at", base);
        insert("social_account", row);
    }

    private long writePost(long memberId, LocalDateTime createdAt, LocalDateTime deletedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "제목");
        row.put("content", "본문");
        row.put("deleted_at", deletedAt);
        row.put("created_at", createdAt);
        row.put("updated_at", deletedAt == null ? createdAt : deletedAt);
        return insert("post", row);
    }

    private void like(long postId, long memberId) {
        like(postId, memberId, base);
    }

    private void like(long postId, long memberId, LocalDateTime at) {
        Map<String, Object> row = new HashMap<>();
        row.put("post_id", postId);
        row.put("member_id", memberId);
        row.put("created_at", at);
        insert("post_like", row);
    }

    private void relation(long follower, long following, LocalDateTime at) {
        Map<String, Object> row = new HashMap<>();
        row.put("follower_id", follower);
        row.put("following_id", following);
        row.put("created_at", at);
        row.put("updated_at", at);
        insert("follow", row);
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
