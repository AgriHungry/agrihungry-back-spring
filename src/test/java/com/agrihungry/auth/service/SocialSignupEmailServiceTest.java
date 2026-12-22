package com.agrihungry.auth.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.mail.PasswordResetDispatcher;
import com.agrihungry.auth.mail.UnconfiguredPasswordResetMailer;
import com.agrihungry.auth.oauth.SocialSignupEmailProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class SocialSignupEmailServiceTest {

    @Test
    @DisplayName("켰는데 발송 수단이 없으면 기동을 거부한다(오류 메시지에 설정 값 없음)")
    void enabledWithoutMailFailsStartup() {
        PasswordResetDispatcher dispatcher = new PasswordResetDispatcher(new UnconfiguredPasswordResetMailer());
        try {
            assertThatThrownBy(() -> new SocialSignupEmailService(
                            new SocialSignupEmailProperties(true), null, dispatcher, null, null, null, null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("app.oauth.signup-email.enabled");
        } finally {
            ReflectionTestUtils.invokeMethod(dispatcher, "shutdown");
        }
    }
}
