package com.agrihungry.subscription.config;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.gateway.PaymentGateway;
import com.agrihungry.subscription.gateway.TossPaymentGateway;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 유료 구독 구성. 설정 객체는 항상 만들고, 결제사·암호화 빈과 값 검사는 켰을 때만 한다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SubscriptionProperties.class)
public class SubscriptionConfig {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
    static class Enabled {

        Enabled(SubscriptionProperties properties, AiProperties ai, Environment environment) {
            // 가짜 결제사는 아무 값이나 승인하므로 운영에 두지 않는다.
            if (environment.matchesProfiles("prod") && !"toss".equals(properties.gateway())) {
                throw new IllegalStateException("app.subscription.gateway는 prod 프로필에서 toss여야 합니다.");
            }
            properties.plan().validate(ai);
            properties.renewal().validate();
            properties.scheduler().validate(properties.toss());
            properties.notice().validate();
        }

        @Bean
        BillingKeyCipher billingKeyCipher(SubscriptionProperties properties, AuthProperties auth) {
            int active = properties.encryption().requiredActiveKeyVersion();
            Map<Integer, byte[]> keys = properties.encryption().decodedKeys();
            byte[] jwtSecret = auth.jwt().secretBytes();
            try {
                return new BillingKeyCipher(keys, active, jwtSecret);
            } catch (IllegalArgumentException e) {
                // 메시지는 고정 문구이며 키 값을 담지 않는다.
                throw new IllegalStateException("app.subscription.encryption 키 설정이 올바르지 않습니다: " + e.getMessage());
            } finally {
                keys.values().forEach(key -> Arrays.fill(key, (byte) 0));
                Arrays.fill(jwtSecret, (byte) 0);
            }
        }

        @Bean
        PaymentGateway paymentGateway(SubscriptionProperties properties, Clock clock) {
            return switch (properties.gateway()) {
                case "fake" -> new FakePaymentGateway(clock);
                case "toss" -> {
                    properties.toss().validate();
                    yield new TossPaymentGateway(properties.toss());
                }
                default -> throw new IllegalStateException("app.subscription.gateway는 fake 또는 toss여야 합니다.");
            };
        }
    }
}
