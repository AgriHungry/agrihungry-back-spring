package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * SCRUM-37 인수 검토: 같은 회원의 M-13 해제와 M-12 재팔로우가 겹치는 HTTP 경합 탐침.
 *
 * <p>SCRUM-64에서 같은 구조(회원 {@code FOR SHARE} → 유일 키 관계 INSERT/DELETE)의 P-7·P-8이 이 경합에서 InnoDB 교착(1213)으로 500을
 * 냈고 {@code DeadlockRetryTransaction}으로 고쳤다(docs/verification/SCRUM-64-engagement-verification.md §6). 이 탐침은 CI 실행
 * 46792159547에서 {@code FollowService.follow}의 {@code INSERT INTO follow} 교착(1213) 3건이 500이 되는 것을 잡았고, 이후 팔로우·해제도 같은
 * 재시도 실행기를 쓴다. 회귀 테스트로 그대로 둔다: 결과가 201/204/409/404뿐이고 남은 행 수·FOLLOW 알림 수가 결과와 맞는지 본다.
 *
 * <p>비결정적 경합 테스트다. 실패만으로 교착을 증명하지 않으며(로그의 {@code Deadlock found}로 확인), 통과도 교착이 없다는 증명이 아니다. 로컬에서는
 * Docker가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class FollowUnfollowRefollowRaceIntegrationTest {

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

    private final LocalDateTime base =
            LocalDateTime.now(JpaAuditingConfig.KST).minusDays(5).truncatedTo(ChronoUnit.SECONDS);

    @BeforeEach
    void setUp() {
        clean();
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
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

    @Test
    @DisplayName("같은 회원의 해제 1건과 재팔로우 3건이 겹쳐도 500이 없고 201/204/409/404 결과와 남은 관계·FOLLOW 알림 수가 맞는다")
    void unfollowAndRefollowSameMember_noServerErrorAndRowsMatchOutcomes() throws Exception {
        long follower = member("r-follower@example.com", "rfollower");
        long target = member("r-target@example.com", "rtarget");
        String token = login("r-follower@example.com");
        String url = "/api/v1/members/" + target + "/followers";
        int rounds = 15;
        List<String> unexpected = new ArrayList<>();
        for (int round = 0; round < rounds; round++) {
            jdbc.update("DELETE FROM notification");
            jdbc.update("DELETE FROM follow");
            relation(follower, target, base);
            List<Callable<MockHttpServletResponse>> calls = new ArrayList<>();
            calls.add(() -> send(delete(url), token));
            for (int i = 0; i < 3; i++) {
                calls.add(() -> send(post(url), token));
            }

            int unfollowed = 0;
            int followed = 0;
            for (MockHttpServletResponse response : runConcurrently(calls)) {
                int code = response.getStatus();
                String body = response.getContentAsString();
                switch (code) {
                    case 204 -> unfollowed++;
                    case 201 -> followed++;
                    case 409 -> assertThat(body).contains("ALREADY_FOLLOWING");
                    case 404 -> assertThat(body).contains("NOT_FOLLOWING");
                    default -> unexpected.add("round " + round + ": " + code + " " + body);
                }
            }
            if (unexpected.isEmpty()) {
                long rows = count("SELECT COUNT(*) FROM follow");
                assertThat(rows).as("round %d rows", round).isEqualTo(1 - unfollowed + followed);
                assertThat(rows).as("round %d unique", round).isBetween(0L, 1L);
                assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'FOLLOW'"))
                        .as("round %d FOLLOW notifications", round)
                        .isEqualTo(followed);
            }
        }
        assertThat(unexpected).as("경합 중 201/204/409/404 이외의 응답(교착 등 500)").isEmpty();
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
        request.header("Authorization", "Bearer " + token);
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private long count(String sql) {
        Long total = jdbc.queryForObject(sql, Long.class);
        return total == null ? 0 : total;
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

    private void relation(long follower, long following, LocalDateTime createdAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("follower_id", follower);
        row.put("following_id", following);
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        new SimpleJdbcInsert(jdbc).withTableName("follow").execute(row);
    }
}
