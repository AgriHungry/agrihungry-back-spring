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
 * 켜면 키 묶음({@link ProviderTokenCipher}: 32바이트, JWT 키와 다름, 활성 버전 있음)과 작업자 값을 기동 때 검사한다. 같은 스위치가 3단계 token 캡처(M-16)와
 * 탈퇴 트랜잭션의 outbox 기록(M-6)도 켠다({@link ProviderTokenCipher} 빈의 유무). 운영 가드({@code WithdrawalReauthSettings})는 바꾸지 않는다. 스케줄링은
 * {@link com.agrihungry.global.config.SchedulingConfig}가 켠다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.oauth.revocation.worker", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ProviderRevocationProperties.class)
public class ProviderRevocationWorkerConfig {

    /**
     * 검증한 키 묶음의 유일한 암호화 빈. M-16 캡처(암호화, {@code WithdrawalReauthService})와 작업자(복호화)가 같은 빈을 쓴다. 이 빈이 있다는 것이 곧 token 캡처와
     * outbox 기록(3단계)이 켜졌다는 뜻이다. 꺼져 있으면 빈이 없어 token을 보관하지 않고 행도 넣지 않는다.
     */
    @Bean
    ProviderTokenCipher providerTokenCipher(ProviderRevocationProperties properties, AuthProperties authProperties) {
        properties.worker().validate();
        return cipher(properties, authProperties);
    }

    @Bean
    ProviderRevocationWorker providerRevocationWorker(
            ProviderRevocationProperties properties,
            OAuthProperties oauthProperties,
            ProviderTokenCipher providerTokenCipher,
            ProviderRevocationOutboxMapper outbox,
            TransactionTemplate tx,
            Clock clock) {
        return new ProviderRevocationWorker(
                outbox,
                tx,
                clock,
                providerTokenCipher,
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
