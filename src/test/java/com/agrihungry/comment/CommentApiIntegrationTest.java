package com.agrihungry.comment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.comment.service.CommentService;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W20 댓글(R-1~R-3)·닉네임 검색(M-14)을 실제 MySQL·Redis와 W08 로그인으로 검증한다. 각 테스트는 전후로 커뮤니티·팔로우·회원 데이터를 비워 다른 스키마 테스트에 영향을 주지
 * 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class CommentApiIntegrationTest {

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
    private CommentService commentService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(10).truncatedTo(ChronoUnit.SECONDS);

    private long author;
    private long other;
    private long admin;
    private String authorToken;
    private String otherToken;
    private String adminToken;
    private long postId;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        author = member("author@example.com", "author1", "USER", "ACTIVE", "https://cdn.example.test/a.png");
        other = member("other@example.com", "other22", "USER", "ACTIVE", null);
        admin = member("admin@example.com", "admin11", "ADMIN", "ACTIVE", null);
        authorToken = login("author@example.com");
        otherToken = login("other@example.com");
        adminToken = login("admin@example.com");
        postId = insertPost(author, base, null);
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
    // R-1 목록
    // =====================================================================================

    @Test
    @DisplayName("목록: 오래된순이며 같은 시각은 commentId 오름차순, 페이지 경계는 공통 규칙(1부터, 범위 밖 빈 content, size 1~100)을 따른다")
    void list_orderTiesAndPaging() throws Exception {
        long c3 = comment(postId, other, "셋째", base.plusMinutes(2), null);
        long c1 = comment(postId, other, "첫째", base.plusMinutes(1), null);
        long c2 = comment(postId, author, "둘째(같은 시각)", base.plusMinutes(1), null);
        long c0 = comment(postId, author, "가장 오래됨", base, null);
        comment(insertPost(author, base, null), other, "다른 글", base, null);

        fetch(comments(postId), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].commentId", contains((int) c0, (int) c1, (int) c2, (int) c3)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(header().string("Cache-Control", "private, no-store"));
        fetch(comments(postId) + "?size=3&page=2", null)
                .andExpect(jsonPath("$.content[*].commentId", contains((int) c3)))
                .andExpect(jsonPath("$.totalPages").value(2));
        fetch(comments(postId) + "?size=3&page=3", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(4));
        fetch(comments(postId) + "?page=2147483647&size=100", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
        for (String bad : List.of("?page=0", "?page=-1", "?size=0", "?size=101", "?page=abc")) {
            fetch(comments(postId) + bad, null)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("목록: 댓글이 없으면 빈 페이지, 삭제·없는 게시글은 404 POST_NOT_FOUND, 숫자가 아닌 ID는 400")
    void list_emptyAndMissingPost() throws Exception {
        fetch(comments(postId), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));

        long deletedPost = insertPost(author, base, base.plusMinutes(1));
        comment(deletedPost, other, "삭제된 글의 댓글", base.plusMinutes(1), null);
        for (long missing : List.of(deletedPost, 999_999L, 0L, -1L)) {
            fetch(comments(missing), null)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        }
        fetch("/api/v1/posts/abc/comments", null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("목록: 삭제 댓글은 자리를 유지하고(totalElements 포함) 작성자·본문·언급을 숨기며 게시글 commentCount에서는 빠진다")
    void list_deletedPlaceholder() throws Exception {
        long live = comment(postId, other, "살아 있음", base, null);
        long gone = comment(postId, other, "삭제됨 @author1", base.plusMinutes(1), base.plusMinutes(2));
        mention(gone, author);

        fetch(comments(postId), otherToken)
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].commentId").value(live))
                .andExpect(jsonPath("$.content[1].commentId").value(gone))
                .andExpect(jsonPath("$.content[1].deleted").value(true))
                .andExpect(jsonPath("$.content[1].author").value(nullValue()))
                .andExpect(jsonPath("$.content[1].content").value(nullValue()))
                .andExpect(jsonPath("$.content[1].mentions").isEmpty())
                .andExpect(jsonPath("$.content[1].isMine").value(false))
                .andExpect(jsonPath("$.content[1].canDelete").value(false))
                .andExpect(jsonPath("$.content[1].createdAt").value(kst(base.plusMinutes(1))));
        fetch(comments(postId), adminToken)
                .andExpect(jsonPath("$.content[1].canDelete").value(false));
        fetch("/api/v1/posts/" + postId, null)
                .andExpect(jsonPath("$.commentCount").value(1));
    }

    @Test
    @DisplayName("목록: isMine·canDelete는 비회원 false, 작성자 true, ADMIN은 삭제만 가능, 다른 회원 false")
    void list_viewerFlags() throws Exception {
        comment(postId, other, "다른 회원 댓글", base, null);

        fetch(comments(postId), null)
                .andExpect(jsonPath("$.content[0].isMine").value(false))
                .andExpect(jsonPath("$.content[0].canDelete").value(false))
                .andExpect(jsonPath("$.content[0].author.memberId").value(other))
                .andExpect(jsonPath("$.content[0].author.nickname").value("other22"))
                .andExpect(jsonPath("$.content[0].author.withdrawn").value(false))
                .andExpect(jsonPath("$.content[0].mentions").isArray())
                .andExpect(jsonPath("$.content[0].mentions").isEmpty())
                .andExpect(jsonPath("$.content[0].deleted").value(false));
        fetch(comments(postId), otherToken)
                .andExpect(jsonPath("$.content[0].isMine").value(true))
                .andExpect(jsonPath("$.content[0].canDelete").value(true));
        fetch(comments(postId), authorToken) // 게시글 작성자라도 남의 댓글은 지울 수 없다.
                .andExpect(jsonPath("$.content[0].isMine").value(false))
                .andExpect(jsonPath("$.content[0].canDelete").value(false));
        fetch(comments(postId), adminToken)
                .andExpect(jsonPath("$.content[0].isMine").value(false))
                .andExpect(jsonPath("$.content[0].canDelete").value(true));
    }

    @Test
    @DisplayName("목록(선택 인증): 전달된 토큰이 거부되면 비회원으로 내리지 않고 401")
    void list_rejectedTokenIsUnauthorized() throws Exception {
        comment(postId, other, "댓글", base, null);
        fetch(comments(postId), "not-a-jwt")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(get(comments(postId)).header("Authorization", "Basic abc"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("목록: 탈퇴한 작성자·언급 대상은 공개 규칙(memberId·프로필 null, ‘탈퇴한 회원’)으로 표시하고 댓글은 유지한다")
    void list_withdrawnAuthorAndMention() throws Exception {
        long gone = member("gone@example.com", "gone111", "USER", "WITHDRAWN", "https://cdn.example.test/g.png");
        long c = comment(postId, gone, "탈퇴 전에 쓴 댓글", base, null);
        mention(c, other);
        long c2 = comment(postId, other, "탈퇴 회원 언급", base.plusMinutes(1), null);
        mention(c2, gone);
        mention(c2, author);

        fetch(comments(postId), adminToken)
                .andExpect(jsonPath("$.content[0].author.memberId").value(nullValue()))
                .andExpect(jsonPath("$.content[0].author.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.content[0].author.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.content[0].author.withdrawn").value(true))
                .andExpect(jsonPath("$.content[0].content").value("탈퇴 전에 쓴 댓글"))
                .andExpect(jsonPath("$.content[0].isMine").value(false))
                .andExpect(jsonPath("$.content[0].canDelete").value(true))
                .andExpect(jsonPath("$.content[0].mentions[0].memberId").value(other))
                .andExpect(jsonPath("$.content[1].mentions[0].memberId").value(nullValue()))
                .andExpect(jsonPath("$.content[1].mentions[0].nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.content[1].mentions[1].memberId").value(author))
                .andExpect(jsonPath("$.content[1].mentions[1].nickname").value("author1"));
    }

    // =====================================================================================
    // R-2 작성
    // =====================================================================================

    @Test
    @DisplayName("작성: 201·Location·Comment 응답이며 중복 언급은 한 번만, 요청 순서대로 저장하고 이어지는 GET과 같다")
    void create_success() throws Exception {
        String body = send(
                        post(comments(postId)),
                        otherToken,
                        "{\"content\":\"청양댁님은\\r\\n어떤 방법을\\r쓰셨나요?\",\"mentionMemberIds\":[%d,%d,%d,%d]}"
                                .formatted(admin, author, admin, author))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.author.memberId").value(other))
                .andExpect(jsonPath("$.author.nickname").value("other22"))
                .andExpect(jsonPath("$.author.withdrawn").value(false))
                .andExpect(jsonPath("$.content").value("청양댁님은\n어떤 방법을\n쓰셨나요?"))
                .andExpect(jsonPath("$.mentions[*].memberId", contains((int) admin, (int) author)))
                .andExpect(jsonPath("$.mentions[*].nickname", contains("admin11", "author1")))
                .andExpect(jsonPath("$.deleted").value(false))
                .andExpect(jsonPath("$.isMine").value(true))
                .andExpect(jsonPath("$.canDelete").value(true))
                .andExpect(jsonPath("$.createdAt").value(containsString("+09:00")))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long commentId = ((Number) JsonPath.read(body, "$.commentId")).longValue();
        fetch(comments(postId), otherToken)
                .andExpect(jsonPath("$.content[0].commentId").value(commentId))
                .andExpect(jsonPath("$.content[0].mentions[*].memberId", contains((int) admin, (int) author)));
        assertThat(jdbc.queryForList(
                        "SELECT mentioned_member_id FROM comment_mention WHERE comment_id = ? ORDER BY id",
                        Long.class,
                        commentId))
                .containsExactly(admin, author);
        assertThat(jdbc.queryForObject("SELECT content FROM comment WHERE id = ?", String.class, commentId))
                .isEqualTo("청양댁님은\n어떤 방법을\n쓰셨나요?");
        fetch("/api/v1/posts/" + postId, null)
                .andExpect(jsonPath("$.commentCount").value(1));
    }

    @Test
    @DisplayName("작성: Location은 /api/v1/posts/{postId}/comments/{commentId}이고 언급 생략·null은 빈 배열이다")
    void create_locationAndNoMentions() throws Exception {
        String location = send(post(comments(postId)), authorToken, "{\"content\":\"언급 없음\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mentions").isArray())
                .andExpect(jsonPath("$.mentions").isEmpty())
                .andReturn()
                .getResponse()
                .getHeader("Location");
        Long id = jdbc.queryForObject("SELECT MAX(id) FROM comment", Long.class);
        assertThat(location).isEqualTo("/api/v1/posts/" + postId + "/comments/" + id);
        send(post(comments(postId)), authorToken, "{\"content\":\"null 언급\",\"mentionMemberIds\":null}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mentions").isEmpty());
        send(post(comments(postId)), authorToken, "{\"content\":\"빈 언급\",\"mentionMemberIds\":[]}")
                .andExpect(status().isCreated());
        assertThat(count("comment_mention")).isZero();
    }

    @Test
    @DisplayName("작성: 길이는 LF 정규화 뒤 코드포인트 1~500(조합 이모지·CRLF 포함), 공백만·NUL·필수 누락·잘못된 언급 형식은 400")
    void create_validation() throws Exception {
        String family = "👨‍👩‍👧"; // 코드포인트 5개
        String exact = "가".repeat(490) + family + "\\r\\n".repeat(5); // JSON 이스케이프. 490 + 5 + LF 5 = 500
        send(post(comments(postId)), authorToken, "{\"content\":\"" + exact + "\"}")
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT CHAR_LENGTH(content) FROM comment", Integer.class))
                .isEqualTo(500);
        send(post(comments(postId)), authorToken, "{\"content\":\"" + exact + "a\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[0].field").value("content"));

        for (String bad : List.of(
                "{}",
                "{\"content\":null}",
                "{\"content\":\"\"}",
                "{\"content\":\" \\n\\u3000\\t\"}",
                "{\"content\":\"a\\u0000b\"}",
                "{\"content\":\"\\ud800\"}",
                "{\"content\":123}",
                "{\"content\":\"ok\",\"mentionMemberIds\":5}",
                "{\"content\":\"ok\",\"mentionMemberIds\":[0]}",
                "{\"content\":\"ok\",\"mentionMemberIds\":[-1]}",
                "{\"content\":\"ok\",\"mentionMemberIds\":[1.5]}",
                "{\"content\":\"ok\",\"mentionMemberIds\":[\"1\"]}",
                "{\"content\":\"ok\",\"mentionMemberIds\":[null]}",
                "[]")) {
            send(post(comments(postId)), authorToken, bad)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(count("comment")).isEqualTo(1);
    }

    @Test
    @DisplayName("작성: 비로그인 401, 삭제·없는 게시글 404 POST_NOT_FOUND, 검증 오류가 게시글 확인보다 먼저다")
    void create_authAndPost() throws Exception {
        send(post(comments(postId)), null, "{\"content\":\"비회원\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        long deletedPost = insertPost(author, base, base.plusMinutes(1));
        send(post(comments(deletedPost)), otherToken, "{\"content\":\"삭제된 글\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        send(post(comments(999_999L)), otherToken, "{\"content\":\"없는 글\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        send(post(comments(999_999L)), otherToken, "{\"content\":\" \"}").andExpect(status().isBadRequest());
        assertThat(count("comment")).isZero();
    }

    @Test
    @DisplayName("작성: 탈퇴·없는 회원을 하나라도 언급하면 404 MEMBER_NOT_FOUND이며 댓글·언급 모두 저장하지 않는다. 본인 언급은 허용한다")
    void create_mentionTargets() throws Exception {
        long gone = member("gone@example.com", "gone111", "USER", "WITHDRAWN", null);
        for (String ids : List.of("[%d,%d]".formatted(author, gone), "[%d,999999]".formatted(author))) {
            send(post(comments(postId)), otherToken, "{\"content\":\"언급\",\"mentionMemberIds\":" + ids + "}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        }
        assertThat(count("comment")).isZero();
        assertThat(count("comment_mention")).isZero();

        // 게시글이 없으면 언급 대상보다 게시글 오류가 먼저다.
        send(post(comments(999_999L)), otherToken, "{\"content\":\"언급\",\"mentionMemberIds\":[%d]}".formatted(gone))
                .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));

        // 자기 언급은 명세가 막지 않는다(알림 대상 여부는 W35 소관).
        send(post(comments(postId)), otherToken, "{\"content\":\"나\",\"mentionMemberIds\":[%d]}".formatted(other))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mentions[0].memberId").value(other));
    }

    @Test
    @DisplayName("작성: 서비스는 JWT가 아니라 DB의 회원 상태를 확인한다(탈퇴 회원은 AUTH_UNAUTHORIZED)")
    void create_withdrawnActorRejectedByService() {
        long gone = member("gone@example.com", "gone111", "USER", "WITHDRAWN", null);
        assertCode(() -> commentService.create(gone, postId, "탈퇴", List.of()), ErrorCode.AUTH_UNAUTHORIZED);
        assertCode(() -> commentService.create(999_999L, postId, "없음", List.of()), ErrorCode.AUTH_UNAUTHORIZED);
        assertThat(count("comment")).isZero();
    }

    // =====================================================================================
    // R-3 삭제
    // =====================================================================================

    @Test
    @DisplayName("삭제: 작성자는 204 soft delete(행·본문·언급 행 유지), 다른 회원 403, 이미 삭제된 댓글 404 COMMENT_NOT_FOUND")
    void delete_byAuthor() throws Exception {
        long c = comment(postId, other, "지울 댓글", base, null);
        mention(c, author);

        send(delete(comments(postId) + "/" + c), authorToken, null) // 게시글 작성자라도 남의 댓글은 불가
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        send(delete(comments(postId) + "/" + c), otherToken, null).andExpect(status().isNoContent());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT content, deleted_at IS NOT NULL AS deleted, deleted_at = updated_at AS same FROM comment"
                        + " WHERE id = ?",
                c);
        assertThat(row.get("content")).isEqualTo("지울 댓글");
        assertThat(((Number) row.get("deleted")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("same")).intValue()).isEqualTo(1);
        assertThat(count("comment_mention")).isEqualTo(1);

        send(delete(comments(postId) + "/" + c), otherToken, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMENT_NOT_FOUND"));
        fetch(comments(postId), null)
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].deleted").value(true));
        fetch("/api/v1/posts/" + postId, null)
                .andExpect(jsonPath("$.commentCount").value(0));
    }

    @Test
    @DisplayName("삭제: ADMIN은 남의 댓글(탈퇴 작성자 포함)을 지울 수 있고 비로그인은 401")
    void delete_byAdminAndGuest() throws Exception {
        long gone = member("gone@example.com", "gone111", "USER", "WITHDRAWN", null);
        long c = comment(postId, gone, "탈퇴 회원 댓글", base, null);
        send(delete(comments(postId) + "/" + c), null, null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        send(delete(comments(postId) + "/" + c), adminToken, null).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM comment WHERE id = ?", Boolean.class, c))
                .isTrue();
    }

    @Test
    @DisplayName("삭제: 다른 게시글의 댓글 ID·없는 댓글은 COMMENT_NOT_FOUND, 삭제·없는 게시글은 POST_NOT_FOUND가 권한보다 먼저다")
    void delete_notFoundOrder() throws Exception {
        long otherPost = insertPost(author, base, null);
        long c = comment(otherPost, other, "다른 글 댓글", base, null);
        send(delete(comments(postId) + "/" + c), otherToken, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMENT_NOT_FOUND"));
        send(delete(comments(postId) + "/999999"), otherToken, null)
                .andExpect(jsonPath("$.code").value("COMMENT_NOT_FOUND"));

        long deletedPost = insertPost(author, base, base.plusMinutes(1));
        long orphan = comment(deletedPost, other, "삭제된 글의 댓글", base.plusMinutes(1), null);
        send(delete(comments(deletedPost) + "/" + orphan), authorToken, null) // 권한 없는 회원도 404가 먼저
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM comment WHERE deleted_at IS NOT NULL", Long.class))
                .isZero();
    }

    // =====================================================================================
    // 동시성
    // =====================================================================================

    @Test
    @DisplayName("동시성: 진행 중인 게시글 삭제가 커밋될 때까지 댓글 작성이 기다렸다가 POST_NOT_FOUND가 된다(삭제된 글에 댓글이 생기지 않는다)")
    void concurrent_createWaitsForPostDeletion() throws Exception {
        ErrorCode result = whileLocked(
                "UPDATE post SET deleted_at = updated_at WHERE id = " + postId,
                () -> commentService.create(other, postId, "경합", List.of()));
        assertThat(result).isEqualTo(ErrorCode.POST_NOT_FOUND);
        assertThat(count("comment")).isZero();
    }

    @Test
    @DisplayName("동시성: 언급 대상의 탈퇴가 커밋될 때까지 댓글 작성이 기다렸다가 MEMBER_NOT_FOUND가 된다(탈퇴 회원 언급이 저장되지 않는다)")
    void concurrent_createWaitsForMentionWithdrawal() throws Exception {
        ErrorCode result = whileLocked(
                "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = created_at WHERE id = " + author,
                () -> commentService.create(other, postId, "경합", List.of(author)));
        assertThat(result).isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
        assertThat(count("comment")).isZero();
        assertThat(count("comment_mention")).isZero();
    }

    @Test
    @DisplayName("동시성: 작성자의 탈퇴가 커밋될 때까지 댓글 삭제가 기다렸다가 AUTH_UNAUTHORIZED가 된다")
    void concurrent_deleteWaitsForActorWithdrawal() throws Exception {
        long c = comment(postId, other, "댓글", base, null);
        ErrorCode result = whileLocked(
                "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = created_at WHERE id = " + other, () -> {
                    commentService.delete(other, postId, c);
                    return null;
                });
        assertThat(result).isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM comment WHERE id = ?", Boolean.class, c))
                .isTrue();
    }

    @Test
    @DisplayName("동시성: 같은 댓글을 동시에 삭제하면 하나만 성공하고 다른 하나는 COMMENT_NOT_FOUND다")
    void concurrent_doubleDelete() throws Exception {
        long c = comment(postId, other, "댓글", base, null);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ErrorCode>> results = List.of(
                    pool.submit(() -> deleteResult(start, other, c)), pool.submit(() -> deleteResult(start, admin, c)));
            start.countDown();
            List<ErrorCode> codes = java.util.Arrays.asList(
                    results.get(0).get(30, TimeUnit.SECONDS), results.get(1).get(30, TimeUnit.SECONDS));
            assertThat(codes).containsExactlyInAnyOrder(null, ErrorCode.COMMENT_NOT_FOUND);
        } finally {
            pool.shutdownNow();
        }
    }

    // =====================================================================================
    // M-14 닉네임 검색
    // =====================================================================================

    @Test
    @DisplayName("M-14: 회원 전용이며 활성 회원만 닉네임 접두로 찾고 닉네임·ID 오름차순, 기본·최대 10건이다")
    void search_prefixActiveOrdered() throws Exception {
        long b = member("b@example.com", "farmB", "USER", "ACTIVE", "https://cdn.example.test/b.png");
        long a = member("a@example.com", "farmA", "USER", "ACTIVE", null);
        member("w@example.com", "farmW", "USER", "WITHDRAWN", null);
        member("x@example.com", "xfarm", "USER", "ACTIVE", null);

        search("farm", null, null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        search("farm", null, otherToken)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.content[*].memberId", contains((int) a, (int) b)))
                .andExpect(jsonPath("$.content[0].nickname").value("farmA"))
                .andExpect(jsonPath("$.content[0].profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.content[1].profileImageUrl").value("https://cdn.example.test/b.png"))
                .andExpect(jsonPath("$.content[0].email").doesNotExist());
        search("FARM", "1", otherToken).andExpect(jsonPath("$.content[*].memberId", contains((int) a)));
        search(" farm ", null, otherToken)
                .andExpect(jsonPath("$.content.length()").value(2));
        search("nobody", null, otherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
        search("ㅊ", null, otherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        for (int i = 0; i < 12; i++) {
            member("m" + i + "@example.com", "many" + (char) ('a' + i), "USER", "ACTIVE", null);
        }
        search("many", null, otherToken)
                .andExpect(jsonPath("$.content.length()").value(10));
        search("many", "10", otherToken)
                .andExpect(jsonPath("$.content[0].nickname").value("manya"))
                .andExpect(jsonPath("$.content[9].nickname").value("manyj"));
    }

    @Test
    @DisplayName("M-14: nickname 누락·공백·13자 이상, size 0·11·숫자 아님은 400이고 %·_는 문자 그대로 비교한다")
    void search_validationAndLiteralWildcards() throws Exception {
        long pct = member("p@example.com", "a%b", "USER", "ACTIVE", null);
        member("q@example.com", "axb", "USER", "ACTIVE", null);
        long under = member("u@example.com", "a_c", "USER", "ACTIVE", null);

        search("a%", null, otherToken).andExpect(jsonPath("$.content[*].memberId", contains((int) pct)));
        search("a_", null, otherToken).andExpect(jsonPath("$.content[*].memberId", contains((int) under)));
        String[][] bad = {
            {null, null}, {"", null}, {"  ", null}, {"a".repeat(13), null}, {"a", "0"}, {"a", "11"}, {"a", "x"}
        };
        for (String[] params : bad) {
            search(params[0], params[1], otherToken)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        search("a".repeat(12), null, otherToken).andExpect(status().isOk());
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /**
     * 별도 트랜잭션에서 {@code lockingSql}로 행을 잠근 채 {@code action}을 실행하고, action이 잠금을 기다리는지(300ms 안에 끝나지 않음) 확인한 뒤 커밋한다. action의
     * 오류 코드(성공이면 null)를 돌려준다.
     */
    private ErrorCode whileLocked(String lockingSql, java.util.concurrent.Callable<?> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder =
                    pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                        jdbc.update(lockingSql);
                        locked.countDown();
                        try {
                            release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }));
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
            Future<ErrorCode> waiting = pool.submit(() -> {
                try {
                    action.call();
                    return null;
                } catch (BusinessException e) {
                    return e.getErrorCode();
                }
            });
            try {
                waiting.get(300, TimeUnit.MILLISECONDS);
                org.junit.jupiter.api.Assertions.fail("action should wait for the row lock");
            } catch (TimeoutException expected) {
                // 잠금을 기다리는 중
            }
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            return waiting.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private ErrorCode deleteResult(CountDownLatch start, long memberId, long commentId) throws Exception {
        start.await();
        try {
            commentService.delete(memberId, postId, commentId);
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        try {
            action.run();
            org.junit.jupiter.api.Assertions.fail("BusinessException expected: " + expected);
        } catch (BusinessException e) {
            assertThat(e.getErrorCode()).isEqualTo(expected);
        }
    }

    private static String comments(long postId) {
        return "/api/v1/posts/" + postId + "/comments";
    }

    private static String kst(LocalDateTime value) {
        return java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value.atZone(JpaAuditingConfig.KST));
    }

    /** nickname·size가 null이면 파라미터를 보내지 않는다. 값은 디코딩된 그대로 전달된다. */
    private ResultActions search(String nickname, String size, String token) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/members");
        if (nickname != null) {
            request.param("nickname", nickname);
        }
        if (size != null) {
            request.param("size", size);
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    private ResultActions fetch(String url, String token) throws Exception {
        MockHttpServletRequestBuilder request = get(url);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8));
        }
        return mockMvc.perform(request);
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

    private long count(String table) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return total == null ? 0 : total;
    }

    private long member(String email, String nickname, String role, String status, String profileImageUrl) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", role);
        row.put("status", status);
        row.put("auth_version", 0);
        row.put("profile_image_url", profileImageUrl);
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

    private long insertPost(long memberId, LocalDateTime createdAt, LocalDateTime deletedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "제목");
        row.put("content", "내용");
        row.put("deleted_at", deletedAt);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("post")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private long comment(long postId, long memberId, String content, LocalDateTime createdAt, LocalDateTime deletedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("post_id", postId);
        row.put("member_id", memberId);
        row.put("content", content);
        row.put("deleted_at", deletedAt);
        row.put("created_at", createdAt);
        row.put("updated_at", deletedAt == null ? createdAt : deletedAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("comment")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private void mention(long commentId, long memberId) {
        jdbc.update(
                "INSERT INTO comment_mention (comment_id, mentioned_member_id, created_at) VALUES (?, ?, ?)",
                commentId,
                memberId,
                base);
    }
}
