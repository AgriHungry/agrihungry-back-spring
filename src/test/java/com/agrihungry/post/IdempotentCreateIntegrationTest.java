package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.global.config.ClockConfig;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 새 글·새 댓글의 {@code Idempotency-Key}(SCRUM-176)를 실제 MySQL·Redis로 검증한다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.post-image.public-base-url=https://api.example.test",
            "app.community.image-base-url=https://img.example.test"
        })
class IdempotentCreateIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String POSTS = "/api/v1/posts";
    private static final String HEADER = "Idempotency-Key";
    private static final String POST_BODY = "{\"category\":\"FREE\",\"title\":\"제목\",\"content\":\"본문\"}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private long author;
    private long follower;
    private long admin;
    private String authorToken;
    private String followerToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        author = member("author@example.com", "author1");
        follower = member("follower@example.com", "follow1");
        admin = member("admin@example.com", "admin11");
        authorToken = login("author@example.com");
        followerToken = login("follower@example.com");
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                follower,
                author,
                now(),
                now());
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "post_image_cleanup",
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
    @DisplayName("글: 사진이 있어도 다시 보내면 201·같은 Location·같은 postId이고 글·첨부·알림은 한 번, 본문이 달라도 처음 것이 남는다")
    void post_replay() throws Exception {
        long image = temporaryImage(author);
        String body = "{\"category\":\"FREE\",\"title\":\"제목\",\"content\":\"본문\",\"imageIds\":[" + image + "]}";

        MockHttpServletResponse first = send(POSTS, authorToken, "key-1", body);
        MockHttpServletResponse second = send(POSTS, authorToken, "key-1", body);
        MockHttpServletResponse changed = send(POSTS, authorToken, "key-1", POST_BODY.replace("제목", "다른 제목"));

        long postId = id(first, "$.postId");
        for (MockHttpServletResponse response : List.of(first, second, changed)) {
            assertThat(response.getStatus()).isEqualTo(201);
            assertThat(response.getHeader("Location")).isEqualTo(POSTS + "/" + postId);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
            assertThat(id(response, "$.postId")).isEqualTo(postId);
            assertThat((String) JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.title"))
                    .isEqualTo("제목");
        }
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM post_image WHERE post_id = ?", postId))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM notification WHERE type = 'FOLLOWING_POST' AND recipient_id = ?",
                        follower))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("댓글: 다시 보내면 같은 commentId이고 댓글·언급·MENTION·COMMENT 알림은 한 번만 생긴다")
    void comment_replay() throws Exception {
        long postId = id(send(POSTS, authorToken, null, POST_BODY), "$.postId");
        String body = "{\"content\":\"댓글\",\"mentionMemberIds\":[" + admin + "]}";

        MockHttpServletResponse first = send(comments(postId), followerToken, "key-1", body);
        MockHttpServletResponse second = send(comments(postId), followerToken, "key-1", body);

        long commentId = id(first, "$.commentId");
        for (MockHttpServletResponse response : List.of(first, second)) {
            assertThat(response.getStatus()).isEqualTo(201);
            assertThat(response.getHeader("Location")).isEqualTo(comments(postId) + "/" + commentId);
            assertThat(id(response, "$.commentId")).isEqualTo(commentId);
        }
        assertThat(count("SELECT COUNT(*) FROM comment")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment_mention")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'MENTION' AND recipient_id = ?", admin))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'COMMENT' AND recipient_id = ?", author))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("키 없는 두 요청은 각각 저장하고, 키는 회원별·글/댓글별·대소문자별이다")
    void keyScope() throws Exception {
        long first = id(send(POSTS, authorToken, null, POST_BODY), "$.postId");
        assertThat(id(send(POSTS, authorToken, null, POST_BODY), "$.postId")).isNotEqualTo(first);
        assertThat(count("SELECT COUNT(*) FROM post WHERE idempotency_key IS NULL"))
                .isEqualTo(2);

        long mine = id(send(POSTS, authorToken, "same", POST_BODY), "$.postId");
        assertThat(id(send(POSTS, followerToken, "same", POST_BODY), "$.postId"))
                .isNotEqualTo(mine);
        assertThat(id(send(POSTS, authorToken, "SAME", POST_BODY), "$.postId")).isNotEqualTo(mine);
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(5);

        String body = "{\"content\":\"댓글\"}";
        assertThat(send(comments(mine), authorToken, "same", body).getStatus()).isEqualTo(201);
        assertThat(send(comments(mine), followerToken, "same", body).getStatus())
                .isEqualTo(201);
        send(comments(mine), authorToken, null, body);
        send(comments(mine), authorToken, null, body);
        assertThat(count("SELECT COUNT(*) FROM comment")).isEqualTo(4);
    }

    @Test
    @DisplayName("형식이 어긋난 키는 400 INVALID_INPUT(Idempotency-Key)이고 아무것도 저장하지 않는다")
    void invalidKey() throws Exception {
        long postId = id(send(POSTS, authorToken, null, POST_BODY), "$.postId");
        for (String bad : List.of("", "a b", "a.b", "k".repeat(65))) {
            for (MockHttpServletResponse response : List.of(
                    send(POSTS, authorToken, bad, POST_BODY),
                    send(comments(postId), authorToken, bad, "{\"content\":\"댓글\"}"))) {
                assertError(response, 400, "INVALID_INPUT");
                assertThat((String)
                                JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.errors[0].field"))
                        .isEqualTo(HEADER);
            }
        }
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment")).isZero();
        assertThat(send(POSTS, authorToken, "k".repeat(64), POST_BODY).getStatus())
                .isEqualTo(201);
    }

    @Test
    @DisplayName("삭제 뒤 같은 키는 없음 오류이고, 다른 게시글에 쓴 댓글 키는 400이며, 아무것도 새로 만들지 않는다")
    void deletedAndOtherPost() throws Exception {
        long postId = id(send(POSTS, authorToken, "p", POST_BODY), "$.postId");
        long otherPost = id(send(POSTS, authorToken, null, POST_BODY), "$.postId");
        String body = "{\"content\":\"댓글\"}";
        long commentId = id(send(comments(postId), authorToken, "c", body), "$.commentId");

        assertError(send(comments(otherPost), authorToken, "c", body), 400, "INVALID_INPUT");

        remove(comments(postId) + "/" + commentId);
        assertError(send(comments(postId), authorToken, "c", body), 404, "COMMENT_NOT_FOUND");

        remove(POSTS + "/" + postId);
        assertError(send(POSTS, authorToken, "p", POST_BODY), 404, "POST_NOT_FOUND");
        assertError(send(comments(postId), authorToken, "c", body), 404, "POST_NOT_FOUND");
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM comment")).isEqualTo(1);
    }

    @Test
    @DisplayName("동시 글 작성: 같은 키 두 요청이 모두 키 조회를 지나 INSERT에서 겹쳐도 글·알림은 하나이고 둘 다 201·같은 ID")
    void post_concurrent() throws Exception {
        List<MockHttpServletResponse> responses =
                overlapping("post", author, "race", () -> send(POSTS, authorToken, "race", POST_BODY));

        assertSameCreated(responses, "$.postId");
        assertThat(count("SELECT COUNT(*) FROM post")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'FOLLOWING_POST'"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("동시 댓글 작성: 같은 키 두 요청이 INSERT에서 겹쳐도 댓글·언급·알림은 하나이고 둘 다 201·같은 ID")
    void comment_concurrent() throws Exception {
        long postId = id(send(POSTS, authorToken, null, POST_BODY), "$.postId");
        String body = "{\"content\":\"댓글\",\"mentionMemberIds\":[" + admin + "]}";

        List<MockHttpServletResponse> responses =
                overlapping("comment", follower, "race", () -> send(comments(postId), followerToken, "race", body));

        assertSameCreated(responses, "$.commentId");
        assertThat(count("SELECT COUNT(*) FROM comment")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM comment_mention")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE source_type = 'COMMENT'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("CORS 사전 요청은 Idempotency-Key 요청 헤더를 허용한다")
    void corsPreflight() throws Exception {
        for (String path : List.of(POSTS, comments(1))) {
            mockMvc.perform(options(path)
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "POST")
                            .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                    .andExpect(header().string(
                                    "Access-Control-Allow-Headers",
                                    org.hamcrest.Matchers.containsString("idempotency-key")));
        }
    }

    private interface Request {
        MockHttpServletResponse send() throws Exception;
    }

    /**
     * 키의 유일 인덱스에 갭 잠금을 걸어 두 요청의 키 조회(잠금 없음)는 "없음"으로 지나가고 INSERT에서 멈추게 한 뒤, 둘 다 멈춘 것을 확인하고 풀어 준다.
     */
    private List<MockHttpServletResponse> overlapping(String table, long memberId, String key, Request request)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForList(
                        "SELECT id FROM " + table + " FORCE INDEX (uk_" + table + "_member_idempotency_key)"
                                + " WHERE member_id = ? AND idempotency_key = ? FOR UPDATE",
                        memberId,
                        key);
                futures.add(executor.submit(request::send));
                futures.add(executor.submit(request::send));
                awaitBlockedInserts(table);
            });
            List<MockHttpServletResponse> responses = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }

    private void awaitBlockedInserts(String table) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (count(
                        "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE INFO LIKE ?",
                        "INSERT INTO " + table + " (%")
                < 2) {
            assertThat(System.nanoTime()).as("두 INSERT가 잠금에서 기다린다").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    private void assertSameCreated(List<MockHttpServletResponse> responses, String idPath) throws Exception {
        for (MockHttpServletResponse response : responses) {
            assertThat(response.getStatus()).isEqualTo(201);
        }
        assertThat(id(responses.get(0), idPath)).isEqualTo(id(responses.get(1), idPath));
    }

    private MockHttpServletResponse send(String path, String token, String key, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (key != null) {
            request.header(HEADER, key);
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        return response;
    }

    private void remove(String path) throws Exception {
        mockMvc.perform(delete(path).header("Authorization", "Bearer " + authorToken))
                .andExpect(status().isNoContent());
    }

    private static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat((String) JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.code"))
                .isEqualTo(code);
    }

    private static long id(MockHttpServletResponse response, String path) throws Exception {
        return ((Number) JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), path)).longValue();
    }

    private static String comments(long postId) {
        return POSTS + "/" + postId + "/comments";
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ClockConfig.KST).truncatedTo(ChronoUnit.SECONDS);
    }

    private long temporaryImage(long memberId) {
        jdbc.update(
                "INSERT INTO post_image (member_id, object_key, storage, content_type, byte_size, expires_at, created_at)"
                        + " VALUES (?, 'posts/idempotent.png', 'PRIVATE', 'image/png', 10, ?, ?)",
                memberId,
                now().plusHours(1),
                now());
        return count("SELECT id FROM post_image WHERE object_key = 'posts/idempotent.png'");
    }

    private long member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'USER', 'ACTIVE', ?, ?)",
                email,
                passwordEncoder.encode(PASSWORD),
                nickname,
                now(),
                now());
        return count("SELECT id FROM member WHERE email = ?", email);
    }

    private String login(String email) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse();
        return JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$.accessToken");
    }
}
