package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.ai.config.AiConfig;
import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.global.exception.GlobalExceptionHandler;
import com.agrihungry.subscription.config.SubscriptionConfig;
import com.agrihungry.subscription.config.SubscriptionGate;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.controller.SubscriptionDisabledController;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.gateway.TossPaymentGateway;
import com.agrihungry.subscription.service.SubscriptionCycle;
import com.agrihungry.subscription.service.SubscriptionScheduler;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** DB 없이 구독 구성의 기동 검사, 저장소 기본 설정, 꺼짐 응답을 본다. */
class SubscriptionStartupTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[] {
        1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30,
        31, 32
    });

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class Auth {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(SubscriptionGate.class, SubscriptionConfig.class, AiConfig.class, Auth.class)
            .withBean(Clock.class, Clock::systemUTC)
            .withPropertyValues(
                    "app.auth.jwt.secret=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfGhIjKlMnOpQrStUvWx",
                    "app.ai.profiles.price-chat.model=m",
                    "app.ai.profiles.price-chat.daily-limit=30");

    private ApplicationContextRunner enabled() {
        return context.withPropertyValues(
                "spring.profiles.active=local",
                "app.subscription.enabled=true",
                "app.subscription.plan.daily-limits.price-chat=100",
                "app.subscription.encryption.keys.1=" + KEY,
                "app.subscription.encryption.active-key-version=1");
    }

    private static void assertFails(ApplicationContextRunner runner, String message) {
        runner.run(started -> assertThat(started).getFailure().hasStackTraceContaining(message));
    }

    @Test
    @DisplayName("기본은 꺼짐: 결제사·암호화 빈이 없고 키가 필요 없다")
    void disabledByDefault() {
        context.withPropertyValues("app.subscription.gateway=toss", "app.subscription.plan.daily-limits.price-chat=1")
                .run(started -> assertThat(started)
                        .hasNotFailed()
                        .doesNotHaveBean(PaymentGateway.class)
                        .doesNotHaveBean(BillingKeyCipher.class));
    }

    @Test
    @DisplayName("켜면 기본 결제사는 가짜다")
    void enabledWithFake() {
        enabled().run(started -> {
            assertThat(started).hasNotFailed().hasSingleBean(BillingKeyCipher.class);
            assertThat(started.getBean(PaymentGateway.class)).isInstanceOf(FakePaymentGateway.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,local"})
    @DisplayName("prod 프로필에서 켜면 기동 거부")
    void prodRefused(String profiles) {
        assertFails(enabled().withPropertyValues("spring.profiles.active=" + profiles), "prod 프로필에서 허용하지 않습니다");
    }

    @Test
    @DisplayName("스위치 값은 true/false만 받는다")
    void strictSwitch() {
        assertFails(context.withPropertyValues("app.subscription.enabled=yes"), "true 또는 false");
    }

    @Test
    @DisplayName("toss는 test_ 키만: 없음·live_는 기동 거부이며 키 값은 오류에 없다")
    void tossKeys() {
        ApplicationContextRunner toss = enabled().withPropertyValues("app.subscription.gateway=toss");
        assertFails(toss, "toss.secret-key가 필요합니다");
        toss.withPropertyValues("app.subscription.toss.secret-key=live_sk_do_not_use")
                .run(started -> assertThat(started)
                        .getFailure()
                        .hasStackTraceContaining("test_로 시작하는")
                        .satisfies(e -> {
                            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                                assertThat(String.valueOf(cause.getMessage())).doesNotContain("do_not_use");
                            }
                        }));
        toss.withPropertyValues("app.subscription.toss.secret-key=test_sk_local")
                .run(started ->
                        assertThat(started.getBean(PaymentGateway.class)).isInstanceOf(TossPaymentGateway.class));
        assertFails(enabled().withPropertyValues("app.subscription.gateway=other"), "fake 또는 toss");
    }

    @Test
    @DisplayName("플러스 한도가 무료보다 작거나 없는 용도면 기동 거부")
    void plusLimitBelowFree() {
        assertFails(enabled().withPropertyValues("app.subscription.plan.daily-limits.price-chat=29"), "무료 한도(30)");
        assertFails(enabled().withPropertyValues("app.subscription.plan.daily-limits.nothing=1"), "없는 AI 용도");
    }

    @Test
    @DisplayName("켰는데 빌링키 암호화 키가 없거나 JWT 키와 같으면 기동 거부")
    void encryptionKeyRequired() {
        ApplicationContextRunner base = context.withPropertyValues("app.subscription.enabled=true");
        assertFails(base, "encryption.active-key-version");
        assertFails(base.withPropertyValues("app.subscription.encryption.active-key-version=1"), "encryption.keys");
        assertFails(enabled().withPropertyValues("app.auth.jwt.secret=" + KEY), "must differ from the jwt secret");
    }

    @Test
    @DisplayName("임대·맞추기 대기가 결제사 응답 제한보다 짧거나 재시도 간격이 줄어들면 기동 거부")
    void schedulerValues() {
        assertFails(enabled().withPropertyValues("app.subscription.scheduler.lease=PT1M"), "scheduler.lease");
        assertFails(
                enabled().withPropertyValues("app.subscription.scheduler.reconcile-after=PT30S"),
                "scheduler.reconcile-after");
        assertFails(enabled().withPropertyValues("app.subscription.renewal.retry-delays=P3D,P1D"), "retry-delays");
        assertFails(enabled().withPropertyValues("app.subscription.scheduler.batch-size=0"), "batch-size");
    }

    @Test
    @DisplayName("주기 처리는 구독이 켜진 서비스 인스턴스에서만 만든다")
    void schedulerOnlyOnServiceInstance() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(SubscriptionCycle.class, () -> mock(SubscriptionCycle.class))
                .withUserConfiguration(SubscriptionScheduler.class);
        String on = "app.subscription.enabled=true";
        runner.withPropertyValues(on).run(started -> assertThat(started).hasSingleBean(SubscriptionScheduler.class));
        for (String[] off : new String[][] {
            {}, {on, "app.subscription.scheduler.enabled=false"}, {on, "app.price.load.exit-after-load=true"}
        }) {
            runner.withPropertyValues(off)
                    .run(started -> assertThat(started).doesNotHaveBean(SubscriptionScheduler.class));
        }
    }

    @Test
    @DisplayName("저장소의 application.yml: 꺼짐·가짜 결제사·월 990원·플러스 100/30·환불 7일")
    void repositoryDefaults() throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        List<PropertySource<?>> sources =
                new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        // 개발자 셸의 환경 변수가 기본값을 바꾸지 않게 한다.
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addLast(sources.getFirst());

        Binder binder = new Binder(
                ConfigurationPropertySources.get(environment), new PropertySourcesPlaceholdersResolver(environment));
        SubscriptionProperties properties =
                binder.bind("app.subscription", SubscriptionProperties.class).get();

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.gateway()).isEqualTo("fake");
        assertThat(properties.plan().code()).isEqualTo("plus-monthly");
        assertThat(properties.plan().name()).isEqualTo("agrimate 플러스");
        assertThat(properties.plan().amount()).isEqualTo(990);
        assertThat(properties.plan().refundWindow()).hasDays(7);
        assertThat(properties.plan().dailyLimits())
                .containsExactlyInAnyOrderEntriesOf(Map.of("price-chat", 100, "crop-coaching", 30));
        assertThat(properties.toss().responseTimeout()).hasSeconds(65);
        assertThat(properties.toss().connectTimeout()).hasSeconds(3);
        assertThat(properties.toss().secretKey()).isEmpty();
        assertThat(properties.toss().shortResponseTimeout()).hasSeconds(15);
        assertThat(properties.scheduler().enabled()).isTrue();
        assertThat(properties.scheduler().interval()).hasMinutes(1);
        assertThat(properties.scheduler().batchSize()).isEqualTo(20);
        assertThat(properties.scheduler().lease()).hasMinutes(3);
        assertThat(properties.scheduler().reconcileAfter()).hasMinutes(5);
        assertThat(properties.scheduler().alertAfter()).hasDays(1);
        assertThat(properties.scheduler().maxDeleteAttempts()).isEqualTo(5);
        assertThat(properties.renewal().retryDelays()).containsExactly(Duration.ofDays(1), Duration.ofDays(3));
        assertThat(properties.renewal().grace()).hasDays(3);
        assertThat(properties.renewal().providerErrorDelay()).hasHours(1);
    }

    @Test
    @DisplayName("꺼져 있으면 구독 API는 모두 503 SUBSCRIPTION_UNAVAILABLE")
    void disabledEndpoints() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SubscriptionDisabledController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        mvc.perform(put("/api/v1/subscription/payment-method"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_UNAVAILABLE"));
        for (String path : new String[] {"", "/plan", "/payments"}) {
            mvc.perform(get("/api/v1/subscription" + path))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SUBSCRIPTION_UNAVAILABLE"));
        }
        for (String path : new String[] {"", "/billing-auth", "/cancel", "/resume", "/refund"}) {
            mvc.perform(post("/api/v1/subscription" + path))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SUBSCRIPTION_UNAVAILABLE"));
        }
    }
}
