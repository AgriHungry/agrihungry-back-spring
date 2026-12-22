package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.config.ConditionalOnServiceInstance;
import com.agrihungry.global.config.SchedulingConfig;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import com.agrihungry.price.service.ServiceItemList;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.ExitCodeEvent;
import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** SCRUM-80 "적재만 하고 종료"(DB 없음, 저장소는 대역). 실제 DB·전체 컨텍스트는 {@code PriceLoadRunOnceIntegrationTest}. */
class PriceLoadRunOnceTest {

    private static final String RUN_ONCE = PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY + "=true";
    private static final String ON = PriceLoadGate.ENABLED_PROPERTY + "=true";
    private static final String SYNTHETIC = PriceLoadGate.DATA_ORIGIN_PROPERTY + "=synthetic";
    private static final String REPORTS = "app.price.load.report-dir=target/price-load-run-once-test";
    private static final String RULE = "SYNTHETIC_RULE_FOR_TEST";

    @TempDir
    Path dir;

    // ------------------------------------------------------------------ 게이트·빈

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(SqlSessionFactory.class, PriceLoadRunOnceTest::sqlSessionFactory)
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(
                    com.agrihungry.global.config.MyBatisConfig.class,
                    PriceLoadGate.class,
                    PriceLoadConfiguration.class,
                    PriceLoadRunOnceConfiguration.class)
            .withPropertyValues("spring.profiles.active=test");

    private static SqlSessionFactory sqlSessionFactory() {
        try {
            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(mock(DataSource.class));
            factory.setMapperLocations(
                    new PathMatchingResourcePatternResolver().getResources("classpath:mapper/**/*.xml"));
            return factory.getObject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("exit-after-load는 적재를 켜지 않고는 기동 실패(적재 없이 성공 종료하지 않는다)")
    void requiresLoadEnabled() {
        runner.withPropertyValues(RUN_ONCE).run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(RUN_ONCE, PriceLoadGate.ENABLED_PROPERTY + "=false")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(RUN_ONCE, "spring.profiles.active=prod")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("true·false가 아닌 값은 기동 실패")
    void ambiguousValueFails() {
        runner.withPropertyValues(PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY + "=yes", ON, SYNTHETIC, REPORTS)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("켜면 Flyway 검증 전략과 종료 코드 매퍼가 생기고, runner가 적재 뒤 종료 모드다. 끄면 없다")
    void beansOnlyWhenOn() {
        runner.withPropertyValues(RUN_ONCE, ON, SYNTHETIC, REPORTS).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(FlywayMigrationStrategy.class);
            assertThat(context).hasSingleBean(ExitCodeExceptionMapper.class);
            assertThat(context.getBean(PriceLoadGate.class).exitAfterLoad()).isTrue();
        });
        runner.withPropertyValues(ON, SYNTHETIC, REPORTS).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(FlywayMigrationStrategy.class);
            assertThat(context).doesNotHaveBean(ExitCodeExceptionMapper.class);
            assertThat(context.getBean(PriceLoadGate.class).exitAfterLoad()).isFalse();
        });
        runner.withPropertyValues(RUN_ONCE + "X")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("prod 게이트 조건은 그대로다: exit-after-load를 켜도 prod 조건 위반은 기동 실패")
    void productionConditionsUnchanged() {
        String approval = PriceLoadGate.PRODUCTION_APPROVAL_PROPERTY + "=TEST-APPROVAL-1";
        String kamis = PriceLoadGate.DATA_ORIGIN_PROPERTY + "=kamis";
        String scope = PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=service-list";
        ApplicationContextRunner prod = runner.withPropertyValues("spring.profiles.active=prod", RUN_ONCE, ON, REPORTS);
        prod.withPropertyValues(kamis, scope, approval)
                .run(context -> assertThat(context).hasNotFailed());
        prod.withPropertyValues(kamis, approval)
                .run(context -> assertThat(context).hasFailed());
        prod.withPropertyValues(kamis, scope).run(context -> assertThat(context).hasFailed());
        prod.withPropertyValues(SYNTHETIC, scope, approval)
                .run(context -> assertThat(context).hasFailed());
        prod.withPropertyValues(kamis, scope, approval, PriceLoadGate.PREDICTIONS_PROPERTY + ".artifact=a.json")
                .run(context -> assertThat(context).hasFailed());
    }

    // ------------------------------------------------------------------ 서비스용 일을 하지 않는다

    @Configuration(proxyBeanMethods = false)
    static class ServiceOnlyConfig {
        @Bean
        @ConditionalOnServiceInstance
        ServiceOnly serviceOnly() {
            return new ServiceOnly();
        }
    }

    static class ServiceOnly {}

    @Component
    static class Cleanup {
        @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
        void clean() {}
    }

    @Test
    @DisplayName("서비스 인스턴스에는 @Scheduled 후처리기와 서비스용 빈이 있고, 적재만 하고 종료에는 없다")
    void serviceOnlyThingsAreAbsentInRunOnce() {
        ApplicationContextRunner service =
                new ApplicationContextRunner().withUserConfiguration(SchedulingConfig.class, ServiceOnlyConfig.class);
        service.run(context -> {
            assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class);
            assertThat(context).hasSingleBean(ServiceOnly.class);
        });
        service.withPropertyValues(PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY + "=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class);
                    assertThat(context).hasSingleBean(ServiceOnly.class);
                });
        service.withPropertyValues(RUN_ONCE).run(context -> {
            assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class);
            assertThat(context).doesNotHaveBean(ServiceOnly.class);
        });
    }

    @Test
    @DisplayName("서비스의 알림 스트림(SSE)과 그 컨트롤러는 서비스 인스턴스에만 있다")
    void notificationStreamIsServiceOnly() {
        for (Class<?> type : List.of(
                com.agrihungry.notification.stream.NotificationStreams.class,
                com.agrihungry.notification.controller.NotificationStreamController.class)) {
            assertThat(type.isAnnotationPresent(ConditionalOnServiceInstance.class))
                    .as(type.getSimpleName())
                    .isTrue();
        }
    }

    @Test
    @DisplayName("HTTP 포트: 켜면 server.port·management.server.port가 -1(설정 파일·환경 변수보다 앞), 끄면 건드리지 않는다")
    void noHttpPort() {
        StandardEnvironment on = new StandardEnvironment();
        on.getPropertySources().addFirst(new MapPropertySource("config", java.util.Map.of("server.port", "8080")));
        new PriceLoadRunOnceEnvironment().postProcessEnvironment(on, null);
        assertThat(on.getProperty("server.port")).isEqualTo("8080");

        on.getPropertySources()
                .addFirst(new MapPropertySource(
                        "env",
                        java.util.Map.of(PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY, "true", "server.port", "9")));
        new PriceLoadRunOnceEnvironment().postProcessEnvironment(on, null);
        assertThat(on.getProperty("server.port")).isEqualTo("-1");
        assertThat(on.getProperty("management.server.port")).isEqualTo("-1");
    }

    @Test
    @DisplayName("EnvironmentPostProcessor는 spring.factories로 등록돼 있다")
    void environmentPostProcessorRegistered() throws IOException {
        try (var in = getClass().getClassLoader().getResourceAsStream("META-INF/spring.factories")) {
            assertThat(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .contains("org.springframework.boot.EnvironmentPostProcessor")
                    .contains(PriceLoadRunOnceEnvironment.class.getName());
        }
    }

    // ------------------------------------------------------------------ 종료 코드

    @Test
    @DisplayName("종료 코드: 입력 거부 2, 실행 실패 3, 원인 사슬 안의 적재 예외도 같다, 모르는 예외는 3")
    void exitCodes() {
        assertThat(PriceLoadRunOnce.exitCode(new PriceLoadException("EMPTY_SNAPSHOT")))
                .isEqualTo(PriceLoadRunOnce.EXIT_REJECTED)
                .isEqualTo(2);
        assertThat(PriceLoadRunOnce.exitCode(PriceLoadException.failure("DB_ERROR", "X")))
                .isEqualTo(PriceLoadRunOnce.EXIT_FAILED)
                .isEqualTo(3);
        assertThat(PriceLoadRunOnce.exitCode(
                        new IllegalStateException("Failed to execute ApplicationRunner", new PriceLoadException("A"))))
                .isEqualTo(2);
        assertThat(PriceLoadRunOnce.exitCode(new IllegalStateException(
                        "Failed to execute ApplicationRunner", PriceLoadException.failure("UNEXPECTED_ERROR", "X"))))
                .isEqualTo(3);
        assertThat(PriceLoadRunOnce.exitCode(new IllegalStateException("x"))).isEqualTo(3);
        assertThat(PriceLoadRunOnce.EXIT_SUCCEEDED).isZero();
        assertThat(PriceLoadRunOnce.EXIT_STARTUP_FAILED).isEqualTo(1);
    }

    @Configuration(proxyBeanMethods = false)
    static class RejectingRunnerConfig {
        @Bean
        org.springframework.boot.ApplicationRunner rejecting() {
            return args -> {
                throw new PriceLoadException("EMPTY_SNAPSHOT");
            };
        }

        @Bean
        ExitCodeExceptionMapper mapper() {
            return PriceLoadRunOnce.exitCodeMapper();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FailingRunnerConfig {
        @Bean
        org.springframework.boot.ApplicationRunner failing() {
            return args -> {
                throw PriceLoadException.failure("DB_ERROR", "DataAccessResourceFailureException");
            };
        }

        @Bean
        ExitCodeExceptionMapper mapper() {
            return PriceLoadRunOnce.exitCodeMapper();
        }
    }

    @Test
    @DisplayName("Boot가 runner 실패를 종료 코드로 바꾼다: 거부 2, 실패 3")
    void bootAppliesExitCodes() {
        assertThat(exitCodeOfFailedRun(RejectingRunnerConfig.class)).isEqualTo(2);
        assertThat(exitCodeOfFailedRun(FailingRunnerConfig.class)).isEqualTo(3);
    }

    private static int exitCodeOfFailedRun(Class<?> config) {
        List<Integer> codes = new ArrayList<>();
        SpringApplicationBuilder builder = new SpringApplicationBuilder(config)
                .web(WebApplicationType.NONE)
                .listeners(event -> {
                    if (event instanceof ExitCodeEvent exit) {
                        codes.add(exit.getExitCode());
                    }
                });
        assertThatThrownBy(() -> builder.run().close()).isInstanceOf(RuntimeException.class);
        assertThat(codes).hasSize(1);
        return codes.get(0);
    }

    // ------------------------------------------------------------------ runner 동작(적재 서비스는 실제, 저장소는 대역)

    private final PriceWriteMapper repository = mock(PriceWriteMapper.class);

    private PriceLoadRunner runnerFor(Path snapshot, boolean runOnce) {
        when(repository.findRegion(anyString())).thenReturn(Optional.of(new CatalogRow(1, true)));
        when(repository.findItem(any())).thenReturn(Optional.of(new CatalogRow(2, true)));
        PriceLoadJournal journal =
                new PriceLoadJournal(dir.resolve("reports"), "KAMIS", "TEST-APPROVAL-1", Clock.systemUTC());
        ActualLoadService actuals = new ActualLoadService(
                repository,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                journal,
                Clock.systemUTC());
        return new PriceLoadRunner(
                new PriceLoadProperties(
                        dir.resolve("reports").toString(),
                        new PriceLoadProperties.Actuals(snapshot.toString(), RULE, "service-list"),
                        null),
                actuals,
                mock(PredictionLoadService.class),
                ServiceItemList.bundled(),
                true,
                runOnce);
    }

    @Test
    @DisplayName("성공: 예외 없이 끝나(종료 코드 0) result.json이 SUCCEEDED, 값은 기록에 없다")
    void succeeds() throws IOException {
        runnerFor(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), true)
                .run(new DefaultApplicationArguments());

        JsonNode report = report();
        assertThat(report.get("outcome").asString()).isEqualTo("SUCCEEDED");
        assertThat(report.get("kind").asString()).isEqualTo("actuals");
        PriceLoadReportAssertions.assertNoPriceValues(report, "1500", "1200", "1100");
        assertThat(reportFiles("started.json")).hasSize(1);
    }

    @Test
    @DisplayName("입력 거부(표본이 매니페스트와 맞지 않음): REJECTED 기록과 함께 적재 예외 → 종료 코드 2, DB에 쓰지 않는다")
    void rejectedInput() throws IOException {
        Path snapshot = SyntheticFourItemSnapshot.write(dir.resolve("snapshot"));
        Files.writeString(
                snapshot.resolve("market_rows.csv"),
                Files.readAllLines(snapshot.resolve("market_rows.csv")).get(0) + "\n");
        PriceLoadRunner rejected = runnerFor(snapshot, true);

        Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(() -> rejected.run(new DefaultApplicationArguments()));

        assertThat(thrown).isInstanceOf(PriceLoadException.class);
        assertThat(PriceLoadRunOnce.exitCode(thrown)).isEqualTo(2);
        assertThat(report().get("outcome").asString()).isEqualTo("REJECTED");
        assertThat(report().get("errorCode").asString()).isNotBlank();
    }

    @Test
    @DisplayName("실행 실패(DB 오류): FAILED 기록과 함께 → 종료 코드 3, 드라이버 메시지는 기록에 없다")
    void failedRun() throws IOException {
        PriceLoadRunner runner = runnerFor(SyntheticFourItemSnapshot.write(dir.resolve("snapshot")), true);
        when(repository.findRegion(anyString())).thenThrow(new DataAccessResourceFailureException("secret-1500"));

        Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(() -> runner.run(new DefaultApplicationArguments()));

        assertThat(PriceLoadRunOnce.exitCode(thrown)).isEqualTo(3);
        JsonNode report = report();
        assertThat(report.get("outcome").asString()).isEqualTo("FAILED");
        assertThat(report.get("errorCode").asString()).isEqualTo("DB_ERROR");
        assertThat(report.toString()).doesNotContain("secret-1500");
    }

    @Test
    @DisplayName("적재할 입력이 하나도 없으면 종료 모드는 성공으로 끝나지 않고 NOTHING_TO_LOAD로 거부한다. 서비스 모드는 지금처럼 아무것도 하지 않는다")
    void nothingToLoad() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadProperties empty = new PriceLoadProperties("r", null, null);

        assertThatThrownBy(() -> new PriceLoadRunner(empty, actuals, predictions, null, false, true)
                        .run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("NOTHING_TO_LOAD"));
        new PriceLoadRunner(empty, actuals, predictions, null, false, false).run(new DefaultApplicationArguments());
        verifyNoInteractions(actuals, predictions);
    }

    private List<Path> reportFiles(String suffix) throws IOException {
        try (Stream<Path> files = Files.list(dir.resolve("reports"))) {
            return files.filter(file -> file.getFileName().toString().endsWith(suffix))
                    .toList();
        }
    }

    private JsonNode report() {
        try {
            List<Path> results = reportFiles("result.json");
            assertThat(results).hasSize(1);
            return JsonMapper.builder().build().readTree(Files.readString(results.get(0)));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
