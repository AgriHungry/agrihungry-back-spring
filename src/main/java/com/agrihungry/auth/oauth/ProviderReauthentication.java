package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import java.time.Instant;

/**
 * 탈퇴 재인증 콜백(M-16)에서 검증한 결과. 제공자 어댑터만 만든다.
 *
 * @param authTime 서명 검증을 마친 ID 토큰의 {@code auth_time}(초 단위). 없거나 정수 초가 아니면 {@code null}. 네이버는 이 값을 쓰지 않으므로 항상
 *     {@code null}이다
 */
public record ProviderReauthentication(VerifiedProviderIdentity identity, Instant authTime) {

    @Override
    public String toString() {
        return "ProviderReauthentication[identity=" + identity + ", authTime=" + (authTime != null) + "]";
    }
}
