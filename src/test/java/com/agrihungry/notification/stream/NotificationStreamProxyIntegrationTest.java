package com.agrihungry.notification.stream;

import static com.agrihungry.notification.stream.SseTestClient.EOF;
import static com.agrihungry.notification.stream.SseTestClient.HEARTBEAT;
import static com.agrihungry.notification.stream.SseTestClient.SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.agrihungry.TestcontainersConfiguration;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * 배포에 쓰는 {@code deploy/Caddyfile}과 같은 Caddy 버전을 로컬 컨테이너로 띄워 스트림이 버퍼링 없이 지나가는지 본다. 평문 HTTP/1.1만이며 운영의 TLS·HTTP/2·
 * 인터넷 구간은 검증하지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationStreamProxyIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private NotificationStreams streams;

    @Test
    @DisplayName("Caddy 경유: 즉시 신호·커밋 신호·heartbeat가 흐르고, 클라이언트 끊김과 서버 종료가 양쪽에 전달된다")
    void throughCaddy() throws Exception {
        SseTestClient.clean(jdbc);
        long bob = SseTestClient.member(jdbc, passwordEncoder, "bob@example.com", "bob222");
        SseTestClient.member(jdbc, passwordEncoder, "alice@example.com", "alice1");
        org.testcontainers.Testcontainers.exposeHostPorts(port);
        try (GenericContainer<?> caddy = new GenericContainer<>(DockerImageName.parse("caddy:2.11.9"))
                .withCopyFileToContainer(MountableFile.forHostPath("deploy/Caddyfile"), "/etc/caddy/Caddyfile")
                .withEnv("API_SITE_ADDRESS", ":8081")
                .withEnv("API_UPSTREAM", "host.testcontainers.internal:" + port)
                .withAccessToHost(true)
                .withExposedPorts(8081)
                .waitingFor(Wait.forListeningPort())) {
            caddy.start();
            try (SseTestClient client =
                    new SseTestClient("http://" + caddy.getHost() + ":" + caddy.getMappedPort(8081))) {
                String token = client.login("bob@example.com");
                SseTestClient.Stream stream = client.open(token);
                assertThat(stream.response.statusCode()).isEqualTo(200);
                assertThat(stream.response.headers().firstValue("Content-Type"))
                        .hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
                assertThat(stream.next(Duration.ofSeconds(3))).isEqualTo(SIGNAL);

                String alice = client.login("alice@example.com");
                assertThat(client.send("POST", "/api/v1/members/" + bob + "/followers", alice, null)
                                .statusCode())
                        .isEqualTo(201);
                assertThat(stream.next(Duration.ofSeconds(3))).isEqualTo(SIGNAL);
                assertThat(stream.nextRaw(Duration.ofSeconds(18))).isEqualTo(HEARTBEAT);

                SseTestClient.Stream abandoned = client.open(token);
                assertThat(abandoned.next(Duration.ofSeconds(3))).isEqualTo(SIGNAL);
                abandoned.close();
                await().atMost(Duration.ofSeconds(40))
                        .pollInterval(Duration.ofMillis(200))
                        .until(() -> {
                            streams.signal(List.of(bob));
                            return streams.openCount() == 1;
                        });

                assertThat(client.send("POST", "/api/v1/auth/logout", token, "{}")
                                .statusCode())
                        .isEqualTo(204);
                String block = stream.next(Duration.ofSeconds(8));
                while (SIGNAL.equals(block)) {
                    block = stream.next(Duration.ofSeconds(8));
                }
                assertThat(block).isEqualTo(EOF);
            }
        } finally {
            SseTestClient.clean(jdbc);
        }
    }
}
