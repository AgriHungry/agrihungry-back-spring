package com.agrihungry.auth.oauth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 소셜 탈퇴 재인증(M-15~M-18, M-6 {@code reauthToken}) 설정. <b>기본은 꺼짐</b>이고 local·test 프로필에서만 켤 수 있다({@link WithdrawalReauthSettings}).
 * 제공자 연결 폐기(revocation)와 그 재시도 기록이 정해지지 않아 운영 스위치는 열지 않는다(docs/deployment/SCRUM-27-social-withdrawal.md).
 *
 * @param enabled 명시적으로 켤 때만 동작한다
 * @param feCallbackUrl M-16 뒤 돌아갈 FE 탈퇴 화면의 절대 URL. 로그인 콜백({@code app.oauth.fe-callback-url})과 분리한다. 요청 값으로 바꿀 수 없다
 */
@ConfigurationProperties(prefix = "app.oauth.withdrawal-reauth")
public record WithdrawalReauthProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String feCallbackUrl) {}
