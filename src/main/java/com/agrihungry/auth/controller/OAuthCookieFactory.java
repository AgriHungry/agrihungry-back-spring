package com.agrihungry.auth.controller;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.session.WithdrawalReauthStore;
import com.agrihungry.member.domain.SocialProvider;
import java.time.Duration;
import java.util.Locale;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * 소셜 로그인의 시도 쿠키와 가입 증명 쿠키. {@code HttpOnly; SameSite=Lax; Path=/}이고 {@code Domain}은 두지 않는다. Secure 설정이면 이름에 {@code __Host-}를 붙여
 * 다른 하위 도메인이 같은 이름의 쿠키를 심지 못하게 한다. Lax라 제공자에서 돌아오는 최상위 GET 이동에 실린다.
 */
@Component
public class OAuthCookieFactory {

    private static final String STATE = "oauth_state_";
    private static final String SIGNUP_PROOF = "signup_proof";
    private static final String REAUTH_STATE = "withdrawal_reauth_state_";
    private static final String REAUTH_PENDING = "withdrawal_reauth";

    private final boolean secure;

    public OAuthCookieFactory(AuthProperties properties) {
        this.secure = properties.cookie().secure();
    }

    /** 제공자별 이름이라 두 제공자의 시도는 서로 덮어쓰지 않는다. 같은 제공자를 다시 시작하면 앞 시도는 끝낼 수 없다. */
    public String stateName(SocialProvider provider) {
        return name(STATE + provider.name().toLowerCase(Locale.ROOT));
    }

    public ResponseCookie state(SocialProvider provider, String browserToken) {
        return build(stateName(provider), browserToken, OAuthStateStore.STATE_TTL);
    }

    public ResponseCookie clearState(SocialProvider provider) {
        return build(stateName(provider), "", Duration.ZERO);
    }

    /** A-8이 심고 A-9가 읽는 이름. */
    public String signupProofName() {
        return name(SIGNUP_PROOF);
    }

    public ResponseCookie signupProof(String signupToken) {
        return build(signupProofName(), signupToken, SocialSignupProofStore.PROOF_TTL);
    }

    public ResponseCookie clearSignupProof() {
        return build(signupProofName(), "", Duration.ZERO);
    }

    /** M-15가 심고 M-16이 읽는 탈퇴 재인증 시작 쿠키. 로그인 시도 쿠키와 이름이 달라 서로 덮어쓰지 않는다. */
    public String reauthStateName(SocialProvider provider) {
        return name(REAUTH_STATE + provider.name().toLowerCase(Locale.ROOT));
    }

    public ResponseCookie reauthState(SocialProvider provider, String browserToken) {
        return build(reauthStateName(provider), browserToken, WithdrawalReauthStore.STATE_TTL);
    }

    public ResponseCookie clearReauthState(SocialProvider provider) {
        return build(reauthStateName(provider), "", Duration.ZERO);
    }

    /** M-16이 심고 M-17·M-18이 읽는 확인 쿠키. 증명은 URL에 넣지 않는다. */
    public String reauthPendingName() {
        return name(REAUTH_PENDING);
    }

    public ResponseCookie reauthPending(String pendingToken) {
        return build(reauthPendingName(), pendingToken, WithdrawalReauthStore.PENDING_TTL);
    }

    public ResponseCookie clearReauthPending() {
        return build(reauthPendingName(), "", Duration.ZERO);
    }

    private String name(String base) {
        return secure ? "__Host-" + base : base;
    }

    private ResponseCookie build(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }
}
