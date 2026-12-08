package com.agrihungry.auth.oauth;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 제공자 연결 폐기 작업자. {@code app.oauth.revocation.worker.enabled=true}일 때만 설정을 읽고 빈을 만든다. 꺼져 있으면(기본) 키가 필요 없고 제공자 호출도 없다.
 * 켜면 키 묶음({@link ProviderTokenCipher}: 32바이트, JWT 키와 다름, 활성 버전 있음)과 작업자 값을 기동 때 검사한다. 이 설정은 탈퇴 흐름·운영 가드(M-6)를 바꾸지
 * 않는다. 스케줄링은 {@link com.agrihungry.global.config.SchedulingConfig}가 켠다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.oauth.revocation.worker", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ProviderRevocationProperties.class)
public class ProviderRevocationWorkerConfig {

    @Bean
    ProviderRevocationWorker providerRevocationWorker(
            ProviderRevocationProperties properties,
            OAuthProperties oauthProperties,
            AuthProperties authProperties,
            ProviderRevocationOutboxMapper outbox,
            TransactionTemplate tx,
            Clock clock) {
        properties.worker().validate();
        return new ProviderRevocationWorker(
                outbox,
                tx,
                clock,
                cipher(properties, authProperties),
                new ProviderRevocationClient(oauthProperties.naver()),
                properties.worker().lease());
    }

    @Bean
    ProviderRevocationWorkerScheduler providerRevocationWorkerScheduler(
            ProviderRevocationWorker worker, ProviderRevocationProperties properties) {
        return new ProviderRevocationWorkerScheduler(worker, properties.worker().maxBatch());
    }

    static ProviderTokenCipher cipher(ProviderRevocationProperties properties, AuthProperties authProperties) {
        int activeKeyVersion = properties.requiredActiveKeyVersion();
        Map<Integer, byte[]> keys = properties.decodedKeys();
        byte[] jwtSecret = authProperties.jwt().secretBytes();
        try {
            return new ProviderTokenCipher(keys, activeKeyVersion, jwtSecret);
        } catch (IllegalArgumentException e) {
            // ProviderTokenCipher의 메시지는 고정 문구이며 키 값을 담지 않는다.
            throw new IllegalStateException("app.oauth.revocation 키 설정이 올바르지 않습니다: " + e.getMessage());
        } finally {
            keys.values().forEach(key -> Arrays.fill(key, (byte) 0));
            Arrays.fill(jwtSecret, (byte) 0);
        }
    }
}
