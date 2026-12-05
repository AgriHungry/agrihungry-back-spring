package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import com.agrihungry.member.domain.SocialProvider;
import java.time.Clock;
import java.util.Map;

/**
 * 네이버 로그인(OIDC 경로: PKCE·nonce 지원). 계정 식별자는 프로필 API의 {@code response.id}다. ID 토큰의 {@code sub}는 로그인 응답 검증에만 쓰며, 두 값이 같다는
 * 공식 설명이 없어 비교하거나 대신 쓰지 않는다.
 *
 * <p>프로필 API 명세에는 이메일 검증 여부가 없다(내정보의 ‘기본 이메일’이며 외부 메일로 바꿀 수 있다). 따라서 항상 <b>미검증</b>이다.
 */
class NaverProviderClient extends OidcProviderClient {

    private static final String SUCCESS_CODE = "00";

    NaverProviderClient(ProviderEndpoints endpoints, OAuthProperties.Client credentials, Clock clock) {
        super(endpoints, credentials, "openid", clock);
    }

    @Override
    public VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        Exchange exchange = exchange(code, redirectUri, codeVerifier, nonce);
        Map<String, Object> body = userInfo(exchange.accessToken());
        if (!SUCCESS_CODE.equals(body.get("resultcode")) || !(body.get("response") instanceof Map<?, ?> profile)) {
            throw new OAuthProviderException("userinfo request rejected");
        }
        String email = profile.get("email") instanceof String value ? value : null;
        return new VerifiedProviderIdentity(SocialProvider.NAVER, text(profile, "id"), email, false);
    }
}
