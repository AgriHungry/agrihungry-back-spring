package com.agrihungry.auth.oauth;

/**
 * 저장된 제공자 token 암호문을 풀 수 없음. 메시지는 고정 문구이고 원인 예외를 연결하지 않는다(암호문·키·token이 섞일 수 있다). 재시도해도 결과가 같으므로 후속 작업자는
 * 종결({@code KEY_UNAVAILABLE})로 다룬다.
 */
public class ProviderTokenCipherException extends RuntimeException {

    /** 실패 분류. 값 자체는 노출해도 안전하다. */
    public enum Reason {
        /** 형식이 틀린 암호문(접두어·구분자·Base64·길이). */
        MALFORMED,
        /** 암호문의 키 버전이 키 묶음에 없다. */
        KEY_UNAVAILABLE,
        /** GCM 태그 검증 실패: 변조, 다른 키, 다른 회원·제공자·버전의 AAD. */
        AUTHENTICATION_FAILED
    }

    private final Reason reason;

    ProviderTokenCipherException(Reason reason) {
        super("provider token decryption failed: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
