package com.agrihungry.post.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.post.config.CommunityConfig;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.service.ConfiguredRegionItemAvailability;
import com.agrihungry.price.service.ServiceListRegionItemAvailability;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/** {@code app.community.item-source}의 빈 선택과 기동 거부(DB 없음, 저장소는 대역). */
class ItemSourceSelectionTest {

    private static final String SOURCE = "app.community.item-source=";
    private static final String PRICE = SOURCE + "price-catalog";
    private static final String READ_API = PriceReadApiGate.ENABLED_PROPERTY + "=true";
    private static final String ORIGIN = PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(PriceCatalogMapper.class, ServiceCatalogFixture::repositoryDouble)
            .withUserConfiguration(
                    PriceReadApiGate.class,
                    ConfiguredRegionItemAvailability.class,
                    ServiceListRegionItemAvailability.class,
                    CommunityConfig.class);

    @Test
    @DisplayName("기본(값 없음)은 설정 카탈로그이며 app.community.items를 그대로 쓴다")
    void defaultIsConfig() {
        runner.withPropertyValues("app.community.items[0].id=7", "app.community.items[0].name=합성품목")
                .run(context -> {
                    assertThat(context).hasSingleBean(ItemCatalog.class);
                    assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(ConfigItemCatalog.class);
                    assertThat(context.getBean(ItemCatalog.class).find(7)).isPresent();
                });
    }

    @Test
    @DisplayName("가격 조회 API를 켜도 item-source를 바꾸지 않으면 설정 카탈로그다(prod의 config도 기동)")
    void configUnaffectedByPriceApi() {
        runner.withPropertyValues("spring.profiles.active=test", READ_API, ORIGIN)
                .run(context -> assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(ConfigItemCatalog.class));
        runner.withPropertyValues("spring.profiles.active=prod", SOURCE + "config")
                .run(context -> assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(ConfigItemCatalog.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local"})
    @DisplayName("local·test에서 가격 조회 API와 함께 price-catalog를 고르면 가격 카탈로그다")
    void priceCatalog(String profile) {
        runner.withPropertyValues("spring.profiles.active=" + profile, PRICE, READ_API, ORIGIN)
                .run(context -> {
                    assertThat(context).hasSingleBean(ItemCatalog.class);
                    assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(PriceItemCatalog.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "price", "PRICE-CATALOG", "price_catalog", "Config"})
    @DisplayName("알 수 없는 item-source는 빈 값까지 기동 실패")
    void unknownValue(String value) {
        runner.withPropertyValues("spring.profiles.active=test", SOURCE + value, READ_API, ORIGIN)
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("app.community.item-source는 config 또는 price-catalog"));
    }

    @Test
    @DisplayName("price-catalog에 app.community.items가 함께 있으면 기동 실패")
    void bothSources() {
        runner.withPropertyValues(
                        "spring.profiles.active=test",
                        PRICE,
                        READ_API,
                        ORIGIN,
                        "app.community.items[0].id=7",
                        "app.community.items[0].name=합성품목")
                .run(context ->
                        assertThat(context).getFailure().rootCause().hasMessageContaining("app.community.items를 비워야"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local", "prod", "prod,local"})
    @DisplayName("가격 조회 API가 꺼진 price-catalog는 prod를 포함해 기동 실패하고 메시지가 원인을 말한다")
    void requiresReadApi(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles, PRICE)
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("가격 조회 API가 켜져 있어야")
                        .hasMessageContaining(PriceReadApiGate.ENABLED_PROPERTY + "=true")
                        .hasMessageNotContaining("local·test 프로필 전용"));
    }

    @Test
    @DisplayName("prod에서 가격 조회 API까지 켜면 기존 게이트가 기동을 막는다")
    void prodCannotEnable() {
        runner.withPropertyValues("spring.profiles.active=prod", PRICE, READ_API, ORIGIN)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("prod에서 가격 조회 API를 운영 조건대로 켜면 price-catalog는 기동하고 가격 카탈로그다(미지정은 설정 카탈로그)")
    void prodPriceCatalogWithProductionReadApi() {
        String[] production = {
            "spring.profiles.active=prod",
            READ_API,
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list"
        };
        runner.withPropertyValues(production)
                .run(context -> assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(ConfigItemCatalog.class));
        runner.withPropertyValues(production).withPropertyValues(PRICE).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ItemCatalog.class);
            assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(PriceItemCatalog.class);
        });
    }

    @Test
    @DisplayName("prod에서도 알 수 없는 값, items와 함께 지정은 기동 실패")
    void prodKeepsOtherRefusals() {
        String[] production = {
            "spring.profiles.active=prod",
            READ_API,
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=kamis",
            PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY + "=service-list"
        };
        runner.withPropertyValues(production)
                .withPropertyValues(SOURCE + "price")
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("app.community.item-source는 config 또는 price-catalog"));
        runner.withPropertyValues(production)
                .withPropertyValues(PRICE, "app.community.items[0].id=7", "app.community.items[0].name=합성품목")
                .run(context ->
                        assertThat(context).getFailure().rootCause().hasMessageContaining("app.community.items를 비워야"));
    }

    @Test
    @DisplayName("운영 환경 변수 APP_COMMUNITY_ITEMSOURCE=price-catalog(prod.env → 컨테이너 환경)가 item-source로 묶인다")
    void environmentVariableBinds() {
        runner.withInitializer(context -> context.getEnvironment()
                        .getPropertySources()
                        .addFirst(new SystemEnvironmentPropertySource(
                                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                Map.of(
                                        "SPRING_PROFILES_ACTIVE", "prod",
                                        "APP_PRICE_READAPI_ENABLED", "true",
                                        "APP_PRICE_READAPI_AVAILABILITY_SOURCE", "service-list",
                                        "APP_PRICE_READAPI_DATAORIGIN", "kamis",
                                        "APP_COMMUNITY_ITEMSOURCE", "price-catalog"))))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ItemCatalog.class)).isInstanceOf(PriceItemCatalog.class);
                });
    }

    @Test
    @DisplayName("배포 설정은 price-catalog를 고르지 않는다")
    void shippedConfigurationKeepsConfig() throws IOException {
        for (String file : List.of("application.yml", "application-prod.yml", "application-local.example.yml")) {
            for (PropertySource<?> source : new YamlPropertySourceLoader().load(file, new ClassPathResource(file))) {
                Object value = source.getProperty("app.community.item-source");
                assertThat(value == null ? "config" : value.toString()).as(file).isEqualTo("config");
            }
        }
    }
}
