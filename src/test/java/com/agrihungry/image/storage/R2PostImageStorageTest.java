package com.agrihungry.image.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.image.config.ImageProperties.R2;
import com.agrihungry.image.storage.R2ImageStorageTest.Recorded;
import com.agrihungry.image.storage.R2ImageStorageTest.RecordingHttpClient;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpMethod;

/** 비공개 게시글 이미지 R2 버킷 어댑터의 요청 형태(가짜 HTTP 클라이언트, 네트워크 없음). */
class R2PostImageStorageTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String SECRET = "test-secret-value-do-not-leak-0005";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 7};

    private final RecordingHttpClient http = new RecordingHttpClient();
    private R2PostImageStorage storage;

    @AfterEach
    void tearDown() {
        if (storage != null) {
            storage.close();
        }
    }

    @Test
    @DisplayName("put: 비공개 버킷 path-style 주소, 판정한 Content-Type·길이, 체크섬·chunked 헤더 없음")
    void put() {
        storage = R2PostImageStorage.create(config(), http);
        storage.put("post-images/abc.png", PNG, "image/png");

        Recorded put = http.requests.getFirst();
        assertThat(put.request().method()).isEqualTo(SdkHttpMethod.PUT);
        assertThat(put.request().getUri().toString())
                .isEqualTo("https://" + ACCOUNT + ".r2.cloudflarestorage.com/agrihungry-private/post-images/abc.png");
        assertThat(put.request().firstMatchingHeader("Content-Type")).hasValue("image/png");
        assertThat(put.body()).isEqualTo(PNG);
        assertThat(put.request().headers().keySet())
                .noneMatch(name -> name.toLowerCase().startsWith("x-amz-checksum-"));
        assertThat(put.request().firstMatchingHeader("Content-Encoding")).isEmpty();
    }

    @Test
    @DisplayName("open: GET 본문을 스트림으로 넘기고, 404 NoSuchKey는 빈 값이다")
    void open() throws Exception {
        storage = R2PostImageStorage.create(config(), http);
        http.responseBody = "image-bytes";
        Optional<InputStream> body = storage.open("post-images/abc.png");
        assertThat(body).isPresent();
        try (InputStream in = body.get()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("image-bytes");
        }
        assertThat(http.requests.getFirst().request().method()).isEqualTo(SdkHttpMethod.GET);

        http.status = 404;
        http.responseBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Error><Code>NoSuchKey</Code><Message>missing</Message></Error>";
        assertThat(storage.open("post-images/missing.png")).isEmpty();
    }

    @Test
    @DisplayName("delete와 오류 매핑: 403은 ImageStorageException이며 비밀 키를 포함하지 않는다. close는 HTTP 클라이언트를 닫는다")
    void deleteAndFailures() {
        storage = R2PostImageStorage.create(config(), http);
        http.status = 204;
        storage.delete("post-images/abc.png");
        assertThat(http.requests.getFirst().request().method()).isEqualTo(SdkHttpMethod.DELETE);

        http.status = 403;
        http.responseBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>";
        assertThatThrownBy(() -> storage.open("k.png"))
                .isInstanceOf(ImageStorageException.class)
                .satisfies(e -> assertThat(String.valueOf(e)).doesNotContain(SECRET));
        assertThatThrownBy(() -> storage.delete("k.png")).isInstanceOf(ImageStorageException.class);

        storage.close();
        storage = null;
        assertThat(http.closed).isTrue();
    }

    private static R2 config() {
        return new R2(
                ACCOUNT,
                null,
                "agrihungry-private",
                "TESTACCESSKEYID0005",
                SECRET,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10));
    }
}
