package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.post.view.GuestViewCookie;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-64(W19-B) 독립 교차 검증. SCRUM-63 {@code PostEngagementIntegrationTest}가 다루지 않은 조건만 추가한다.
 *
 * <ul>
 *   <li>같은 회원의 좋아요 취소와 재좋아요가 겹치는 HTTP 경합에서 500 없이 201/204/409/404만 나오고 행 수가 결과와 맞는지
 *   <li>서로 다른 회원의 동시 좋아요가 모두 성공하고 P-1·P-2·M-7·M-8 공개 집계가 같은지
 *   <li>같은 비회원 쿠키·같은 회원 토큰의 동시 HTTP 상세 요청이 모두 200이고 식별자별 중복 행이 없으며, 순차 조회 뒤 한 행·viewCount로
 *       수렴하는지(잠금 실패 시 기록을 건너뛰는 계약 때문에 동시 응답마다 포함 여부는 단언하지 않는다)
 *   <li>KST 자정 직전(23:59:59.999999)·자정(00:00:00.000000) 마이크로초 경계
 *   <li>삭제 글이 섞인 상태에서 조회순·좋아요순 정렬과 P-1·M-8·M-7 개수 정의 일치
 * </ul>
 *
 * 미결 정책(D10 본인 조회, 비회원→로그인 중복 제거, 쿠키 자정 만료, 보관 기간)은 고정하지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PostEngagementCrossCheckIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String POSTS = "/api/v1/posts";
    private static final SecureRandom RANDOM = new SecureRandom();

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
            LocalDateTime.now(ClockConfig.KST).minusDays(10).truncatedTo(ChronoUnit.SECONDS);

    private long author;
    private long viewer;

    @BeforeEach
    void setUp() {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        author = member("x-author@example.com", "xauthor");
        viewer = member("x-viewer@example.com", "xviewer");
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
    // 좋아요 경합
    // =====================================================================================

    @Test
    @DisplayName("같은 회원의 취소 1건과 좋아요 3건이 겹쳐도 500이 없고 201/204/409/404 결과와 남은 행 수가 맞는다")
    void like_concurrentUnlikeAndRelikeSameMember_noServerErrorAndRowsMatchOutcomes() throws Exception {
        long id = insertPost(author, "경합", base);
        String token = login("x-viewer@example.com");
        int rounds = 15;
        List<String> unexpected = new ArrayList<>();
        for (int round = 0; round < rounds; round++) {
            jdbc.update("DELETE FROM post_like");
            insertLike(id, viewer);
            List<Callable<MockHttpServletResponse>> calls = new ArrayList<>();
            calls.add(() -> send(delete(POSTS + "/" + id + "/likes"), token));
            for (int i = 0; i < 3; i++) {
                calls.add(() -> send(post(POSTS + "/" + id + "/likes"), token));
            }
            List<MockHttpServletResponse> responses = runConcurrently(calls);

            int unliked = 0;
            int liked = 0;
            for (MockHttpServletResponse response : responses) {
                int code = response.getStatus();
                String body = response.getContentAsString();
                switch (code) {
                    case 204 -> unliked++;
                    case 201 -> liked++;
                    case 409 -> assertThat(body).contains("ALREADY_LIKED");
                    case 404 -> assertThat(body).contains("LIKE_NOT_FOUND");
                    default -> unexpected.add("round " + round + ": " + code + " " + body);
                }
            }
            long rows = count("post_like");
            if (unexpected.isEmpty()) {
                assertThat(rows).as("round %d rows", round).isEqualTo(1 - unliked + liked);
                assertThat(rows).as("round %d unique", round).isBetween(0L, 1L);
            }
        }
        assertThat(unexpected).as("경합 중 201/204/409/404 이외의 응답(교착 등 500)").isEmpty();
    }

    @Test
    @DisplayName("서로 다른 회원 8명의 동시 좋아요는 모두 201이고 P-2·P-1·M-8 likeCount와 M-7 receivedLikeCount가 8이다")
    void like_concurrentDistinctMembers_allCreatedAndPublicTotalsAgree() throws Exception {
        long id = insertPost(author, "인기", base);
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            member("x-liker" + i + "@example.com", "xliker" + i);
            tokens.add(login("x-liker" + i + "@example.com"));
        }
        List<Callable<MockHttpServletResponse>> calls = new ArrayList<>();
        for (String token : tokens) {
            calls.add(() -> send(post(POSTS + "/" + id + "/likes"), token));
        }
        for (MockHttpServletResponse response : runConcurrently(calls)) {
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
            int likeCount = JsonPath.read(response.getContentAsString(), "$.likeCount");
            assertThat(likeCount).isBetween(1, 8);
        }

        assertThat(count("post_like")).isEqualTo(8);
        assertThat(intAt(send(get(POSTS + "/" + id), null), "$.likeCount")).isEqualTo(8);
        assertThat(intAt(send(get(POSTS + "?sort=likeCount,desc"), null), "$.content[0].likeCount"))
                .isEqualTo(8);
        assertThat(intAt(send(get("/api/v1/members/" + author + "/posts"), null), "$.content[0].likeCount"))
                .isEqualTo(8);
        assertThat(intAt(send(get("/api/v1/members/" + author), null), "$.receivedLikeCount"))
                .isEqualTo(8);
    }

    // =====================================================================================
    // 일별 조회 경합·KST 경계
    // =====================================================================================

    @Test
    @DisplayName("같은 비회원 쿠키·같은 회원 토큰의 동시 상세 요청은 모두 200이고 식별자별 행이 1개를 넘지 않으며, 이어진 순차 조회 뒤 각각 한 행으로 수렴한다")
    void detail_concurrentSameViewerOverHttp_noDuplicateRowsAndConvergesAfterSequentialRead() throws Exception {
        // PostViewService는 잠금 실패 시 조회 기록만 건너뛴다(문서화된 계약). 그래서 동시 응답 각각에 이번 조회가
        // 포함된다고 단언하지 않고, 성공 응답·중복 행 없음·순차 조회 뒤 개수 일치만 확인한다.
        long id = insertPost(author, "조회", base);
        String guestId = UUID.randomUUID().toString();
        String token = login("x-viewer@example.com");
        int threads = 8;

        List<Callable<MockHttpServletResponse>> guests = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            guests.add(() -> guestDetail(id, guestId));
        }
        for (MockHttpServletResponse response : runConcurrently(guests)) {
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
            assertThat(response.getHeader("Set-Cookie")).isNull();
            assertThat(intAt(response, "$.viewCount")).isBetween(0L, 1L);
        }
        assertThat(guestRows(id)).as("동시 비회원 요청 뒤 중복 행 없음").isBetween(0L, 1L);

        // 경합 없는 순차 조회: 행이 없었다면 여기서 기록되고, 있었다면 새 행을 만들지 않는다.
        MockHttpServletResponse guestSequential = guestDetail(id, guestId);
        assertThat(guestSequential.getStatus()).isEqualTo(200);
        assertThat(guestRows(id)).isEqualTo(1);
        assertThat(intAt(guestSequential, "$.viewCount")).isEqualTo(1);

        List<Callable<MockHttpServletResponse>> members = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            members.add(() -> send(get(POSTS + "/" + id), token));
        }
        for (MockHttpServletResponse response : runConcurrently(members)) {
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
            assertThat(intAt(response, "$.viewCount")).isBetween(1L, 2L);
        }
        assertThat(memberRows(id)).as("동시 회원 요청 뒤 중복 행 없음").isBetween(0L, 1L);

        MockHttpServletResponse memberSequential = send(get(POSTS + "/" + id), token);
        assertThat(memberSequential.getStatus()).isEqualTo(200);
        assertThat(memberRows(id)).isEqualTo(1);
        assertThat(guestRows(id)).isEqualTo(1);
        assertThat(count("post_daily_view")).isEqualTo(2);
        assertThat(intAt(memberSequential, "$.viewCount")).isEqualTo(2);
    }

    @Test
    @DisplayName("KST 23:59:59.999999와 00:00:00.000000은 다른 날짜 행이고, 자정 이후 반복 조회는 새 행을 만들지 않는다")
    void view_exactKstMidnightMicrosecondBoundary() throws Exception {
        long id = insertPost(author, "경계", base);
        String guestId = UUID.randomUUID().toString();
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(ClockConfig.KST);
        ZonedDateTime midnight = now.toLocalDate().plusDays(1).atStartOfDay(ClockConfig.KST);
        ZonedDateTime lastMicro = midnight.minus(1, ChronoUnit.MICROS);
        LocalDate day = lastMicro.toLocalDate();
        clock.advance(Duration.between(now, lastMicro));
        String token = login("x-viewer@example.com");

        send(get(POSTS + "/" + id), token);
        guestView(id, guestId);
        clock.advance(Duration.of(1, ChronoUnit.MICROS));
        send(get(POSTS + "/" + id), token);
        guestView(id, guestId);
        clock.advance(Duration.ofSeconds(1));
        assertThat(intAt(send(get(POSTS + "/" + id), token), "$.viewCount")).isEqualTo(4);
        assertThat(intAt(guestView(id, guestId), "$.viewCount")).isEqualTo(4);

        assertThat(jdbc.queryForList(
                        "SELECT view_date FROM post_daily_view WHERE member_id = ? ORDER BY view_date",
                        LocalDate.class,
                        viewer))
                .containsExactly(day, day.plusDays(1));
        assertThat(jdbc.queryForList(
                        "SELECT view_date FROM post_daily_view WHERE guest_hash IS NOT NULL ORDER BY view_date",
                        LocalDate.class))
                .containsExactly(day, day.plusDays(1));
        assertThat(jdbc.queryForObject(
                        "SELECT MAX(created_at) FROM post_daily_view WHERE view_date = ?", LocalDateTime.class, day))
                .isEqualTo(lastMicro.toLocalDateTime());
    }

    // =====================================================================================
    // 공개 집계·정렬
    // =====================================================================================

    @Test
    @DisplayName("삭제 글이 섞여도 조회순·좋아요순은 개수 내림차순·최신순 동률이고 P-1·M-8·M-7 개수가 DB 행 수와 같다")
    void totals_sortAndCountsConsistentAcrossListProfileAndDb() throws Exception {
        long older = insertPost(author, "older", base); // 조회 3, 좋아요 1
        long middle = insertPost(author, "middle", base.plusMinutes(1)); // 조회 1, 좋아요 3
        long newer = insertPost(author, "newer", base.plusMinutes(2)); // 조회 3, 좋아요 3
        long deleted = insertPost(author, "deleted", base.plusMinutes(3), base.plusMinutes(4)); // 조회 5, 좋아요 4
        List<Long> likers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            likers.add(member("x-l" + i + "@example.com", "xl" + i));
        }
        seed(older, 3, likers.subList(0, 1));
        seed(middle, 1, likers.subList(0, 3));
        seed(newer, 3, likers.subList(0, 3));
        seed(deleted, 5, likers);

        assertThat(ids(send(get(POSTS + "?sort=viewCount,desc"), null))).containsExactly(newer, older, middle);
        assertThat(ids(send(get(POSTS + "?sort=likeCount,desc"), null))).containsExactly(newer, middle, older);
        // 페이지를 나눠도 같은 순서다.
        List<Long> paged = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            paged.addAll(ids(send(get(POSTS + "?sort=viewCount,desc&size=1&page=" + page), null)));
        }
        assertThat(paged).containsExactly(newer, older, middle);

        MockHttpServletResponse list = send(get(POSTS), null);
        MockHttpServletResponse profilePosts = send(get("/api/v1/members/" + author + "/posts"), null);
        long likeSum = 0;
        for (long id : List.of(older, middle, newer)) {
            long views = jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view WHERE post_id = ?", Long.class, id);
            long likes = jdbc.queryForObject("SELECT COUNT(*) FROM post_like WHERE post_id = ?", Long.class, id);
            likeSum += likes;
            for (MockHttpServletResponse response : List.of(list, profilePosts)) {
                assertThat(intAt(response, "$.content[?(@.postId == " + id + ")].viewCount"))
                        .isEqualTo(views);
                assertThat(intAt(response, "$.content[?(@.postId == " + id + ")].likeCount"))
                        .isEqualTo(likes);
            }
        }
        assertThat(intAt(send(get("/api/v1/members/" + author), null), "$.receivedLikeCount"))
                .isEqualTo(likeSum)
                .isEqualTo(7);
        assertThat(intAt(send(get("/api/v1/members/" + author), null), "$.postCount"))
                .isEqualTo(3);
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    private List<MockHttpServletResponse> runConcurrently(List<Callable<MockHttpServletResponse>> calls)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (Callable<MockHttpServletResponse> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<MockHttpServletResponse> responses = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get(60, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private MockHttpServletResponse guestView(long postId, String guestId) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(
                        get(POSTS + "/" + postId).cookie(new Cookie(GuestViewCookie.NAME, guestId)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse();
        return response;
    }

    private MockHttpServletResponse guestDetail(long postId, String guestId) throws Exception {
        return mockMvc.perform(get(POSTS + "/" + postId).cookie(new Cookie(GuestViewCookie.NAME, guestId)))
                .andReturn()
                .getResponse();
    }

    private long guestRows(long postId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM post_daily_view WHERE post_id = ? AND guest_hash IS NOT NULL",
                Long.class,
                postId);
    }

    private long memberRows(long postId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM post_daily_view WHERE post_id = ? AND member_id = ?", Long.class, postId, viewer);
    }

    private static long intAt(MockHttpServletResponse response, String path) throws Exception {
        Object value = JsonPath.read(response.getContentAsString(), path);
        if (value instanceof List<?> list) {
            assertThat(list).as(path).hasSize(1);
            value = list.get(0);
        }
        return ((Number) value).longValue();
    }

    private static List<Long> ids(MockHttpServletResponse response) throws Exception {
        List<Number> ids = JsonPath.read(response.getContentAsString(), "$.content[*].postId");
        return ids.stream().map(Number::longValue).toList();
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

    /** 조회 행(서로 다른 합성 비회원 해시)과 좋아요 행을 직접 넣는다. */
    private void seed(long postId, int views, List<Long> likers) {
        for (int i = 0; i < views; i++) {
            byte[] hash = new byte[32];
            RANDOM.nextBytes(hash);
            jdbc.update(
                    "INSERT INTO post_daily_view (post_id, view_date, member_id, guest_hash, created_at)"
                            + " VALUES (?, ?, NULL, ?, ?)",
                    postId,
                    base.toLocalDate(),
                    hash,
                    base);
            jdbc.update("UPDATE post SET view_count = view_count + 1 WHERE id = ?", postId);
        }
        for (long liker : likers) {
            insertLike(postId, liker);
        }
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
