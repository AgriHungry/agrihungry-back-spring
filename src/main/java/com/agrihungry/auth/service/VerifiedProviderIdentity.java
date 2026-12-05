package com.agrihungry.auth.service;

import com.agrihungry.member.domain.SocialProvider;

/**
 * 서버가 제공자 콜백을 검증한 뒤 얻은 사용자 식별 결과(A-8, W11).
 *
 * <p><b>신뢰 전제:</b> 제공자 어댑터만 만든다. state·인가 코드 교환·ID 토큰(또는 사용자 정보 응답) 검증을 마친 값이어야 하며, 요청 본문·쿼리·헤더 값으로 만들면
 * 임의 계정으로 로그인할 수 있게 된다. 어댑터는 {@code com.agrihungry.auth.oauth}다.
 *
 * @param subject 제공자 고유 식별자(OIDC {@code sub}, 네이버 프로필 API의 {@code response.id})
 * @param email 제공자가 준 이메일. 없으면 {@code null}
 * @param emailVerified 제공자가 이 이메일을 검증했다고 어댑터가 <b>확인할 수 있을 때만</b> 참. 판단할 정보가 없으면 거짓이다
 */
public record VerifiedProviderIdentity(SocialProvider provider, String subject, String email, boolean emailVerified) {

    /** subject·이메일은 로그·예외 메시지에 남기지 않는다. */
    @Override
    public String toString() {
        return "VerifiedProviderIdentity[provider=" + provider + ", emailVerified=" + emailVerified + "]";
    }
}
