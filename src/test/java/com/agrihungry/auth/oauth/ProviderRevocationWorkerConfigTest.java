package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 폐기 작업자 설정: 기본 꺼짐이면 키 없이 기동하고 빈이 없다. 켜면 키 묶음·작업자 값을 기동 때 검사하고 오류에 키 값을 넣지 않는다. DB·제공자 없음. */
class ProviderRevocationWorkerConfigTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] JWT = random(32);
    private static final String KEY_1 = base64(random(32));
    private static final String KEY_2 = base64(random(32));

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Infrastructure.class, ProviderRevocationWorkerConfig.class)
            .withPropertyValues("app.auth.jwt.secret=" + base64(JWT));

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AuthProperties.class, OAuthProperties.class})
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

    @Test
    @DisplayName("기본 꺼짐: 키가 없거나 틀려도 기동하고 작업자·스케줄러·설정 빈이 없다")
    void disabledNeedsNoKeys() {
        runner.run(context -> assertNoWorker(context));
        runner.withPropertyValues("app.oauth.revocation.worker.enabled=false", "app.oauth.revocation.keys.1=%%%")
                .run(context -> assertNoWorker(context));
    }

    @Test
    @DisplayName("켬: 키 묶음(이전 버전 포함)과 활성 버전이 맞으면 작업자·스케줄러를 만든다")
    void enabledWithKeys() {
        enabled(
                        "app.oauth.revocation.keys.1=" + KEY_1,
                        "app.oauth.revocation.keys.2=" + KEY_2,
                        "app.oauth.revocation.active-key-version=2",
                        "app.oauth.revocation.worker.max-batch=5",
                        "app.oauth.revocation.worker.lease=PT2M")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ProviderRevocationWorker.class);
                    assertThat(context).hasSingleBean(ProviderRevocationWorkerScheduler.class);
                    // 3단계 캡처와 작업자가 같은 검증된 암호화 빈 하나를 쓴다(키 설정 중복 없음).
                    assertThat(context).hasSingleBean(ProviderTokenCipher.class);
                    ProviderTokenCipher cipher = context.getBean(ProviderTokenCipher.class);
                    assertThat(cipher.activeKeyVersion()).isEqualTo(2);
                    assertThat(cipher.toString()).doesNotContain(KEY_1, KEY_2);
                    ProviderRevocationProperties properties = context.getBean(ProviderRevocationProperties.class);
                    assertThat(properties.worker().maxBatch()).isEqualTo(5);
                    assertThat(properties.toString()).doesNotContain(KEY_1, KEY_2);
                });
    }

    @Test
    @DisplayName("켬: 키·활성 버전 없음, Base64 아님, 32바이트 아님, 없는 활성 버전, JWT 키와 같은 바이트, 작업자 값 범위 밖이면 기동 거부(키 값 비노출)")
    void enabledRejectsInvalidConfiguration() {
        String jwtAsKey = base64(JWT);
        String shortKey = base64(random(31));
        List<String[]> invalid = new ArrayList<>(List.of(
                new String[] {"app.oauth.revocation.active-key-version=1"},
                new String[] {"app.oauth.revocation.keys.1=" + KEY_1},
                new String[] {"app.oauth.revocation.keys.1=not*base64", "app.oauth.revocation.active-key-version=1"},
                new String[] {"app.oauth.revocation.keys.v1=" + KEY_1, "app.oauth.revocation.active-key-version=1"},
                new String[] {"app.oauth.revocation.keys.1=" + shortKey, "app.oauth.revocation.active-key-version=1"},
                new String[] {"app.oauth.revocation.keys.1=" + KEY_1, "app.oauth.revocation.active-key-version=2"},
                new String[] {"app.oauth.revocation.keys.1=" + jwtAsKey, "app.oauth.revocation.active-key-version=1"}));
        for (String worker : List.of("max-batch=0", "max-batch=101", "lease=PT10S", "lease=PT11M", "interval=PT0S")) {
            invalid.add(new String[] {
                "app.oauth.revocation.keys.1=" + KEY_1,
                "app.oauth.revocation.active-key-version=1",
                "app.oauth.revocation.worker." + worker
            });
        }
        for (String[] properties : invalid) {
            enabled(properties).run(context -> {
                assertThat(context).as(String.join(",", properties)).hasFailed();
                assertThat(stackMessages(context.getStartupFailure()))
                        .doesNotContain(KEY_1, jwtAsKey, shortKey, "not*base64");
            });
        }
    }

    @Test
    @DisplayName("스케줄러: 실행 실패를 삼키고 설정한 묶음 수로 부른다")
    void schedulerSwallowsFailures() {
        ProviderRevocationWorker worker = mock(ProviderRevocationWorker.class);
        when(worker.processDue(7)).thenReturn(2).thenThrow(new IllegalStateException("db down"));
        ProviderRevocationWorkerScheduler scheduler = new ProviderRevocationWorkerScheduler(worker, 7);

        scheduler.run();
        scheduler.run();

        verify(worker, times(2)).processDue(7);
    }

    private ApplicationContextRunner enabled(String... properties) {
        return runner.withPropertyValues("app.oauth.revocation.worker.enabled=true")
                .withPropertyValues(properties);
    }

    private static void assertNoWorker(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed();
        assertThat(context).doesNotHaveBean(ProviderRevocationWorker.class);
        assertThat(context).doesNotHaveBean(ProviderRevocationWorkerScheduler.class);
        assertThat(context).doesNotHaveBean(ProviderRevocationProperties.class);
        // 꺼짐이면 암호화 빈이 없어 token 캡처·outbox 기록도 꺼진다.
        assertThat(context).doesNotHaveBean(ProviderTokenCipher.class);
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
