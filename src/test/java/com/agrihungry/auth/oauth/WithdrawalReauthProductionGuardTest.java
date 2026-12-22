package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.member.domain.SocialProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SCRUM-27 §10.7 4단계 운영 opt-in 가드를 실제 컨텍스트 기동으로 확인한다. 환경 변수는 운영과 같은 경로로 들어간다: 진짜 시스템 환경 대신 합성 값만 담은
 * {@code systemEnvironment} 출처 + {@code application.yml}의 공통 문서({@code ${OAUTH_*}} 자리표시자, {@code APP_OAUTH_REVOCATION_*} 느슨한 바인딩). 작업자
 * 설정({@link ProviderRevocationWorkerConfig})과 OAuth 설정({@link OAuthConfig})은 그대로 쓰고 DB 매퍼·트랜잭션만 가짜다. 키는 실행마다 만든 난수이며 실제 제공자·DB에
 * 접속하지 않는다.
 */
class WithdrawalReauthProductionGuardTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String JWT = base64(random(32));
    private static final String KEY_1 = base64(random(32));
    private static final String KEY_2 = base64(random(32));
    private static final String GOOGLE_SECRET = "synthetic-google-secret-" + base64(random(9));
    private static final String NAVER_SECRET = "synthetic-naver-secret-" + base64(random(9));

    private final ApplicationContextRunner withWorkerConfig = new ApplicationContextRunner()
            .withUserConfiguration(Infrastructure.class, OAuthConfig.class, ProviderRevocationWorkerConfig.class);
    private final ApplicationContextRunner withoutWorkerConfig =
            new ApplicationContextRunner().withUserConfiguration(Infrastructure.class, OAuthConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class Infrastructure {

        @Bean
        ProviderRevocationOutboxMapper outboxMapper() {
            return mock(ProviderRevocationOutboxMapper.class);
        }

        @Bean
        TransactionTemplate transactionTemplate() {
            return new TransactionTemplate(mock(PlatformTransactionManager.class));
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    /** 작업자 설정 없이 검증된 암호화 빈만 있는 경우(스케줄러 없음). */
    @Configuration(proxyBeanMethods = false)
    static class CipherOnly {

        @Bean
        ProviderTokenCipher providerTokenCipher() {
            return new ProviderTokenCipher(
                    Map.of(1, Base64.getDecoder().decode(KEY_1)),
                    1,
                    Base64.getDecoder().decode(JWT));
        }
    }

    @Test
    @DisplayName("예시 파일 그대로: .env.example·deploy/prod.env.example의 기본값(꺼짐)은 prod에서도 키 없이 기동하고 재인증·작업자·암호화 빈이 없다")
    void exampleDefaultsStayOff() {
        for (Path example : List.of(Path.of(".env.example"), Path.of("deploy/prod.env.example"))) {
            Map<String, String> env = exampleFile(example);
            assertThat(env).as(example.toString()).containsEntry("OAUTH_WITHDRAWAL_REAUTH_ENABLED", "false");
            assertThat(env).as(example.toString()).containsEntry("OAUTH_REVOCATION_WORKER_ENABLED", "false");
            env.put("SPRING_PROFILES_ACTIVE", "prod");
            env.put("JWT_SECRET", JWT);
            run(withWorkerConfig, env, context -> {
                assertThat(context).as(example.toString()).hasNotFailed();
                assertThat(context.getBean(WithdrawalReauthSettings.class).enabled())
                        .isFalse();
                assertThat(context).doesNotHaveBean(ProviderTokenCipher.class);
                assertThat(context).doesNotHaveBean(ProviderRevocationWorkerScheduler.class);
            });
        }
    }

    @Test
    @DisplayName("local·test: 작업자 없이 loopback http 주소로 켜진다(이전 동작). 키를 요구하지 않는다")
    void localAndTestKeepPreviousBehavior() {
        for (String profile : List.of("local", "test")) {
            Map<String, String> env = productionEnv();
            env.put("SPRING_PROFILES_ACTIVE", profile);
            env.put("OAUTH_REVOCATION_WORKER_ENABLED", "false");
            env.remove("APP_OAUTH_REVOCATION_KEYS_1");
            env.remove("APP_OAUTH_REVOCATION_KEYS_2");
            env.remove("APP_OAUTH_REVOCATION_ACTIVEKEYVERSION");
            env.put("OAUTH_FE_CALLBACK_URL", "http://localhost:5173/auth/oauth/callback");
            env.put("OAUTH_CALLBACK_BASE_URL", "http://localhost:8080");
            env.put("OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL", "http://localhost:5173/auth/oauth/reauth");
            run(withWorkerConfig, env, context -> {
                assertThat(context).as(profile).hasNotFailed();
                assertThat(context.getBean(WithdrawalReauthSettings.class).enabled())
                        .isTrue();
                assertThat(context).doesNotHaveBean(ProviderTokenCipher.class);
            });
        }
    }

    @Test
    @DisplayName("prod 허용: 검증된 키(이전 버전 포함)·작업자·https 주소가 모두 맞으면 기동하고, 캡처·작업자가 같은 암호화 빈을 쓴다")
    void productionAcceptsValidatedWiring() {
        run(withWorkerConfig, productionEnv(), context -> {
            assertThat(context).hasNotFailed();
            WithdrawalReauthSettings settings = context.getBean(WithdrawalReauthSettings.class);
            assertThat(settings.enabled()).isTrue();
            assertThat(settings.client(SocialProvider.GOOGLE)).isPresent();
            assertThat(settings.feCallbackUrl()).isEqualTo("https://app.example.test/auth/oauth/reauth");
            assertThat(settings.redirectUri(SocialProvider.GOOGLE))
                    .isEqualTo("https://api.example.test/api/v1/auth/oauth2/google/reauth/callback");

            // M-16 캡처(ObjectProvider로 찾음)와 작업자·스케줄러가 같은 검증된 빈 하나를 쓴다.
            assertThat(context).hasSingleBean(ProviderTokenCipher.class);
            ProviderTokenCipher cipher = context.getBean(ProviderTokenCipher.class);
            assertThat(cipher.activeKeyVersion()).isEqualTo(2);
            ProviderRevocationWorker worker = context.getBean(ProviderRevocationWorker.class);
            assertThat(ReflectionTestUtils.getField(worker, "cipher")).isSameAs(cipher);
            ProviderRevocationWorkerScheduler scheduler = context.getBean(ProviderRevocationWorkerScheduler.class);
            assertThat(ReflectionTestUtils.getField(scheduler, "worker")).isSameAs(worker);
            // 이전 버전 키(1)로 만든 봉투도 복호화된다(회전 중 남은 행).
            ProviderTokenCipher previous = new ProviderTokenCipher(
                    Map.of(1, Base64.getDecoder().decode(KEY_1)),
                    1,
                    Base64.getDecoder().decode(JWT));
            String envelope = previous.encrypt(SocialProvider.GOOGLE, 7L, "synthetic-access-token");
            assertThat(cipher.decrypt(SocialProvider.GOOGLE, 7L, envelope)).isEqualTo("synthetic-access-token");
        });
    }

    @Test
    @DisplayName("prod 허용(네이버만): Google을 끄고 네이버만 켜도 같은 조건으로 기동하고 네이버 재인증 클라이언트·redirect URI만 있다")
    void productionAcceptsNaverOnly() {
        Map<String, String> env = productionEnv();
        env.put("OAUTH_GOOGLE_ENABLED", "false");
        env.put("OAUTH_NAVER_ENABLED", "true");
        env.put("OAUTH_NAVER_CLIENT_ID", "synthetic-naver-client");
        env.put("OAUTH_NAVER_CLIENT_SECRET", NAVER_SECRET);
        run(withWorkerConfig, env, context -> {
            assertThat(context).hasNotFailed();
            WithdrawalReauthSettings settings = context.getBean(WithdrawalReauthSettings.class);
            assertThat(settings.enabled()).isTrue();
            assertThat(settings.client(SocialProvider.NAVER)).isPresent();
            assertThat(settings.client(SocialProvider.GOOGLE)).isEmpty();
            assertThat(settings.redirectUri(SocialProvider.NAVER))
                    .isEqualTo("https://api.example.test/api/v1/auth/oauth2/naver/reauth/callback");
            assertThat(context).hasSingleBean(ProviderRevocationWorkerScheduler.class);
            assertThat(context.getBean(OAuthProperties.class).naver().toString())
                    .doesNotContain(NAVER_SECRET);
        });
    }

    @Test
    @DisplayName("prod 거부: 작업자 꺼짐, 스위치만 true(작업자 설정 빈 없음), 암호화 빈만 있음(스케줄러 없음)")
    void productionRequiresActualWorkerBeans() {
        Map<String, String> workerOff = productionEnv();
        workerOff.put("OAUTH_REVOCATION_WORKER_ENABLED", "false");
        run(withWorkerConfig, workerOff, this::assertWorkerGuardFailure);

        // 스위치·키 값은 맞지만 실제 작업자 설정이 빈을 만들지 않았다 = 스위치 값만으로 허용하지 않는다.
        run(withoutWorkerConfig, productionEnv(), this::assertWorkerGuardFailure);
        ApplicationContextRunner cipherOnly = withoutWorkerConfig.withUserConfiguration(CipherOnly.class);
        run(cipherOnly, productionEnv(), this::assertWorkerGuardFailure);
    }

    @Test
    @DisplayName("prod 거부: 키 없음·Base64 아님·32바이트 아님·JWT 키와 같음·활성 버전 없음·활성 버전에 키 없음(키 값 비노출)")
    void productionRejectsInvalidKeys() {
        String shortKey = base64(random(31));
        List<Map<String, String>> cases = List.of(
                Map.of("APP_OAUTH_REVOCATION_KEYS_1", "", "APP_OAUTH_REVOCATION_KEYS_2", ""),
                Map.of("APP_OAUTH_REVOCATION_KEYS_2", "not*base64"),
                Map.of("APP_OAUTH_REVOCATION_KEYS_2", shortKey),
                Map.of("APP_OAUTH_REVOCATION_KEYS_2", JWT),
                Map.of("APP_OAUTH_REVOCATION_ACTIVEKEYVERSION", ""),
                Map.of("APP_OAUTH_REVOCATION_ACTIVEKEYVERSION", "3"));
        for (Map<String, String> overrides : cases) {
            Map<String, String> env = productionEnv();
            env.putAll(overrides);
            run(withWorkerConfig, env, context -> {
                assertThat(context).as(overrides.keySet().toString()).hasFailed();
                assertThat(stackMessages(context.getStartupFailure()))
                        .contains("app.oauth.revocation")
                        .doesNotContain(KEY_1, KEY_2, JWT, shortKey, "not*base64", GOOGLE_SECRET);
            });
        }
    }

    @Test
    @DisplayName("prod가 섞이면(prod+local·prod+test) 운영 조건을 그대로 검사한다: 작업자 없음·loopback 주소 거부")
    void mixedProductionProfilesDoNotBypass() {
        for (String profiles : List.of("prod,local", "test,prod")) {
            Map<String, String> workerOff = productionEnv();
            workerOff.put("SPRING_PROFILES_ACTIVE", profiles);
            workerOff.put("OAUTH_REVOCATION_WORKER_ENABLED", "false");
            run(withWorkerConfig, workerOff, this::assertWorkerGuardFailure);

            Map<String, String> loopback = productionEnv();
            loopback.put("SPRING_PROFILES_ACTIVE", profiles);
            loopback.put("OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL", "http://localhost:5173/auth/oauth/reauth");
            run(withWorkerConfig, loopback, WithdrawalReauthProductionGuardTest::assertReauthUrlGuardFailure);
        }
    }

    @Test
    @DisplayName("프로필 없음(빈 SPRING_PROFILES_ACTIVE)·모르는 프로필(prod와 섞여도)은 켠 상태로 기동하지 않는다")
    void unknownOrMissingProfilesFail() {
        for (String profiles : List.of("", "staging", "prod,staging", "test,staging")) {
            Map<String, String> env = productionEnv();
            env.put("SPRING_PROFILES_ACTIVE", profiles);
            run(withWorkerConfig, env, context -> {
                assertThat(context).as("[" + profiles + "]").hasFailed();
                assertThat(stackMessages(context.getStartupFailure())).contains("local·test·prod");
            });
        }
    }

    @Test
    @DisplayName("prod 거부: 로그인 FE 콜백·API 공개 origin·탈퇴 FE 콜백이 loopback이거나 http면 기동하지 않는다")
    void productionRejectsInsecureUrls() {
        Map<String, List<String>> insecure = Map.of(
                "OAUTH_FE_CALLBACK_URL",
                List.of("http://localhost:5173/auth/oauth/callback", "https://localhost/auth/oauth/callback"),
                "OAUTH_CALLBACK_BASE_URL",
                List.of("http://localhost:8080", "https://127.0.0.1", "https://api.localhost"),
                "OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL",
                List.of("http://127.0.0.1:5173/auth/oauth/reauth", "https://[::1]/auth/oauth/reauth"));
        insecure.forEach((name, values) -> {
            for (String value : values) {
                Map<String, String> env = productionEnv();
                env.put(name, value);
                run(withWorkerConfig, env, context -> {
                    assertThat(context).as(name + "=" + value).hasFailed();
                    assertThat(stackMessages(context.getStartupFailure()))
                            .contains("loopback이 아닌 https")
                            .doesNotContain(value);
                });
            }
        });
    }

    @Test
    @DisplayName("prod 거부: 켠 소셜 제공자가 없으면 기동하지 않는다")
    void productionRequiresProvider() {
        Map<String, String> env = productionEnv();
        env.put("OAUTH_GOOGLE_ENABLED", "false");
        run(withWorkerConfig, env, context -> {
            assertThat(context).hasFailed();
            assertThat(stackMessages(context.getStartupFailure())).contains("제공자가 하나 이상");
        });
    }

    private void assertWorkerGuardFailure(AssertableApplicationContext context) {
        assertThat(context).hasFailed();
        assertThat(stackMessages(context.getStartupFailure()))
                .contains("폐기 작업자가 실제로 켜졌을 때만")
                .doesNotContain(KEY_1, KEY_2, JWT, GOOGLE_SECRET);
    }

    private static void assertReauthUrlGuardFailure(AssertableApplicationContext context) {
        assertThat(context).hasFailed();
        assertThat(stackMessages(context.getStartupFailure()))
                .contains("app.oauth.withdrawal-reauth.fe-callback-url")
                .contains("loopback이 아닌 https");
    }

    /**
     * 운영 허용 조합. {@code .env.example}의 이름 그대로에서 시작해 값만 채운다(문서의 env 이름이 실제 설정에 닿는지 함께 확인). 키는 env 느슨한 바인딩
     * {@code APP_OAUTH_REVOCATION_KEYS_<version>}으로 넣는다.
     */
    private static Map<String, String> productionEnv() {
        Map<String, String> env = exampleFile(Path.of(".env.example"));
        env.put("SPRING_PROFILES_ACTIVE", "prod");
        env.put("JWT_SECRET", JWT);
        env.put("OAUTH_GOOGLE_ENABLED", "true");
        env.put("OAUTH_GOOGLE_CLIENT_ID", "synthetic-google-client");
        env.put("OAUTH_GOOGLE_CLIENT_SECRET", GOOGLE_SECRET);
        env.put("OAUTH_FE_CALLBACK_URL", "https://app.example.test/auth/oauth/callback");
        env.put("OAUTH_CALLBACK_BASE_URL", "https://api.example.test");
        env.put("OAUTH_WITHDRAWAL_REAUTH_ENABLED", "true");
        env.put("OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL", "https://app.example.test/auth/oauth/reauth");
        env.put("OAUTH_REVOCATION_WORKER_ENABLED", "true");
        assertThat(env).containsKeys("APP_OAUTH_REVOCATION_KEYS_1", "APP_OAUTH_REVOCATION_ACTIVEKEYVERSION");
        env.put("APP_OAUTH_REVOCATION_KEYS_1", KEY_1);
        env.put("APP_OAUTH_REVOCATION_KEYS_2", KEY_2);
        env.put("APP_OAUTH_REVOCATION_ACTIVEKEYVERSION", "2");
        return env;
    }

    /** {@code KEY=value} 줄만 읽는다(주석 줄 제외, 값 뒤 " # ..." 인라인 주석 제거). 비밀 파일이 아니라 저장소의 예시 파일이다. */
    private static Map<String, String> exampleFile(Path path) {
        List<String> lines;
        try {
            lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, String> env = new HashMap<>();
        for (String line : lines) {
            String trimmed = line.strip();
            int eq = trimmed.indexOf('=');
            if (trimmed.isEmpty() || trimmed.startsWith("#") || eq <= 0) {
                continue;
            }
            String value =
                    trimmed.substring(eq + 1).replaceFirst("\\s+#.*$", "").strip();
            env.put(trimmed.substring(0, eq).strip(), value);
        }
        return env;
    }

    private static void run(
            ApplicationContextRunner runner,
            Map<String, String> env,
            ContextConsumer<AssertableApplicationContext> check) {
        runner.withInitializer(context -> useEnvironment(context.getEnvironment(), env))
                .run(check);
    }

    /** 진짜 시스템 환경을 합성 값으로 바꾸고 application.yml 공통 문서(0번)를 붙인다. local 전용 문서는 on-profile이 있어 넣지 않는다. */
    private static void useEnvironment(ConfigurableEnvironment environment, Map<String, String> env) {
        MutablePropertySources sources = environment.getPropertySources();
        String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        sources.replace(name, new SystemEnvironmentPropertySource(name, new HashMap<String, Object>(env)));
        try {
            YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
            sources.addLast(loader.load("application.yml", new ClassPathResource("application.yml"))
                    .get(0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String stackMessages(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) {
            messages.append(t).append('\n');
        }
        return messages.toString();
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
