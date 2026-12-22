package com.agrihungry.auth.oauth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 소셜 로그인(A-7·A-8) 설정. 기본은 모두 꺼짐·빈 값이다. 켠 제공자가 있으면 아래 두 주소와 그 제공자의 자격 증명이 필요하다({@link OAuthSettings}).
 *
 * @param feCallbackUrl 콜백 처리 뒤 돌아갈 FE 화면의 절대 URL. 요청 값으로 바꿀 수 없다
 * @param callbackBaseUrl 브라우저가 보는 API 공개 origin. 제공자에 등록하는 redirect URI의 접두어다. 요청 Host 헤더로 만들지 않는다
 */
@ConfigurationProperties(prefix = "app.oauth")
public record OAuthProperties(
        @DefaultValue("") String feCallbackUrl,
        @DefaultValue("") String callbackBaseUrl,
        @DefaultValue Client google,
        @DefaultValue Client naver) {

    public record Client(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("") String clientId,
            @DefaultValue("") String clientSecret) {

        /** 비밀 값은 로그·예외 메시지에 남기지 않는다. */
        @Override
        public String toString() {
            return "Client[enabled=" + enabled + "]";
        }
    }
}
