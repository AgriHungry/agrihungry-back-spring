package com.agrihungry.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.config.ImageProperties;
import com.agrihungry.image.config.ImageProperties.StorageType;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ImageUploadValidatorTest {

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0};
    static final byte[] WEBP = {'R', 'I', 'F', 'F', 4, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P'};
    static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 0, 0};

    private final ImageUploadValidator validator = new ImageUploadValidator(new ImageProperties(16L, null, null, null));

    @Test
    @DisplayName("시그니처로 JPEG·PNG·WebP를 판정하고 선언된 Content-Type·파일명은 믿지 않는다")
    void sniffsAllowedFormats() {
        assertThat(validator.validate(file(JPEG, "image/png", "a.png")).format())
                .isEqualTo(ImageFormat.JPEG);
        assertThat(validator
                        .validate(file(PNG, "application/octet-stream", "a"))
                        .format())
                .isEqualTo(ImageFormat.PNG);
        ValidatedImage webp = validator.validate(file(WEBP, "image/jpeg", "a.jpg"));
        assertThat(webp.format()).isEqualTo(ImageFormat.WEBP);
        assertThat(webp.format().contentType()).isEqualTo("image/webp");
        assertThat(webp.bytes()).isEqualTo(WEBP);
    }

    @Test
    @DisplayName("허용하지 않는 형식은 image/* 로 선언해도 거부한다")
    void rejectsOtherFormats() {
        assertInvalid(file(GIF, "image/png", "a.png"));
        assertInvalid(file(new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E'}, "image/webp", "a.webp"));
        assertInvalid(file(new byte[] {(byte) 0xFF, (byte) 0xD8}, "image/jpeg", "a.jpg"));
    }

    @Test
    @DisplayName("파일 누락·빈 파일은 거부한다")
    void rejectsMissingOrEmpty() {
        assertInvalid(null);
        assertInvalid(file(new byte[0], "image/png", "a.png"));
    }

    @Test
    @DisplayName("최대 바이트와 같으면 허용하고 1바이트라도 넘으면 거부한다")
    void enforcesMaxBytes() {
        byte[] exact = Arrays.copyOf(PNG, 16);
        assertThat(validator.validate(file(exact, "image/png", "a.png")).format())
                .isEqualTo(ImageFormat.PNG);
        assertRejected(file(Arrays.copyOf(PNG, 17), "image/png", "a.png"), ErrorCode.IMAGE_TOO_LARGE);
        // 크기 검사가 형식 검사보다 먼저다(초과한 비이미지도 413).
        assertRejected(file(new byte[17], "image/png", "a.png"), ErrorCode.IMAGE_TOO_LARGE);
    }

    @Test
    @DisplayName("기능별 한도로 거절하면 실제로 적용한 한도를 안내하고, 공통 경로는 공통 한도를 안내한다")
    void tooLargeNamesTheAppliedLimit() {
        MockMultipartFile big = file(Arrays.copyOf(PNG, 17), "image/png", "a.png");

        assertThatThrownBy(() -> validator.validate(big, 12, "형식")).hasMessage("이미지는 최대 12바이트까지 업로드할 수 있습니다.");
        assertThatThrownBy(() -> validator.validate(big, 100, "형식")).hasMessage("이미지는 최대 16바이트까지 업로드할 수 있습니다.");
        assertThatThrownBy(() -> validator.validate(big)).hasMessage("이미지는 최대 16바이트까지 업로드할 수 있습니다.");
    }

    @Test
    @DisplayName("max-bytes는 필수 양수이고 local 저장소는 디렉터리를 요구한다. 기본 저장소는 none이다")
    void propertiesValidation() {
        assertThatThrownBy(() -> new ImageProperties(null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageProperties(0L, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageProperties(1L, StorageType.LOCAL, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ImageProperties(1L, StorageType.LOCAL, Path.of(""), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ImageProperties(1L, null, null, null).storage()).isEqualTo(StorageType.NONE);
    }

    private void assertInvalid(MockMultipartFile file) {
        assertRejected(file, ErrorCode.INVALID_IMAGE);
    }

    private void assertRejected(MockMultipartFile file, ErrorCode code) {
        assertThatThrownBy(() -> validator.validate(file))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    private static MockMultipartFile file(byte[] bytes, String contentType, String name) {
        return new MockMultipartFile("file", name, contentType, bytes);
    }
}
