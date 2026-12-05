package com.agrihungry.auth.oauth;

import java.net.URI;
import java.util.Set;

/**
 * 제공자의 고정 주소. 환경 변수로 바꿀 수 없다(client secret과 인가 코드가 가는 곳이다). 테스트만 {@link OAuthConfig.Endpoints} 빈을 바꿔 로컬 가짜 제공자를 가리킨다.
 *
 * @param userInfo ID 토큰만으로 충분한 제공자는 {@code null}
 * @param issuers ID 토큰 {@code iss}로 인정하는 값
 */
public record ProviderEndpoints(URI authorization, URI token, URI jwkSet, URI userInfo, Set<String> issuers) {

    /** https://accounts.google.com/.well-known/openid-configuration. Google 문서는 scheme 없는 {@code iss}도 인정한다. */
    static final ProviderEndpoints GOOGLE = new ProviderEndpoints(
            URI.create("https://accounts.google.com/o/oauth2/v2/auth"),
            URI.create("https://oauth2.googleapis.com/token"),
            URI.create("https://www.googleapis.com/oauth2/v3/certs"),
            null,
            Set.of("https://accounts.google.com", "accounts.google.com"));

    /** 네이버 로그인 개발가이드 3.5(OIDC)와 https://nid.naver.com/.well-known/openid-configuration. 프로필은 3.4.5의 API다. */
    static final ProviderEndpoints NAVER = new ProviderEndpoints(
            URI.create("https://nid.naver.com/oauth2/authorize"),
            URI.create("https://nid.naver.com/oauth2/token"),
            URI.create("https://nid.naver.com/oauth2/jwks"),
            URI.create("https://openapi.naver.com/v1/nid/me"),
            Set.of("https://nid.naver.com"));
}
