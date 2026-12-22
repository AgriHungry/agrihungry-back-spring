package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import com.agrihungry.member.domain.SocialProvider;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Google OpenID Connect. 식별자와 이메일은 검증한 ID 토큰에서만 읽는다. 이메일 검증은 {@code email_verified}가 참일 때만 인정한다(Google 문서의 응답 예시는 문자열
 * {@code "true"}라 그 값도 받는다).
 *
 * <p>탈퇴 재인증(M-15·M-16)은 OIDC {@code max_age=0}을 보내고, 서명 검증을 마친 ID 토큰의 {@code auth_time}을 돌려준다. 계정 선택·동의 화면만으로는 새 인증이 아니므로
 * {@code prompt}로 재인증을 대신하지 않는다. {@code auth_time}이 실제로 새 로그인인지는 호출자가 요청 시각과 비교해 판단한다(W10).
 */
class GoogleProviderClient extends OidcProviderClient {

    private static final Map<String, String> REAUTHENTICATION = Map.of("max_age", "0");

    GoogleProviderClient(ProviderEndpoints endpoints, OAuthProperties.Client credentials, Clock clock) {
        super(endpoints, credentials, "openid email", clock);
    }

    @Override
    public VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        return identity(exchange(code, redirectUri, codeVerifier, nonce).idToken());
    }

    @Override
    public ProviderReauthentication reauthenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        Exchange exchange = exchange(code, redirectUri, codeVerifier, nonce);
        Jwt idToken = exchange.idToken();
        // access token은 호출자가 같은 회원의 연결과 일치를 확인한 뒤에만 폐기용으로 암호화한다(SCRUM-27 §10.1).
        return new ProviderReauthentication(
                identity(idToken), authTime(idToken.getClaims().get("auth_time")), exchange.accessToken());
    }

    @Override
    Map<String, String> reauthenticationParameters() {
        return REAUTHENTICATION;
    }

    private static VerifiedProviderIdentity identity(Jwt idToken) {
        String email = idToken.getClaims().get("email") instanceof String value ? value : null;
        Object verified = idToken.getClaims().get("email_verified");
        boolean emailVerified = email != null && (Boolean.TRUE.equals(verified) || "true".equals(verified));
        return new VerifiedProviderIdentity(SocialProvider.GOOGLE, idToken.getSubject(), email, emailVerified);
    }

    /**
     * OIDC Core §2: {@code auth_time}은 epoch 초의 JSON 숫자다. 디코더가 날짜로 바꿨으면 그 값을, 정수 숫자면 초로 읽는다. 문자열·소수·음수·범위 밖은 쓸 수 없는 값이라
     * {@code null}이다(메일 대체 확인으로 넘어간다).
     */
    static Instant authTime(Object claim) {
        if (claim instanceof Instant instant) {
            return instant.getNano() == 0 && instant.getEpochSecond() > 0 ? instant : null;
        }
        if (claim instanceof Integer || claim instanceof Long || claim instanceof BigInteger) {
            Number number = (Number) claim;
            return seconds(new BigDecimal(number.toString()));
        }
        return null;
    }

    private static Instant seconds(BigDecimal value) {
        try {
            long seconds = value.longValueExact();
            return seconds > 0 && seconds < Instant.MAX.getEpochSecond() ? Instant.ofEpochSecond(seconds) : null;
        } catch (ArithmeticException e) {
            return null;
        }
    }
}
