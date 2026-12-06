package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.AgrihungryApplication;
import com.agrihungry.TestClassExclusion;
import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.notification.stream.NotificationStreams;
import com.agrihungry.price.load.PriceLoadReportAssertions;
import com.agrihungry.price.load.SyntheticFourItemSnapshot;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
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
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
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

    /** run()이 직접 등록하는 test-classes의 제외 필터 빈. 테스트 클래스 경로 단언에서 이 이름 하나만 예외다. */
    private static final String TEST_CLASS_EXCLUSION_BEAN = "runOnceTestClassExclusion";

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
        // 테스트 프레임워크 컨텍스트가 아니라 TestTypeExcludeFilter가 없다: test-classes의 설정(TestcontainersConfiguration의
        // @ServiceConnection,
        // 실패하는 runner 설정 등)이 스캔에 섞이지 않게 초기화 단계에서 제외 필터를 등록한다. 접속은 인자(arguments)로만 정해진다.
        return new SpringApplicationBuilder(AgrihungryApplication.class)
                .initializers(context ->
                        context.getBeanFactory().registerSingleton(TEST_CLASS_EXCLUSION_BEAN, new TestClassExclusion()))
                .listeners(event -> {
                    if (event instanceof ExitCodeEvent exit) {
                        exitCodes.add(exit.getExitCode());
                    }
                })
                .run(args.toArray(String[]::new));
    }

    @Test
    @DisplayName("성공 → 종료 코드 0, result.json SUCCEEDED. 같은 입력 재실행 → 0, 아무 행도 바뀌지 않음. 서비스용 일은 없고 Flyway는 이력을 바꾸지 않는다")
    void succeedsAndRerunChangesNothing() throws SQLException {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        long migrations = jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Long.class);
        String migrationState = jdbc.queryForObject(
                "SELECT GROUP_CONCAT(version, ':', checksum ORDER BY installed_rank) FROM flyway_schema_history",
                String.class);

        try (ConfigurableApplicationContext first = run(arguments(snapshot, true), new ArrayList<>())) {
            assertServiceWorkAbsent(first);
            assertConnectedToPreparedInfrastructure(first);
            assertThat(SpringApplication.exit(first)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                .isEqualTo(8);
        assertThat(results()).singleElement().satisfies(r -> {
            assertThat(r).contains("\"outcome\" : \"SUCCEEDED\"", "TEST-APPROVAL-1");
            PriceLoadReportAssertions.assertNoPriceValues(r, "1500", "1100");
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

    @Test
    @DisplayName("미적용 마이그레이션이 있는 DB → Flyway 검증에서 기동 실패: DB에 쓰지 않고 기록도 없다")
    void unappliedMigrationFailsBeforeAnyWrite() {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        Map<String, Object> last =
                jdbc.queryForMap("SELECT * FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1");
        List<String> before;
        jdbc.update("DELETE FROM flyway_schema_history WHERE installed_rank = ?", last.get("installed_rank"));
        try {
            before = dump();
            assertThatThrownBy(() ->
                            run(arguments(snapshot, true), new ArrayList<>()).close())
                    .isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("FlywayValidateException");
            assertThat(dump()).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                    .isZero();
            assertThat(Files.exists(work.resolve("reports"))).isFalse();
        } finally {
            jdbc.update(
                    "INSERT INTO flyway_schema_history (installed_rank, version, description, type, script, checksum,"
                            + " installed_by, installed_on, execution_time, success) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    last.get("installed_rank"),
                    last.get("version"),
                    last.get("description"),
                    last.get("type"),
                    last.get("script"),
                    last.get("checksum"),
                    last.get("installed_by"),
                    last.get("installed_on"),
                    last.get("execution_time"),
                    last.get("success"));
        }
    }

    @Test
    @DisplayName("적용 이력의 체크섬이 다른 DB → Flyway 검증에서 기동 실패: DB에 쓰지 않고 기록도 없다")
    void checksumMismatchFailsBeforeAnyWrite() {
        Path snapshot = SyntheticFourItemSnapshot.write(work.resolve("snapshot"));
        Integer rank = jdbc.queryForObject("SELECT MAX(installed_rank) FROM flyway_schema_history", Integer.class);
        Integer original = jdbc.queryForObject(
                "SELECT checksum FROM flyway_schema_history WHERE installed_rank = ?", Integer.class, rank);
        jdbc.update("UPDATE flyway_schema_history SET checksum = ? WHERE installed_rank = ?", original + 1, rank);
        try {
            List<String> before = dump();
            assertThatThrownBy(() ->
                            run(arguments(snapshot, true), new ArrayList<>()).close())
                    .isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("FlywayValidateException");
            assertThat(dump()).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Long.class))
                    .isZero();
            assertThat(Files.exists(work.resolve("reports"))).isFalse();
        } finally {
            jdbc.update("UPDATE flyway_schema_history SET checksum = ? WHERE installed_rank = ?", original, rank);
        }
    }

    /** HTTP 포트·{@code @Scheduled}·SSE가 없고 Flyway는 검증 전략이다. */
    private static void assertServiceWorkAbsent(ConfigurableApplicationContext context) {
        TomcatWebServer web = (TomcatWebServer) ((ServletWebServerApplicationContext) context).getWebServer();
        // Boot 4.2는 server.port=-1이어도 Connector 수명 주기 상태가 STARTED이므로 상태가 아니라 실제 수신 포트로 판정한다.
        assertThat(web.getPort()).as("HTTP 수신 포트가 열리지 않았다").isNotPositive();
        assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class))
                .isEmpty();
        assertThat(context.getBeansOfType(NotificationStreams.class)).isEmpty();
        assertThat(context.getBeansOfType(FlywayMigrationStrategy.class)).hasSize(1);
    }

    /** 안쪽 앱이 테스트가 준비한 컨테이너에 붙었고 test-classes의 설정이 섞이지 않았다. */
    private void assertConnectedToPreparedInfrastructure(ConfigurableApplicationContext context) throws SQLException {
        assertThat(context.getBean(DataSource.class)
                        .unwrap(HikariDataSource.class)
                        .getJdbcUrl())
                .isEqualTo(mysql.getJdbcUrl());
        LettuceConnectionFactory redisFactory =
                (LettuceConnectionFactory) context.getBean(RedisConnectionFactory.class);
        assertThat(redisFactory.getHostName()).isEqualTo(redis.getHost());
        assertThat(redisFactory.getPort()).isEqualTo(redis.getMappedPort(6379));
        assertThat(context.getBeansOfType(GenericContainer.class)).isEmpty();
        assertThat(context.getBeanFactory().getBeanNamesForType(Object.class, true, false))
                .filteredOn(name -> !TEST_CLASS_EXCLUSION_BEAN.equals(name))
                .noneMatch(name -> context.getType(name) != null
                        && context.getType(name).getProtectionDomain().getCodeSource() != null
                        && context.getType(name)
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .getPath()
                                .contains("test-classes"));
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
