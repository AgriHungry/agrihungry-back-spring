package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import java.net.URI;

/** 제공자 하나의 OAuth 2.0 authorization code 흐름. 로그인(A-7·A-8)과 탈퇴 재인증(M-15·M-16)이 같은 클라이언트·검증을 쓴다. */
public interface OAuthProviderClient {

    /** 브라우저를 보낼 제공자 인가 URL. */
    URI authorizationUri(String redirectUri, String state, String nonce, String codeChallenge);

    /**
     * 탈퇴 재인증(M-15)용 인가 URL. 로그인과 같은 매개변수에 제공자의 재인증 요청을 더한다(Google {@code max_age=0}, 네이버
     * {@code auth_type=reauthenticate}). 제공자가 실제로 다시 인증시켰는지는 이 URL이 아니라 콜백 검증({@link #reauthenticate})이 판단한다.
     */
    URI reauthenticationUri(String redirectUri, String state, String nonce, String codeChallenge);

    /** 콜백 {@code iss}(RFC 9207)가 있을 때 이 제공자의 것인지. */
    boolean acceptsResponseIssuer(String issuer);

    /**
     * 인가 코드를 교환하고 결과를 검증한다. <b>호출 전제:</b> state를 이미 검증·소비했다.
     *
     * @throws OAuthProviderException 교환·검증 실패
     */
    VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce);

    /**
     * {@link #authenticate}와 같은 교환·검증에 더해, 제공자가 서명한 인증 시각을 돌려준다. <b>호출 전제:</b> state를 이미 검증·소비했다.
     *
     * @throws OAuthProviderException 교환·검증 실패
     */
    ProviderReauthentication reauthenticate(String code, String redirectUri, String codeVerifier, String nonce);
}
