package com.agrihungry.notification.stream;

import static com.agrihungry.notification.stream.SseTestClient.EOF;
import static com.agrihungry.notification.stream.SseTestClient.SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 인증 저장소가 실제로 응답하지 않을 때(컨테이너 pause): 열린 스트림은 닫히고 새 요청은 503이다. 대기를 줄이려고 Redis 명령·DB 연결 타임아웃만 짧게 둔다.
 * Redis 타임아웃(20s)은 staleAfter(15s)보다 길어, 열린 스트림은 오류가 아니라 확인 지연으로 닫힌다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.data.redis.timeout=20s",
            "spring.datasource.hikari.connection-timeout=3000",
            "spring.datasource.hikari.validation-timeout=1000"
        })
class NotificationStreamOutageIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MySQLContainer mysql;

    @Autowired
    @Qualifier("redisContainer")
    private GenericContainer<?> redis;

    private SseTestClient client;

    @BeforeEach
    void setUp() {
        SseTestClient.clean(jdbc);
        SseTestClient.member(jdbc, passwordEncoder, "bob@example.com", "bob222");
        client = new SseTestClient("http://localhost:" + port);
    }

    @AfterEach
    void tearDown() {
        client.close();
        SseTestClient.clean(jdbc);
    }

    @Test
    @DisplayName("Redis 정지: 열린 스트림은 15초 확인 지연 상한에서 닫히고, 새 연결은 503 AUTH_STATE_UNAVAILABLE")
    void redisHang() throws Exception {
        String token = client.login("bob@example.com");
        SseTestClient.Stream open = client.open(token);
        assertThat(open.next(Duration.ofSeconds(5))).isEqualTo(SIGNAL);

        pause(redis);
        try {
            assertThat(open.next(Duration.ofSeconds(19))).isEqualTo(EOF);
            assertUnavailable(client.open(token));
        } finally {
            unpause(redis);
        }
        assertThat(client.open(token).next(Duration.ofSeconds(10))).isEqualTo(SIGNAL);
    }

    @Test
    @DisplayName("MySQL 정지: 열린 스트림은 닫히고, 새 연결은 503 AUTH_STATE_UNAVAILABLE")
    void mysqlHang() throws Exception {
        String token = client.login("bob@example.com");
        SseTestClient.Stream open = client.open(token);
        assertThat(open.next(Duration.ofSeconds(5))).isEqualTo(SIGNAL);

        pause(mysql);
        try {
            // 풀의 유휴 연결을 버려 새 연결 획득(3s 상한) 실패 경로를 확정한다.
            dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
            assertThat(open.next(Duration.ofSeconds(19))).isEqualTo(EOF);
            assertUnavailable(client.open(token));
        } finally {
            unpause(mysql);
        }
    }

    private static void assertUnavailable(SseTestClient.Stream rejected) throws InterruptedException {
        assertThat(rejected.response.statusCode()).isEqualTo(503);
        assertThat(rejected.next(Duration.ofSeconds(5))).contains("\"code\":\"AUTH_STATE_UNAVAILABLE\"");
    }

    private static void pause(GenericContainer<?> container) {
        DockerClientFactory.instance()
                .client()
                .pauseContainerCmd(container.getContainerId())
                .exec();
    }

    private static void unpause(GenericContainer<?> container) {
        DockerClientFactory.instance()
                .client()
                .unpauseContainerCmd(container.getContainerId())
                .exec();
    }
}
