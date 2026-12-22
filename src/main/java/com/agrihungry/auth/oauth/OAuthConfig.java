package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.time.Clock;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 켠 제공자의 클라이언트를 만든다. 켜지 않으면 아무 외부 호출도 하지 않는다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
    OAuthProperties.class,
    SocialSignupEmailProperties.class,
    WithdrawalReauthProperties.class
})
public class OAuthConfig {

    /**
     * prod 운영 조건은 스위치 값이 아니라 {@link ProviderRevocationWorkerConfig}가 실제로 만든 빈으로 판단한다: 검증된 키 묶음의 유일한 암호화 빈(M-16 캡처와 작업자가
     * 함께 씀)과 스케줄러 빈. 꺼져 있거나 prod가 아니면 찾지 않는다. 두 빈은 이 설정에 의존하지 않으므로 순환이 없다.
     */
    @Bean
    WithdrawalReauthSettings withdrawalReauthSettings(
            WithdrawalReauthProperties properties,
            OAuthSettings oauthSettings,
            Environment environment,
            ObjectProvider<ProviderTokenCipher> revocationCipher,
            ObjectProvider<ProviderRevocationWorkerScheduler> revocationScheduler) {
        return new WithdrawalReauthSettings(
                properties,
                oauthSettings,
                environment,
                () -> revocationCipher.getIfUnique() != null && revocationScheduler.getIfUnique() != null);
    }

    @Bean
    Endpoints oauthEndpoints() {
        return new Endpoints(ProviderEndpoints.GOOGLE, ProviderEndpoints.NAVER);
    }

    @Bean
    OAuthSettings oauthSettings(OAuthProperties properties, Endpoints endpoints, Clock clock) {
        Map<SocialProvider, OAuthProviderClient> clients = new EnumMap<>(SocialProvider.class);
        if (enabled("google", properties.google())) {
            clients.put(
                    SocialProvider.GOOGLE, new GoogleProviderClient(endpoints.google(), properties.google(), clock));
        }
        if (enabled("naver", properties.naver())) {
            clients.put(SocialProvider.NAVER, new NaverProviderClient(endpoints.naver(), properties.naver(), clock));
        }
        return new OAuthSettings(properties, clients);
    }

    private static boolean enabled(String name, OAuthProperties.Client client) {
        if (!client.enabled()) {
            return false;
        }
        if (client.clientId().isBlank() || client.clientSecret().isBlank()) {
            throw new IllegalStateException("app.oauth." + name + "를 켜려면 client-id와 client-secret이 필요합니다.");
        }
        return true;
    }

    /** 제공자 주소 묶음. */
    public record Endpoints(ProviderEndpoints google, ProviderEndpoints naver) {}
}
