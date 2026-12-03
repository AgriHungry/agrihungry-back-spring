package com.agrihungry.notification.stream;

import static com.agrihungry.notification.stream.SseTestClient.EOF;
import static com.agrihungry.notification.stream.SseTestClient.SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.AgrihungryApplication;
import com.agrihungry.TestcontainersConfiguration;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 열린 스트림이 있어도 애플리케이션 종료(graceful shutdown)가 대기 시간(30s)을 쓰지 않는다. 컨텍스트를 직접 닫아야 하므로 테스트 프레임워크의 캐시 컨텍스트를 쓰지
 * 않고 애플리케이션을 직접 띄운다.
 */
@Testcontainers(disabledWithoutDocker = true)
class NotificationStreamShutdownIntegrationTest {

    @Test
    @DisplayName("종료: 열린 스트림은 EOF가 되고 컨텍스트는 바로 닫힌다")
    void shutdownClosesStreamsBeforeGracefulWait() throws Exception {
        ConfigurableApplicationContext context = SpringApplication.from(AgrihungryApplication::main)
                .with(TestcontainersConfiguration.class)
                .run("--spring.profiles.active=test", "--server.port=0", "--server.shutdown=graceful")
                .getApplicationContext();
        try {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            SseTestClient.member(jdbc, context.getBean(PasswordEncoder.class), "bob@example.com", "bob222");
            String port = context.getEnvironment().getRequiredProperty("local.server.port");
            try (SseTestClient client = new SseTestClient("http://localhost:" + port)) {
                SseTestClient.Stream stream = client.open(client.login("bob@example.com"));
                assertThat(stream.next(Duration.ofSeconds(5))).isEqualTo(SIGNAL);

                long started = System.nanoTime();
                context.close();

                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(15));
                assertThat(stream.next(Duration.ofSeconds(5))).isEqualTo(EOF);
            }
        } finally {
            context.close();
        }
    }
}
