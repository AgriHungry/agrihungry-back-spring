package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.RedisFaultProxy;
import com.agrihungry.auth.support.RedisFaultProxy.Fault;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * SCRUM-23: A-5 재발급 중 Redis 장애의 응답 코드와 시간. 앱의 Redis 설정은 {@code application.yml} 그대로 두고 접속 대상만 장애 중계({@link RedisFaultProxy})로
 * 바꾼다. FE는 재발급을 8초에 포기하므로 BE의 답은 그 전에 와야 한다. Redis 상태는 중계를 거치지 않고 컨테이너 안에서 직접 읽는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(RefreshRedisOutageIntegrationTest.ProxiedStores.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class RefreshRedisOutageIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(RefreshRedisOutageIntegrationTest.class);

    /** FE의 재발급 제한 시간. */
    private static final Duration FE_LIMIT = Duration.ofSeconds(8);

    /** Redis 대기가 한 번인 경로의 상한(명령 제한 2초 + 여유). */
    private static final Duration ONE_WAIT_LIMIT = Duration.ofSeconds(5);

    private static final String EMAIL = "outage@example.com";
    private static final String PASSWORD = "correct-horse-1";
    private static final String COOKIE = "refresh_token";

    /** 회전 스크립트의 키에는 있고 조회 스크립트의 키에는 없는 표식. */
    private static final String ROTATE_MARKER = ":used";

    @TestConfiguration(proxyBeanMethods = false)
    static class ProxiedStores {

        @Bean
        @ServiceConnection
        MySQLContainer mysqlContainer() {
            return new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                    .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
                    .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci");
        }

        /** {@code @ServiceConnection}을 붙이지 않는다. 앱은 중계로만 접속한다. */
        @Bean
        GenericContainer<?> proxiedRedis() {
            return new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
        }

        @Bean(destroyMethod = "close")
        RedisFaultProxy redisProxy(@Qualifier("proxiedRedis") GenericContainer<?> redis) throws IOException {
            redis.start();
            return new RedisFaultProxy(redis.getHost(), redis.getMappedPort(6379));
        }

        @Bean
        DynamicPropertyRegistrar redisThroughProxy(RedisFaultProxy proxy) {
            return registry -> {
                registry.add("spring.data.redis.host", proxy::host);
                registry.add("spring.data.redis.port", proxy::port);
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RedisFaultProxy proxy;

    @Autowired
    private LettuceConnectionFactory connectionFactory;

    @Autowired
    @Qualifier("proxiedRedis")
    private GenericContainer<?> redis;

    private record Answer(int status, String code, String refresh, boolean setCookie, Duration elapsed) {
        String sid() {
            return refresh.substring(0, 36);
        }
    }

    /** 로그인하고 한 번 재발급해 스크립트를 Redis에 올린 상태의 refresh 토큰. */
    private String refreshToken;

    @BeforeEach
    void setUp() throws Exception {
        proxy.restore();
        awaitRedis();
        redisCli("FLUSHDB");
        deleteMembers();
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, '장애시험', 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                EMAIL,
                passwordEncoder.encode(PASSWORD));
        Answer login =
                send("/api/v1/auth/login", "{\"email\":\"" + EMAIL + "\",\"password\":\"" + PASSWORD + "\"}", null);
        assertThat(login.status()).isEqualTo(200);
        Answer warm = refresh(login.refresh());
        assertThat(warm.status()).isEqualTo(200);
        refreshToken = warm.refresh();
    }

    @AfterEach
    void tearDown() throws Exception {
        proxy.restore();
        deleteMembers();
    }

    @Test
    @DisplayName("Redis가 응답하지 않으면 FE 제한 전에 503 AUTH_STATE_UNAVAILABLE이고, 복구 뒤 같은 쿠키로 재발급된다")
    void hungRedis_isStateUnavailableWithinFeLimit() throws Exception {
        String before = currentHash(refreshToken);

        proxy.stall();
        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_STATE_UNAVAILABLE", ONE_WAIT_LIMIT, "hung");
        proxy.restore();
        awaitRedis();
        assertThat(currentHash(refreshToken)).isEqualTo(before);
        assertThat(refresh(refreshToken).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("Redis가 내려가 있으면 FE 제한 전에 503 AUTH_STATE_UNAVAILABLE이고, 재연결 뒤 같은 쿠키로 재발급된다")
    void stoppedRedis_isStateUnavailableWithinFeLimit() throws Exception {
        String before = currentHash(refreshToken);

        proxy.down();
        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_STATE_UNAVAILABLE", ONE_WAIT_LIMIT, "stopped");
        proxy.restore();
        assertThat(currentHash(refreshToken)).isEqualTo(before);
        awaitRedis();
        assertThat(refresh(refreshToken).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("앱의 Redis 연결이 아직 없을 때 Redis가 응답하지 않아도 FE 제한 전에 503 AUTH_STATE_UNAVAILABLE이다")
    void hungRedisWithoutConnection_isStateUnavailableWithinFeLimit() throws Exception {
        connectionFactory.resetConnection();
        proxy.stall();

        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_STATE_UNAVAILABLE", ONE_WAIT_LIMIT, "hung-before-connect");
    }

    @Test
    @DisplayName("회전이 실행됐는데 응답이 없으면 503 AUTH_REFRESH_OUTCOME_UNKNOWN이고, 실제로 회전돼 있어 같은 쿠키는 재사용이 된다")
    void rotationReplyMissing_isOutcomeUnknownAlthoughRotated() throws Exception {
        String before = currentHash(refreshToken);

        Fault fault = proxy.holdReply(ROTATE_MARKER);
        Answer answer = refresh(refreshToken);

        assertThat(fault.awaitReply()).isEqualTo(":1\r\n");
        assertUnavailable(answer, "AUTH_REFRESH_OUTCOME_UNKNOWN", ONE_WAIT_LIMIT, "rotate-reply-missing");
        assertThat(currentHash(refreshToken)).isNotEqualTo(before);
        proxy.restore();
        awaitRedis();
        Answer retry = refresh(refreshToken);
        assertThat(retry.status()).isEqualTo(401);
        assertThat(retry.code()).isEqualTo("AUTH_REFRESH_REUSED");
    }

    @Test
    @DisplayName("시간 초과는 회전이 없었다는 증거가 아니다: 응답 시점에 미적용이던 회전 명령이 뒤늦게 적용된다")
    void lateRotation_isAppliedAfterOutcomeUnknown() throws Exception {
        String before = currentHash(refreshToken);

        Fault fault = proxy.holdRequest(ROTATE_MARKER);
        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_REFRESH_OUTCOME_UNKNOWN", ONE_WAIT_LIMIT, "rotate-late");
        assertThat(currentHash(refreshToken)).isEqualTo(before);
        fault.release();
        assertThat(fault.awaitReply()).isEqualTo(":1\r\n");
        assertThat(currentHash(refreshToken)).isNotEqualTo(before);
    }

    @Test
    @DisplayName("조회 뒤 Redis가 내려가면 회전 명령이 닿지 않았어도 503 AUTH_REFRESH_OUTCOME_UNKNOWN이고, 포기한 명령은 재연결 뒤에 실행되지 않는다")
    void redisLostBeforeRotation_staysOutcomeUnknownAndAbandonedCommandIsNotReplayed() throws Exception {
        String before = currentHash(refreshToken);

        proxy.downBeforeRequest(ROTATE_MARKER);
        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_REFRESH_OUTCOME_UNKNOWN", ONE_WAIT_LIMIT, "stopped-before-rotate");
        proxy.restore();
        awaitRedis();
        assertThat(currentHash(refreshToken)).isEqualTo(before);
    }

    @Test
    @DisplayName("조회가 늦게 성공하고 회전 응답이 없는, Redis 대기가 두 번인 경우도 FE 제한 전에 답한다")
    void slowLookupThenMissingRotationReply_staysWithinFeLimit() throws Exception {
        proxy.delayReply("auth:session:", Duration.ofMillis(1500));
        proxy.holdReply(ROTATE_MARKER);

        Answer answer = refresh(refreshToken);

        assertUnavailable(answer, "AUTH_REFRESH_OUTCOME_UNKNOWN", FE_LIMIT, "two-waits");
        assertThat(answer.elapsed()).isGreaterThan(Duration.ofMillis(1500));
    }

    @Test
    @DisplayName("회전 직후 연결이 끊겨 클라이언트 라이브러리가 같은 명령을 다시 보내도 재사용으로 판정하지 않고 한 번의 회전으로 끝난다")
    void rotationRetransmittedAfterDisconnect_isNotTreatedAsReuse() throws Exception {
        Fault fault = proxy.dropReplyAndDisconnect(ROTATE_MARKER);

        Answer answer = refresh(refreshToken);

        assertThat(fault.awaitReply()).isEqualTo(":1\r\n");
        assertThat(answer.status()).as("code=%s", answer.code()).isEqualTo(200);
        assertThat(currentHash(refreshToken)).isEqualTo(RefreshTokenCodec.hash(answer.refresh()));
        assertThat(redisCli("SCARD", "auth:session:" + answer.sid() + ":used")).isEqualTo("2");
        assertThat(refresh(answer.refresh()).status()).isEqualTo(200);
        // 클라이언트가 이전 쿠키를 다시 내는 것은 여전히 재사용이다(유예시간 0).
        Answer reuse = refresh(refreshToken);
        assertThat(reuse.status()).isEqualTo(401);
        assertThat(reuse.code()).isEqualTo("AUTH_REFRESH_REUSED");
    }

    private static void assertUnavailable(Answer answer, String code, Duration limit, String scenario) {
        log.info(
                "SCRUM-23 scenario={} code={} elapsedMs={}",
                scenario,
                answer.code(),
                answer.elapsed().toMillis());
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.code()).isEqualTo(code);
        assertThat(answer.setCookie()).as("503은 쿠키를 지우지도 새로 주지도 않는다").isFalse();
        assertThat(answer.elapsed()).isLessThan(limit);
    }

    private Answer refresh(String token) throws Exception {
        return send("/api/v1/auth/refresh", "{}", token);
    }

    private Answer send(String path, String body, String token) throws Exception {
        var request = post(path)
                .header("Origin", "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (token != null) {
            request.cookie(new Cookie(COOKIE, token));
        }
        long startedAt = System.nanoTime();
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        String code = response.getStatus() == 200 ? null : JsonPath.read(response.getContentAsString(), "$.code");
        Cookie cookie = response.getCookie(COOKIE);
        return new Answer(
                response.getStatus(),
                code,
                cookie == null ? null : cookie.getValue(),
                response.getHeader("Set-Cookie") != null,
                elapsed);
    }

    private String currentHash(String token) throws Exception {
        return redisCli("HGET", "auth:session:" + token.substring(0, 36), "refreshHash");
    }

    private String redisCli(String... arguments) throws Exception {
        String[] command = new String[arguments.length + 1];
        command[0] = "redis-cli";
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        return redis.execInContainer(command).getStdout().trim();
    }

    /** 장애를 걷은 뒤 앱의 연결이 다시 쓸 수 있을 때까지 기다린다(Lettuce 재연결 간격). */
    private void awaitRedis() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try (var connection = connectionFactory.getConnection()) {
                connection.ping();
                return;
            } catch (RuntimeException e) {
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
    }

    private void deleteMembers() {
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
    }
}
