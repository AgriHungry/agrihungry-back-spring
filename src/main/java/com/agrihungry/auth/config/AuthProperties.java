package com.agrihungry.auth.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 인증 설정(W08). 비밀 값은 환경 변수로만 받고 코드·저장소에 폴백을 두지 않는다.
 *
 * @param trustedProxies 신뢰하는 리버스 프록시 IP/CIDR. 비어 있으면 {@code X-Forwarded-For}를 믿지 않는다.
 */
@Validated
@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(
        @DefaultValue @Valid Jwt jwt,
        @DefaultValue @Valid Refresh refresh,
        @DefaultValue @Valid Cookie cookie,
        @DefaultValue List<String> trustedProxies) {

    public static final int MIN_SECRET_BYTES = 32;

    public record Jwt(
            @NotBlank(message = "app.auth.jwt.secret(JWT_SECRET)이 필요합니다.")
            String secret,

            @DefaultValue("agrihungry") @NotBlank String issuer,
            @DefaultValue("30m") @NotNull Duration accessTtl) {

        /** Base64로 디코딩한 서명 키. 형식이 잘못되었거나 32바이트 미만이면 기동을 막는다. 값은 오류 메시지에 넣지 않는다. */
        public byte[] secretBytes() {
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(secret.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("app.auth.jwt.secret은 Base64 형식이어야 합니다.");
            }
            if (decoded.length < MIN_SECRET_BYTES) {
                throw new IllegalStateException("app.auth.jwt.secret은 디코딩 후 " + MIN_SECRET_BYTES + "바이트 이상이어야 합니다.");
            }
            return decoded;
        }
    }

    public record Refresh(@DefaultValue("14d") @NotNull Duration ttl) {}

    public record Cookie(
            @DefaultValue("refresh_token") @NotBlank String name,
            @DefaultValue("true") boolean secure) {}
}
