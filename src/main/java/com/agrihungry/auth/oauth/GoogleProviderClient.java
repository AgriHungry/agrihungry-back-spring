package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import com.agrihungry.member.domain.SocialProvider;
import java.time.Clock;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Google OpenID Connect. 식별자와 이메일은 검증한 ID 토큰에서만 읽는다. 이메일 검증은 {@code email_verified}가 참일 때만 인정한다(Google 문서의 응답 예시는 문자열
 * {@code "true"}라 그 값도 받는다).
 */
class GoogleProviderClient extends OidcProviderClient {

    GoogleProviderClient(ProviderEndpoints endpoints, OAuthProperties.Client credentials, Clock clock) {
        super(endpoints, credentials, "openid email", clock);
    }

    @Override
    public VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        Jwt idToken = exchange(code, redirectUri, codeVerifier, nonce).idToken();
        String email = idToken.getClaims().get("email") instanceof String value ? value : null;
        Object verified = idToken.getClaims().get("email_verified");
        boolean emailVerified = email != null && (Boolean.TRUE.equals(verified) || "true".equals(verified));
        return new VerifiedProviderIdentity(SocialProvider.GOOGLE, idToken.getSubject(), email, emailVerified);
    }
}
