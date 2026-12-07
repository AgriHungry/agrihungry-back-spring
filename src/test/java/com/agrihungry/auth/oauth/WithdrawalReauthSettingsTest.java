package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.member.domain.SocialProvider;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 탈퇴 재인증 스위치·주소 검증과 Google {@code auth_time} 해석. 실제 제공자에 접속하지 않는다. */
class WithdrawalReauthSettingsTest {

    private static final String FE = "https://app.example.test/withdrawal/reauth";

    @Test
    @DisplayName("기본 꺼짐: 제공자가 켜져 있어도 재인증 클라이언트가 없고 프로필 검사도 하지 않는다")
    void disabledByDefault() {
        WithdrawalReauthSettings settings =
                new WithdrawalReauthSettings(new WithdrawalReauthProperties(false, ""), oauth(true), env("prod"));

        assertThat(settings.enabled()).isFalse();
        assertThat(settings.client(SocialProvider.GOOGLE)).isEmpty();
        assertThat(settings.feCallbackUrl()).isEmpty();
    }

    @Test
    @DisplayName("켬: prod 프로필이 섞이거나 local·test가 아니면 기동을 거부한다")
    void enabledOnlyInLocalOrTest() {
        for (String[] profiles : new String[][] {{"prod"}, {"test", "prod"}, {"local", "prod"}, {}, {"staging"}}) {
            assertThatThrownBy(() -> new WithdrawalReauthSettings(
                            new WithdrawalReauthProperties(true, FE), oauth(true), env(profiles)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("prod 제외");
        }
        for (String profile : new String[] {"local", "test"}) {
            WithdrawalReauthSettings settings =
                    new WithdrawalReauthSettings(new WithdrawalReauthProperties(true, FE), oauth(true), env(profile));
            assertThat(settings.enabled()).isTrue();
            assertThat(settings.client(SocialProvider.GOOGLE)).isPresent();
            assertThat(settings.redirectUri(SocialProvider.NAVER))
                    .isEqualTo("http://localhost:8080/api/v1/auth/oauth2/naver/reauth/callback");
        }
    }

    @Test
    @DisplayName("켬: 켠 제공자가 없거나 FE 주소가 규칙에 어긋나면 기동을 거부하고 값은 메시지에 넣지 않는다")
    void enabledRequiresProviderAndValidUrl() {
        assertThatThrownBy(() -> new WithdrawalReauthSettings(
                        new WithdrawalReauthProperties(true, FE), oauth(false), env("test")))
                .isInstanceOf(IllegalStateException.class);
        for (String bad : new String[] {
            "",
            "http://app.example.test/x",
            "https://app.example.test/x?next=evil",
            "https://app.example.test/x#f",
            "https://user@app.example.test/x",
            "javascript:alert(1)"
        }) {
            assertThatThrownBy(() -> new WithdrawalReauthSettings(
                            new WithdrawalReauthProperties(true, bad), oauth(true), env("test")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageNotContaining("evil");
        }
    }

    @Test
    @DisplayName("auth_time: 양의 정수 초만 쓴다. 문자열·소수·음수·0·날짜의 소수 초는 null이다")
    void authTimeParsing() {
        Instant second = Instant.ofEpochSecond(1_765_000_000L);
        assertThat(GoogleProviderClient.authTime(1_765_000_000L)).isEqualTo(second);
        assertThat(GoogleProviderClient.authTime(1_765_000_000)).isEqualTo(second);
        assertThat(GoogleProviderClient.authTime(BigInteger.valueOf(1_765_000_000L)))
                .isEqualTo(second);
        assertThat(GoogleProviderClient.authTime(second)).isEqualTo(second);
        for (Object unusable : new Object[] {
            null, "1765000000", 1.765e9, 1_765_000_000.5, 0L, -1L, true, second.plusMillis(1), Map.of()
        }) {
            assertThat(GoogleProviderClient.authTime(unusable))
                    .as(String.valueOf(unusable))
                    .isNull();
        }
    }

    private static OAuthSettings oauth(boolean googleEnabled) {
        OAuthProperties properties = new OAuthProperties(
                "https://app.example.test/oauth/callback",
                "http://localhost:8080",
                new OAuthProperties.Client(googleEnabled, "id", "secret"),
                new OAuthProperties.Client(false, "", ""));
        Map<SocialProvider, OAuthProviderClient> clients = googleEnabled
                ? Map.of(
                        SocialProvider.GOOGLE,
                        new GoogleProviderClient(ProviderEndpoints.GOOGLE, properties.google(), new MutableClock()))
                : Map.of();
        return new OAuthSettings(properties, clients);
    }

    private static MockEnvironment env(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }
}
