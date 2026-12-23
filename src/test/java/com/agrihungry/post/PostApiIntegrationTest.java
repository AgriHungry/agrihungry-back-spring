package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.IssuedAccessToken;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.PostPatchCommand;
import com.agrihungry.post.service.PostCommandService;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W16 게시글 API(P-1·P-2·P-4·P-5·P-6)를 실제 MySQL·Redis와 W08 로그인으로 검증한다. 품목 카탈로그는 테스트 설정의 fixture(101 토마토, 102 고추)이며 운영 설정에는 없다.
 * 각 테스트는 전후로 커뮤니티·팔로우·회원 데이터를 비워 다른 스키마 테스트에 영향을 주지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.community.items[0].id=101",
            "app.community.items[0].name=토마토",
            "app.community.items[1].id=102",
            "app.community.items[1].name=고추",
            "app.community.image-base-url=https://img.example.test/"
        })
class PostApiIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String POSTS = "/api/v1/posts";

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
    private PostCommandService commandService;

    @Autowired
    private AccessTokenService accessTokens;

    @MockitoSpyBean
    private AuthSessionStore sessionStore;

    private final LocalDateTime base =
            LocalDateTime.now(ClockConfig.KST).minusDays(10).truncatedTo(ChronoUnit.SECONDS);

    private long author;
    private long other;
    private long admin;
    private String authorToken;
    private String otherToken;
    private String adminToken;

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
    // P-1 목록
    // =====================================================================================

    @Test
    @DisplayName("목록: 기본은 최신순(created_at DESC, id DESC)이며 동률은 id로 정하고 삭제 글은 보이지 않는다")
    void list_defaultOrderTiesAndPaging() throws Exception {
        long p1 = insertPost(author, "FREE", null, "첫째", "내용", base);
        long p2 = insertPost(author, "FREE", null, "둘째", "내용", base);
        long p3 = insertPost(author, "FREE", null, "셋째", "내용", base);
        long p4 = insertPost(author, "FREE", null, "넷째", "내용", base.minusMinutes(1));
        insertPost(author, "FREE", null, "삭제됨", "내용", base.plusMinutes(5), base.plusMinutes(6));

        fetch(POSTS, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$.content[*].postId", org.hamcrest.Matchers.contains((int) p3, (int) p2, (int) p1, (int) p4)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(1));
        fetch(POSTS + "?size=2&page=2", null)
                .andExpect(jsonPath("$.content[*].postId", org.hamcrest.Matchers.contains((int) p1, (int) p4)))
                .andExpect(jsonPath("$.totalPages").value(2));
        fetch(POSTS + "?size=2&page=3", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(3))
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(2));
        fetch(POSTS + "?size=101", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        fetch(POSTS + "?page=0", null).andExpect(status().isBadRequest());
        fetch(POSTS + "?page=2147483647&size=100", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(4));
    }

    @Test
    @DisplayName("목록: 게시글이 없으면 빈 페이지이고 totalPages는 0이다")
    void list_empty() throws Exception {
        fetch(POSTS, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    @DisplayName("목록: 카테고리·품목·검색어는 AND로 합쳐지고 검색어의 %, _, 이스케이프 문자는 문자 그대로 비교한다")
    void list_filtersCombineAndKeywordIsLiteral() throws Exception {
        long a = insertPost(author, "FREE", null, "100% 할인", "x", base.minusMinutes(1));
        long b = insertPost(author, "FREE", null, "1000 할인", "x", base.minusMinutes(2));
        long c = insertPost(author, "PEST", 101L, "a_b 방제", "병해", base.minusMinutes(3));
        long d = insertPost(author, "PEST", 101L, "axb 방제", "PercentX", base.minusMinutes(4));
        long e = insertPost(author, "CROP", 102L, "!!중요", "back\\slash", base.minusMinutes(5));

        assertIds(list("keyword", "%"), a);
        assertIds(list("keyword", "_"), c);
        assertIds(list("keyword", "!"), e);
        assertIds(list("keyword", "\\"), e);
        assertIds(list("keyword", "a_b"), c);
        assertIds(list("keyword", "병해"), c); // 본문 검색
        assertIds(list("keyword", "percentx"), d); // 기본 콜레이션은 대소문자를 구분하지 않는다
        assertIds(list("keyword", " 100% "), a); // 앞뒤 공백은 제거한다
        assertIds(list("category", "PEST"), c, d);
        assertIds(list("itemId", "102"), e);
        assertIds(list("category", "PEST", "itemId", "101", "keyword", "a_b"), c);
        assertIds(list("category", "PEST", "itemId", "102"));
        assertIds(list("keyword", "  "), a, b, c, d, e); // 공백뿐인 검색어는 필터 없음

        fetch(POSTS + "?category=pest", null).andExpect(status().isBadRequest());
        fetch(POSTS + "?category=NEWS", null).andExpect(status().isBadRequest());
        fetch(POSTS + "?itemId=0", null).andExpect(status().isBadRequest());
        fetch(POSTS + "?itemId=-3", null).andExpect(status().isBadRequest());
        fetch(POSTS + "?itemId=abc", null).andExpect(status().isBadRequest());
        assertIds(list("keyword", "가".repeat(101))); // 길이 상한이 없으므로 400이 아니라 빈 결과
    }

    @Test
    @DisplayName("목록: viewCount·likeCount 정렬은 동률을 최신순·id 역순으로 정하고 그 밖의 sort는 400이다")
    void list_sortByCounts() throws Exception {
        long p1 = insertPost(author, "FREE", null, "p1", "c", base);
        long p2 = insertPost(author, "FREE", null, "p2", "c", base.plusMinutes(1));
        long p3 = insertPost(author, "FREE", null, "p3", "c", base.plusMinutes(2));
        view(p1, "g1");
        view(p1, "g2");
        view(p1, "g3");
        view(p2, "g1");
        view(p3, "g1");
        like(p2, author);
        like(p2, other);
        like(p3, author);
        like(p1, admin);

        fetch(POSTS + "?sort=viewCount,desc", null)
                .andExpect(
                        jsonPath("$.content[*].postId", org.hamcrest.Matchers.contains((int) p1, (int) p3, (int) p2)))
                .andExpect(jsonPath("$.content[0].viewCount").value(3))
                .andExpect(jsonPath("$.content[0].likeCount").value(1));
        fetch(POSTS + "?sort=likeCount,desc", null)
                .andExpect(
                        jsonPath("$.content[*].postId", org.hamcrest.Matchers.contains((int) p2, (int) p3, (int) p1)));
        fetch(POSTS + "?sort=createdAt,desc", null)
                .andExpect(
                        jsonPath("$.content[*].postId", org.hamcrest.Matchers.contains((int) p3, (int) p2, (int) p1)));
        fetch(POSTS + "?sort=viewCount,desc&size=1&page=2", null)
                .andExpect(jsonPath("$.content[0].postId").value((int) p3))
                .andExpect(jsonPath("$.totalElements").value(3));
        for (String bad :
                List.of("createdAt,asc", "viewCount", "id,desc", "VIEWCOUNT,DESC", "createdAt,desc;DROP", "")) {
            mockMvc.perform(list("sort", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("목록: 요약 필드·집계(삭제 댓글 제외)·대표 이미지·탈퇴 작성자·알 수 없는 품목")
    void list_summaryFields() throws Exception {
        long withdrawnMember =
                member("gone@example.com", "gone111", "USER", "WITHDRAWN", "https://cdn.example.test/g.png");
        long first = insertPost(author, "PEST", 101L, "제목 하나", "첫 줄\n\n둘째   줄 " + "가".repeat(200), base);
        image(first, "posts/second.png", 2);
        long firstImage = image(first, "posts/first image.png", 1);
        jdbc.update("UPDATE post SET edited_at = ? WHERE id = ?", base.plusMinutes(1), first);
        comment(first, other, null);
        comment(first, other, base.plusMinutes(2));
        long ghost = insertPost(withdrawnMember, "CROP", 999L, "탈퇴글", "본문", base.minusMinutes(1));

        fetch(POSTS, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].postId").value((int) first))
                .andExpect(jsonPath("$.content[0].category").value("PEST"))
                .andExpect(jsonPath("$.content[0].item.itemId").value(101))
                .andExpect(jsonPath("$.content[0].item.name").value("토마토"))
                .andExpect(jsonPath("$.content[0].title").value("제목 하나"))
                .andExpect(jsonPath("$.content[0].excerpt").value(("첫 줄 둘째 줄 " + "가".repeat(200)).substring(0, 100)))
                .andExpect(jsonPath("$.content[0].content").doesNotExist())
                .andExpect(
                        jsonPath("$.content[0].thumbnailUrl").value("https://img.example.test/posts/first%20image.png"))
                .andExpect(jsonPath("$.content[0].author.memberId").value((int) author))
                .andExpect(jsonPath("$.content[0].author.nickname").value("author1"))
                .andExpect(jsonPath("$.content[0].author.profileImageUrl").value("https://cdn.example.test/a.png"))
                .andExpect(jsonPath("$.content[0].author.withdrawn").value(false))
                .andExpect(jsonPath("$.content[0].viewCount").value(0))
                .andExpect(jsonPath("$.content[0].likeCount").value(0))
                .andExpect(jsonPath("$.content[0].commentCount").value(1))
                .andExpect(jsonPath("$.content[0].edited").value(true))
                .andExpect(jsonPath("$.content[0].createdAt").value(containsString("+09:00")))
                .andExpect(jsonPath("$.content[1].postId").value((int) ghost))
                .andExpect(jsonPath("$.content[1].item").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.content[1].thumbnailUrl").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.content[1].edited").value(false))
                .andExpect(jsonPath("$.content[1].author.memberId").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.content[1].author.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.content[1].author.profileImageUrl").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.content[1].author.withdrawn").value(true));
        assertThat(firstImage).isPositive();
    }

    @Test
    @DisplayName("목록은 공개라 잘못된 Bearer 토큰이 있어도 비회원으로 200이다")
    void list_publicIgnoresBadToken() throws Exception {
        insertPost(author, "FREE", null, "공개", "내용", base);
        fetch(POSTS, "garbage.token.value")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    // =====================================================================================
    // P-2 상세
    // =====================================================================================

    @Test
    @DisplayName("상세: 비회원·다른 회원·작성자·관리자의 isLiked·isFollowing·isMine·canDelete와 캐시 헤더")
    void detail_viewerFlags() throws Exception {
        long id = insertPost(author, "PEST", 101L, "상세", "본문\n둘째줄", base);
        long img = image(id, "posts/one.png", 1);
        like(id, other);
        like(id, admin);
        view(id, "g1");
        comment(id, other, null);
        follow(other, author);

        fetch(POSTS + "/" + id, null)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(result ->
                        assertThat(result.getResponse().getHeaders("Vary")).contains("Authorization"))
                .andExpect(jsonPath("$.postId").value((int) id))
                .andExpect(jsonPath("$.category").value("PEST"))
                .andExpect(jsonPath("$.item.itemId").value(101))
                .andExpect(jsonPath("$.item.name").value("토마토"))
                .andExpect(jsonPath("$.content").value("본문\n둘째줄"))
                .andExpect(jsonPath("$.images[0].imageId").value((int) img))
                .andExpect(jsonPath("$.images[0].url").value("https://img.example.test/posts/one.png"))
                .andExpect(jsonPath("$.author.memberId").value((int) author))
                .andExpect(jsonPath("$.author.isFollowing").value(false))
                // 10일 전 비회원 조회 1행 + 이번 비회원 상세 조회가 기록한 오늘 1행(W19)
                .andExpect(jsonPath("$.viewCount").value(2))
                .andExpect(jsonPath("$.likeCount").value(2))
                .andExpect(jsonPath("$.commentCount").value(1))
                .andExpect(jsonPath("$.isLiked").value(false))
                .andExpect(jsonPath("$.isMine").value(false))
                .andExpect(jsonPath("$.canDelete").value(false))
                .andExpect(jsonPath("$.edited").value(false))
                .andExpect(jsonPath("$.createdAt").value(containsString("+09:00")))
                .andExpect(jsonPath("$.updatedAt").value(containsString("+09:00")))
                .andExpect(jsonPath("$.prevPost").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.nextPost").value(org.hamcrest.Matchers.nullValue()));
        fetch(POSTS + "/" + id, otherToken)
                .andExpect(jsonPath("$.isLiked").value(true))
                .andExpect(jsonPath("$.author.isFollowing").value(true))
                .andExpect(jsonPath("$.isMine").value(false))
                .andExpect(jsonPath("$.canDelete").value(false));
        fetch(POSTS + "/" + id, authorToken)
                .andExpect(jsonPath("$.isLiked").value(false))
                .andExpect(jsonPath("$.author.isFollowing").value(false))
                .andExpect(jsonPath("$.isMine").value(true))
                .andExpect(jsonPath("$.canDelete").value(true));
        fetch(POSTS + "/" + id, adminToken)
                .andExpect(jsonPath("$.isLiked").value(true))
                .andExpect(jsonPath("$.isMine").value(false))
                .andExpect(jsonPath("$.canDelete").value(true));
    }

    @Test
    @DisplayName("상세: 탈퇴 작성자는 memberId·프로필 이미지·팔로잉 없이 ‘탈퇴한 회원’으로 내려간다")
    void detail_withdrawnAuthor() throws Exception {
        long gone = member("gone@example.com", "gone111", "USER", "WITHDRAWN", "https://cdn.example.test/g.png");
        long id = insertPost(gone, "FREE", null, "탈퇴글", "본문", base);
        follow(other, gone);

        fetch(POSTS + "/" + id, otherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.author.memberId").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.author.nickname").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.author.profileImageUrl").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.author.withdrawn").value(true))
                .andExpect(jsonPath("$.author.isFollowing").value(false))
                .andExpect(jsonPath("$.isMine").value(false));
    }

    @Test
    @DisplayName("상세: 이전·다음은 전체 노출 목록에서 가장 가까운 더 오래된·더 새로운 글이며 동률은 id로 정하고 삭제 글은 건너뛴다")
    void detail_prevNextWithTies() throws Exception {
        long oldest = insertPost(author, "FREE", null, "가장 오래됨", "c", base);
        insertPost(author, "FREE", null, "삭제", "c", base.plusMinutes(1), base.plusMinutes(2));
        long a = insertPost(author, "PEST", null, "동률 a", "c", base.plusMinutes(5));
        long b = insertPost(author, "CROP", null, "동률 b", "c", base.plusMinutes(5));
        long newest = insertPost(author, "FREE", null, "가장 새로움", "c", base.plusMinutes(9));

        fetch(POSTS + "/" + b, null)
                .andExpect(jsonPath("$.prevPost.postId").value((int) a))
                .andExpect(jsonPath("$.prevPost.title").value("동률 a"))
                .andExpect(jsonPath("$.nextPost.postId").value((int) newest));
        fetch(POSTS + "/" + a, null)
                .andExpect(jsonPath("$.prevPost.postId").value((int) oldest))
                .andExpect(jsonPath("$.nextPost.postId").value((int) b));
        fetch(POSTS + "/" + oldest, null)
                .andExpect(jsonPath("$.prevPost").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.nextPost.postId").value((int) a));
        fetch(POSTS + "/" + newest, null).andExpect(jsonPath("$.nextPost").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @DisplayName("상세: 없는·삭제된·양수가 아닌 ID는 404 POST_NOT_FOUND이고 숫자가 아니면 400이다")
    void detail_notFound() throws Exception {
        long deleted = insertPost(author, "FREE", null, "삭제", "c", base, base.plusMinutes(1));
        for (String id : List.of(String.valueOf(deleted), "999999", "0", "-1")) {
            fetch(POSTS + "/" + id, null)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        }
        fetch(POSTS + "/abc", null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("상세: Authorization이 없으면 비회원이고, 불량·만료·Redis 장애 토큰은 W08 오류를 그대로 낸다")
    void detail_optionalAuth() throws Exception {
        long id = insertPost(author, "FREE", null, "선택 인증", "c", base);

        fetch(POSTS + "/" + id, null).andExpect(status().isOk());
        fetch(POSTS + "/" + id, "garbage.token.value")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(get(POSTS + "/" + id).header("Authorization", "Basic dXNlcjpwdw=="))
                .andExpect(status().isUnauthorized());

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .find(anyString());
        fetch(POSTS + "/" + id, authorToken)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"));
        fetch(POSTS + "/" + id, null).andExpect(status().isOk());
        fetch(POSTS, authorToken).andExpect(status().isOk());
    }

    @Test
    @DisplayName("상세: 만료된 토큰은 401 AUTH_TOKEN_EXPIRED이고 목록은 영향이 없다")
    void detail_expiredToken() throws Exception {
        long id = insertPost(author, "FREE", null, "만료", "c", base);
        clock.advance(Duration.ofMinutes(31));

        fetch(POSTS + "/" + id, authorToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_EXPIRED"));
        fetch(POSTS, authorToken).andExpect(status().isOk());
    }

    // =====================================================================================
    // P-4 작성
    // =====================================================================================

    @Test
    @DisplayName("작성: 201과 정확한 Location이며 응답은 이어지는 GET과 같고 줄바꿈은 LF로 저장된다")
    void create_success() throws Exception {
        insertPost(other, "FREE", null, "이전 글", "c", base);
        String body = "{\"category\":\"PEST\",\"title\":\"제목\\r\\n둘째\",\"content\":\"본문\\r줄\\r\\n끝\","
                + "\"itemId\":101,\"imageIds\":[]}";

        ResultActions created = send(post(POSTS), authorToken, body)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.title").value("제목\n둘째"))
                .andExpect(jsonPath("$.content").value("본문\n줄\n끝"))
                .andExpect(jsonPath("$.item.name").value("토마토"))
                .andExpect(jsonPath("$.images").isEmpty())
                .andExpect(jsonPath("$.author.memberId").value((int) author))
                .andExpect(jsonPath("$.isMine").value(true))
                .andExpect(jsonPath("$.canDelete").value(true))
                .andExpect(jsonPath("$.edited").value(false))
                .andExpect(jsonPath("$.viewCount").value(0))
                .andExpect(jsonPath("$.prevPost.title").value("이전 글"));
        String response = created.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long id = ((Number) JsonPath.read(response, "$.postId")).longValue();
        assertThat(created.andReturn().getResponse().getHeader("Location")).isEqualTo("/api/v1/posts/" + id);
        String fetched = fetch(POSTS + "/" + id, authorToken)
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        // 이어지는 GET은 W19 일별 조회 1행을 남기므로 viewCount만 0 → 1로 바뀌고 나머지 필드는 같다.
        assertThat(detailWithoutViewCount(fetched)).isEqualTo(detailWithoutViewCount(response));
        assertThat(((Number) JsonPath.read(response, "$.viewCount")).longValue())
                .isZero();
        assertThat(((Number) JsonPath.read(fetched, "$.viewCount")).longValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT content FROM post WHERE id = ?", String.class, id))
                .doesNotContain("\r");
        assertThat(jdbc.queryForObject("SELECT edited_at IS NULL FROM post WHERE id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    @DisplayName("작성: 비회원은 401이고 만료·불량 토큰도 보호 경로 오류를 낸다")
    void create_requiresAuthentication() throws Exception {
        String body = validBody("FREE");
        send(post(POSTS), null, body)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        send(post(POSTS), "garbage.token.value", body).andExpect(status().isUnauthorized());
        assertThat(count("post")).isZero();
    }

    @Test
    @DisplayName("작성: 코드포인트 길이(제목 100·본문 5000)와 공백·타입·ID 검증은 400 INVALID_INPUT이고 아무것도 저장하지 않는다")
    void create_validation() throws Exception {
        String emoji100 = "😀".repeat(100);
        send(
                        post(POSTS),
                        authorToken,
                        "{\"category\":\"FREE\",\"title\":\"" + emoji100 + "\",\"content\":\"" + "가".repeat(5000)
                                + "\"}")
                .andExpect(status().isCreated());
        long before = count("post");

        List<String> bodies = new ArrayList<>(List.of(
                "{\"category\":\"free\",\"title\":\"t\",\"content\":\"c\"}",
                "{\"category\":\"NEWS\",\"title\":\"t\",\"content\":\"c\"}",
                "{\"title\":\"t\",\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"  \\r\\n \",\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"\\u00a0\\u3000\"}",
                "{\"category\":\"FREE\",\"title\":null,\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"t\"}",
                "{\"category\":\"FREE\",\"title\":1,\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"" + emoji100 + "😀\",\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"" + "가".repeat(5001) + "\"}",
                "{\"category\":\"FREE\",\"title\":\"t\\u0000\",\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"t\\ud800\",\"content\":\"c\"}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"itemId\":0}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"itemId\":\"101\"}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"itemId\":101.5}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"itemId\":9999999999999999999999}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"imageIds\":\"1\"}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"imageIds\":[1,1]}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"imageIds\":[0]}",
                "{\"category\":\"FREE\",\"title\":\"t\",\"content\":\"c\",\"imageIds\":[1,2,3,4,5,6]}"));
        for (String body : bodies) {
            send(post(POSTS), authorToken, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        send(post(POSTS), authorToken, "{not json").andExpect(status().isBadRequest());
        assertThat(count("post")).isEqualTo(before);
    }

    @Test
    @DisplayName("작성: 알 수 없는 품목은 404 ITEM_NOT_FOUND, 비어 있지 않은 이미지는 W18 전까지 404 IMAGE_NOT_FOUND이고 저장하지 않는다")
    void create_itemAndImageRules() throws Exception {
        send(post(POSTS), authorToken, "{\"category\":\"CROP\",\"title\":\"t\",\"content\":\"c\",\"itemId\":999}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        send(post(POSTS), authorToken, "{\"category\":\"CROP\",\"title\":\"t\",\"content\":\"c\",\"imageIds\":[1]}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        send(
                        post(POSTS),
                        authorToken,
                        "{\"category\":\"CROP\",\"title\":\"t\",\"content\":\"c\",\"itemId\":null,\"imageIds\":null}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.item").value(org.hamcrest.Matchers.nullValue()));
        assertThat(count("post")).isEqualTo(1);
    }

    @Test
    @DisplayName("쓰기: 같은 트랜잭션에서 회원 상태를 확인하므로 탈퇴한 회원의 작성·수정·삭제는 아무것도 바꾸지 않는다")
    void writes_rejectWithdrawnActorInsideService() {
        long id = insertPost(author, "FREE", null, "원본", "c", base);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, author);

        assertCode(
                () -> commandService.create(
                        author,
                        new PostCreateCommand(com.agrihungry.post.domain.PostCategory.FREE, "t", "c", null, List.of())),
                ErrorCode.AUTH_UNAUTHORIZED);
        assertCode(
                () -> commandService.update(author, id, new PostPatchCommand(null, "바뀜", null, false, null, null)),
                ErrorCode.AUTH_UNAUTHORIZED);
        assertCode(() -> commandService.delete(author, id), ErrorCode.AUTH_UNAUTHORIZED);

        assertThat(count("post")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT title FROM post WHERE id = ?", String.class, id))
                .isEqualTo("원본");
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM post WHERE id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    @DisplayName("쓰기: 탈퇴한 회원의 기존 access token은 요청 단계에서 401이다(JWT 권한을 믿지 않는다)")
    void writes_withdrawnTokenIsRejected() throws Exception {
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, author);
        send(post(POSTS), authorToken, validBody("FREE")).andExpect(status().isUnauthorized());
        assertThat(count("post")).isZero();
    }

    @Test
    @DisplayName("쓰기: 관리자 권한은 DB의 최신 역할로 판단하므로 강등된 관리자는 타인 글을 삭제할 수 없다")
    void delete_adminRoleReadFromDatabase() throws Exception {
        long id = insertPost(author, "FREE", null, "남의 글", "c", base);
        Map<String, Object> before = postRow(id);
        jdbc.update("UPDATE member SET role = 'USER' WHERE id = ?", admin);
        // 토큰은 발급 시점 역할을 담지 않으므로(인증 필터가 매 요청 DB에서 역할을 읽는다) 403이어야 한다.
        send(delete(POSTS + "/" + id), adminToken, null).andExpect(forbiddenProblem());
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM post WHERE id = ?", Boolean.class, id))
                .isTrue();
        assertThat(postRow(id)).isEqualTo(before);
    }

    @Test
    @DisplayName("쓰기: 살아 있는 세션의 만료된 access로 작성·수정·삭제하면 쓰기 전에 401 AUTH_TOKEN_EXPIRED이고 행이 그대로다")
    void writes_expiredLiveSessionTokenIsRejectedBeforeWrite() throws Exception {
        long id = insertPost(author, "FREE", null, "원본", "내용", base);
        Map<String, Object> before = postRow(id);
        long postsBefore = count("post");

        // 로그인으로 만든 실제 Redis 세션의 sid·authVersion을 그대로 써서, 같은 토큰 서비스로 명시한 시각에 발급한다.
        VerifiedAccessToken live = accessTokens.verify(authorToken).orElseThrow();
        assertThat(live.memberId()).isEqualTo(author);
        assertThat(live.authVersion()).isZero(); // member()가 auth_version 0으로 넣었다
        assertThat(redis.opsForHash().entries("auth:session:" + live.sessionId()))
                .containsEntry("memberId", String.valueOf(author))
                .containsEntry("authVersion", "0");
        IssuedAccessToken minted = accessTokens.issue(author, live.sessionId(), live.authVersion());
        // verify는 now >= exp를 만료로 본다. exp 시각 정각으로 옮긴다(sleep 없음, 테스트 시계만).
        clock.setTo(minted.expiresAt());
        assertThat(accessTokens.verify(minted.value()).orElseThrow().expired()).isTrue();

        send(post(POSTS), minted.value(), validBody("FREE")).andExpect(expiredProblem());
        send(patch(POSTS + "/" + id), minted.value(), "{\"title\":\"바뀜\"}").andExpect(expiredProblem());
        send(delete(POSTS + "/" + id), minted.value(), null).andExpect(expiredProblem());

        assertThat(count("post")).isEqualTo(postsBefore);
        assertThat(postRow(id)).isEqualTo(before);
        assertThat(redis.hasKey("auth:session:" + live.sessionId())).isTrue();

        // 대조: 같은 토큰을 exp 1초 전에 쓰면 수정이 성공한다. 위 401의 원인은 세션·버전이 아니라 만료뿐이다.
        clock.setTo(minted.expiresAt().minusSeconds(1));
        send(patch(POSTS + "/" + id), minted.value(), "{\"title\":\"바뀜\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("바뀜"));
    }

    // =====================================================================================
    // P-5 수정
    // =====================================================================================

    @Test
    @DisplayName("수정: 작성자만 가능하고 비회원 401, 다른 회원·관리자 403이다")
    void update_ownerOnly() throws Exception {
        long id = insertPost(author, "FREE", null, "원본", "내용", base);
        Map<String, Object> before = postRow(id);
        String body = "{\"title\":\"바뀜\"}";

        send(patch(POSTS + "/" + id), null, body).andExpect(status().isUnauthorized());
        send(patch(POSTS + "/" + id), otherToken, body)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        // 관리자도 타인의 글은 수정할 수 없다(삭제와 다르다).
        send(patch(POSTS + "/" + id), adminToken, body).andExpect(forbiddenProblem());
        assertThat(jdbc.queryForObject("SELECT title FROM post WHERE id = ?", String.class, id))
                .isEqualTo("원본");
        assertThat(postRow(id)).isEqualTo(before);

        send(patch(POSTS + "/" + id), authorToken, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("바뀜"))
                .andExpect(jsonPath("$.edited").value(true))
                .andExpect(jsonPath("$.content").value("내용"));
        assertThat(jdbc.queryForObject(
                        "SELECT edited_at IS NOT NULL AND updated_at = edited_at AND edited_at >= created_at"
                                + " FROM post WHERE id = ?",
                        Boolean.class,
                        id))
                .isTrue();
    }

    @Test
    @DisplayName("수정: itemId는 null이면 해제, 생략하면 유지, 알 수 없으면 404이고 그 밖의 null·잘못된 타입은 400이다")
    void update_presenceSemantics() throws Exception {
        long id = insertPost(author, "PEST", 101L, "원본", "내용", base);

        send(patch(POSTS + "/" + id), authorToken, "{\"title\":\"유지\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.itemId").value(101));
        send(patch(POSTS + "/" + id), authorToken, "{\"itemId\":102}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.name").value("고추"));
        send(patch(POSTS + "/" + id), authorToken, "{\"itemId\":999}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        send(patch(POSTS + "/" + id), authorToken, "{\"itemId\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.edited").value(true));
        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, id))
                .isNull();

        for (String bad : List.of(
                "{\"title\":null}",
                "{\"content\":null}",
                "{\"category\":null}",
                "{\"category\":\"free\"}",
                "{\"imageIds\":null}",
                "{\"title\":\"   \"}",
                "{\"itemId\":0}",
                "{\"itemId\":\"101\"}",
                "{\"imageIds\":[1,1]}",
                "{\"imageIds\":[1,2,3,4,5,6]}")) {
            send(patch(POSTS + "/" + id), authorToken, bad)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("수정: 변경이 없으면 edited_at·updated_at을 건드리지 않고 정규화한 같은 값도 변경이 아니다")
    void update_noChangeKeepsTimestamps() throws Exception {
        long id = insertPost(author, "FREE", null, "원본", "줄1\n줄2", base);

        send(patch(POSTS + "/" + id), authorToken, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(false));
        send(
                        patch(POSTS + "/" + id),
                        authorToken,
                        "{\"title\":\"원본\",\"content\":\"줄1\\r\\n줄2\",\"category\":\"FREE\",\"imageIds\":[]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(false));
        assertThat(jdbc.queryForObject(
                        "SELECT edited_at IS NULL AND updated_at = created_at FROM post WHERE id = ?",
                        Boolean.class,
                        id))
                .isTrue();

        send(patch(POSTS + "/" + id), authorToken, "{\"content\":\"줄1\\r\\n줄3\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("줄1\n줄3"));
    }

    @Test
    @DisplayName("수정: 이미지는 요청 순서대로 같은 id를 유지한 채 원자적으로 재배치되고 빈 배열은 모두 해제한다")
    void update_imageReorderAndClear() throws Exception {
        long id = insertPost(author, "FREE", null, "이미지", "내용", base);
        long a = image(id, "posts/a.png", 1);
        long b = image(id, "posts/b.png", 2);
        long c = image(id, "posts/c.png", 3);

        send(patch(POSTS + "/" + id), authorToken, "{\"imageIds\":[" + c + "," + a + "," + b + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images[*].imageId", org.hamcrest.Matchers.contains((int) c, (int) a, (int) b)))
                .andExpect(jsonPath("$.images[0].url").value("https://img.example.test/posts/c.png"))
                .andExpect(jsonPath("$.edited").value(true));
        assertThat(positions(id)).containsExactly(Map.entry(c, 1), Map.entry(a, 2), Map.entry(b, 3));
        assertThat(jdbc.queryForObject("SELECT object_key FROM post_image WHERE id = ?", String.class, a))
                .isEqualTo("posts/a.png");
        // 레거시 행은 재배치(삭제 후 재삽입) 뒤에도 LEGACY_PUBLIC이며 공개 접두어 URL 규칙을 유지한다(삭제 대기열 대상 아님).
        assertThat(jdbc.queryForList("SELECT DISTINCT storage FROM post_image WHERE post_id = ?", String.class, id))
                .containsExactly("LEGACY_PUBLIC");

        send(patch(POSTS + "/" + id), authorToken, "{\"imageIds\":[" + b + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images.length()").value(1));
        assertThat(positions(id)).containsExactly(Map.entry(b, 1));

        send(patch(POSTS + "/" + id), authorToken, "{\"title\":\"유지\"}")
                .andExpect(jsonPath("$.images.length()").value(1));
        send(patch(POSTS + "/" + id), authorToken, "{\"imageIds\":[]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images").isEmpty());
        assertThat(count("post_image")).isZero();
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("수정: 다른 글·없는 이미지 ID는 404 IMAGE_NOT_FOUND이며 같은 요청의 다른 변경도 저장되지 않고 다른 글의 이미지는 그대로다")
    void update_foreignImageIsRejectedAtomically() throws Exception {
        long mine = insertPost(author, "FREE", null, "내 글", "내용", base);
        long mineImage = image(mine, "posts/mine.png", 1);
        long theirs = insertPost(other, "FREE", null, "남의 글", "내용", base.plusMinutes(1));
        long theirImage = image(theirs, "posts/theirs.png", 1);

        send(
                        patch(POSTS + "/" + mine),
                        authorToken,
                        "{\"title\":\"바뀜\",\"imageIds\":[" + mineImage + "," + theirImage + "]}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        send(patch(POSTS + "/" + mine), authorToken, "{\"imageIds\":[999999]}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));

        assertThat(jdbc.queryForObject("SELECT title FROM post WHERE id = ?", String.class, mine))
                .isEqualTo("내 글");
        assertThat(jdbc.queryForObject("SELECT edited_at IS NULL FROM post WHERE id = ?", Boolean.class, mine))
                .isTrue();
        assertThat(positions(mine)).containsExactly(Map.entry(mineImage, 1));
        assertThat(jdbc.queryForObject("SELECT post_id FROM post_image WHERE id = ?", Long.class, theirImage))
                .isEqualTo(theirs);
    }

    @Test
    @DisplayName("수정: 삭제됐거나 없는 글은 404 POST_NOT_FOUND다")
    void update_missingOrDeleted() throws Exception {
        long deleted = insertPost(author, "FREE", null, "삭제", "c", base, base.plusMinutes(1));
        for (long id : List.of(deleted, 999999L)) {
            send(patch(POSTS + "/" + id), authorToken, "{\"title\":\"x\"}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        }
    }

    // =====================================================================================
    // P-6 삭제
    // =====================================================================================

    @Test
    @DisplayName("삭제: 비회원 401, 다른 회원 403, 작성자·관리자 204이며 이후 404이고 원본 행은 모두 보존된다")
    void delete_permissionsAndPreservation() throws Exception {
        long mine = insertPost(author, "FREE", null, "작성자 삭제", "내용", base);
        long mineImage = image(mine, "posts/m.png", 1);
        comment(mine, other, null);
        like(mine, other);
        view(mine, "g1");
        long theirs = insertPost(other, "FREE", null, "관리자 삭제", "내용", base.plusMinutes(1));

        send(delete(POSTS + "/" + mine), null, null).andExpect(status().isUnauthorized());
        send(delete(POSTS + "/" + mine), otherToken, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM post WHERE id = ?", Boolean.class, mine))
                .isTrue();

        send(delete(POSTS + "/" + mine), authorToken, null).andExpect(status().isNoContent());
        send(delete(POSTS + "/" + theirs), adminToken, null).andExpect(status().isNoContent());

        for (long id : List.of(mine, theirs)) {
            send(delete(POSTS + "/" + id), authorToken, null)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
            fetch(POSTS + "/" + id, null).andExpect(status().isNotFound());
            send(patch(POSTS + "/" + id), otherToken, "{\"title\":\"x\"}").andExpect(status().isNotFound());
        }
        fetch(POSTS, null).andExpect(jsonPath("$.totalElements").value(0));
        send(delete(POSTS + "/999999"), authorToken, null).andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject(
                        "SELECT deleted_at IS NOT NULL AND deleted_at >= created_at AND updated_at = deleted_at"
                                + " AND title = '작성자 삭제' AND content = '내용' FROM post WHERE id = ?",
                        Boolean.class,
                        mine))
                .isTrue();
        assertThat(count("post")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_image WHERE id = ?", Long.class, mineImage))
                .isEqualTo(1);
        assertThat(count("comment")).isEqualTo(1);
        assertThat(count("post_like")).isEqualTo(1);
        assertThat(count("post_daily_view")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 수정·삭제: 게시글 잠금으로 직렬화되어 결과는 항상 삭제 상태이고 수정은 성공하거나 404다")
    void concurrentUpdateAndDelete() throws Exception {
        long id = insertPost(author, "FREE", null, "원본", "내용", base);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<ErrorCode> update = pool.submit(() -> {
                start.await();
                try {
                    commandService.update(author, id, new PostPatchCommand(null, "동시", null, false, null, null));
                    return null;
                } catch (BusinessException e) {
                    return e.getErrorCode();
                }
            });
            Future<ErrorCode> deletion = pool.submit(() -> {
                start.await();
                commandService.delete(author, id);
                return null;
            });
            start.countDown();
            ErrorCode updateResult = update.get();
            assertThat(deletion.get()).isNull();
            assertThat(updateResult).isIn((ErrorCode) null, ErrorCode.POST_NOT_FOUND);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM post WHERE id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    @DisplayName("수정: 명시한 itemId는 기존 값과 같아도 현재 카탈로그로 검증하고, 생략하면 오래된 저장 값을 유지한다")
    void update_explicitStaleItemIsValidatedButOmittedIsPreserved() throws Exception {
        long id = insertPost(author, "PEST", 999L, "원본", "내용", base); // 999는 카탈로그에 없는 오래된 값

        fetch(POSTS + "/" + id, null).andExpect(jsonPath("$.item").value(org.hamcrest.Matchers.nullValue()));
        send(patch(POSTS + "/" + id), authorToken, "{\"itemId\":999}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        send(patch(POSTS + "/" + id), authorToken, "{\"title\":\"제목만\"}").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, id))
                .isEqualTo(999L);
        send(patch(POSTS + "/" + id), authorToken, "{\"itemId\":null}").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, id))
                .isNull();
    }

    @Test
    @DisplayName("목록: 본문이 300자 넘는 공백(유니코드 공백 포함)으로 시작해도 excerpt는 의미 있는 앞부분이다")
    void list_excerptSkipsLongLeadingWhitespace() throws Exception {
        String lead = " \n\t　 ".repeat(120); // 600자 공백
        insertPost(author, "FREE", null, "공백", lead + "본문 시작" + lead + "끝", base);

        fetch(POSTS, null).andExpect(jsonPath("$.content[0].excerpt").value("본문 시작 끝"));
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    private static String validBody(String category) {
        return "{\"category\":\"" + category + "\",\"title\":\"제목\",\"content\":\"내용\"}";
    }

    /** 쿼리 파라미터를 {@code param}으로 넣어 URL 템플릿의 이중 인코딩 없이 특수문자를 그대로 보낸다. */
    private static MockHttpServletRequestBuilder list(String... keyValues) {
        MockHttpServletRequestBuilder request = get(POSTS);
        for (int i = 0; i < keyValues.length; i += 2) {
            request.param(keyValues[i], keyValues[i + 1]);
        }
        return request;
    }

    /** 상세 JSON을 구조(Map)로 읽고 상세 GET이 바꾸는 {@code viewCount}만 뺀다. */
    private static Map<String, Object> detailWithoutViewCount(String json) {
        Map<String, Object> parsed = JsonPath.parse(json).json();
        Map<String, Object> detail = new HashMap<>(parsed);
        assertThat(detail).containsKey("viewCount");
        detail.remove("viewCount");
        return detail;
    }

    private void assertIds(MockHttpServletRequestBuilder request, long... expected) throws Exception {
        String body = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        List<Integer> ids = JsonPath.read(body, "$.content[*].postId");
        assertThat(ids.stream().map(Integer::longValue).toList())
                .containsExactlyElementsOf(
                        java.util.Arrays.stream(expected).boxed().toList());
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        try {
            action.run();
            org.junit.jupiter.api.Assertions.fail("BusinessException expected: " + expected);
        } catch (BusinessException e) {
            assertThat(e.getErrorCode()).isEqualTo(expected);
        }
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

    /** 서비스 권한 검사가 낸 403 ProblemDetail(RFC 9457 + code). */
    private static ResultMatcher forbiddenProblem() {
        return problem(403, "AUTH_FORBIDDEN");
    }

    /** 인증 필터가 살아 있는 세션의 만료 access에 낸 401 ProblemDetail. */
    private static ResultMatcher expiredProblem() {
        return problem(401, "AUTH_TOKEN_EXPIRED");
    }

    private static ResultMatcher problem(int httpStatus, String code) {
        return result -> {
            status().is(httpStatus).match(result);
            content()
                    .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                    .match(result);
            jsonPath("$.status").value(httpStatus).match(result);
            jsonPath("$.code").value(code).match(result);
        };
    }

    /** 쓰기 거부 전후 비교용. 사용자에게 보이는 값과 변경·삭제 시각을 모두 담는다. */
    private Map<String, Object> postRow(long id) {
        return jdbc.queryForMap(
                "SELECT member_id, category, item_id, title, content, edited_at, updated_at, deleted_at"
                        + " FROM post WHERE id = ?",
                id);
    }

    private long count(String table) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return total == null ? 0 : total;
    }

    private List<Map.Entry<Long, Integer>> positions(long postId) {
        return jdbc.query(
                "SELECT id, position FROM post_image WHERE post_id = ? ORDER BY position",
                (rs, i) -> Map.entry(rs.getLong("id"), rs.getInt("position")),
                postId);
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

    private long insertPost(
            long memberId, String category, Long itemId, String title, String content, LocalDateTime createdAt) {
        return insertPost(memberId, category, itemId, title, content, createdAt, null);
    }

    private long insertPost(
            long memberId,
            String category,
            Long itemId,
            String title,
            String content,
            LocalDateTime createdAt,
            LocalDateTime deletedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", category);
        row.put("item_id", itemId);
        row.put("title", title);
        row.put("content", content);
        row.put("deleted_at", deletedAt);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("post")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    /**
     * W18 이전 방식의 첨부 행. 지정한 컬럼만 넣어 {@code storage}는 DB 기본값 {@code LEGACY_PUBLIC}이 된다(SimpleJdbcInsert가 나머지 컬럼에 NULL을 명시하지
     * 않도록 {@code usingColumns}).
     */
    private long image(long postId, String objectKey, int position) {
        Map<String, Object> row = new HashMap<>();
        row.put("post_id", postId);
        row.put("object_key", objectKey);
        row.put("position", position);
        row.put("created_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("post_image")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }

    private void comment(long postId, long memberId, LocalDateTime deletedAt) {
        jdbc.update(
                "INSERT INTO comment (post_id, member_id, content, deleted_at, created_at, updated_at)"
                        + " VALUES (?, ?, '댓글', ?, ?, ?)",
                postId,
                memberId,
                deletedAt,
                base,
                base);
    }

    private void like(long postId, long memberId) {
        jdbc.update("INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", postId, memberId, base);
    }

    private void view(long postId, String guest) {
        jdbc.update(
                "INSERT INTO post_daily_view (post_id, view_date, guest_hash, created_at)"
                        + " VALUES (?, ?, UNHEX(SHA2(?, 256)), ?)",
                postId,
                LocalDate.from(base),
                guest,
                base);
        jdbc.update("UPDATE post SET view_count = view_count + 1 WHERE id = ?", postId);
    }

    private void follow(long follower, long following) {
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                follower,
                following,
                base,
                base);
    }
}
