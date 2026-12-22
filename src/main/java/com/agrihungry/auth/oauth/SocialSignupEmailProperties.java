package com.agrihungry.auth.oauth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 소셜 가입 이메일 확인(A-13·A-14) 설정. 기본은 꺼짐이며 A-8 {@code NEED_EMAIL_VERIFICATION}은 가입 증명을 주지 않고 A-13·A-14는 503
 * {@code SIGNUP_EMAIL_UNAVAILABLE}이다. 켜려면 발송 수단({@code app.password-reset.mail.*})도 구성되어 있어야 한다(아니면 기동 거부).
 *
 * @param enabled 명시적으로 켤 때만 동작한다
 */
@ConfigurationProperties(prefix = "app.oauth.signup-email")
public record SocialSignupEmailProperties(
        @DefaultValue("false") boolean enabled) {}
