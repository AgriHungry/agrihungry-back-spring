package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.controller.OAuthCookieFactory;
import com.agrihungry.member.domain.SocialProvider;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OAuthConfigTest {

    private static final String FE = "https://app.example.test/oauth/callback";
    private static final String BASE = "https://api.example.test";
    private static final OAuthProperties.Client OFF = new OAuthProperties.Client(false, "", "");
    private static final OAuthProperties.Client ON = new OAuthProperties.Client(true, "fake-id", "fake-secret");

    private final OAuthConfig config = new OAuthConfig();

    @Test
    @DisplayName("기본(모두 꺼짐)은 주소 없이도 기동하고 클라이언트가 없다")
    void disabledByDefault() {
        OAuthSettings settings = settings("", "", OFF, OFF);

        assertThat(settings.client(SocialProvider.GOOGLE)).isEmpty();
        assertThat(settings.client(SocialProvider.NAVER)).isEmpty();
    }

    @Test
    @DisplayName("켠 제공자만 만들고 등록용 redirect URI는 설정한 origin에서 나온다")
    void enabledProvider() {
        OAuthSettings settings = settings(FE, BASE + "/", ON, OFF);

        assertThat(settings.client(SocialProvider.GOOGLE)).isPresent();
        assertThat(settings.client(SocialProvider.NAVER)).isEmpty();
        assertThat(settings.redirectUri(SocialProvider.GOOGLE))
                .isEqualTo("https://api.example.test/api/v1/auth/oauth2/google/callback");
    }

    @Test
    @DisplayName("켰는데 자격 증명·주소가 없거나 안전하지 않으면 기동을 거부한다")
    void rejectsUnsafeConfiguration() {
        assertThatThrownBy(() -> settings(FE, BASE, new OAuthProperties.Client(true, "id", " "), OFF))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> settings(FE, BASE, OFF, new OAuthProperties.Client(true, "", "secret")))
                .isInstanceOf(IllegalStateException.class);
        for (String fe : List.of(
                "",
                "/oauth/callback",
                "//app.example.test/cb",
                "http://app.example.test/cb",
                "javascript:alert(1)",
                "https://user@app.example.test/cb",
                "https://app.example.test/cb?next=x",
                "https://app.example.test/cb#x")) {
            assertThatThrownBy(() -> settings(fe, BASE, ON, OFF)).isInstanceOf(IllegalStateException.class);
        }
        for (String base : List.of("", "http://api.example.test", "https://api.example.test/prefix")) {
            assertThatThrownBy(() -> settings(FE, base, ON, OFF)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(settings("http://localhost:5173/oauth/callback", "http://localhost:8080", ON, OFF)
                        .client(SocialProvider.GOOGLE))
                .isPresent();
        assertThat(ON.toString()).doesNotContain("fake-secret", "fake-id");
    }

    @Test
    @DisplayName("운영 고정 주소: 인가 URL은 공식 endpoint다")
    void officialEndpoints() {
        OAuthSettings settings = settings(FE, BASE, ON, ON);

        assertThat(authorize(settings, SocialProvider.GOOGLE))
                .startsWith("https://accounts.google.com/o/oauth2/v2/auth?");
        assertThat(authorize(settings, SocialProvider.NAVER)).startsWith("https://nid.naver.com/oauth2/authorize?");
        assertThat(ProviderEndpoints.NAVER.userInfo()).isEqualTo(URI.create("https://openapi.naver.com/v1/nid/me"));
    }

    @Test
    @DisplayName("Secure 설정이면 쿠키 이름에 __Host-를 붙이고 Secure·Path=/·Domain 없음이다")
    void secureCookies() {
        OAuthCookieFactory cookies = new OAuthCookieFactory(
                new AuthProperties(null, null, new AuthProperties.Cookie("refresh_token", true), List.of()));

        for (String cookie : List.of(
                cookies.state(SocialProvider.NAVER, "value").toString(),
                cookies.signupProof("value").toString(),
                cookies.clearSignupProof().toString())) {
            assertThat(cookie)
                    .startsWith("__Host-")
                    .contains("Secure", "HttpOnly", "SameSite=Lax", "Path=/")
                    .doesNotContain("Domain");
        }
        // A-9가 읽는 이름과 지우는 쿠키의 이름이 같아야 브라우저가 같은 쿠키로 덮어쓴다.
        assertThat(cookies.signupProofName()).isEqualTo("__Host-signup_proof");
        assertThat(cookies.clearSignupProof().toString())
                .startsWith("__Host-signup_proof=;")
                .contains("Max-Age=0");
    }

    private static String authorize(OAuthSettings settings, SocialProvider provider) {
        return settings.client(provider)
                .orElseThrow()
                .authorizationUri(settings.redirectUri(provider), "s", "n", "c")
                .toString();
    }

    private OAuthSettings settings(
            String fe, String base, OAuthProperties.Client google, OAuthProperties.Client naver) {
        return config.oauthSettings(
                new OAuthProperties(fe, base, google, naver), config.oauthEndpoints(), Clock.systemUTC());
    }
}
