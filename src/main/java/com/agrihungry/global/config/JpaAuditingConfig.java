package com.agrihungry.global.config;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 서비스 시계. JVM 기본 시간대(CI는 UTC일 수 있음)와 관계없이 KST 시각을 저장하도록 시계를 고정한다. (41-6)
 */
@Configuration(proxyBeanMethods = false)
public class JpaAuditingConfig {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Bean
    Clock clock() {
        return Clock.system(KST);
    }
}
