package com.agrihungry.member;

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
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.member.mapper.FollowMapper;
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
import org.springframework.dao.CannotAcquireLockException;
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
 * M-12·M-13 교착 재시도를 실제 MySQL 트랜잭션으로 결정적으로 확인한다. M-12는 관계 INSERT와 FOLLOW 알림 INSERT를 실제로 실행한 <b>뒤</b>(유효 팔로워 수
 * 조회 시점) 교착 예외(MySQL 1213 원인을 가진 합성 예외)를 던져, 그 시도의 관계·알림이 함께 롤백되고 재시도가 새 트랜잭션에서 커밋된 상태를 다시 읽는지 본다. 같은
 * 트랜잭션을 재사용하거나 롤백이 없었다면 재시도 INSERT는 중복(409)이 되거나 알림이 두 건 남는다.
 *
 * <p>합성 예외는 InnoDB가 실제로 교착 희생자를 고르는 경로를 재현하지 않는다. 실제 경합 재현은 {@code FollowUnfollowRefollowRaceIntegrationTest}가 맡는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class FollowDeadlockRetryIntegrationTest {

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
    private FollowMapper follows;

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(3).truncatedTo(ChronoUnit.SECONDS);

    private long follower;
    private long target;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        follower = member("d-follower@example.com", "dfollower");
        target = member("d-target@example.com", "dtarget");
        token = login("d-follower@example.com");
    }

    @AfterEach
    void clean() {
        reset(follows);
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
        return new CannotAcquireLockException(
                "injected deadlock", new SQLException("Deadlock found when trying to get lock", "40001", 1213));
    }

    @Test
    @DisplayName("관계·알림 INSERT 뒤 교착이면 둘 다 롤백되고 새 트랜잭션 재시도가 201·관계 1행·FOLLOW 알림 1건(커밋된 관계 ID)이다")
    void follow_deadlockAfterInsertAndNotification_rolledBackAndRetriedOnce() throws Exception {
        AtomicInteger counts = new AtomicInteger();
        doAnswer(invocation -> {
                    // 이 시점에는 이번 시도의 관계와 FOLLOW 알림이 같은 트랜잭션 안에 있다.
                    Object real = callMapper(invocation);
                    if (counts.incrementAndGet() == 1) {
                        throw deadlock();
                    }
                    return real;
                })
                .when(follows)
                .countActiveFollowers(anyLong());

        MockHttpServletResponse response = send(post(path()));

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        assertThat((Integer) JsonPath.read(response.getContentAsString(), "$.followerCount"))
                .isEqualTo(1);
        assertThat(relations()).isEqualTo(1);
        assertThat(followNotifications()).isEqualTo(1);
        Long committedId = jdbc.queryForObject(
                "SELECT id FROM follow WHERE follower_id = ? AND following_id = ?", Long.class, follower, target);
        assertThat(jdbc.queryForObject(
                        "SELECT source_id FROM notification WHERE type = 'FOLLOW' AND recipient_id = ?",
                        Long.class,
                        target))
                .as("알림은 롤백된 시도가 아니라 커밋된 관계를 가리킨다")
                .isEqualTo(committedId);
        verify(follows, times(2)).insert(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("팔로우가 매번 교착이면 3회 뒤 500이고 관계·FOLLOW 알림이 하나도 남지 않는다(201을 주장하지 않음)")
    void follow_deadlockEveryAttempt_500AndNothingCommitted() throws Exception {
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(follows)
                .countActiveFollowers(anyLong());

        MockHttpServletResponse response = send(post(path()));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString()).contains("INTERNAL_ERROR");
        assertThat(relations()).isZero();
        assertThat(followNotifications()).isZero();
        verify(follows, times(3)).insert(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("DELETE 뒤 교착이면 그 DELETE는 롤백되고 재시도가 204·관계 0행이다")
    void unfollow_deadlockAfterDelete_rolledBackAndRetriedOnce() throws Exception {
        relation();
        AtomicInteger deletes = new AtomicInteger();
        doAnswer(invocation -> {
                    Object real = callMapper(invocation);
                    if (deletes.incrementAndGet() == 1) {
                        assertThat(real).isEqualTo(1);
                        throw deadlock();
                    }
                    return real;
                })
                .when(follows)
                .delete(anyLong(), anyLong());

        MockHttpServletResponse response = send(delete(path()));

        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(204);
        assertThat(relations()).isZero();
        assertThat(deletes).hasValue(2);
    }

    @Test
    @DisplayName("해제가 매번 교착이면 3회 뒤 500이고 관계는 그대로 남는다(204를 주장하지 않음)")
    void unfollow_deadlockEveryAttempt_500AndRowKept() throws Exception {
        relation();
        doAnswer(invocation -> {
                    callMapper(invocation);
                    throw deadlock();
                })
                .when(follows)
                .delete(anyLong(), anyLong());

        MockHttpServletResponse response = send(delete(path()));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(relations()).isEqualTo(1);
        verify(follows, times(3)).delete(anyLong(), anyLong());
    }

    private String path() {
        return "/api/v1/members/" + target + "/followers";
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token))
                .andReturn()
                .getResponse();
    }

    private long relations() {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow WHERE follower_id = ? AND following_id = ?", Long.class, follower, target);
        return total == null ? 0 : total;
    }

    private long followNotifications() {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE type = 'FOLLOW'", Long.class);
        return total == null ? 0 : total;
    }

    private void relation() {
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                follower,
                target,
                base,
                base);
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

    /** 매퍼(JDK 프록시)를 spy로 감싸면 추상 메서드의 실제 호출은 기본 응답(위임)으로 한다(docs/db/mybatis.md 11.8). */
    private static Object callMapper(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }
}
