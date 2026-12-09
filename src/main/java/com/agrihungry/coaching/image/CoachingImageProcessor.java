package com.agrihungry.coaching.image;

import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.JpegReencoder;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 올린 사진을 모델에 보낼 JPEG로 바꾼다: 크기·형식 확인 → {@link JpegReencoder}(픽셀 수 확인, 디코드, 긴 변 축소와 방향 반영, 새 JPEG로 인코딩 — EXIF·위치정보 등 메타데이터는 옮기지 않는다). 모두
 * 메모리에서 한다. 어디에도 저장하거나 기록하지 않는다.
 *
 * <p>디코드는 메모리를 많이 써서 동시에 {@code max-concurrent-decodes}건까지만 처리하고, 자리가 없으면 기다리지 않고 거절한다.
 *
 * <p>받는 형식은 JPEG·PNG다(JDK에 WebP 디코더가 없다). 확장자·Content-Type이 아니라 파일 내용과 실제 디코드로 정한다.
 */
@Slf4j
@Component
public class CoachingImageProcessor {

    static final String FORMAT_MESSAGE = "JPEG, PNG 사진만 올릴 수 있습니다.";

    private final ImageUploadValidator validator;
    private final CropCoachingProperties properties;
    private final JpegReencoder reencoder;
    private final Semaphore decodeSlots;

    public CoachingImageProcessor(ImageUploadValidator validator, CropCoachingProperties properties) {
        this.validator = validator;
        this.properties = properties;
        this.reencoder = new JpegReencoder(properties.maxEdge(), properties.maxImagePixels(), FORMAT_MESSAGE);
        this.decodeSlots = new Semaphore(properties.maxConcurrentDecodes());
    }

    /**
     * @return 모델에 보낼 JPEG 바이트
     * @throws BusinessException 400 {@code INVALID_IMAGE}, 413 {@code IMAGE_TOO_LARGE}, 처리 자리가 없으면 503 {@code AI_UNAVAILABLE}
     */
    public byte[] prepare(MultipartFile file) {
        if (!decodeSlots.tryAcquire()) {
            log.warn("crop image decode busy. limit={}", properties.maxConcurrentDecodes());
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
        }
        try {
            return reencoder.reencode(validator.validate(file, properties.maxImageBytes(), FORMAT_MESSAGE));
        } finally {
            decodeSlots.release();
        }
    }
}
