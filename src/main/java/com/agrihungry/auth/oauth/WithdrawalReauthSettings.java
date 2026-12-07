package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 기동 시 검증한 소셜 탈퇴 재인증 설정. 로그인(A-7·A-8)과 같은 제공자 클라이언트·검증을 쓰되 목적·redirect URI·FE 이동 주소·쿠키·저장소 키를 분리한다.
 *
 * <ul>
 *   <li>꺼짐(기본): M-15·M-18은 503 {@code REAUTH_UNAVAILABLE}, M-6의 {@code reauthToken}은 모두 {@code REAUTH_TOKEN_INVALID}(이전 동작).
 *   <li>켬: {@code local} 또는 {@code test} 프로필이 활성이고 {@code prod}가 비활성이어야 한다. 켠 제공자가 하나 이상 있어야 하며 FE 주소는 로그인 콜백과 같은
 *       규칙(https 절대 URL, 로컬은 loopback http, query·fragment 없음)이다. 어긋나면 기동 실패다(설정 값은 메시지에 넣지 않는다).
 * </ul>
 */
public class WithdrawalReauthSettings {

    static final Set<String> ALLOWED_PROFILES = Set.of("local", "test");

    private final boolean enabled;
    private final String feCallbackUrl;
    private final OAuthSettings oauth;

    WithdrawalReauthSettings(WithdrawalReauthProperties properties, OAuthSettings oauth, Environment environment) {
        this.oauth = oauth;
        this.enabled = properties.enabled();
        if (!enabled) {
            feCallbackUrl = "";
            return;
        }
        if (environment.matchesProfiles("prod")
                || !environment.acceptsProfiles(Profiles.of(ALLOWED_PROFILES.toArray(String[]::new)))) {
            throw new IllegalStateException(
                    "app.oauth.withdrawal-reauth.enabled=true는 개발·테스트 전용입니다(local 또는 test 프로필, prod 제외)."
                            + " 제공자 연결 폐기와 재시도 정책이 정해지기 전에는 운영에서 켜지 않습니다.");
        }
        if (!oauth.anyEnabled()) {
            throw new IllegalStateException("app.oauth.withdrawal-reauth.enabled=true이면 켠 소셜 로그인 제공자가 하나 이상 필요합니다.");
        }
        feCallbackUrl =
                OAuthSettings.checkUrl("app.oauth.withdrawal-reauth.fe-callback-url", properties.feCallbackUrl(), true);
    }

    public boolean enabled() {
        return enabled;
    }

    /** 켜져 있고 그 제공자도 켜져 있을 때만 클라이언트가 있다. */
    public Optional<OAuthProviderClient> client(SocialProvider provider) {
        return enabled ? oauth.client(provider) : Optional.empty();
    }

    public String feCallbackUrl() {
        return feCallbackUrl;
    }

    /** 제공자 콘솔에 로그인 콜백과 별도로 등록하는 값. */
    public String redirectUri(SocialProvider provider) {
        return oauth.reauthRedirectUri(provider);
    }
}
