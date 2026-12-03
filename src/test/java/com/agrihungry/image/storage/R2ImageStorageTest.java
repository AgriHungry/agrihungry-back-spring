package com.agrihungry.image.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.image.config.ImageProperties.R2;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;

/** R2 어댑터의 요청 형태를 가짜 HTTP 클라이언트로 검증한다. 실제 계정·네트워크에 접속하지 않는다. */
class R2ImageStorageTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String ACCESS_KEY = "TESTACCESSKEYID0001";
    private static final String SECRET = "test-secret-value-do-not-leak-0001";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    private final RecordingHttpClient http = new RecordingHttpClient();
    private R2ImageStorage storage;

    @AfterEach
    void tearDown() {
        if (storage != null) {
            storage.close();
        }
    }

    @Test
    @DisplayName("생성만으로는 네트워크 요청을 보내지 않는다")
    void noNetworkOnCreate() {
        storage = R2ImageStorage.create(config(null), http);
        assertThat(http.requests).isEmpty();
    }

    @Test
    @DisplayName("put: 계정 엔드포인트·path-style·리전 auto로 서명하고 Content-Type·길이·본문을 그대로 보낸다. 체크섬·chunked 헤더는 없다")
    void putRequestShape() {
        storage = R2ImageStorage.create(config(null), http);

        storage.put("profile-images/7/abc.png", PNG, "image/png");

        assertThat(http.requests).hasSize(1);
        Recorded put = http.requests.getFirst();
        assertThat(put.request.method()).isEqualTo(SdkHttpMethod.PUT);
        assertThat(put.request.getUri().toString())
                .isEqualTo(
                        "https://" + ACCOUNT + ".r2.cloudflarestorage.com/agrihungry-images/profile-images/7/abc.png");
        assertThat(header(put, "Content-Type")).isEqualTo("image/png");
        assertThat(header(put, "Content-Length")).isEqualTo(String.valueOf(PNG.length));
        assertThat(put.body).isEqualTo(PNG);

        String authorization = header(put, "Authorization");
        assertThat(authorization)
                .startsWith("AWS4-HMAC-SHA256 Credential=" + ACCESS_KEY + "/")
                .contains("/auto/s3/aws4_request");

        Map<String, List<String>> headers = put.request.headers();
        assertThat(headers.keySet())
                .noneMatch(name -> name.toLowerCase().startsWith("x-amz-checksum-"))
                .noneMatch(name -> name.equalsIgnoreCase("x-amz-sdk-checksum-algorithm"))
                .noneMatch(name -> name.equalsIgnoreCase("x-amz-trailer"))
                .noneMatch(name -> name.equalsIgnoreCase("x-amz-decoded-content-length"));
        assertThat(put.request.firstMatchingHeader("Content-Encoding")).isEmpty();
        assertThat(put.request.firstMatchingHeader("x-amz-content-sha256"))
                .hasValueSatisfying(value -> assertThat(value).doesNotStartWith("STREAMING-"));
        assertThat(headers.toString()).doesNotContain(SECRET);
    }

    @Test
    @DisplayName("delete: 같은 path-style 주소로 DELETE를 보낸다(204 성공)")
    void deleteRequestShape() {
        storage = R2ImageStorage.create(config(null), http);
        http.status = 204;

        storage.delete("profile-images/7/abc.png");

        Recorded delete = http.requests.getFirst();
        assertThat(delete.request.method()).isEqualTo(SdkHttpMethod.DELETE);
        assertThat(delete.request.getUri().getPath()).isEqualTo("/agrihungry-images/profile-images/7/abc.png");
    }

    @Test
    @DisplayName("엔드포인트를 지정하면 그 호스트를 쓴다(관할 구역 엔드포인트 등)")
    void customEndpoint() {
        storage = R2ImageStorage.create(config("https://" + ACCOUNT + ".eu.r2.cloudflarestorage.com"), http);
        storage.put("k.png", PNG, "image/png");
        assertThat(http.requests.getFirst().request.getUri().getHost())
                .isEqualTo(ACCOUNT + ".eu.r2.cloudflarestorage.com");
    }

    @Test
    @DisplayName("R2 오류 응답·전송 실패는 ImageStorageException이며 메시지·원인 어디에도 비밀 키가 없다")
    void failuresMapToStorageException() {
        storage = R2ImageStorage.create(config(null), http);
        http.status = 403;
        http.responseBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>";

        assertThatThrownBy(() -> storage.put("k.png", PNG, "image/png"))
                .isInstanceOf(ImageStorageException.class)
                .satisfies(e -> assertThat(stackTrace(e)).doesNotContain(SECRET));
        assertThatThrownBy(() -> storage.delete("k.png"))
                .isInstanceOf(ImageStorageException.class)
                .satisfies(e -> assertThat(stackTrace(e)).doesNotContain(SECRET));

        http.ioFailure = true;
        assertThatThrownBy(() -> storage.put("k.png", PNG, "image/png"))
                .isInstanceOf(ImageStorageException.class)
                .satisfies(e -> assertThat(stackTrace(e)).doesNotContain(SECRET));
    }

    @Test
    @DisplayName("open: path-style GET의 본문과 길이를 넘기고, NoSuchKey는 빈 값, 그 밖의 오류는 비밀 키 없는 ImageStorageException이다")
    void openForAppDelivery() throws Exception {
        storage = R2ImageStorage.create(config(null), http);
        http.responseBody = "image-bytes";

        ImageStorage.StoredObject object =
                storage.open("profile-images/7/abc.png").orElseThrow();
        try (InputStream body = object.body()) {
            assertThat(new String(body.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("image-bytes");
        }
        assertThat(object.length()).isEqualTo("image-bytes".length());
        Recorded request = http.requests.getFirst();
        assertThat(request.request.method()).isEqualTo(SdkHttpMethod.GET);
        assertThat(request.request.getUri().getPath()).isEqualTo("/agrihungry-images/profile-images/7/abc.png");

        http.status = 404;
        http.responseBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Error><Code>NoSuchKey</Code><Message>missing</Message></Error>";
        assertThat(storage.open("profile-images/7/missing.png")).isEmpty();

        http.status = 403;
        http.responseBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>";
        assertThatThrownBy(() -> storage.open("k.png"))
                .isInstanceOf(ImageStorageException.class)
                .satisfies(e -> assertThat(stackTrace(e)).doesNotContain(SECRET));
    }

    @Test
    @DisplayName("close는 SDK 클라이언트와 함께 넘겨받은 HTTP 클라이언트도 닫는다")
    void closeReleasesHttpClient() {
        storage = R2ImageStorage.create(config(null), http);
        storage.close();
        storage = null;
        assertThat(http.closed).isTrue();
    }

    @Test
    @DisplayName("운영 생성 경로(UrlConnection 클라이언트)도 네트워크 없이 만들고 닫을 수 있다")
    void productionFactoryBuildsWithoutNetwork() {
        R2ImageStorage real = R2ImageStorage.create(config(null));
        real.close();
    }

    // ------------------------------------------------------------------ helpers

    private static R2 config(String endpoint) {
        return new R2(
                ACCOUNT,
                endpoint,
                "agrihungry-images",
                ACCESS_KEY,
                SECRET,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10));
    }

    private static String header(Recorded recorded, String name) {
        return recorded.request.firstMatchingHeader(name).orElse(null);
    }

    private static String stackTrace(Throwable e) {
        StringWriter out = new StringWriter();
        e.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    record Recorded(SdkHttpRequest request, byte[] body) {}

    /** 요청을 기록하고 정해진 응답을 돌려주는 HTTP 클라이언트. 소켓을 열지 않는다. */
    static final class RecordingHttpClient implements SdkHttpClient {
        final List<Recorded> requests = new CopyOnWriteArrayList<>();
        volatile int status = 200;
        volatile String responseBody = "";
        volatile boolean ioFailure;
        volatile boolean closed;

        @Override
        public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
            return new ExecutableHttpRequest() {
                @Override
                public HttpExecuteResponse call() throws IOException {
                    byte[] body = request.contentStreamProvider().isPresent()
                            ? readAll(request.contentStreamProvider().get().newStream())
                            : new byte[0];
                    requests.add(new Recorded(request.httpRequest(), body));
                    if (ioFailure) {
                        throw new IOException("simulated connection reset");
                    }
                    byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
                    SdkHttpResponse.Builder response = SdkHttpResponse.builder()
                            .statusCode(status)
                            .putHeader("Content-Length", String.valueOf(payload.length));
                    if (status == 200 && request.httpRequest().method() == SdkHttpMethod.PUT) {
                        response.putHeader("ETag", "\"" + md5Hex(body) + "\"");
                    }
                    if (payload.length > 0) {
                        response.putHeader("Content-Type", "application/xml");
                    }
                    return HttpExecuteResponse.builder()
                            .response(response.build())
                            .responseBody(AbortableInputStream.create(new ByteArrayInputStream(payload)))
                            .build();
                }

                @Override
                public void abort() {}
            };
        }

        @Override
        public void close() {
            closed = true;
        }

        private static byte[] readAll(InputStream in) throws IOException {
            try (in) {
                return in.readAllBytes();
            }
        }

        private static String md5Hex(byte[] body) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(body));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
