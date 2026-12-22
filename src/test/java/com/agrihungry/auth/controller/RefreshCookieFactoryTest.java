package com.agrihungry.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.config.AuthProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefreshCookieFactoryTest {

    private static RefreshCookieFactory factory(boolean secure) {
        return new RefreshCookieFactory(new AuthProperties(
                new AuthProperties.Jwt("unused", "agrihungry", Duration.ofMinutes(30)),
                new AuthProperties.Refresh(Duration.ofDays(14)),
                new AuthProperties.Cookie("refresh_token", secure),
                List.of()));
    }

    @Test
    @DisplayName("발급 쿠키는 HttpOnly·SameSite=Lax·Path=/api/v1/auth이고 Secure는 설정을 따른다")
    void issue_attributes() {
        String secure = factory(true).issue("v", Duration.ofDays(14)).toString();
        String http = factory(false).issue("v", Duration.ofDays(14)).toString();

        for (String cookie : new String[] {secure, http}) {
            assertThat(cookie)
                    .startsWith("refresh_token=v")
                    .contains("HttpOnly")
                    .contains("SameSite=Lax")
                    .contains("Path=/api/v1/auth")
                    .contains("Max-Age=1209600")
                    .doesNotContain("Domain");
        }
        assertThat(secure).contains("Secure");
        assertThat(http).doesNotContain("Secure");
    }

    @Test
    @DisplayName("삭제 쿠키는 발급과 같은 이름·Path·속성에 Max-Age=0이다")
    void clear_sameScope() {
        for (boolean secure : new boolean[] {true, false}) {
            String cleared = factory(secure).clear().toString();

            assertThat(cleared)
                    .startsWith("refresh_token=;")
                    .contains("Max-Age=0")
                    .contains("HttpOnly")
                    .contains("SameSite=Lax")
                    .contains("Path=/api/v1/auth");
            assertThat(cleared.contains("Secure")).isEqualTo(secure);
        }
    }
}
