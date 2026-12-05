package com.agrihungry.price.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.controller.PriceController;
import com.agrihungry.price.controller.PricePredictionController;
import com.agrihungry.price.controller.PricePredictionDisabledController;
import com.agrihungry.price.controller.PriceReadApiDisabledController;
import com.agrihungry.price.repository.PriceActualJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PricePredictionJdbcRepository;
import com.agrihungry.price.service.ConfiguredRegionItemAvailability;
import com.agrihungry.price.service.PriceQueryService;
import com.agrihungry.price.service.RegionItemAvailability;
import com.agrihungry.price.service.ServiceListRegionItemAvailability;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * 가격 조회 API 스위치의 빈 구성과 기동 거부를 실제 조건 평가로 본다(DB 없음, 저장소는 대역). 꺼짐이면 임시 조합 규칙({@link ConfiguredRegionItemAvailability})을 포함한
 * 조회 빈이 아예 없어야 한다.
 */
class PriceReadApiGateTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(PriceCatalogJdbcRepository.class, ServiceCatalogFixture::repositoryDouble)
            .withBean(PriceActualJdbcRepository.class, () -> mock(PriceActualJdbcRepository.class))
            .withBean(PricePredictionJdbcRepository.class, () -> mock(PricePredictionJdbcRepository.class))
            .withUserConfiguration(
                    PriceReadApiGate.class,
                    ConfiguredRegionItemAvailability.class,
                    ServiceListRegionItemAvailability.class,
                    PriceQueryService.class,
                    PriceController.class,
                    PricePredictionController.class,
                    PriceReadApiDisabledController.class,
                    PricePredictionDisabledController.class);

    @Test
    @DisplayName("기본(값 없음): 조회 빈·임시 조합 규칙 없음, 꺼짐 컨트롤러만")
    void defaultOff() {
        runner.withPropertyValues("spring.profiles.active=test").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(PriceController.class);
            assertThat(context).doesNotHaveBean(PriceQueryService.class);
            assertThat(context).doesNotHaveBean(RegionItemAvailability.class);
            assertThat(context).hasSingleBean(PriceReadApiDisabledController.class);
        });
    }

    @Test
    @DisplayName("명시적 false도 꺼짐. prod 프로필에서도 기동한다")
    void explicitFalse() {
        runner.withPropertyValues("spring.profiles.active=prod", PriceReadApiGate.ENABLED_PROPERTY + "=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PriceQueryService.class);
                    assertThat(context).doesNotHaveBean(RegionItemAvailability.class);
                    assertThat(context).hasSingleBean(PriceReadApiDisabledController.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local", "local,test", "TRUE"})
    @DisplayName("local·test 프로필에서 명시적 true: 조회 빈 등록, 꺼짐 컨트롤러 없음")
    void enabledInDevOrTest(String profilesOrValue) {
        String profiles = profilesOrValue.equals("TRUE") ? "test" : profilesOrValue;
        String value = profilesOrValue.equals("TRUE") ? "TRUE" : "true";
        runner.withPropertyValues(
                        "spring.profiles.active=" + profiles,
                        PriceReadApiGate.ENABLED_PROPERTY + "=" + value,
                        PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(PriceController.class);
                    assertThat(context).hasSingleBean(PriceQueryService.class);
                    assertThat(context).hasSingleBean(RegionItemAvailability.class);
                    assertThat(context).doesNotHaveBean(PriceReadApiDisabledController.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,local", "test,prod", "staging", "default"})
    @DisplayName("prod가 있거나 local·test가 없으면 true는 기동 실패")
    void enabledOutsideDevOrTest_fails(String profiles) {
        runner.withPropertyValues(
                        "spring.profiles.active=" + profiles,
                        PriceReadApiGate.ENABLED_PROPERTY + "=true",
                        PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining(PriceReadApiGate.ENABLED_PROPERTY);
                });
    }

    @Test
    @DisplayName("프로필이 하나도 없으면 true는 기동 실패")
    void enabledWithoutProfile_fails() {
        runner.withPropertyValues(PriceReadApiGate.ENABLED_PROPERTY + "=true")
                .run(context -> assertThat(context).hasFailed());
    }

    private static final String ON = PriceReadApiGate.ENABLED_PROPERTY + "=true";
    private static final String SERVICE_LIST = PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list";
    private static final String KAMIS = PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis";

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,staging"})
    @DisplayName("prod는 service-list + kamis + 설정 주입 목록 없음일 때 켜지고 서비스 목록 구현 하나가 등록된다")
    void productionEnabled(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles, ON, SERVICE_LIST, KAMIS)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(PriceController.class);
                    assertThat(context).hasSingleBean(PriceQueryService.class);
                    assertThat(context.getBean(RegionItemAvailability.class))
                            .isInstanceOf(ServiceListRegionItemAvailability.class);
                    assertThat(context).doesNotHaveBean(PriceReadApiDisabledController.class);
                    // 라벨을 주지 않으면 I-4는 계속 503이다.
                    assertThat(context).doesNotHaveBean(PricePredictionController.class);
                    assertThat(context).hasSingleBean(PricePredictionDisabledController.class);
                });
    }

    static Stream<Arguments> productionRefusals() {
        String config = PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=config";
        String synthetic = PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic";
        String regions = PriceReadApiGate.CONFIGURED_REGIONS_PROPERTY;
        return Stream.of(
                Arguments.of("출처 미지정(기본 config)", new String[] {ON, KAMIS}, "=service-list"),
                Arguments.of("출처 config", new String[] {ON, KAMIS, config}, "=service-list"),
                Arguments.of("synthetic", new String[] {ON, SERVICE_LIST, synthetic}, "=kamis"),
                Arguments.of("자료 출처 없음", new String[] {ON, SERVICE_LIST}, PriceReadApiGate.DATA_ORIGIN_PROPERTY),
                Arguments.of("설정 주입 목록", new String[] {ON, SERVICE_LIST, KAMIS, regions + ".3211=101"}, regions),
                Arguments.of("값이 빈 지역 키", new String[] {ON, SERVICE_LIST, KAMIS, regions + ".3211="}, regions),
                Arguments.of("배열 형태", new String[] {ON, SERVICE_LIST, KAMIS, regions + ".3211[0]=101"}, regions),
                Arguments.of("접두어 자체", new String[] {ON, SERVICE_LIST, KAMIS, regions + "=101"}, regions));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("productionRefusals")
    @DisplayName("prod에서 조건이 하나라도 어긋나면 기동 실패")
    void productionRefused(String name, String[] properties, String message) {
        runner.withPropertyValues("spring.profiles.active=prod")
                .withPropertyValues(properties)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining(message);
                });
    }

    @Test
    @DisplayName("환경 변수로 준 설정 주입 목록도 prod에서 거부한다")
    void productionRefusesRegionsFromEnvironmentVariable() {
        runner.withInitializer(context -> context.getEnvironment()
                        .getPropertySources()
                        .addFirst(new SystemEnvironmentPropertySource(
                                "test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                Map.of("APP_PRICE_READAPI_AVAILABILITY_REGIONS_3211", "101"))))
                .withPropertyValues("spring.profiles.active=prod", ON, SERVICE_LIST, KAMIS)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessageContaining(PriceReadApiGate.CONFIGURED_REGIONS_PROPERTY);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"staging", "default"})
    @DisplayName("운영 조건을 갖춰도 prod·local·test가 아니면 기동 실패")
    void serviceListOutsideAllowedProfiles_fails(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles, ON, SERVICE_LIST, KAMIS)
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local"})
    @DisplayName("local·test는 기본이 config이고 service-list를 고를 수 있다")
    void developmentSources(String profile) {
        String synthetic = PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic";
        runner.withPropertyValues("spring.profiles.active=" + profile, ON, synthetic)
                .run(context -> assertThat(context.getBean(RegionItemAvailability.class))
                        .isInstanceOf(ConfiguredRegionItemAvailability.class));
        runner.withPropertyValues("spring.profiles.active=" + profile, ON, synthetic, SERVICE_LIST)
                .run(context -> assertThat(context.getBean(RegionItemAvailability.class))
                        .isInstanceOf(ServiceListRegionItemAvailability.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Service-List", "CONFIG", "service_list", "db"})
    @DisplayName("알 수 없는 제공 목록 출처는 켤 때 기동 실패, 꺼져 있으면 읽지 않는다")
    void unknownSource(String value) {
        String source = PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=" + value;
        runner.withPropertyValues("spring.profiles.active=test", ON, KAMIS, source)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY);
                });
        runner.withPropertyValues("spring.profiles.active=prod", source)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "on", "1", "enabled"})
    @DisplayName("true/false 외 값은 조건 판정과 어긋날 수 있어 기동 실패")
    void ambiguousValue_fails(String value) {
        runner.withPropertyValues("spring.profiles.active=test", PriceReadApiGate.ENABLED_PROPERTY + "=" + value)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("true 또는 false");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"kamis", "synthetic", "KAMIS"})
    @DisplayName("켤 때 선언한 자료 출처가 그대로 응답 source가 된다")
    void declaredDataOrigin(String value) {
        runner.withPropertyValues(
                        "spring.profiles.active=test",
                        PriceReadApiGate.ENABLED_PROPERTY + "=true",
                        PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=" + value)
                .run(context -> assertThat(context.getBean(PriceReadApiGate.class)
                                .dataOrigin()
                                .source())
                        .isEqualTo(value.toUpperCase(Locale.ROOT)));
    }

    @Test
    @DisplayName("켜면서 자료 출처를 선언하지 않으면 KAMIS로 간주하지 않고 기동 실패")
    void enabledWithoutDataOrigin_fails() {
        runner.withPropertyValues("spring.profiles.active=test", PriceReadApiGate.ENABLED_PROPERTY + "=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining(PriceReadApiGate.DATA_ORIGIN_PROPERTY);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "mock", "real", "kamis-retail"})
    @DisplayName("kamis·synthetic 외의 자료 출처 값은 기동 실패")
    void unknownDataOrigin_fails(String value) {
        runner.withPropertyValues(
                        "spring.profiles.active=test",
                        PriceReadApiGate.ENABLED_PROPERTY + "=true",
                        PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=" + value)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessageContaining(PriceReadApiGate.DATA_ORIGIN_PROPERTY);
                });
    }

    @Test
    @DisplayName("I-4는 조회 API와 간격 라벨이 모두 있어야 동작하고(아니면 503 컨트롤러 하나), 라벨은 설정한 그대로다")
    void predictionNeedsSwitchAndInterval() {
        String on = PriceReadApiGate.ENABLED_PROPERTY + "=true";
        String origin = PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic";
        String interval = PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY";

        runner.withPropertyValues("spring.profiles.active=test", on, origin, interval)
                .run(context -> {
                    assertThat(context).hasSingleBean(PricePredictionController.class);
                    assertThat(context).doesNotHaveBean(PricePredictionDisabledController.class);
                    assertThat(context).doesNotHaveBean(PriceReadApiDisabledController.class);
                    assertThat(context.getBean(PriceReadApiGate.class).predictionInterval())
                            .isEqualTo("TEST_DAY");
                });
        // 라벨 미지정·false: I-4 전용 503 컨트롤러만
        for (String[] properties : new String[][] {
            {"spring.profiles.active=test", on, origin},
            {"spring.profiles.active=test", on, origin, PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=FALSE"}
        }) {
            runner.withPropertyValues(properties).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(PricePredictionController.class);
                assertThat(context).hasSingleBean(PricePredictionDisabledController.class);
                assertThat(context).doesNotHaveBean(PriceReadApiDisabledController.class);
            });
        }
        // 게이트 꺼짐: 라벨 유무와 무관하게 공통 503 컨트롤러만
        for (String[] properties : new String[][] {
            {"spring.profiles.active=test"},
            {"spring.profiles.active=test", interval},
            {"spring.profiles.active=prod", PriceReadApiGate.ENABLED_PROPERTY + "=false", interval}
        }) {
            runner.withPropertyValues(properties).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(PricePredictionController.class);
                assertThat(context).doesNotHaveBean(PricePredictionDisabledController.class);
                assertThat(context).hasSingleBean(PriceReadApiDisabledController.class);
            });
        }
        runner.withPropertyValues("spring.profiles.active=prod", on, origin, interval)
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ABCDEFGHIJKLMNOPQRSTU", "A\tB"})
    @DisplayName("저장할 수 없는 모양의 간격 라벨은 기동 실패")
    void invalidPredictionInterval_fails(String value) {
        runner.withPropertyValues(
                        "spring.profiles.active=test",
                        PriceReadApiGate.ENABLED_PROPERTY + "=true",
                        PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
                        PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=" + value)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessageContaining(PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY);
                });
    }

    @Test
    @DisplayName("저장소의 공통·prod·local 예시 설정은 스위치를 켜지 않고 자료 출처도 선언하지 않는다")
    void shippedConfigDoesNotEnable() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (String file : List.of("application.yml", "application-prod.yml", "application-local.example.yml")) {
            List<PropertySource<?>> sources = loader.load(file, new ClassPathResource(file));
            assertThat(sources).as(file).isNotEmpty();
            for (PropertySource<?> source : sources) {
                Object value = source.getProperty(PriceReadApiGate.ENABLED_PROPERTY);
                assertThat(value == null || "false".equalsIgnoreCase(value.toString()))
                        .as("%s: %s=%s", file, PriceReadApiGate.ENABLED_PROPERTY, value)
                        .isTrue();
                assertThat(source.getProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY))
                        .as(file)
                        .isNull();
                assertThat(source.getProperty(PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY))
                        .as(file)
                        .isNull();
                assertThat(source.getProperty(PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY))
                        .as(file)
                        .isNull();
            }
        }
    }
}
