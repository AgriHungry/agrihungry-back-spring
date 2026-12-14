package com.agrihungry.subscription.config;

import java.util.Locale;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 유료 구독 스위치의 게이트. <b>기본은 꺼짐</b>이다. 값은 {@code true}/{@code false}만 받는다({@code @ConditionalOnProperty}와 해석이 어긋나지 않게). 운영에서
 * 켤 때의 결제사 제한은 {@link SubscriptionConfig}가 본다.
 */
@Configuration(proxyBeanMethods = false)
public class SubscriptionGate {

    public SubscriptionGate(Environment environment) {
        String raw = environment.getProperty(SubscriptionProperties.ENABLED_PROPERTY);
        if (raw == null) {
            return;
        }
        switch (raw.toLowerCase(Locale.ROOT)) {
            case "true", "false" -> {}
            default ->
                throw new IllegalStateException(
                        SubscriptionProperties.ENABLED_PROPERTY + "는 true 또는 false여야 합니다: '" + raw + "'");
        }
    }
}
