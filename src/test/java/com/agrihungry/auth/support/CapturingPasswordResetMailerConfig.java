package com.agrihungry.auth.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 기본(사용 불가) 발송 수단 대신 메모리 대역을 주입한다. */
@TestConfiguration(proxyBeanMethods = false)
public class CapturingPasswordResetMailerConfig {

    @Bean
    @Primary
    CapturingPasswordResetMailer capturingPasswordResetMailer() {
        return new CapturingPasswordResetMailer();
    }
}
