package com.agrihungry.image;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.config.ImageProperties;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 업로드 파일 검증(M-3, 이후 P-3 공용, 35 API 명세 v2 오류 코드).
 *
 * <ul>
 *   <li>파일 누락·빈 파일·읽을 수 없는 파일, 시그니처가 JPEG·PNG·WebP가 아닌 파일: 400 {@code INVALID_IMAGE}. 선언된 Content-Type·확장자는 믿지도, 거부
 *       사유로 쓰지도 않는다.
 *   <li>{@code app.image.max-bytes} 초과: 413 {@code IMAGE_TOO_LARGE}(같은 값은 허용). 컨테이너 multipart 한도 초과도 같은 코드다
 *       ({@code GlobalExceptionHandler}).
 * </ul>
 */
@Component
public class ImageUploadValidator {

    private final long maxBytes;

    public ImageUploadValidator(ImageProperties properties) {
        this.maxBytes = properties.maxBytes();
    }

    public record ValidatedImage(byte[] bytes, ImageFormat format) {}

    public ValidatedImage validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw invalid("이미지 파일이 필요합니다.");
        }
        if (file.getSize() > maxBytes) {
            throw tooLarge();
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw invalid("이미지 파일을 읽을 수 없습니다.");
        }
        if (bytes.length == 0) {
            throw invalid("이미지 파일이 필요합니다.");
        }
        if (bytes.length > maxBytes) {
            throw tooLarge();
        }
        ImageFormat format = ImageFormat.sniff(bytes).orElseThrow(() -> invalid("JPEG, PNG, WebP 이미지만 업로드할 수 있습니다."));
        return new ValidatedImage(bytes, format);
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(ErrorCode.INVALID_IMAGE, detail);
    }

    private BusinessException tooLarge() {
        return new BusinessException(ErrorCode.IMAGE_TOO_LARGE, "이미지는 최대 " + maxBytes + "바이트까지 업로드할 수 있습니다.");
    }
}
