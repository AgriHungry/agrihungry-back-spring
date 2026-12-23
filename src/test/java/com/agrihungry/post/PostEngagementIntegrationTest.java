package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.post.service.PostCommandService;
import com.agrihungry.post.service.PostLikeService;
import com.agrihungry.post.view.GuestViewCookie;
import com.agrihungry.post.view.PostViewService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W19(SCRUM-63) 좋아요(P-7·P-8)와 P-2 상세의 일별 조회 기록 기준선을 실제 MySQL·Redis와 W08 로그인으로 검증한다. 미결 정책(D10 본인 조회, 비회원→로그인 중복
 * 제거, 쿠키 자정 만료, 보관 기간)은 현재 동작을 고정하지 않고, 기준선이 정한 것(하루 한 행, 해시만 저장, 삭제 글 미기록)만 검사한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class PostEngagementIntegrationTest {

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
    private PostLikeService likeService;

    @Autowired
    private PostViewService viewService;

    @Autowired
    private PostCommandService commandService;

    private final LocalDateTime base =
            LocalDateTime.now(ClockConfig.KST).minusDays(10).truncatedTo(ChronoUnit.SECONDS);

    private long author;
    private long other;
    private long third;
    private String authorToken;
    private String otherToken;
    private String thirdToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        author = member("author@example.com", "author1");
        other = member("other@example.com", "other22");
        third = member("third@example.com", "third33");
        authorToken = login("author@example.com");
        otherToken = login("other@example.com");
        thirdToken = login("third@example.com");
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
    // P-7·P-8 좋아요
    // =====================================================================================

    @Test
    @DisplayName("좋아요: 201·Location·{postId,isLiked,likeCount}이고 상세·목록·좋아요순 정렬이 같은 개수를 쓴다")
    void like_createdAndCountsConsistent() throws Exception {
        long older = insertPost(author, "제목1", base);
        long newer = insertPost(author, "제목2", base.plusMinutes(1));
        insertLike(older, third);

        send(post(POSTS + "/" + older + "/likes"), otherToken)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/posts/" + older + "/likes"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.postId").value((int) older))
                .andExpect(jsonPath("$.isLiked").value(true))
                .andExpect(jsonPath("$.likeCount").value(2));

        send(get(POSTS + "/" + older), otherToken)
                .andExpect(jsonPath("$.isLiked").value(true))
                .andExpect(jsonPath("$.likeCount").value(2));
        send(get(POSTS + "/" + older), authorToken)
                .andExpect(jsonPath("$.isLiked").value(false));
        send(get(POSTS + "?sort=likeCount,desc"), null)
                .andExpect(jsonPath("$.content[*].postId", contains((int) older, (int) newer)))
                .andExpect(jsonPath("$.content[0].likeCount").value(2))
                .andExpect(jsonPath("$.content[1].likeCount").value(0));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post_like WHERE post_id = ? AND member_id = ?", Long.class, older, other))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("좋아요: 중복은 409 ALREADY_LIKED이고 개수는 그대로다")
    void like_duplicateIsConflict() throws Exception {
        long id = insertPost(author, "제목", base);
        send(post(POSTS + "/" + id + "/likes"), otherToken).andExpect(status().isCreated());

        send(post(POSTS + "/" + id + "/likes"), otherToken)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_LIKED"));
        assertThat(count("post_like")).isEqualTo(1);
    }

    @Test
    @DisplayName("취소: 204 후 상세·목록 개수가 줄고, 좋아요가 없으면 404 LIKE_NOT_FOUND")
    void unlike_removesAndMissingIsNotFound() throws Exception {
        long id = insertPost(author, "제목", base);
        insertLike(id, other);
        insertLike(id, third);

        send(delete(POSTS + "/" + id + "/likes"), otherToken).andExpect(status().isNoContent());
        send(get(POSTS + "/" + id), otherToken)
                .andExpect(jsonPath("$.isLiked").value(false))
                .andExpect(jsonPath("$.likeCount").value(1));
        send(get(POSTS), null).andExpect(jsonPath("$.content[0].likeCount").value(1));

        send(delete(POSTS + "/" + id + "/likes"), otherToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LIKE_NOT_FOUND"));
        send(post(POSTS + "/" + id + "/likes"), otherToken)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.likeCount").value(2));
    }

    @Test
    @DisplayName("좋아요·취소: 비로그인·잘못된 토큰은 401, 숫자가 아닌 ID는 400")
    void like_requiresAuthentication() throws Exception {
        long id = insertPost(author, "제목", base);
        for (MockHttpServletRequestBuilder request :
                List.of(post(POSTS + "/" + id + "/likes"), delete(POSTS + "/" + id + "/likes"))) {
            mockMvc.perform(request).andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post(POSTS + "/" + id + "/likes").header("Authorization", "Bearer nope"))
                .andExpect(status().isUnauthorized());
        send(post(POSTS + "/abc/likes"), otherToken).andExpect(status().isBadRequest());
        assertThat(count("post_like")).isZero();
    }

    @Test
    @DisplayName("좋아요·취소: 삭제·없는 게시글은 404 POST_NOT_FOUND이며 삭제 글의 기존 좋아요 행은 보존된다")
    void like_deletedOrMissingPostIsNotFound() throws Exception {
        long deleted = insertPost(author, "삭제", base, base.plusMinutes(1));
        insertLike(deleted, other);

        for (String url : List.of(POSTS + "/" + deleted + "/likes", POSTS + "/999999/likes", POSTS + "/0/likes")) {
            send(post(url), thirdToken)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
            send(delete(url), otherToken)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("POST_NOT_FOUND"));
        }
        assertThat(count("post_like")).isEqualTo(1);
    }

    @Test
    @DisplayName("좋아요: 자기 글도 현재는 허용한다(명세 미정 가안)")
    void like_ownPostAllowedProvisionally() throws Exception {
        long id = insertPost(author, "제목", base);
        send(post(POSTS + "/" + id + "/likes"), authorToken).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("동시 좋아요: 같은 회원의 동시 요청은 하나만 성공하고 나머지는 ALREADY_LIKED다")
    void like_concurrentDuplicates() throws Exception {
        long id = insertPost(author, "제목", base);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ErrorCode>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        likeService.like(other, id);
                        return null;
                    } catch (BusinessException e) {
                        return e.getErrorCode();
                    }
                }));
            }
            start.countDown();
            List<ErrorCode> codes = new ArrayList<>();
            for (Future<ErrorCode> result : results) {
                codes.add(result.get());
            }
            assertThat(codes.stream().filter(c -> c == null).count()).isEqualTo(1);
            assertThat(codes.stream().filter(c -> c != null)).allMatch(c -> c == ErrorCode.ALREADY_LIKED);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("post_like")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 좋아요·삭제: 게시글 잠금으로 직렬화되어 좋아요는 성공하거나 POST_NOT_FOUND이고 글은 삭제 상태다")
    void like_concurrentWithPostDelete() throws Exception {
        long id = insertPost(author, "제목", base);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<ErrorCode> like = pool.submit(() -> {
                start.await();
                try {
                    likeService.like(other, id);
                    return null;
                } catch (BusinessException e) {
                    return e.getErrorCode();
                }
            });
            Future<?> deletion = pool.submit(() -> {
                start.await();
                commandService.delete(author, id);
                return null;
            });
            start.countDown();
            assertThat(like.get()).isIn((ErrorCode) null, ErrorCode.POST_NOT_FOUND);
            deletion.get();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM post WHERE id = ?", Boolean.class, id))
                .isTrue();
    }

    // =====================================================================================
    // P-2 일별 조회 기록
    // =====================================================================================

    @Test
    @DisplayName("회원 조회: 같은 KST 날짜에는 한 행이고 KST 자정이 지나면 새 행이며 응답 viewCount에 이번 조회가 포함된다")
    void memberView_oncePerKstDay() throws Exception {
        long id = insertPost(author, "제목", base);

        send(get(POSTS + "/" + id), otherToken)
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.viewCount").value(1));
        send(get(POSTS + "/" + id), otherToken)
                .andExpect(jsonPath("$.viewCount").value(1));
        assertThat(jdbc.queryForObject(
                        "SELECT view_date FROM post_daily_view WHERE post_id = ? AND member_id = ?",
                        LocalDate.class,
                        id,
                        other))
                .isEqualTo(LocalDate.now(clock));

        advancePastKstMidnight();
        otherToken = login("other@example.com");
        send(get(POSTS + "/" + id), otherToken)
                .andExpect(jsonPath("$.viewCount").value(2));
        send(get(POSTS + "/" + id), otherToken)
                .andExpect(jsonPath("$.viewCount").value(2));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(DISTINCT view_date) FROM post_daily_view WHERE member_id = ?", Long.class, other))
                .isEqualTo(2);
        assertThat(count("post_daily_view")).isEqualTo(2);
    }

    @Test
    @DisplayName("비회원 조회: 쿠키가 없으면 발급하고 해시만 저장하며, 같은 쿠키는 같은 날 한 행이다")
    void guestView_cookieIssuedAndHashedOncePerDay() throws Exception {
        long id = insertPost(author, "제목", base);

        MvcResult first = mockMvc.perform(get(POSTS + "/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(1))
                .andReturn();
        String setCookie = first.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie)
                .startsWith(GuestViewCookie.NAME + "=")
                .contains("Path=/api/v1/posts")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Max-Age=86400");
        String guestId = first.getResponse().getCookie(GuestViewCookie.NAME).getValue();
        assertThat(UUID.fromString(guestId).version()).isEqualTo(4);

        byte[] stored = jdbc.queryForObject(
                "SELECT guest_hash FROM post_daily_view WHERE post_id = ? AND member_id IS NULL", byte[].class, id);
        assertThat(HexFormat.of().formatHex(stored)).isEqualTo(sha256Hex(guestId));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post_daily_view WHERE guest_hash = ?",
                        Long.class,
                        guestId.getBytes(StandardCharsets.UTF_8)))
                .as("원본 쿠키 값은 저장하지 않는다")
                .isZero();

        mockMvc.perform(get(POSTS + "/" + id).cookie(new Cookie(GuestViewCookie.NAME, guestId)))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.viewCount").value(1));
        // 대문자로 와도 같은 식별자로 정규화한다.
        mockMvc.perform(get(POSTS + "/" + id).cookie(new Cookie(GuestViewCookie.NAME, guestId.toUpperCase())))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.viewCount").value(1));

        // 쿠키 없는 다른 비회원은 새 식별자·새 행
        mockMvc.perform(get(POSTS + "/" + id))
                .andExpect(header().exists("Set-Cookie"))
                .andExpect(jsonPath("$.viewCount").value(2));

        advancePastKstMidnight();
        mockMvc.perform(get(POSTS + "/" + id).cookie(new Cookie(GuestViewCookie.NAME, guestId)))
                .andExpect(jsonPath("$.viewCount").value(3));
        send(get(POSTS + "?sort=viewCount,desc"), null)
                .andExpect(jsonPath("$.content[0].viewCount").value(3));
    }

    @Test
    @DisplayName("비회원 조회: 형식이 틀린 쿠키는 무시하고 새로 발급한다")
    void guestView_malformedCookieIsReplaced() throws Exception {
        long id = insertPost(author, "제목", base);
        for (String bad : List.of("abc", "00000000-0000-1000-8000-000000000000", "x".repeat(36))) {
            MvcResult result = mockMvc.perform(get(POSTS + "/" + id).cookie(new Cookie(GuestViewCookie.NAME, bad)))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(result.getResponse().getCookie(GuestViewCookie.NAME).getValue())
                    .isNotEqualTo(bad);
        }
        assertThat(count("post_daily_view")).isEqualTo(3);
    }

    @Test
    @DisplayName("조회 기록: 회원은 비회원 쿠키가 있어도 회원 행만 남기고, 삭제·없는 글과 거부된 토큰은 기록·쿠키 발급이 없다")
    void view_memberIgnoresGuestCookieAndFailuresRecordNothing() throws Exception {
        long id = insertPost(author, "제목", base);
        long deleted = insertPost(author, "삭제", base, base.plusMinutes(1));
        String guestId = UUID.randomUUID().toString();

        mockMvc.perform(get(POSTS + "/" + id)
                        .header("Authorization", "Bearer " + otherToken)
                        .cookie(new Cookie(GuestViewCookie.NAME, guestId)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view WHERE guest_hash IS NOT NULL", Long.class))
                .isZero();

        for (long missing : List.of(deleted, 999999L)) {
            mockMvc.perform(get(POSTS + "/" + missing))
                    .andExpect(status().isNotFound())
                    .andExpect(header().doesNotExist("Set-Cookie"));
            send(get(POSTS + "/" + missing), otherToken).andExpect(status().isNotFound());
        }
        mockMvc.perform(get(POSTS + "/" + id).header("Authorization", "Bearer nope"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"));
        send(get(POSTS), null).andExpect(status().isOk()).andExpect(header().doesNotExist("Set-Cookie"));

        assertThat(count("post_daily_view")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 조회: 같은 회원·같은 비회원 식별자의 동시 기록은 각각 한 행이다")
    void view_concurrentSameViewerIsOneRow() throws Exception {
        long id = insertPost(author, "제목", base);
        String guestId = UUID.randomUUID().toString();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                boolean member = i % 2 == 0;
                results.add(pool.submit(() -> {
                    start.await();
                    if (member) {
                        viewService.recordMemberView(id, other);
                    } else {
                        viewService.recordGuestView(id, guestId);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view WHERE member_id = ?", Long.class, other))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view WHERE guest_hash IS NOT NULL", Long.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("누적 조회수: 새 조회 행이 생길 때만 1 오르고, 글의 updated_at은 그대로이며, 기록을 지워도 줄지 않는다")
    void viewCount_incrementsOnlyForNewViewRow() {
        long id = insertPost(author, "제목", base);
        String guestId = UUID.randomUUID().toString();
        Object updatedAt = updatedAt(id);

        viewService.recordMemberView(id, other);
        viewService.recordMemberView(id, other);
        assertThat(viewCountColumn(id)).isEqualTo(1);
        viewService.recordGuestView(id, guestId);
        viewService.recordGuestView(id, guestId);
        assertThat(viewCountColumn(id)).isEqualTo(2);
        advancePastKstMidnight();
        viewService.recordMemberView(id, other);
        assertThat(viewCountColumn(id)).isEqualTo(3).isEqualTo(count("post_daily_view"));
        assertThat(updatedAt(id)).isEqualTo(updatedAt);

        jdbc.update("DELETE FROM post_daily_view");
        assertThat(viewCountColumn(id)).isEqualTo(3);
    }

    @Test
    @DisplayName("누적 조회수: 증가가 실패하면 조회 행도 남지 않는다(같은 트랜잭션)")
    void viewCount_failedIncrementRollsBackViewRow() {
        long id = insertPost(author, "제목", base);
        jdbc.update("UPDATE post SET view_count = ? WHERE id = ?", Long.MAX_VALUE, id);

        assertThatThrownBy(() -> viewService.recordMemberView(id, other)).isInstanceOf(DataAccessException.class);

        assertThat(count("post_daily_view")).isZero();
    }

    @Test
    @DisplayName("동시 조회: 여러 조회자가 같은 글을 겹쳐 봐도 모두 기록되고 누적 조회수는 기록 수와 같다")
    void view_concurrentDistinctViewersCountMatchesRows(CapturedOutput output) throws Exception {
        long id = insertPost(author, "제목", base);
        List<String> guests = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            guests.add(UUID.randomUUID().toString());
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int round = 0; round < 3; round++) {
                for (String guest : guests) {
                    results.add(pool.submit(() -> {
                        start.await();
                        viewService.recordGuestView(id, guest);
                        return null;
                    }));
                }
                for (long member : List.of(author, other, third)) {
                    results.add(pool.submit(() -> {
                        start.await();
                        viewService.recordMemberView(id, member);
                        return null;
                    }));
                }
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdownNow();
        }
        // 뒤 라운드가 앞에서 빠진 기록을 채울 수 있으므로, 잠금 충돌로 건너뛴 시도가 하나도 없었는지도 본다.
        assertThat(output).doesNotContain("post view was not recorded");
        assertThat(count("post_daily_view")).isEqualTo(19);
        assertThat(viewCountColumn(id)).isEqualTo(19);
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    private long viewCountColumn(long postId) {
        return jdbc.queryForObject("SELECT view_count FROM post WHERE id = ?", Long.class, postId);
    }

    private Object updatedAt(long postId) {
        return jdbc.queryForObject("SELECT updated_at FROM post WHERE id = ?", LocalDateTime.class, postId);
    }

    private void advancePastKstMidnight() {
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(ClockConfig.KST);
        ZonedDateTime nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(ClockConfig.KST);
        clock.advance(Duration.between(now, nextMidnight).plusSeconds(1));
    }

    private static String sha256Hex(String value) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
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

    private long insertPost(long memberId, String title, LocalDateTime createdAt) {
        return insertPost(memberId, title, createdAt, null);
    }

    private long insertPost(long memberId, String title, LocalDateTime createdAt, LocalDateTime deletedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", title);
        row.put("content", "내용");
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

    private void insertLike(long postId, long memberId) {
        jdbc.update("INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", postId, memberId, base);
    }
}
