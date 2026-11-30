package com.agrihungry.global.config;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * JPA Auditing. JVM 기본 시간대(CI는 UTC일 수 있음)와 관계없이 KST 시각을 저장하도록 시계를 고정한다. (41-6)
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaAuditing(dateTimeProviderRef = "kstDateTimeProvider")
public class JpaAuditingConfig {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Bean
    Clock clock() {
        return Clock.system(KST);
    }

    @Bean
    DateTimeProvider kstDateTimeProvider(Clock clock) {
        return () -> Optional.of(LocalDateTime.now(clock.withZone(KST)));
    }
}
