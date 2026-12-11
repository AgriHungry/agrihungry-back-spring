package com.agrihungry.subscription.config;

import java.util.Locale;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 유료 구독 스위치의 게이트. <b>기본은 꺼짐</b>이다. 값은 {@code true}/{@code false}만 받고({@code @ConditionalOnProperty}와 해석이 어긋나지 않게), 실험 구현이므로
 * {@code prod} 프로필에서 켜면 기동을 거부한다.
 */
@Configuration(proxyBeanMethods = false)
public class SubscriptionGate {

    public SubscriptionGate(Environment environment) {
        String raw = environment.getProperty(SubscriptionProperties.ENABLED_PROPERTY);
        if (raw == null) {
            return;
        }
        boolean enabled = switch (raw.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default ->
                throw new IllegalStateException(
                        SubscriptionProperties.ENABLED_PROPERTY + "는 true 또는 false여야 합니다: '" + raw + "'");
        };
        if (enabled && environment.matchesProfiles("prod")) {
            throw new IllegalStateException(
                    SubscriptionProperties.ENABLED_PROPERTY + "=true는 prod 프로필에서 허용하지 않습니다(실험 구현).");
        }
    }
}
