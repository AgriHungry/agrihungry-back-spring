package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.time.Clock;
import java.util.EnumMap;
import java.util.Map;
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

    @Bean
    WithdrawalReauthSettings withdrawalReauthSettings(
            WithdrawalReauthProperties properties, OAuthSettings oauthSettings, Environment environment) {
        return new WithdrawalReauthSettings(properties, oauthSettings, environment);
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
