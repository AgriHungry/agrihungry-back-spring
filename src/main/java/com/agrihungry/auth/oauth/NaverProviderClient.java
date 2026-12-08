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

    /** 네이버 로그인 개발가이드 3.4.2: 재인증 요청. 로그인 상태여도 비밀번호를 다시 입력받는다. */
    private static final Map<String, String> REAUTHENTICATION = Map.of("auth_type", "reauthenticate");

    @Override
    Map<String, String> reauthenticationParameters() {
        return REAUTHENTICATION;
    }

    /**
     * 탈퇴 재인증(W10). 식별자는 로그인과 같은 프로필 API {@code response.id}다. 네이버는 인증 시각을 확인할 표준 수단이 없어, {@code auth_type=reauthenticate}로
     * 시작한 이 시도의 state·브라우저·회원 바인딩과 식별자 일치로 판단한다. 인증 시각은 돌려주지 않는다.
     */
    @Override
    public ProviderReauthentication reauthenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        Exchange exchange = exchange(code, redirectUri, codeVerifier, nonce);
        // access token은 호출자가 같은 회원의 연결과 일치를 확인한 뒤에만 폐기용으로 암호화한다(SCRUM-27 §10.1).
        return new ProviderReauthentication(profile(exchange.accessToken()), null, exchange.accessToken());
    }

    @Override
    public VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce) {
        return profile(exchange(code, redirectUri, codeVerifier, nonce).accessToken());
    }

    private VerifiedProviderIdentity profile(String accessToken) {
        Map<String, Object> body = userInfo(accessToken);
        if (!SUCCESS_CODE.equals(body.get("resultcode")) || !(body.get("response") instanceof Map<?, ?> profile)) {
            throw new OAuthProviderException("userinfo request rejected");
        }
        String email = profile.get("email") instanceof String value ? value : null;
        return new VerifiedProviderIdentity(SocialProvider.NAVER, text(profile, "id"), email, false);
    }
}
