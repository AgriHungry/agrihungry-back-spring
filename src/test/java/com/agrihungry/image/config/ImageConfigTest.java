package com.agrihungry.image.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.image.config.ImageProperties.R2;
import com.agrihungry.image.config.ImageProperties.StorageType;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.LocalDirectoryImageStorage;
import com.agrihungry.image.storage.R2ImageStorage;
import com.agrihungry.image.storage.UnconfiguredImageStorage;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

/** 저장소 선택·R2 설정 검증. 클라우드에 접속하지 않는다. */
class ImageConfigTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String SECRET = "test-secret-value-do-not-leak-0002";

    private final ImageConfig config = new ImageConfig();

    @TempDir
    Path dir;

    // ------------------------------------------------------------------ 선택

    @Test
    @DisplayName("기본(none)은 아무 데도 쓰지 않는 저장소다")
    void noneByDefault() {
        ImageStorage storage = config.imageStorage(new ImageProperties(1L, null, null, null), new MockEnvironment());
        assertThat(storage).isInstanceOf(UnconfiguredImageStorage.class);
    }

    @Test
    @DisplayName("local은 local 프로필에서만 허용한다")
    void localScopedToLocalProfile() {
        ImageProperties local = new ImageProperties(1L, StorageType.LOCAL, dir, null);
        MockEnvironment localProfile = new MockEnvironment();
        localProfile.setActiveProfiles("local");
        assertThat(config.imageStorage(local, localProfile)).isInstanceOf(LocalDirectoryImageStorage.class);

        for (String profile : new String[] {"prod", "test"}) {
            MockEnvironment other = new MockEnvironment();
            other.setActiveProfiles(profile);
            assertThatThrownBy(() -> config.imageStorage(local, other))
                    .as(profile)
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> config.imageStorage(local, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("r2는 명시적으로 선택했을 때만 R2 저장소이며, 컨텍스트 종료 시 닫힌다(생성 시 네트워크 없음)")
    void r2BeanLifecycle() {
        new ApplicationContextRunner()
                .withUserConfiguration(ImageConfig.class)
                .withPropertyValues(
                        "app.image.max-bytes=20000000",
                        "app.image.storage=r2",
                        "app.image.r2.account-id=" + ACCOUNT,
                        "app.image.r2.bucket=agrihungry-images",
                        "app.image.r2.access-key-id=TESTACCESSKEYID0002",
                        "app.image.r2.secret-access-key=" + SECRET,
                        "app.image.r2.connect-timeout=2s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ImageStorage.class)).isInstanceOf(R2ImageStorage.class);
                    ImageProperties properties = context.getBean(ImageProperties.class);
                    assertThat(properties.r2().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(properties.toString()).doesNotContain(SECRET).doesNotContain("TESTACCESSKEYID0002");
                });
    }

    @Test
    @DisplayName("r2를 선택했는데 값이 빠지면 기동을 거부하고, 오류에 비밀 값이 없다")
    void r2MissingValuesFailStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(ImageConfig.class)
                .withPropertyValues(
                        "app.image.max-bytes=20000000",
                        "app.image.storage=r2",
                        "app.image.r2.account-id=" + ACCOUNT,
                        "app.image.r2.bucket=agrihungry-images",
                        "app.image.r2.secret-access-key=" + SECRET)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(stackTrace(context.getStartupFailure())).doesNotContain(SECRET);
                });
    }

    @Test
    @DisplayName("다른 저장소에서는 R2 값이 비어 있어도(기본 env 자리표시자) 검증하지 않는다")
    void r2IgnoredUnlessSelected() {
        R2 empty = new R2("", "", "", "", "", null, null, null, null);
        ImageProperties none = new ImageProperties(1L, StorageType.NONE, null, empty);
        assertThat(config.imageStorage(none, new MockEnvironment())).isInstanceOf(UnconfiguredImageStorage.class);
    }

    // ------------------------------------------------------------------ R2 검증

    @Test
    @DisplayName("R2: 계정 ID 형식·버킷 이름·자격 증명·제한 시간을 검증하고 기본 엔드포인트를 계정에서 만든다")
    void r2Validation() {
        R2 valid = r2(ACCOUNT, null, "agrihungry-images", "AK", SECRET);
        assertThat(valid.endpointUri().toString()).isEqualTo("https://" + ACCOUNT + ".r2.cloudflarestorage.com");
        assertThat(valid.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(valid.socketTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(valid.apiCallAttemptTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(valid.apiCallTimeout()).isEqualTo(Duration.ofSeconds(120));
        assertThat(r2Props(valid).requireR2()).isSameAs(valid);

        assertRejected(null);
        assertRejected(r2("evil.example.com/x", null, "agrihungry-images", "AK", SECRET));
        assertRejected(r2(ACCOUNT, null, "Bad_Bucket", "AK", SECRET));
        assertRejected(r2(ACCOUNT, null, "ab", "AK", SECRET));
        assertRejected(r2(ACCOUNT, null, "agrihungry-images", null, SECRET));
        assertRejected(r2(ACCOUNT, null, "agrihungry-images", "AK", " "));
        assertRejected(new R2(ACCOUNT, null, "agrihungry-images", "AK", SECRET, Duration.ZERO, null, null, null));
        assertRejected(new R2(
                ACCOUNT,
                null,
                "agrihungry-images",
                "AK",
                SECRET,
                null,
                null,
                Duration.ofSeconds(200),
                Duration.ofSeconds(100)));
    }

    @Test
    @DisplayName("R2 엔드포인트는 호스트가 있는 https만 허용한다(경로·userinfo·query·fragment 금지)")
    void r2EndpointValidation() {
        R2 custom = r2(null, "https://" + ACCOUNT + ".eu.r2.cloudflarestorage.com", "agrihungry-images", "AK", SECRET);
        assertThat(r2Props(custom).requireR2().endpointUri().getHost())
                .isEqualTo(ACCOUNT + ".eu.r2.cloudflarestorage.com");

        for (String bad : new String[] {
            "http://" + ACCOUNT + ".r2.cloudflarestorage.com",
            "https://user:pw@r2.example.test",
            "https://r2.example.test/bucket",
            "https://r2.example.test?x=1",
            "https://r2.example.test#f",
            "not a uri",
            "https:///nohost"
        }) {
            assertRejected(r2(null, bad, "agrihungry-images", "AK", SECRET));
        }
    }

    @Test
    @DisplayName("R2 toString은 접근 키·비밀 키를 가린다")
    void r2ToStringRedacts() {
        R2 r2 = r2(ACCOUNT, null, "agrihungry-images", "TESTACCESSKEYID0003", SECRET);
        assertThat(r2.toString())
                .doesNotContain(SECRET)
                .doesNotContain("TESTACCESSKEYID0003")
                .contains("agrihungry-images");
        assertThat(r2Props(r2).toString()).doesNotContain(SECRET);
    }

    private static R2 r2(String account, String endpoint, String bucket, String accessKey, String secret) {
        return new R2(account, endpoint, bucket, accessKey, secret, null, null, null, null);
    }

    private static ImageProperties r2Props(R2 r2) {
        return new ImageProperties(1L, StorageType.R2, null, r2);
    }

    private static void assertRejected(R2 r2) {
        assertThatThrownBy(() -> r2Props(r2).requireR2())
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(SECRET));
    }

    private static String stackTrace(Throwable e) {
        StringWriter out = new StringWriter();
        e.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
