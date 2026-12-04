package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** 적재 스위치의 빈 구성·기동 거부·일회성 실행(DB 없음). */
class PriceLoadGateTest {

    private static final String ON = PriceLoadGate.ENABLED_PROPERTY + "=true";
    private static final String SYNTHETIC = PriceLoadGate.DATA_ORIGIN_PROPERTY + "=synthetic";
    private static final String REPORTS = "app.price.load.report-dir=target/price-load-gate-test";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(NamedParameterJdbcTemplate.class, () -> mock(NamedParameterJdbcTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(PriceLoadGate.class, PriceLoadConfiguration.class);

    private static void assertNoLoader(org.springframework.boot.test.context.assertj.AssertableApplicationContext c) {
        assertThat(c).hasNotFailed();
        assertThat(c).doesNotHaveBean(PriceWriteJdbcRepository.class);
        assertThat(c).doesNotHaveBean(ActualLoadService.class);
        assertThat(c).doesNotHaveBean(PredictionLoadService.class);
        assertThat(c).doesNotHaveBean(PriceLoadRunner.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "local", "test"})
    @DisplayName("배포 설정 파일만 읽으면(값을 주지 않음) 어느 프로필에서도 적재 빈이 없다")
    void defaultOffWithDeployedConfiguration(String profile) {
        runner.withInitializer(context -> deployed("application-prod.yml", "application.yml")
                        .forEach(source ->
                                context.getEnvironment().getPropertySources().addLast(source)))
                .withPropertyValues("spring.profiles.active=" + profile)
                .run(PriceLoadGateTest::assertNoLoader);
    }

    @Test
    @DisplayName("저장소의 설정 파일은 적재를 켜지 않고 입력·출처 선언도 주지 않는다")
    void deployedConfigurationDoesNotEnable() {
        for (PropertySource<?> source :
                deployed("application.yml", "application-prod.yml", "application-local.example.yml")) {
            Object enabled = source.getProperty(PriceLoadGate.ENABLED_PROPERTY);
            assertThat(enabled == null || "false".equals(enabled.toString())).isTrue();
            assertThat(source.getProperty(PriceLoadGate.DATA_ORIGIN_PROPERTY)).isNull();
            assertThat(source.getProperty("app.price.load.actuals.snapshot-dir"))
                    .isNull();
            assertThat(source.getProperty("app.price.load.predictions.artifact"))
                    .isNull();
        }
    }

    private static List<PropertySource<?>> deployed(String... files) {
        List<PropertySource<?>> sources = new ArrayList<>();
        for (String file : files) {
            try {
                sources.addAll(new YamlPropertySourceLoader().load(file, new ClassPathResource(file)));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return sources;
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,local", "prod,test", "staging", ""})
    @DisplayName("prod이거나 local·test가 아니면 true는 기동 실패")
    void enabledOutsideDevelopmentFails(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles, ON, SYNTHETIC, REPORTS)
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "on", "1", "true "})
    @DisplayName("true·false가 아닌 값은 기동 실패")
    void ambiguousValueFails(String value) {
        runner.withInitializer(context -> context.getEnvironment()
                        .getPropertySources()
                        .addFirst(new org.springframework.core.env.MapPropertySource(
                                "raw", Map.of(PriceLoadGate.ENABLED_PROPERTY, value))))
                .withPropertyValues("spring.profiles.active=test")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("명시적 false는 prod에서도 기동하며 적재 빈이 없다")
    void explicitFalse() {
        runner.withPropertyValues("spring.profiles.active=prod", PriceLoadGate.ENABLED_PROPERTY + "=false")
                .run(PriceLoadGateTest::assertNoLoader);
    }

    @Test
    @DisplayName("켜려면 출처 선언과 기록 폴더가 필요하고, 조회 API의 선언과 달라서는 안 된다")
    void requiredDeclarations() {
        ApplicationContextRunner test = runner.withPropertyValues("spring.profiles.active=test", ON);
        test.withPropertyValues(REPORTS).run(context -> assertThat(context).hasFailed());
        test.withPropertyValues(SYNTHETIC).run(context -> assertThat(context).hasFailed());
        test.withPropertyValues(REPORTS, PriceLoadGate.DATA_ORIGIN_PROPERTY + "=real")
                .run(context -> assertThat(context).hasFailed());
        test.withPropertyValues(
                        REPORTS, SYNTHETIC, "app.price.read-api.enabled=true", "app.price.read-api.data-origin=kamis")
                .run(context -> assertThat(context).hasFailed());
        test.withPropertyValues(
                        REPORTS,
                        SYNTHETIC,
                        "app.price.read-api.enabled=true",
                        "app.price.read-api.data-origin=synthetic")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ActualLoadService.class);
                    assertThat(context).hasSingleBean(PredictionLoadService.class);
                    assertThat(context).hasSingleBean(PriceLoadRunner.class);
                });
    }

    @Test
    @DisplayName("일회성 실행: 지정한 입력만 적재하고, 지정하지 않으면 아무것도 하지 않는다")
    void runnerUsesOnlyDeclaredInputs() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        new PriceLoadRunner(new PriceLoadProperties("r", null, null), actuals, predictions)
                .run(new DefaultApplicationArguments());
        verifyNoInteractions(actuals, predictions);

        new PriceLoadRunner(
                        new PriceLoadProperties(
                                "r",
                                new PriceLoadProperties.Actuals("snapshot", "RULE"),
                                new PriceLoadProperties.Predictions(
                                        "artifact.json", "key", "model", "2026-11-07T09:00:00", Map.of(1, "D1"))),
                        actuals,
                        predictions)
                .run(new DefaultApplicationArguments());

        verify(actuals).load(Path.of("snapshot"), "RULE");
        ArgumentCaptor<PredictionLoadService.Request> request =
                ArgumentCaptor.forClass(PredictionLoadService.Request.class);
        verify(predictions).load(any(), request.capture());
        assertThat(request.getValue())
                .isEqualTo(new PredictionLoadService.Request(
                        "key", "model", LocalDateTime.of(2026, 11, 7, 9, 0), Map.of(1, "D1")));
    }

    @Test
    @DisplayName("설정 키 바인딩: horizon → 간격 이름")
    void bindsProperties() {
        runner.withPropertyValues(
                        "spring.profiles.active=local",
                        ON,
                        SYNTHETIC,
                        REPORTS,
                        "app.price.load.predictions.batch-key=k",
                        "app.price.load.predictions.intervals.1=D1",
                        "app.price.load.predictions.intervals.28=D28")
                .run(context -> {
                    PriceLoadProperties properties = context.getBean(PriceLoadProperties.class);
                    assertThat(properties.actuals()).isNull();
                    assertThat(properties.predictions().batchKey()).isEqualTo("k");
                    assertThat(properties.predictions().intervals())
                            .containsExactlyInAnyOrderEntriesOf(Map.of(1, "D1", 28, "D28"));
                });
    }
}
