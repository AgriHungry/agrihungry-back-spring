package com.agrihungry.auth.oauth;

import com.agrihungry.auth.service.VerifiedProviderIdentity;
import java.time.Instant;

/**
 * 탈퇴 재인증 콜백(M-16)에서 검증한 결과. 제공자 어댑터만 만든다.
 *
 * @param authTime 서명 검증을 마친 ID 토큰의 {@code auth_time}(초 단위). 없거나 정수 초가 아니면 {@code null}. 네이버는 이 값을 쓰지 않으므로 항상
 *     {@code null}이다
 * @param accessToken 이 시도의 코드 교환으로 받은 제공자 access token 원문(SCRUM-27 폐기용). 호출자는 식별자가 시작한 회원의 활성 연결과 같다고 확인한 뒤에만
 *     암호화해 보관하고, 그 밖에는 버린다. 저장·로그·직렬화하지 않으며 {@link #toString}에 없다. 없으면 {@code null}
 */
public record ProviderReauthentication(VerifiedProviderIdentity identity, Instant authTime, String accessToken) {

    /** token 없이 만든다(폐기 캡처를 쓰지 않는 호출·테스트). */
    public ProviderReauthentication(VerifiedProviderIdentity identity, Instant authTime) {
        this(identity, authTime, null);
    }

    @Override
    public String toString() {
        return "ProviderReauthentication[identity=" + identity + ", authTime=" + (authTime != null) + ", accessToken="
                + (accessToken != null) + "]";
    }
}
