package com.agrihungry.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.config.ImageProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorage.StoredObject;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.LocalDirectoryImageStorage;
import com.agrihungry.image.storage.UnconfiguredImageStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DB에 형식·길이 기록이 없는 객체를 내보내기 전의 검사(SCRUM-32). */
class PublicImageReaderTest {

    private static final long MAX = 32;
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3, 4, 5, 6, 7};
    private static final byte[] SHORT_JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1};

    private final ImageStorage storage = mock(ImageStorage.class);
    private final PublicImageReader reader = new PublicImageReader(storage, new ImageProperties(MAX, null, null, null));

    private static final class TrackedStream extends ByteArrayInputStream {
        boolean closed;

        TrackedStream(byte[] bytes) {
            super(bytes);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private TrackedStream object(String key, byte[] bytes, long length) {
        TrackedStream stream = new TrackedStream(bytes);
        when(storage.open(key)).thenReturn(Optional.of(new StoredObject(stream, length)));
        return stream;
    }

    @Test
    @DisplayName("시그니처로 형식을 정하고, 앞부분을 읽은 뒤에도 본문 전체를 그대로 돌려준다")
    void sniffsAndKeepsBody() throws Exception {
        object("a", PNG, PNG.length);
        PublicImageReader.Opened opened = reader.open("a");
        assertThat(opened.format()).isEqualTo(ImageFormat.PNG);
        assertThat(opened.length()).isEqualTo(PNG.length);
        try (InputStream body = opened.body()) {
            assertThat(body.readAllBytes()).isEqualTo(PNG);
        }

        object("b", SHORT_JPEG, SHORT_JPEG.length);
        try (InputStream body = reader.open("b").body()) {
            assertThat(body.readAllBytes()).isEqualTo(SHORT_JPEG);
        }
    }

    @Test
    @DisplayName("이미지가 아니거나 길이가 0·상한 초과면 404이고 저장소 스트림을 닫는다")
    void rejectsAndCloses() {
        TrackedStream html = object("html", "<html><script>".getBytes(), 14);
        TrackedStream tooBig = object("big", PNG, MAX + 1);
        TrackedStream empty = object("empty", new byte[0], 0);

        assertCode(() -> reader.open("html"), ErrorCode.IMAGE_NOT_FOUND);
        assertCode(() -> reader.open("big"), ErrorCode.IMAGE_NOT_FOUND);
        assertCode(() -> reader.open("empty"), ErrorCode.IMAGE_NOT_FOUND);
        assertThat(html.closed).isTrue();
        assertThat(tooBig.closed).isTrue();
        assertThat(empty.closed).isTrue();
    }

    @Test
    @DisplayName("없는 객체는 404, 저장소 실패·미설정은 503이다")
    void storageOutcomes() {
        when(storage.open("missing")).thenReturn(Optional.empty());
        when(storage.open("down")).thenThrow(new ImageStorageException("boom"));
        assertCode(() -> reader.open("missing"), ErrorCode.IMAGE_NOT_FOUND);
        assertCode(() -> reader.open("down"), ErrorCode.IMAGE_STORAGE_UNAVAILABLE);

        PublicImageReader unconfigured =
                new PublicImageReader(new UnconfiguredImageStorage(), new ImageProperties(MAX, null, null, null));
        assertCode(() -> unconfigured.open("k"), ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
    }

    @Test
    @DisplayName("local 저장소: 쓴 객체를 길이와 함께 읽고, 없는 키는 빈 값, 루트 밖 키는 거부한다")
    void localDirectoryOpen(@TempDir Path root) throws Exception {
        LocalDirectoryImageStorage local = new LocalDirectoryImageStorage(root);
        local.put("profile-images/1/a.png", PNG, "image/png");
        StoredObject object = local.open("profile-images/1/a.png").orElseThrow();
        assertThat(object.length()).isEqualTo(PNG.length);
        try (InputStream body = object.body()) {
            assertThat(body.readAllBytes()).isEqualTo(PNG);
        }
        assertThat(local.open("profile-images/1/none.png")).isEmpty();
        assertThatThrownBy(() -> local.open("../outside.png")).isInstanceOf(ImageStorageException.class);
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
