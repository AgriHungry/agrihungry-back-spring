package com.agrihungry.auth.oauth;

/** 제공자 교환·검증 실패. 메시지는 코드에 적은 고정 문구만 담는다. 원인 예외는 응답 본문·토큰을 메시지에 담을 수 있어 연결하지 않는다. */
public class OAuthProviderException extends RuntimeException {

    OAuthProviderException(String reason) {
        super(reason);
    }
}
