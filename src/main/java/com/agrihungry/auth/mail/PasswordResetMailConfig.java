package com.agrihungry.auth.mail;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 재설정 메일 발송 수단 선택({@code app.password-reset.mail.enabled}).
 *
 * <ul>
 *   <li>꺼짐(기본): {@link UnconfiguredPasswordResetMailer}. A-10은 이메일과 무관하게 503이며 코드를 만들지 않는다.
 *   <li>켜짐: {@link SmtpPasswordResetMailer}. 필요한 값이 없거나 잘못되면 기동을 거부한다. 생성 시 SMTP에 접속하지 않는다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PasswordResetMailProperties.class)
public class PasswordResetMailConfig {

    @Bean
    PasswordResetMailer passwordResetMailer(PasswordResetMailProperties properties) {
        if (!properties.enabled()) {
            return new UnconfiguredPasswordResetMailer();
        }
        return new SmtpPasswordResetMailer(properties);
    }
}
