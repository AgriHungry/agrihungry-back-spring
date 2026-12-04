package com.agrihungry.notification.retention;

import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 알림 보관 기간 정리 스위치. <b>기본은 꺼짐</b>이며 개발·테스트 전용 opt-in이다.
 *
 * <p>90일은 2026-12-04 요청자가 승인한 <b>개발 기준</b>이다. 운영 개인정보 보관 기간과 실제 운영 적용은 15 D25와 함께 별도로 확인하므로, 운영 데이터를 지우지 않도록
 * 운영에서는 켤 수 없게 막는다({@code docs/db/notification.md} §9).
 *
 * <ul>
 *   <li>{@value #ENABLED_PROPERTY} 값이 없거나 {@code false}면 정리 빈({@link NotificationRetention}·{@link NotificationRetentionScheduler})이
 *       없다. 아무것도 지우지 않는다.
 *   <li>값은 {@code true}/{@code false}(대소문자 무시)만 허용한다. {@code yes}·{@code on}·{@code 1} 등은 기동 실패다({@code @ConditionalOnProperty}
 *       판정과 해석이 어긋나지 않게).
 *   <li>{@code true}는 {@code local} 또는 {@code test} 프로필이 활성이고 {@code prod} 프로필이 비활성일 때만 허용한다. 아니면 기동 실패다(조용히 무시하지
 *       않는다).
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationRetentionProperties.class)
public class NotificationRetentionGate {

    public static final String ENABLED_PROPERTY = "app.notification.retention.enabled";

    static final Set<String> ALLOWED_PROFILES = Set.of("local", "test");

    public NotificationRetentionGate(Environment environment) {
        if (isEnabled(environment)
                && (environment.matchesProfiles("prod")
                        || !environment.acceptsProfiles(Profiles.of(ALLOWED_PROFILES.toArray(String[]::new))))) {
            throw new IllegalStateException(ENABLED_PROPERTY
                    + "=true는 개발·테스트 전용입니다(local 또는 test 프로필, prod 제외)."
                    + " 운영 알림 보관 기간과 적용은 D25와 함께 확인 전이라 운영 데이터를 지우지 않습니다.");
        }
    }

    static boolean isEnabled(Environment environment) {
        String raw = environment.getProperty(ENABLED_PROPERTY);
        if (raw == null) {
            return false;
        }
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException(ENABLED_PROPERTY + "는 true 또는 false여야 합니다: '" + raw + "'");
        };
    }
}
