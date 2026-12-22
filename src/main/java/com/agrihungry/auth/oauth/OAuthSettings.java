package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 기동 시 검증한 소셜 로그인 설정. 켠 제공자의 클라이언트만 가진다. 설정이 잘못되면 기동을 거부한다(오류 메시지에 설정 값을 넣지 않는다). */
public class OAuthSettings {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    private final Map<SocialProvider, OAuthProviderClient> clients = new EnumMap<>(SocialProvider.class);
    private final String feCallbackUrl;
    private final String callbackBaseUrl;

    OAuthSettings(OAuthProperties properties, Map<SocialProvider, OAuthProviderClient> enabled) {
        clients.putAll(enabled);
        if (clients.isEmpty()) {
            feCallbackUrl = "";
            callbackBaseUrl = "";
            return;
        }
        feCallbackUrl = checkUrl("app.oauth.fe-callback-url", properties.feCallbackUrl(), true);
        String base = checkUrl("app.oauth.callback-base-url", properties.callbackBaseUrl(), false);
        callbackBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    /** 켜진 제공자의 클라이언트. 꺼져 있으면 비어 있다. */
    public Optional<OAuthProviderClient> client(SocialProvider provider) {
        return Optional.ofNullable(clients.get(provider));
    }

    /** 켜진 제공자가 하나라도 있는지. 모두 꺼져 있으면 소셜 가입(A-9)도 받지 않는다. */
    public boolean anyEnabled() {
        return !clients.isEmpty();
    }

    public String feCallbackUrl() {
        return feCallbackUrl;
    }

    /** 제공자 콘솔에 등록하는 값과 글자 그대로 같아야 한다. */
    public String redirectUri(SocialProvider provider) {
        return callbackBaseUrl + "/api/v1/auth/oauth2/" + provider.name().toLowerCase(Locale.ROOT) + "/callback";
    }

    /** 탈퇴 재인증(M-16) 콜백. 로그인 콜백과 다른 경로이며 제공자 콘솔에 따로 등록한다. */
    public String reauthRedirectUri(SocialProvider provider) {
        return callbackBaseUrl + "/api/v1/auth/oauth2/" + provider.name().toLowerCase(Locale.ROOT) + "/reauth/callback";
    }

    /** https 절대 URL(HTTP는 loopback만). 사용자 정보·query·fragment는 받지 않는다. */
    static String checkUrl(String name, String value, boolean pathAllowed) {
        String trimmed = value == null ? "" : value.trim();
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw invalid(name);
        }
        String host = uri.getHost();
        boolean transport = "https".equals(uri.getScheme())
                || ("http".equals(uri.getScheme()) && host != null && LOOPBACK.contains(host));
        String path = uri.getRawPath();
        boolean pathOk = pathAllowed || path == null || path.isEmpty() || "/".equals(path);
        if (!transport
                || host == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !pathOk
                || !trimmed.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            throw invalid(name);
        }
        return trimmed;
    }

    private static IllegalStateException invalid(String name) {
        return new IllegalStateException(
                name
                        + " 설정이 올바르지 않습니다. https 절대 URL(로컬은 http://localhost)이며 query·fragment가 없어야 하고 callback-base-url은 경로도 없어야 합니다.");
    }
}
