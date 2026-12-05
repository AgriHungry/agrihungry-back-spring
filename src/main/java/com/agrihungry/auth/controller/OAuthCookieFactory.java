package com.agrihungry.auth.controller;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.SocialSignupProofStore;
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

    /** A-9(HTTP 미구현)가 읽을 이름. */
    public String signupProofName() {
        return name(SIGNUP_PROOF);
    }

    public ResponseCookie signupProof(String signupToken) {
        return build(signupProofName(), signupToken, SocialSignupProofStore.PROOF_TTL);
    }

    public ResponseCookie clearSignupProof() {
        return build(signupProofName(), "", Duration.ZERO);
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
