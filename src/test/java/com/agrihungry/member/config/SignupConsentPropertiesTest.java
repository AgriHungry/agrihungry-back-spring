package com.agrihungry.member.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;

/** 가입 문서 버전 판정(D02)과 설정 기본값·환경 변수 연결. 컨테이너가 필요 없다. */
class SignupConsentPropertiesTest {

    @Test
    @DisplayName("승인 버전이 없으면 버전 없는 가입은 확인 불가(null)이고, 어떤 값을 보내도 거부한다")
    void noApprovedVersion_neverAcceptsAClaimedVersion() {
        SignupConsentProperties properties = new SignupConsentProperties("", false);

        assertThat(properties.documentVersion()).isNull();
        assertThat(properties.verify(null)).isNull();
        for (String submitted : new String[] {"v1", "", " ", "null"}) {
            assertMismatch(properties, submitted);
        }
    }

    @Test
    @DisplayName("전환 단계(필수 아님): 승인 버전은 저장하고, 안 보내면 승인 버전을 대신 채우지 않는다")
    void approvedButOptional_doesNotFillInMissingVersion() {
        SignupConsentProperties properties = new SignupConsentProperties("v1", false);

        assertThat(properties.verify("v1")).isEqualTo("v1");
        assertThat(properties.verify(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "v2", "V1", "v1 ", " v1", "v1\n", "v1.0", "v1,v2", "v1\u0000"})
    @DisplayName("승인 버전과 정확히 같지 않은 값은 필수 여부와 관계없이 거부한다")
    void approvedVersion_rejectsAnythingElse(String submitted) {
        assertMismatch(new SignupConsentProperties("v1", false), submitted);
        assertMismatch(new SignupConsentProperties("v1", true), submitted);
    }

    @Test
    @DisplayName("필수 단계: 버전이 없으면 거부한다")
    void required_rejectsMissingVersion() {
        SignupConsentProperties properties = new SignupConsentProperties("v1", true);

        assertThat(properties.verify("v1")).isEqualTo("v1");
        assertMismatch(properties, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {" v1", "v1 ", "v1 # 승인 후 입력", "-v1", "버전1", "v1,v2", "v12345678901234567890123456789012"})
    @DisplayName("저장할 수 없거나 모호한 설정 값은 기동을 거부한다")
    void invalidConfiguredVersion_failsFast(String configured) {
        assertThatThrownBy(() -> new SignupConsentProperties(configured, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("승인 버전 없이 필수로 켜면 기동을 거부한다")
    void requiredWithoutVersion_failsFast() {
        assertThatThrownBy(() -> new SignupConsentProperties(null, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SignupConsentProperties("  ", true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("저장소의 application.yml은 환경 변수가 없으면 어떤 버전도 승인하지 않고 필수로 켜지 않는다")
    void shippedDefaults_approveNothing() throws IOException {
        SignupConsentProperties properties = bindApplicationYml(Map.of());

        assertThat(properties.documentVersion()).isNull();
        assertThat(properties.documentVersionRequired()).isFalse();
    }

    @Test
    @DisplayName("SIGNUP_DOCUMENT_VERSION·SIGNUP_DOCUMENT_VERSION_REQUIRED로만 켠다")
    void environmentVariables_enableVerification() throws IOException {
        SignupConsentProperties properties =
                bindApplicationYml(Map.of("SIGNUP_DOCUMENT_VERSION", "v1", "SIGNUP_DOCUMENT_VERSION_REQUIRED", "true"));

        assertThat(properties.documentVersion()).isEqualTo("v1");
        assertThat(properties.documentVersionRequired()).isTrue();
    }

    private static void assertMismatch(SignupConsentProperties properties, String submitted) {
        assertThatThrownBy(() -> properties.verify(submitted))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TERMS_VERSION_MISMATCH));
    }

    /** application.yml의 첫(공통) 문서를 주어진 가짜 환경 변수만으로 바인딩한다. 실행 셸의 환경 변수는 쓰지 않는다. */
    private static SignupConsentProperties bindApplicationYml(Map<String, Object> variables) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new MapPropertySource("variables", variables));
        sources.addLast(new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .getFirst());
        Binder binder = new Binder(
                ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources));
        return binder.bind("app.signup-consent", SignupConsentProperties.class).get();
    }
}
