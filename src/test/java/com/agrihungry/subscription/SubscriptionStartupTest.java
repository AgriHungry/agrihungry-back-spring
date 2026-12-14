package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.ai.config.AiConfig;
import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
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
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** DB 없이 구독 구성의 기동 검사, 저장소 기본 설정, 꺼짐 응답을 본다. */
@ExtendWith(OutputCaptureExtension.class)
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
    @DisplayName("결제 실패 안내: 관리 링크는 http(s) 절대 URL이어야 하고, 시도 상한·간격·유효 시간은 0보다 커야 한다")
    void noticeSettings() {
        enabled()
                .withPropertyValues("app.subscription.notice.manage-url=https://agrimate.example/subscription/manage")
                .run(started -> assertThat(started).hasNotFailed());
        assertFails(
                enabled().withPropertyValues("app.subscription.notice.manage-url=/subscription/manage"),
                "notice.manage-url");
        assertFails(enabled().withPropertyValues("app.subscription.notice.max-attempts=0"), "notice.max-attempts");
        assertFails(enabled().withPropertyValues("app.subscription.notice.retry-delay=0s"), "notice.retry-delay");
        assertFails(enabled().withPropertyValues("app.subscription.notice.max-age=0s"), "notice.max-age");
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
    @DisplayName("prod에서 켜면 toss와 test_ 키로만 기동한다")
    void prodWithTossTestKey(String profiles) {
        enabled()
                .withPropertyValues(
                        "spring.profiles.active=" + profiles,
                        "app.subscription.gateway=toss",
                        "app.subscription.toss.secret-key=test_sk_local")
                .run(started -> {
                    assertThat(started).hasNotFailed();
                    assertThat(started.getBean(PaymentGateway.class)).isInstanceOf(TossPaymentGateway.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,local"})
    @DisplayName("prod에서 가짜 결제사(기본값 포함)나 test_가 아닌 키로 켜면 기동 거부")
    void prodRefusesFakeAndLiveKey(String profiles) {
        ApplicationContextRunner prod = enabled().withPropertyValues("spring.profiles.active=" + profiles);
        assertFails(prod, "prod 프로필에서 toss여야");
        assertFails(prod.withPropertyValues("app.subscription.gateway=fake"), "prod 프로필에서 toss여야");
        assertFails(
                prod.withPropertyValues(
                        "app.subscription.gateway=toss", "app.subscription.toss.secret-key=live_sk_do_not_use"),
                "test_로 시작하는");
    }

    @Test
    @DisplayName("deploy/prod.env.example의 구독 값 그대로(꺼짐, 비밀 값은 빈 값) prod에서 기동한다")
    void productionExampleStartsDisabled() throws IOException {
        Properties example = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("deploy/prod.env.example"), StandardCharsets.UTF_8)) {
            example.load(reader);
        }
        assertThat(example.getProperty("SUBSCRIPTION_ENABLED")).isEqualTo("false");
        assertThat(example.getProperty("SUBSCRIPTION_GATEWAY")).isEqualTo("toss");
        context.withPropertyValues(
                        "spring.profiles.active=prod",
                        "app.subscription.enabled=" + example.getProperty("SUBSCRIPTION_ENABLED"),
                        "app.subscription.gateway=" + example.getProperty("SUBSCRIPTION_GATEWAY"),
                        "app.subscription.toss.secret-key=" + example.getProperty("TOSS_SECRET_KEY"),
                        "app.subscription.encryption.keys.1="
                                + example.getProperty("APP_SUBSCRIPTION_ENCRYPTION_KEYS_1"),
                        "app.subscription.encryption.active-key-version="
                                + example.getProperty("APP_SUBSCRIPTION_ENCRYPTION_ACTIVEKEYVERSION"),
                        "app.subscription.notice.manage-url=" + example.getProperty("SUBSCRIPTION_NOTICE_MANAGE_URL"))
                .run(started -> assertThat(started).hasNotFailed().doesNotHaveBean(PaymentGateway.class));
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
    @DisplayName("꺼져 있으면 구독 API는 모두 503 SUBSCRIPTION_UNAVAILABLE이고 본문은 같으며 ERROR를 남기지 않는다")
    void disabledEndpoints(CapturedOutput output) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SubscriptionDisabledController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        assertUnavailable(mvc, put("/api/v1/subscription/payment-method"), "/api/v1/subscription/payment-method");
        for (String path : new String[] {"", "/plan", "/payments"}) {
            assertUnavailable(mvc, get("/api/v1/subscription" + path), "/api/v1/subscription" + path);
        }
        for (String path : new String[] {"", "/billing-auth", "/cancel", "/resume", "/refund"}) {
            assertUnavailable(mvc, post("/api/v1/subscription" + path), "/api/v1/subscription" + path);
        }
        // 본문·인증 헤더·Accept가 무엇이든 같은 응답이다.
        assertUnavailable(
                mvc,
                post("/api/v1/subscription")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken"),
                "/api/v1/subscription");
        assertUnavailable(mvc, get("/api/v1/subscription").accept(MediaType.TEXT_HTML), "/api/v1/subscription");
        assertThat(output.getAll()).doesNotContain("ERROR", "business error", "BusinessException");
    }

    @RestController
    static class PaymentUnavailableController {
        @GetMapping("/payment-unavailable")
        void fail() {
            throw new BusinessException(ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        }
    }

    @Test
    @DisplayName("다른 5xx BusinessException은 계속 ERROR를 남긴다")
    void otherServerErrorsAreStillLogged(CapturedOutput output) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PaymentUnavailableController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        mvc.perform(get("/payment-unavailable")).andExpect(status().isServiceUnavailable());
        assertThat(output.getAll())
                .contains("ERROR", "business error. code=SUBSCRIPTION_PAYMENT_UNAVAILABLE", "BusinessException");
    }

    private static void assertUnavailable(MockMvc mvc, MockHttpServletRequestBuilder request, String instance)
            throws Exception {
        String expected = """
                {"type":"about:blank","title":"Service Unavailable","status":503,\
                "detail":"유료 구독을 지금은 사용할 수 없습니다.","instance":"%s","code":"SUBSCRIPTION_UNAVAILABLE"}""".formatted(instance);
        mvc.perform(request)
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json(expected, JsonCompareMode.STRICT));
    }
}
