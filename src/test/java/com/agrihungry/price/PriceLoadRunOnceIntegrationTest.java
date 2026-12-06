package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.AgrihungryApplication;
import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.notification.stream.NotificationStreams;
import com.agrihungry.price.load.SyntheticFourItemSnapshot;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ExitCodeEvent;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * SCRUM-80 "적재만 하고 종료"를 실제 MySQL·Redis에서 전체 앱({@link AgrihungryApplication})으로 본다. 서비스 {@code app}에 해당하는 컨텍스트가 스키마(Flyway)를 먼저
 * 만들고, 그 DB에 대해 {@code exit-after-load=true} 프로세스를 같은 설정으로 따로 띄운다. 표본은 <b>지어낸 값</b>({@link SyntheticFourItemSnapshot})이며 {@code
 * data-origin=kamis}는 운영 게이트 조건을 통과시키려는 선언일 뿐이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class PriceLoadRunOnceIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MySQLContainer mysql;

    @Autowired
    @Qualifier("redisContainer")
    private GenericContainer<?> redis;

    @TempDir
    Path work;

    @AfterEach
    void cleanLoadedRows() {
        // 초기 카탈로그(price_region·price_item)는 마이그레이션의 행 그대로 둔다.
        jdbc.update("DELETE FROM price_daily_actual_market");
        jdbc.update("DELETE FROM price_daily_actual");
        jdbc.update("DELETE FROM price_source_market");
    }

    private static final String APPROVAL = "app.price.load.production-approval=TEST-APPROVAL-1";

    private List<String> arguments(Path snapshot, boolean withApproval) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=test,prod",
                "--spring.datasource.url=" + mysql.getJdbcUrl(),
                "--spring.datasource.username=" + mysql.getUsername(),
                "--spring.datasource.password=" + mysql.getPassword(),
                "--spring.data.redis.host=" + redis.getHost(),
                "--spring.data.redis.port=" + redis.getMappedPort(6379),
                "--app.price.load.exit-after-load=true",
                "--app.price.load.enabled=true",
                "--app.price.load.data-origin=kamis",
                "--app.price.load.actuals.scope=service-list",
                "--app.price.load.actuals.calc-rule-version=SYNTHETIC_RULE_FOR_TEST",
                "--app.price.load.actuals.snapshot-dir=" + snapshot,
                "--app.price.load.report-dir=" + work.resolve("reports")));
        if (withApproval) {
            args.add("--" + APPROVAL);
        }
        return args;
    }

    /** 새 프로세스에 해당하는 전체 앱을 띄워 적재까지 마친 컨텍스트를 돌려준다(종료는 부르는 쪽). */
    private ConfigurableApplicationContext run(List<String> args, List<Integer> exitCodes) {
        return new SpringApplicationBuilder(AgrihungryApplication.class)
                .listeners(event -> {
                    if (event instanceof ExitCodeEvent exit) {
                        exitCodes.add(exit.getExitCode());
                    }
                })
                .run(args.toArray(String[]::new));
    }

    @Test
    @DisplayName("성공 → 종료 코드 0, result.json SUCCEEDED. 같은 입력 재실행 → 0, 아무 행도 바뀌지 않음. 서비스용 일은 없고 Flyway는 이력을 바꾸지 않는다")
    void succeedsAndRerunChangesNothing() {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        long migrations = jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Long.class);
        String migrationState = jdbc.queryForObject(
                "SELECT GROUP_CONCAT(version, ':', checksum ORDER BY installed_rank) FROM flyway_schema_history",
                String.class);

        try (ConfigurableApplicationContext first = run(arguments(snapshot, true), new ArrayList<>())) {
            assertServiceWorkAbsent(first);
            assertThat(SpringApplication.exit(first)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                .isEqualTo(8);
        assertThat(results()).singleElement().satisfies(r -> {
            assertThat(r).contains("\"outcome\" : \"SUCCEEDED\"", "TEST-APPROVAL-1");
            assertThat(r).doesNotContain("1500", "1100");
        });
        List<String> before = dump();

        try (ConfigurableApplicationContext second = run(arguments(snapshot, true), new ArrayList<>())) {
            assertThat(SpringApplication.exit(second)).isZero();
        }

        assertThat(dump()).isEqualTo(before);
        assertThat(results()).hasSize(2).allSatisfy(r -> assertThat(r).contains("\"outcome\" : \"SUCCEEDED\""));
        assertThat(results()).anySatisfy(r -> assertThat(r.replace(" ", "")).contains("\"unchanged\":8"));
        // Flyway는 검증만 했다: 적용 이력은 그대로다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Long.class))
                .isEqualTo(migrations);
        assertThat(jdbc.queryForObject(
                        "SELECT GROUP_CONCAT(version, ':', checksum ORDER BY installed_rank) FROM flyway_schema_history",
                        String.class))
                .isEqualTo(migrationState);
    }

    @Test
    @DisplayName("값이 다른 재입력 → UNAPPROVED_ACTUAL_CHANGE로 입력 전체 거부: 종료 코드 2, REJECTED, 저장된 값은 그대로")
    void changedInputIsRejected() {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        try (ConfigurableApplicationContext first = run(arguments(snapshot, true), new ArrayList<>())) {
            assertThat(SpringApplication.exit(first)).isZero();
        }
        // 저장된 값을 바꿔 같은 표본이 "값이 다른 재입력"이 되게 한다.
        jdbc.update("UPDATE price_daily_actual SET price = price + 1 WHERE price IS NOT NULL");
        List<String> before = dump();
        List<Integer> exitCodes = new ArrayList<>();

        assertThatThrownBy(() -> run(arguments(snapshot, true), exitCodes).close())
                .isInstanceOf(RuntimeException.class);

        assertThat(exitCodes).containsExactly(2);
        assertThat(dump()).isEqualTo(before);
        assertThat(results())
                .anySatisfy(r -> assertThat(r)
                        .contains("\"outcome\" : \"REJECTED\"", "\"errorCode\" : \"UNAPPROVED_ACTUAL_CHANGE\""));
    }

    @Test
    @DisplayName("입력 거부(표본이 매니페스트와 맞지 않음) → 종료 코드 2, REJECTED, DB에 쓰지 않음")
    void brokenSnapshotIsRejected() throws IOException {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        Path rows = snapshot.resolve("market_rows.csv");
        Files.writeString(rows, Files.readAllLines(rows).get(0) + "\n", StandardCharsets.UTF_8);
        List<Integer> exitCodes = new ArrayList<>();

        assertThatThrownBy(() -> run(arguments(snapshot, true), exitCodes).close())
                .isInstanceOf(RuntimeException.class);

        assertThat(exitCodes).containsExactly(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                .isZero();
        assertThat(results()).singleElement().satisfies(r -> assertThat(r).contains("\"outcome\" : \"REJECTED\""));
    }

    @Test
    @DisplayName("게이트 거부(승인 값 없음) → 기동 실패(0이 아님): 기록도 DB 쓰기도 없다")
    void gateRefusal() {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));

        assertThatThrownBy(
                        () -> run(arguments(snapshot, false), new ArrayList<>()).close())
                .isInstanceOf(RuntimeException.class);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                .isZero();
        assertThat(Files.exists(work.resolve("reports"))).isFalse();
    }

    /** HTTP 포트·{@code @Scheduled}·SSE가 없고 Flyway는 검증 전략이다. */
    private static void assertServiceWorkAbsent(ConfigurableApplicationContext context) {
        TomcatWebServer web = (TomcatWebServer) ((ServletWebServerApplicationContext) context).getWebServer();
        assertThat(web.getTomcat().getConnector().getState().isAvailable())
                .as("HTTP 수신 소켓이 시작되지 않았다")
                .isFalse();
        assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class))
                .isEmpty();
        assertThat(context.getBeansOfType(NotificationStreams.class)).isEmpty();
        assertThat(context.getBeansOfType(FlywayMigrationStrategy.class)).hasSize(1);
    }

    private List<String> results() {
        Path reports = work.resolve("reports");
        if (!Files.exists(reports)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(reports)) {
            return files.filter(f -> f.getFileName().toString().endsWith("result.json"))
                    .sorted()
                    .map(f -> {
                        try {
                            return Files.readString(f, StandardCharsets.UTF_8);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<String> dump() {
        List<String> lines = new ArrayList<>();
        for (String table : List.of(
                "price_daily_actual_market",
                "price_daily_actual",
                "price_source_market",
                "price_item",
                "price_region")) {
            jdbc.queryForList("SELECT * FROM " + table).stream()
                    .map(row -> table + row)
                    .sorted()
                    .forEach(lines::add);
        }
        return lines;
    }
}
