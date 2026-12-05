package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import java.net.URI;

/** 제공자 하나의 OAuth 2.0 authorization code 흐름. */
public interface OAuthProviderClient {

    /** 브라우저를 보낼 제공자 인가 URL. */
    URI authorizationUri(String redirectUri, String state, String nonce, String codeChallenge);

    /** 콜백 {@code iss}(RFC 9207)가 있을 때 이 제공자의 것인지. */
    boolean acceptsResponseIssuer(String issuer);

    /**
     * 인가 코드를 교환하고 결과를 검증한다. <b>호출 전제:</b> state를 이미 검증·소비했다.
     *
     * @throws OAuthProviderException 교환·검증 실패
     */
    VerifiedProviderIdentity authenticate(String code, String redirectUri, String codeVerifier, String nonce);
}
