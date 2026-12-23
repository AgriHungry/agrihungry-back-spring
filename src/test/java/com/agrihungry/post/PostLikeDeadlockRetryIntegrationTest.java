package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.post.mapper.PostLikeMapper;
import com.jayway.jsonpath.JsonPath;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * P-7·P-8 교착 재시도를 실제 MySQL 트랜잭션으로 결정적으로 확인한다. 실제 쓰기 SQL을 실행한 <b>뒤</b> 교착 예외(MySQL 1213 원인을 가진 합성 예외)를 던져, 그 시도의 쓰기가
 * 롤백되고 재시도가 새 트랜잭션에서 커밋된 상태를 다시 읽는지 본다. 같은 트랜잭션을 재사용하거나 롤백이 없었다면 재시도 INSERT는 중복(409), 재시도 DELETE는 0행(404)이
 * 된다. 실제 교착 경합 재현은 {@code PostEngagementCrossCheckIntegrationTest}가 맡는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PostLikeDeadlockRetryIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private PostLikeMapper likes;

    private final LocalDateTime base =
            LocalDateTime.now(ClockConfig.KST).minusDays(3).truncatedTo(ChronoUnit.SECONDS);

    private long postId;
    private long liker;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        long author = member("r-author@example.com", "rauthor");
        liker = member("r-liker@example.com", "rliker");
        postId = insertPost(author);
        token = login("r-liker@example.com");
    }

    @AfterEach
    void clean() {
        reset(likes);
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

    private static PessimisticLockingFailureException deadlock() {
        return new PessimisticLockingFailureException(
                "injected deadlock", new SQLException("Deadlock found when trying to get lock", "40001", 1213));
    }

    @Test
    @DisplayName("INSERT 뒤 교착이 나면 그 INSERT는 롤백되고 새 트랜잭션 재시도가 201·likeCount 1·한 행이다")
    void like_deadlockAfterInsert_rolledBackAndRetriedOnce() throws Exception {
        AtomicInteger counts = new AtomicInteger();
        doAnswer(invocation -> {
                    // 이 시점에는 이번 시도의 INSERT가 같은 트랜잭션 안에 있다.
                    Object real = callMapper(invocation);
                    if (counts.incrementAndGet() == 1) {
                        throw deadlock();
                    }
                    return real;
                })
                .when(likes)
                .count(anyLong());

        MockHttpServletResponse response = send(post(likesPath()));

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        assertThat((Integer) JsonPath.read(response.getContentAsString(), "$.likeCount"))
                .isEqualTo(1);
        assertThat(rows()).isEqualTo(1);
        verify(likes, times(2)).insert(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("좋아요가 매번 교착이면 3회 뒤 500이고 행이 생기지 않는다(201을 주장하지 않음)")
    void like_deadlockEveryAttempt_500AndNoRow() throws Exception {
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(likes)
                .count(anyLong());

        MockHttpServletResponse response = send(post(likesPath()));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString()).contains("INTERNAL_ERROR");
        assertThat(rows()).isZero();
        verify(likes, times(3)).insert(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("DELETE 뒤 교착이 나면 그 DELETE는 롤백되고 재시도가 204·행 0이다")
    void unlike_deadlockAfterDelete_rolledBackAndRetriedOnce() throws Exception {
        insertLike();
        AtomicInteger deletes = new AtomicInteger();
        doAnswer(invocation -> {
                    Object real = callMapper(invocation);
                    if (deletes.incrementAndGet() == 1) {
                        assertThat(real).isEqualTo(1);
                        throw deadlock();
                    }
                    return real;
                })
                .when(likes)
                .delete(anyLong(), anyLong());

        MockHttpServletResponse response = send(delete(likesPath()));

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(204);
        assertThat(rows()).isZero();
        assertThat(deletes).hasValue(2);
    }

    @Test
    @DisplayName("취소가 매번 교착이면 3회 뒤 500이고 좋아요 행은 그대로 남는다(204를 주장하지 않음)")
    void unlike_deadlockEveryAttempt_500AndRowKept() throws Exception {
        insertLike();
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(likes)
                .delete(anyLong(), anyLong());

        MockHttpServletResponse response = send(delete(likesPath()));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(rows()).isEqualTo(1);
        verify(likes, times(3)).delete(anyLong(), anyLong());
    }

    /** 매퍼 spy는 인터페이스 프록시라 {@code callRealMethod()}를 쓸 수 없다. 실제 매퍼에 위임하는 spy의 기본 응답으로 넘긴다. */
    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }

    private String likesPath() {
        return "/api/v1/posts/" + postId + "/likes";
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token))
                .andReturn()
                .getResponse();
    }

    private long rows() {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM post_like WHERE post_id = ? AND member_id = ?", Long.class, postId, liker);
        return total == null ? 0 : total;
    }

    private void insertLike() {
        jdbc.update("INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", postId, liker, base);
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

    private long insertPost(long memberId) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "retry");
        row.put("content", "내용");
        row.put("created_at", base);
        row.put("updated_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("post")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
