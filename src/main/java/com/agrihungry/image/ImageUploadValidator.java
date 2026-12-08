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
        return validate(file, maxBytes, "JPEG, PNG, WebP 이미지만 업로드할 수 있습니다.");
    }

    /**
     * 기능별 한도가 더 작은 경우. 공통 한도보다 크게 줄 수는 없다. 형식 판정은 같으며(WebP 포함) 기능이 받지 않는 형식은 기능이 거절한다.
     *
     * @param formatMessage 시그니처가 맞지 않을 때의 안내
     */
    public ValidatedImage validate(MultipartFile file, long featureMaxBytes, String formatMessage) {
        long limit = Math.min(featureMaxBytes, maxBytes);
        if (file == null || file.isEmpty()) {
            throw invalid("이미지 파일이 필요합니다.");
        }
        if (file.getSize() > limit) {
            throw tooLarge(limit);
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
        if (bytes.length > limit) {
            throw tooLarge(limit);
        }
        ImageFormat format = ImageFormat.sniff(bytes).orElseThrow(() -> invalid(formatMessage));
        return new ValidatedImage(bytes, format);
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(ErrorCode.INVALID_IMAGE, detail);
    }

    private static BusinessException tooLarge(long limit) {
        return new BusinessException(ErrorCode.IMAGE_TOO_LARGE, "이미지는 최대 " + limit + "바이트까지 업로드할 수 있습니다.");
    }
}
