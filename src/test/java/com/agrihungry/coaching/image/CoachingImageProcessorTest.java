package com.agrihungry.coaching.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.ai.AiImage;
import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.coaching.support.TestImages;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ExifOrientation;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.config.ImageProperties;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

class CoachingImageProcessorTest {

    private static final int LIMIT = 10_000_000;

    private final CoachingImageProcessor processor = new CoachingImageProcessor(
            new ImageUploadValidator(new ImageProperties(20_000_000L, null, null, null)),
            new CropCoachingProperties(LIMIT, 50_000_000, 768, AiImage.Detail.LOW, Duration.ofMinutes(10), 1));

    private byte[] prepare(byte[] bytes) {
        // 이름과 Content-Type은 판정에 쓰지 않는다.
        return processor.prepare(new MockMultipartFile("image", "a.txt", "text/plain", bytes));
    }

    private void assertRejected(byte[] bytes, ErrorCode code) {
        assertThatThrownBy(() -> prepare(bytes))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("거절한 사진도 처리 자리를 돌려준다(자리 1개)")
    void releasesDecodeSlotAfterFailure() {
        assertRejected(new byte[] {1, 2, 3}, ErrorCode.INVALID_IMAGE);

        assertThat(prepare(TestImages.image("png", 4, 4))).isNotEmpty();
    }

    @ParameterizedTest
    @CsvSource({"jpg,2000,1000,768,384", "png,900,1800,384,768", "png,100,60,100,60", "jpg,3000,3000,768,768"})
    @DisplayName("JPEG·PNG를 긴 변 768px 이하 JPEG로 바꾼다. 작은 사진은 키우지 않는다")
    void resizesToJpeg(String format, int width, int height, int expectedWidth, int expectedHeight) {
        byte[] result = prepare(TestImages.image(format, width, height));

        assertThat(Arrays.copyOf(result, 3)).containsExactly(0xFF, 0xD8, 0xFF);
        BufferedImage decoded = TestImages.decode(result);
        assertThat(decoded.getWidth()).isEqualTo(expectedWidth);
        assertThat(decoded.getHeight()).isEqualTo(expectedHeight);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 6, 8})
    @DisplayName("EXIF는 남기지 않고 방향 값은 픽셀에 반영한다")
    void stripsExifAndAppliesOrientation(int orientation) {
        byte[] upload = TestImages.jpegWithExif(200, 100, orientation);
        assertThat(new String(upload, StandardCharsets.ISO_8859_1)).contains("Exif", TestImages.EXIF_SENTINEL);
        assertThat(ExifOrientation.read(upload)).isEqualTo(orientation);

        byte[] result = prepare(upload);

        assertThat(new String(result, StandardCharsets.ISO_8859_1))
                .doesNotContain("Exif")
                .doesNotContain(TestImages.EXIF_SENTINEL);
        BufferedImage decoded = TestImages.decode(result);
        boolean rotated = orientation >= 5;
        assertThat(decoded.getWidth()).isEqualTo(rotated ? 100 : 200);
        assertThat(decoded.getHeight()).isEqualTo(rotated ? 200 : 100);
        // 원본의 왼쪽(빨강)이 옮겨 가는 곳: 1=왼쪽, 3=오른쪽, 6=위(시계 90도), 8=아래(반시계 90도)
        int x = rotated ? 50 : orientation == 3 ? 150 : 50;
        int y = rotated ? (orientation == 6 ? 50 : 150) : 50;
        int rgb = decoded.getRGB(x, y);
        assertThat((rgb >> 16) & 0xFF).isGreaterThan(200);
        assertThat(rgb & 0xFF).isLessThan(60);
    }

    @Test
    @DisplayName("방향을 읽을 수 없는 EXIF는 1로 본다")
    void brokenExif() {
        byte[] jpeg = TestImages.jpegWithExif(20, 10, 6);
        // IFD 위치를 파일 밖으로 바꾼다. SOI 2 + APP1 머리 4 + "Exif\0\0" 6 + TIFF의 4번째 바이트부터.
        Arrays.fill(jpeg, 16, 20, (byte) 0x7F);

        assertThat(ExifOrientation.read(jpeg)).isEqualTo(1);
        assertThat(ExifOrientation.read(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0, 99}))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("크기 경계: 10,000,000바이트는 받고 1바이트 더 크면 413")
    void sizeBoundary() {
        assertThat(prepare(TestImages.paddedJpeg(LIMIT))).isNotEmpty();
        assertRejected(TestImages.paddedJpeg(LIMIT + 1), ErrorCode.IMAGE_TOO_LARGE);
    }

    @Test
    @DisplayName("WebP·GIF·글·빈 파일은 400 INVALID_IMAGE")
    void unsupportedFormats() {
        byte[] webp = "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII);

        assertRejected(webp, ErrorCode.INVALID_IMAGE);
        assertThatThrownBy(() -> prepare(webp)).hasMessage("JPEG, PNG 사진만 올릴 수 있습니다.");
        assertRejected(TestImages.image("gif", 10, 10), ErrorCode.INVALID_IMAGE);
        assertThatThrownBy(() -> prepare("hello".getBytes(StandardCharsets.UTF_8)))
                .hasMessage("JPEG, PNG 사진만 올릴 수 있습니다.");
        assertRejected(new byte[0], ErrorCode.INVALID_IMAGE);
        assertThatThrownBy(() -> processor.prepare(null)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("시그니처만 맞고 내용이 깨진 JPEG·PNG는 400 INVALID_IMAGE")
    void brokenFiles() {
        assertRejected(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3}, ErrorCode.INVALID_IMAGE);
        assertRejected(Arrays.copyOf(TestImages.image("png", 40, 40), 40), ErrorCode.INVALID_IMAGE);
    }

    @Test
    @DisplayName("머리말의 픽셀 수가 상한을 넘으면 디코드하지 않고 거절한다")
    void decompressionBomb() {
        assertThatThrownBy(() -> prepare(TestImages.hugeHeaderPng(30_000, 30_000)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_IMAGE);
                    assertThat(e.getMessage()).contains("너무 큽니다");
                });
        // 곱이 int 범위를 넘어도 거절한다.
        assertRejected(TestImages.hugeHeaderPng(65_536, 65_536), ErrorCode.INVALID_IMAGE);
    }
}
