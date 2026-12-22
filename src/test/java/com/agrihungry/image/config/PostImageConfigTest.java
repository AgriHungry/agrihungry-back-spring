package com.agrihungry.image.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.image.config.ImageProperties.R2;
import com.agrihungry.image.config.ImageProperties.StorageType;
import com.agrihungry.image.storage.LocalDirectoryPostImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.image.storage.R2PostImageStorage;
import com.agrihungry.image.storage.UnconfiguredPostImageStorage;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

/** 게시글 이미지 저장소 선택·설정 검증(D11). 클라우드에 접속하지 않는다. */
class PostImageConfigTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String SECRET = "test-secret-value-do-not-leak-0004";
    private static final String API = "https://api.example.test";

    private final PostImageConfig config = new PostImageConfig();
    private final ImageProperties profileNone = new ImageProperties(20_000_000L, null, null, null);
    private final ImageDeliveryProperties noDelivery = new ImageDeliveryProperties(null);

    @TempDir
    Path dir;

    @Test
    @DisplayName("기본은 꺼짐(none): 저장소는 configured=false이고 public-base-url이 없어도 된다")
    void offByDefault() {
        PostImageProperties props = new PostImageProperties(null, null, null, null, null);
        PostImageStorage storage = config.postImageStorage(props, profileNone, noDelivery, new MockEnvironment());
        assertThat(storage).isInstanceOf(UnconfiguredPostImageStorage.class);
        assertThat(storage.configured()).isFalse();
        assertThat(props.maintenance().enabled()).isTrue();
        assertThat(props.maintenance().interval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(props.maintenance().batchSize()).isEqualTo(100);
    }

    @Test
    @DisplayName("켜면 public-base-url(경로 없는 http(s) origin)이 필수다")
    void publicBaseUrlRequiredAndValidated() {
        assertThatThrownBy(() -> new PostImageProperties(StorageType.LOCAL, dir, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        for (String bad : new String[] {
            "ftp://api.example.test", "https://api.example.test/api", "https://u:p@api.example.test", "https://x?y=1"
        }) {
            assertThatThrownBy(() -> new PostImageProperties(null, null, null, bad, null))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new PostImageProperties(null, null, null, API + "/", null).publicBaseUrl())
                .isEqualTo(API);
    }

    @Test
    @DisplayName("local은 local 프로필 전용이며 프로필 이미지 디렉터리와 달라야 한다")
    void localScoped() {
        PostImageProperties local = new PostImageProperties(StorageType.LOCAL, dir.resolve("posts"), null, API, null);
        MockEnvironment localProfile = new MockEnvironment();
        localProfile.setActiveProfiles("local");
        assertThat(config.postImageStorage(local, profileNone, noDelivery, localProfile))
                .isInstanceOf(LocalDirectoryPostImageStorage.class);

        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> config.postImageStorage(local, profileNone, noDelivery, prod))
                .isInstanceOf(IllegalStateException.class);

        ImageProperties profileSameDir =
                new ImageProperties(20_000_000L, StorageType.LOCAL, dir.resolve("posts"), null);
        assertThatThrownBy(() -> config.postImageStorage(local, profileSameDir, noDelivery, localProfile))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("r2: 앱 전달이 꺼진 채 프로필과 같은 버킷이면 기동을 거부하고, 다른 버킷이면 비공개 저장소를 만든다(네트워크 없음)")
    void sharedBucketNeedsAppDelivery() throws Exception {
        R2 profileBucket = r2("agrihungry-public");
        ImageProperties profileR2 = new ImageProperties(20_000_000L, StorageType.R2, null, profileBucket);

        PostImageProperties same = new PostImageProperties(StorageType.R2, null, r2("agrihungry-public"), API, null);
        assertThatThrownBy(() -> config.postImageStorage(same, profileR2, noDelivery, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(SECRET));

        PostImageProperties distinct =
                new PostImageProperties(StorageType.R2, null, r2("agrihungry-private"), API, null);
        PostImageStorage storage = config.postImageStorage(distinct, profileR2, noDelivery, new MockEnvironment());
        assertThat(storage).isInstanceOf(R2PostImageStorage.class);
        assertThat(storage.configured()).isTrue();
        ((AutoCloseable) storage).close();

        // 단일 비공개 버킷: 앱 전달이 켜져 있으면 같은 버킷을 허용한다.
        PostImageStorage shared =
                config.postImageStorage(same, profileR2, new ImageDeliveryProperties(API), new MockEnvironment());
        assertThat(shared).isInstanceOf(R2PostImageStorage.class);
        ((AutoCloseable) shared).close();
    }

    @Test
    @DisplayName("r2 값이 빠지면 빈 생성 시 거부하고 메시지에 비밀 값이 없다")
    void r2Validated() {
        R2 missingKey = new R2(ACCOUNT, null, "agrihungry-private", null, SECRET, null, null, null, null);
        PostImageProperties props = new PostImageProperties(StorageType.R2, null, missingKey, API, null);
        assertThatThrownBy(() -> config.postImageStorage(props, profileNone, noDelivery, new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(SECRET));
        assertThat(props.toString()).doesNotContain(SECRET);
    }

    private static R2 r2(String bucket) {
        return new R2(ACCOUNT, null, bucket, "TESTACCESSKEYID0004", SECRET, null, null, null, null);
    }
}
