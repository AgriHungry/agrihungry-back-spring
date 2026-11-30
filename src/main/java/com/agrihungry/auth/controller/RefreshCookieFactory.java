package com.agrihungry.auth.controller;

import com.agrihungry.auth.config.AuthProperties;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * refresh token 쿠키. {@code HttpOnly; SameSite=Lax; Path=/api/v1/auth}, Secure는 설정을 따른다(운영 true, 로컬 HTTP만 false). 삭제 쿠키는 발급과 같은
 * 이름·Path·속성을 써야 브라우저가 같은 범위의 쿠키를 지운다.
 */
@Component
public class RefreshCookieFactory {

    public static final String PATH = "/api/v1/auth";

    private final String name;
    private final boolean secure;

    public RefreshCookieFactory(AuthProperties properties) {
        this.name = properties.cookie().name();
        this.secure = properties.cookie().secure();
    }

    public String name() {
        return name;
    }

    public ResponseCookie issue(String refreshToken, Duration maxAge) {
        return base(refreshToken).maxAge(maxAge).build();
    }

    public ResponseCookie clear() {
        return base("").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path(PATH);
    }
}
