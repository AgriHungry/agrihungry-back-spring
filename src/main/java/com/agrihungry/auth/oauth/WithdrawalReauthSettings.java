package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.springframework.core.env.Environment;

/**
 * 기동 시 검증한 소셜 탈퇴 재인증 설정. 로그인(A-7·A-8)과 같은 제공자 클라이언트·검증을 쓰되 목적·redirect URI·FE 이동 주소·쿠키·저장소 키를 분리한다.
 *
 * <ul>
 *   <li>꺼짐(기본): M-15·M-18은 503 {@code REAUTH_UNAVAILABLE}, M-6의 {@code reauthToken}은 모두 {@code REAUTH_TOKEN_INVALID}(이전 동작). 키·프로필 검사도 없다.
 *   <li>켬: 활성 프로필이 하나 이상이고 모두 {@code local}·{@code test}·{@code prod} 중 하나여야 한다. 켠 제공자가 하나 이상 있어야 하며 FE 주소는 로그인 콜백과 같은
 *       규칙(https 절대 URL, 로컬은 loopback http, query·fragment 없음)이다.
 *   <li>{@code prod}가 활성이면(다른 프로필이 섞여도) 운영 조건을 더 검사한다(SCRUM-27 §10.7 4단계): 폐기 작업자 설정이 실제로 만든 검증된 암호화 빈과 스케줄러 빈이
 *       있어야 하고({@code revocationWorkerReady}, 스위치 값만으로 판단하지 않는다), 로그인 FE 콜백·API 공개 origin(로그인·재인증 redirect URI)·탈퇴 FE 콜백이
 *       모두 loopback이 아닌 https여야 한다. {@code local}·{@code test}만 활성이면 작업자 없이도 켤 수 있다(이전 동작).
 * </ul>
 *
 * 어긋나면 기동 실패다(설정 값은 메시지에 넣지 않는다). 이 검사를 통과해도 운영 승인은 아니다. 실제 제공자 콘솔 등록·FE 화면·제공자 응답 확인은 배포 절차
 * (docs/deployment/SCRUM-27-revocation-rollout.md)가 따로 요구한다.
 */
public class WithdrawalReauthSettings {

    static final String PRODUCTION_PROFILE = "prod";
    static final Set<String> KNOWN_PROFILES = Set.of("local", "test", PRODUCTION_PROFILE);

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "0.0.0.0");

    private final boolean enabled;
    private final String feCallbackUrl;
    private final OAuthSettings oauth;

    /**
     * @param revocationWorkerReady prod에서만 부른다. 폐기 작업자 설정의 검증된 암호화 빈과 스케줄러 빈이 실제로 있는지
     */
    WithdrawalReauthSettings(
            WithdrawalReauthProperties properties,
            OAuthSettings oauth,
            Environment environment,
            BooleanSupplier revocationWorkerReady) {
        this.oauth = oauth;
        this.enabled = properties.enabled();
        if (!enabled) {
            feCallbackUrl = "";
            return;
        }
        String[] active = environment.getActiveProfiles();
        if (active.length == 0 || !Arrays.stream(active).allMatch(KNOWN_PROFILES::contains)) {
            throw new IllegalStateException(
                    "app.oauth.withdrawal-reauth.enabled=true는 활성 프로필이 local·test·prod 중에서만 정해졌을 때 켤 수 있습니다(프로필 없음·그 밖의 프로필 거부).");
        }
        if (!oauth.anyEnabled()) {
            throw new IllegalStateException("app.oauth.withdrawal-reauth.enabled=true이면 켠 소셜 로그인 제공자가 하나 이상 필요합니다.");
        }
        feCallbackUrl =
                OAuthSettings.checkUrl("app.oauth.withdrawal-reauth.fe-callback-url", properties.feCallbackUrl(), true);
        if (Arrays.asList(active).contains(PRODUCTION_PROFILE)) {
            requireProduction(revocationWorkerReady);
        }
    }

    private void requireProduction(BooleanSupplier revocationWorkerReady) {
        if (!revocationWorkerReady.getAsBoolean()) {
            throw new IllegalStateException(
                    "prod에서 app.oauth.withdrawal-reauth.enabled=true는 제공자 연결 폐기 작업자가 실제로 켜졌을 때만 허용합니다"
                            + "(app.oauth.revocation.worker.enabled=true와 검증된 키 묶음으로 만든 암호화·작업자 빈 필요).");
        }
        requireProductionUrl("app.oauth.fe-callback-url", oauth.feCallbackUrl());
        requireProductionUrl("app.oauth.callback-base-url", oauth.redirectUri(SocialProvider.GOOGLE));
        requireProductionUrl("app.oauth.withdrawal-reauth.fe-callback-url", feCallbackUrl);
    }

    /** 이미 {@link OAuthSettings#checkUrl}을 통과한 값에 대해 운영 조건(https, loopback 아님)만 더 본다. */
    private static void requireProductionUrl(String name, String value) {
        String host;
        String scheme;
        try {
            URI uri = new URI(value);
            host = uri.getHost();
            scheme = uri.getScheme();
        } catch (URISyntaxException e) {
            host = null;
            scheme = null;
        }
        if (!"https".equals(scheme) || host == null || isLoopback(host.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("prod에서 탈퇴 재인증을 켜려면 " + name + "이(가) loopback이 아닌 https 주소여야 합니다.");
        }
    }

    private static boolean isLoopback(String host) {
        return LOOPBACK.contains(host) || host.endsWith(".localhost") || host.startsWith("127.");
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
