package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.agrihungry.global.config.MyBatisConfig;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.service.ServiceItemList;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;

/** 적재 스위치의 빈 구성·기동 거부·일회성 실행(DB 없음). */
class PriceLoadGateTest {

    private static final String ON = PriceLoadGate.ENABLED_PROPERTY + "=true";
    private static final String SYNTHETIC = PriceLoadGate.DATA_ORIGIN_PROPERTY + "=synthetic";
    private static final String REPORTS = "app.price.load.report-dir=target/price-load-gate-test";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(SqlSessionFactory.class, PriceLoadGateTest::sqlSessionFactory)
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(MyBatisConfig.class, PriceLoadGate.class, PriceLoadConfiguration.class);

    /** 실제 {@code @MapperScan}과 저장소의 매퍼 XML을 읽는다. DB에는 연결하지 않는다. */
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

    private static void assertNoLoader(org.springframework.boot.test.context.assertj.AssertableApplicationContext c) {
        assertThat(c).hasNotFailed();
        // 매퍼 빈은 스캔이 스위치와 무관하게 만든다. 부르는 적재 빈이 없다.
        assertThat(c).hasSingleBean(PriceWriteMapper.class);
        assertThat(c).doesNotHaveBean(PriceLoadJournal.class);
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
    @DisplayName("local·test용 설정(출처·기록 폴더만)은 prod와 그 밖의 프로필에서 기동 실패")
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
                    assertThat(context).hasSingleBean(PriceWriteMapper.class);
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
        new PriceLoadRunner(new PriceLoadProperties("r", null, null), actuals, predictions, null, false)
                .run(new DefaultApplicationArguments());
        verifyNoInteractions(actuals, predictions);

        new PriceLoadRunner(
                        new PriceLoadProperties(
                                "r",
                                new PriceLoadProperties.Actuals("snapshot", "RULE", null),
                                new PriceLoadProperties.Predictions(
                                        "artifact.json", "key", "model", "2026-11-07T09:00:00", Map.of(1, "D1"))),
                        actuals,
                        predictions,
                        null,
                        false)
                .run(new DefaultApplicationArguments());

        verify(actuals).load(Path.of("snapshot"), "RULE");
        ArgumentCaptor<PredictionLoadService.Request> request =
                ArgumentCaptor.forClass(PredictionLoadService.Request.class);
        verify(predictions).load(any(), request.capture());
        assertThat(request.getValue())
                .isEqualTo(new PredictionLoadService.Request(
                        "key", "model", LocalDateTime.of(2026, 11, 7, 9, 0), Map.of(1, "D1")));
    }

    // ------------------------------------------------------------------ prod 실측 일회성 적재

    private static final String KAMIS = PriceLoadGate.DATA_ORIGIN_PROPERTY + "=kamis";
    private static final String SERVICE_SCOPE = PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=service-list";
    private static final String APPROVAL = PriceLoadGate.PRODUCTION_APPROVAL_PROPERTY + "=TEST-APPROVAL-1";
    private static final List<String> PRODUCTION = List.of(ON, KAMIS, SERVICE_SCOPE, APPROVAL, REPORTS);

    private ApplicationContextRunner production(String profiles, List<String> settings) {
        return runner.withPropertyValues("spring.profiles.active=" + profiles)
                .withPropertyValues(settings.toArray(String[]::new));
    }

    private static void assertRefused(
            org.springframework.boot.test.context.assertj.AssertableApplicationContext context, String... messages) {
        assertThat(context).hasFailed();
        assertThat(context.getStartupFailure())
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .satisfies(cause -> assertThat(cause.getMessage()).contains(messages));
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,test", "prod,local", "prod,staging"})
    @DisplayName("prod는 조건을 모두 갖추면 적재 빈이 생긴다. 목록은 저장소의 승인 파일")
    void productionAllowed(String profiles) {
        production(profiles, PRODUCTION).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ActualLoadService.class);
            assertThat(context).hasSingleBean(PriceLoadRunner.class);
            PriceLoadGate gate = context.getBean(PriceLoadGate.class);
            assertThat(gate.actualScopeList()).isEqualTo(ServiceItemList.bundled());
            assertThat(gate.productionApproval()).isEqualTo("TEST-APPROVAL-1");
            assertThat(gate.production()).isTrue();
        });
    }

    static Stream<Arguments> productionViolations() {
        String data = PriceLoadGate.DATA_ORIGIN_PROPERTY;
        String scope = PriceLoadGate.ACTUAL_SCOPE_PROPERTY;
        String approval = PriceLoadGate.PRODUCTION_APPROVAL_PROPERTY;
        String predictions = PriceLoadGate.PREDICTIONS_PROPERTY;
        return Stream.of(
                Arguments.of("출처 없음", KAMIS, null, data),
                Arguments.of("synthetic", KAMIS, SYNTHETIC, data + "=kamis"),
                Arguments.of("범위 없음(기본 전체)", SERVICE_SCOPE, null, scope + "=service-list"),
                Arguments.of("범위 all", SERVICE_SCOPE, scope + "=all", scope + "=service-list"),
                Arguments.of("승인 값 없음", APPROVAL, null, approval),
                Arguments.of("승인 값 빈 문자열", APPROVAL, approval + "=", approval),
                Arguments.of("승인 값 true", APPROVAL, approval + "=true", approval),
                Arguments.of("승인 값 FALSE", APPROVAL, approval + "=FALSE", approval),
                Arguments.of("승인 값 65자", APPROVAL, approval + "=" + "a".repeat(65), approval),
                Arguments.of("예측 산출물", null, predictions + ".artifact=a.json", predictions),
                Arguments.of("예측 배치 키만", null, predictions + ".batch-key=k", predictions),
                Arguments.of("예측 간격만", null, predictions + ".intervals.1=D1", predictions),
                Arguments.of("값이 빈 예측 키", null, predictions + ".model-version=", predictions),
                Arguments.of("접두어 자체", null, predictions + "=x", predictions),
                Arguments.of("값이 빈 v2 예측 머리", null, predictions + ".manifest=", predictions));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("productionViolations")
    @DisplayName("prod는 조건 하나만 어긋나도 기동 실패하고 어긴 조건을 알린다")
    void productionRefused(String name, String removed, String added, String message) {
        List<String> settings = new ArrayList<>(PRODUCTION);
        if (removed != null) {
            assertThat(settings.remove(removed)).isTrue();
        }
        if (added != null) {
            settings.add(added);
        }
        production("prod", settings).run(context -> assertRefused(context, message));
    }

    @Test
    @DisplayName("prod는 승인 대기(pending) 제공 목록이면 기동 실패. local·test의 목록 범위는 pending도 읽는다")
    void productionRefusesPendingList() {
        ApplicationContextRunner pending = runner.withBean(
                ServiceItemList.class, () -> ServiceCatalogFixture.withStatus(ServiceItemList.ApprovalStatus.PENDING));
        pending.withPropertyValues("spring.profiles.active=prod")
                .withPropertyValues(PRODUCTION.toArray(String[]::new))
                .run(context -> assertRefused(context, "approval_status=approved", "상태 pending"));
        pending.withPropertyValues("spring.profiles.active=local", ON, SYNTHETIC, SERVICE_SCOPE, REPORTS)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("prod에서도 조회 API의 출처 선언과 달라서는 안 된다")
    void productionOriginMustMatchReadApi() {
        production("prod", PRODUCTION)
                .withPropertyValues("app.price.read-api.enabled=true", "app.price.read-api.data-origin=synthetic")
                .run(context -> assertRefused(context, "app.price.read-api.data-origin"));
    }

    @ParameterizedTest
    @CsvSource({
        "APP_PRICE_LOAD_DATAORIGIN, APP_PRICE_LOAD_PRODUCTIONAPPROVAL, APP_PRICE_LOAD_REPORTDIR,"
                + " APP_PRICE_LOAD_ACTUALS_SNAPSHOTDIR, APP_PRICE_LOAD_ACTUALS_CALCRULEVERSION",
        "APP_PRICE_LOAD_DATA_ORIGIN, APP_PRICE_LOAD_PRODUCTION_APPROVAL, APP_PRICE_LOAD_REPORT_DIR,"
                + " APP_PRICE_LOAD_ACTUALS_SNAPSHOT_DIR, APP_PRICE_LOAD_ACTUALS_CALC_RULE_VERSION"
    })
    @DisplayName("환경 변수 두 표기만으로 prod 조건과 실측 입력이 읽힌다")
    void productionFromEnvironmentVariables(
            String origin, String approval, String reports, String snapshot, String rule) {
        Map<String, Object> variables = Map.of(
                "APP_PRICE_LOAD_ENABLED",
                "true",
                origin,
                "kamis",
                "APP_PRICE_LOAD_ACTUALS_SCOPE",
                "service-list",
                approval,
                "TEST-APPROVAL-1",
                reports,
                "target/price-load-gate-test",
                snapshot,
                "snapshot",
                rule,
                "RULE");
        environmentVariables(runner, variables)
                .withPropertyValues("spring.profiles.active=prod")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PriceLoadGate.class).productionApproval())
                            .isEqualTo("TEST-APPROVAL-1");
                    PriceLoadProperties properties = context.getBean(PriceLoadProperties.class);
                    assertThat(properties.reportDir()).isEqualTo("target/price-load-gate-test");
                    assertThat(properties.actuals())
                            .isEqualTo(new PriceLoadProperties.Actuals("snapshot", "RULE", "service-list"));
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "APP_PRICE_LOAD_PREDICTIONS_ARTIFACT",
                "APP_PRICE_LOAD_PREDICTIONS_BATCHKEY",
                "APP_PRICE_LOAD_PREDICTIONS_BATCH_KEY",
                "APP_PRICE_LOAD_PREDICTIONS_MODEL_VERSION",
                "APP_PRICE_LOAD_PREDICTIONS_INTERVALS_1",
                "APP_PRICE_LOAD_PREDICTIONS"
            })
    @DisplayName("환경 변수로 준 v1 예측 설정은 두 표기 모두 prod에서 거부한다")
    void productionRefusesPredictionEnvironmentVariables(String variable) {
        environmentVariables(production("prod", PRODUCTION), Map.of(variable, "x"))
                .run(context -> assertRefused(context, PriceLoadGate.PREDICTIONS_PROPERTY));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test"})
    @DisplayName("local·test: 승인 값 없이 기본 범위는 전체, 목록 범위를 고를 수 있고 예측 설정도 그대로 받는다")
    void developmentUnchanged(String profile) {
        ApplicationContextRunner development = runner.withPropertyValues(
                "spring.profiles.active=" + profile,
                ON,
                SYNTHETIC,
                REPORTS,
                PriceLoadGate.PREDICTIONS_PROPERTY + ".batch-key=k");
        development.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PriceLoadGate.class).actualScopeList()).isNull();
            assertThat(context.getBean(PriceLoadGate.class).production()).isFalse();
            assertThat(context.getBean(PriceLoadGate.class).productionApproval())
                    .isNull();
        });
        development
                .withPropertyValues(PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=all")
                .run(context -> assertThat(context.getBean(PriceLoadGate.class).actualScopeList())
                        .isNull());
        development.withPropertyValues(SERVICE_SCOPE, APPROVAL).run(context -> {
            assertThat(context.getBean(PriceLoadGate.class).actualScopeList()).isNotNull();
            assertThat(context.getBean(PriceLoadGate.class).productionApproval())
                    .isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Service-List", "ALL", "service_list", "listed"})
    @DisplayName("알 수 없는 적재 범위는 켤 때 기동 실패, 꺼져 있으면 읽지 않는다")
    void unknownScope(String value) {
        String scope = PriceLoadGate.ACTUAL_SCOPE_PROPERTY + "=" + value;
        runner.withPropertyValues("spring.profiles.active=test", ON, SYNTHETIC, REPORTS, scope)
                .run(context -> assertRefused(context, PriceLoadGate.ACTUAL_SCOPE_PROPERTY));
        runner.withPropertyValues("spring.profiles.active=prod", scope).run(PriceLoadGateTest::assertNoLoader);
    }

    @Test
    @DisplayName("목록 범위의 실행은 목록을 넘겨 적재하고, 범위만 주고 표본 폴더를 빠뜨리면 실패한다")
    void runnerUsesServiceListScope() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        ServiceItemList list = ServiceItemList.bundled();
        new PriceLoadRunner(
                        new PriceLoadProperties(
                                "r", new PriceLoadProperties.Actuals("snapshot", "RULE", "service-list"), null),
                        actuals,
                        predictions,
                        list,
                        true)
                .run(new DefaultApplicationArguments());
        verify(actuals).load(Path.of("snapshot"), "RULE", list);
        verifyNoMoreInteractions(actuals);
        verifyNoInteractions(predictions);

        PriceLoadRunner missing = new PriceLoadRunner(
                new PriceLoadProperties("r", new PriceLoadProperties.Actuals(null, "RULE", "service-list"), null),
                actuals,
                predictions,
                list,
                true);
        assertThatThrownBy(() -> missing.run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("SNAPSHOT_DIR_NOT_SET"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("prod의 runner는 게이트를 지나온 예측 입력이 있으면 실측도 적재하지 않고 실패한다")
    void productionRunnerRefusesBoundPredictions(boolean withActuals) {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadRunner refused = new PriceLoadRunner(
                new PriceLoadProperties(
                        "r",
                        withActuals ? new PriceLoadProperties.Actuals("snapshot", "RULE", "service-list") : null,
                        new PriceLoadProperties.Predictions(null, null, null, null, null)),
                actuals,
                predictions,
                ServiceItemList.bundled(),
                true);

        assertThatThrownBy(() -> refused.run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class,
                        e -> assertThat(e.code()).isEqualTo("PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION"));
        verifyNoInteractions(actuals, predictions);
    }

    // ------------------------------------------------------------------ prod 예측 적재(SCRUM-122)

    private static final String MANIFEST = PriceLoadGate.MANIFEST_PROPERTY + "=batch/forecast-batch.json";

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,test", "prod,local"})
    @DisplayName("prod는 v2 머리 하나만 더하면 기동하고, 범위만 있는 실측 설정과 머리가 바인딩된다")
    void productionAllowsManifest(String profiles) {
        production(profiles, PRODUCTION).withPropertyValues(MANIFEST).run(context -> {
            assertThat(context).hasNotFailed();
            PriceLoadProperties properties = context.getBean(PriceLoadProperties.class);
            assertThat(properties.predictions()).isEqualTo(manifestOnly("batch/forecast-batch.json"));
            assertThat(properties.actuals()).isEqualTo(new PriceLoadProperties.Actuals(null, null, "service-list"));
        });
    }

    @Test
    @DisplayName("prod는 환경 변수로 준 v2 머리를 받는다")
    void productionAllowsManifestEnvironmentVariable() {
        environmentVariables(
                        production("prod", PRODUCTION),
                        Map.of("APP_PRICE_LOAD_PREDICTIONS_MANIFEST", "batch/forecast-batch.json"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PriceLoadProperties.class).predictions())
                            .isEqualTo(manifestOnly("batch/forecast-batch.json"));
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "artifact=a.json",
                "batch-key=k",
                "model-version=",
                "generated-at=2026-11-07T09:00:00",
                "intervals.1=D1_D7_D14_D28",
                "intervals.1=D1"
            })
    @DisplayName("prod는 머리와 함께라도 v1 예측 설정(간격 라벨 포함)이 있으면 기동 실패")
    void productionRefusesLegacyKeyWithManifest(String legacy) {
        production("prod", PRODUCTION)
                .withPropertyValues(MANIFEST, PriceLoadGate.PREDICTIONS_PROPERTY + "." + legacy)
                .run(context -> assertRefused(context, PriceLoadGate.PREDICTIONS_PROPERTY));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "APP_PRICE_LOAD_PREDICTIONS_ARTIFACT",
                "APP_PRICE_LOAD_PREDICTIONS_BATCHKEY",
                "APP_PRICE_LOAD_PREDICTIONS_BATCH_KEY",
                "APP_PRICE_LOAD_PREDICTIONS_MODEL_VERSION",
                "APP_PRICE_LOAD_PREDICTIONS_GENERATEDAT",
                "APP_PRICE_LOAD_PREDICTIONS_INTERVALS_1"
            })
    @DisplayName("prod는 머리와 함께 준 v1 환경 변수도 두 표기 모두 거부한다")
    void productionRefusesLegacyEnvironmentVariableWithManifest(String variable) {
        environmentVariables(
                        production("prod", PRODUCTION),
                        Map.of("APP_PRICE_LOAD_PREDICTIONS_MANIFEST", "batch/forecast-batch.json", variable, "x"))
                .run(context -> assertRefused(context, PriceLoadGate.PREDICTIONS_PROPERTY));
    }

    @Test
    @DisplayName("prod는 머리를 줘도 기존 조건(범위·승인·출처)을 그대로 요구한다")
    void productionManifestKeepsConditions() {
        for (String removed : List.of(KAMIS, SERVICE_SCOPE, APPROVAL)) {
            List<String> settings = new ArrayList<>(PRODUCTION);
            settings.remove(removed);
            settings.add(MANIFEST);
            production("prod", settings).run(context -> assertThat(context).hasFailed());
        }
    }

    private static PriceLoadRunner productionRunOnce(
            PriceLoadProperties.Actuals actual,
            PriceLoadProperties.Predictions prediction,
            ActualLoadService actuals,
            PredictionLoadService predictions) {
        return new PriceLoadRunner(
                new PriceLoadProperties("r", actual, prediction),
                actuals,
                predictions,
                ServiceItemList.bundled(),
                true,
                true);
    }

    @Test
    @DisplayName("prod: 예측 설정이 없으면 지금처럼 실측만 적재한다")
    void productionActualsOnlyUnchanged() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);

        productionRunOnce(
                        new PriceLoadProperties.Actuals("snapshot", "RULE", "service-list"), null, actuals, predictions)
                .run(new DefaultApplicationArguments());

        verify(actuals).load(Path.of("snapshot"), "RULE", ServiceItemList.bundled());
        verifyNoMoreInteractions(actuals);
        verifyNoInteractions(predictions);
    }

    @Test
    @DisplayName("prod: 실측과 머리를 함께 주면 둘 다, 범위와 머리만 주면 예측만 적재한다")
    void productionLoadsManifest() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadProperties.Predictions manifest = manifestOnly("batch/forecast-batch.json");

        productionRunOnce(
                        new PriceLoadProperties.Actuals("snapshot", "RULE", "service-list"),
                        manifest,
                        actuals,
                        predictions)
                .run(new DefaultApplicationArguments());
        verify(actuals).load(Path.of("snapshot"), "RULE", ServiceItemList.bundled());
        verify(predictions).loadManifest(Path.of("batch/forecast-batch.json"));

        ActualLoadService untouched = mock(ActualLoadService.class);
        PredictionLoadService only = mock(PredictionLoadService.class);
        productionRunOnce(new PriceLoadProperties.Actuals(null, null, "service-list"), manifest, untouched, only)
                .run(new DefaultApplicationArguments());
        verify(only).loadManifest(Path.of("batch/forecast-batch.json"));
        verifyNoInteractions(untouched);
    }

    @ParameterizedTest
    @CsvSource(
            value = {"NULL, RULE", "snapshot-is-blank, RULE"},
            nullValues = "NULL")
    @DisplayName("prod: 표본 폴더나 규칙 버전 중 하나라도 줬으면 \"예측만\"으로 보지 않는다")
    void productionPartialActualsFail(String snapshot, String rule) {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadRunner refused = productionRunOnce(
                new PriceLoadProperties.Actuals(snapshot == null ? null : "", rule, "service-list"),
                manifestOnly("batch/forecast-batch.json"),
                actuals,
                predictions);

        assertThatThrownBy(() -> refused.run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("SNAPSHOT_DIR_NOT_SET"));
        verifyNoInteractions(actuals, predictions);
    }

    // ------------------------------------------------------------------ v2 머리(SCRUM-71)

    private static PriceLoadProperties.Predictions manifestOnly(String manifest) {
        return new PriceLoadProperties.Predictions(null, null, null, null, null, manifest);
    }

    @Test
    @DisplayName("v2: 머리만 주면 머리 경로로 적재하고 v1 경로는 부르지 않는다")
    void runnerLoadsManifest() {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        new PriceLoadRunner(
                        new PriceLoadProperties(
                                "r",
                                new PriceLoadProperties.Actuals("snapshot", "RULE", null),
                                manifestOnly("batch/forecast-batch.json")),
                        actuals,
                        predictions,
                        null,
                        false,
                        true)
                .run(new DefaultApplicationArguments());

        verify(actuals).load(Path.of("snapshot"), "RULE");
        verify(predictions).loadManifest(Path.of("batch/forecast-batch.json"));
        verifyNoMoreInteractions(predictions);
    }

    static Stream<Arguments> mixedPredictionInputs() {
        Map<Integer, String> intervals = Map.of(1, "D1");
        return Stream.of(
                Arguments.of("산출물", new PriceLoadProperties.Predictions("a.json", null, null, null, null, "m")),
                Arguments.of("배치 키", new PriceLoadProperties.Predictions(null, "k", null, null, null, "m")),
                Arguments.of("모델 버전", new PriceLoadProperties.Predictions(null, null, "v", null, null, "m")),
                Arguments.of(
                        "생성 시각",
                        new PriceLoadProperties.Predictions(null, null, null, "2026-11-07T09:00:00", null, "m")),
                Arguments.of("간격", new PriceLoadProperties.Predictions(null, null, null, null, intervals, "m")),
                Arguments.of("빈 배치 키", new PriceLoadProperties.Predictions(null, "", null, null, null, "m")),
                Arguments.of("빈 머리 + 산출물", new PriceLoadProperties.Predictions("a.json", null, null, null, null, "")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mixedPredictionInputs")
    @DisplayName("v2 머리와 v1 값을 섞으면 실측을 포함해 아무것도 적재하지 않고 실패한다")
    void mixedPredictionInputsFail(String name, PriceLoadProperties.Predictions mixed) {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadRunner runner = new PriceLoadRunner(
                new PriceLoadProperties("r", new PriceLoadProperties.Actuals("snapshot", "RULE", null), mixed),
                actuals,
                predictions,
                null,
                false);

        assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("PREDICTION_INPUT_MIXED"));
        verifyNoInteractions(actuals, predictions);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    @DisplayName("v2: 머리 경로가 비어 있으면 실측도 적재하지 않고 실패한다")
    void blankManifestFails(String manifest) {
        ActualLoadService actuals = mock(ActualLoadService.class);
        PredictionLoadService predictions = mock(PredictionLoadService.class);
        PriceLoadRunner runner = new PriceLoadRunner(
                new PriceLoadProperties(
                        "r", new PriceLoadProperties.Actuals("snapshot", "RULE", null), manifestOnly(manifest)),
                actuals,
                predictions,
                null,
                false);

        assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(
                        PriceLoadException.class, e -> assertThat(e.code()).isEqualTo("MANIFEST_NOT_SET"));
        verifyNoInteractions(actuals, predictions);
    }

    @Test
    @DisplayName("v2: 설정 키 manifest가 바인딩되고 v1 값은 비어 있다")
    void bindsManifest() {
        runner.withPropertyValues(
                        "spring.profiles.active=test",
                        ON,
                        SYNTHETIC,
                        REPORTS,
                        PriceLoadGate.PREDICTIONS_PROPERTY + ".manifest=batch/forecast-batch.json")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PriceLoadProperties.class).predictions())
                            .isEqualTo(manifestOnly("batch/forecast-batch.json"));
                });
    }

    private static ApplicationContextRunner environmentVariables(
            ApplicationContextRunner base, Map<String, Object> variables) {
        return base.withInitializer(context -> {
            context.getEnvironment()
                    .getPropertySources()
                    .replace(
                            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                            new SystemEnvironmentPropertySource(
                                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
            ConfigurationPropertySources.attach(context.getEnvironment());
        });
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
