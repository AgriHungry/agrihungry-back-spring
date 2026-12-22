package com.agrihungry.challenge.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.JpegReencoder;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 인증 사진을 서버가 다시 인코딩한다(SCRUM-112). 올린 파일의 EXIF·위치정보 등 메타데이터를 옮기지 않은 새 JPEG를 만들고 긴 변을 {@value #MAX_EDGE}px 이하로 줄인다
 * ({@link JpegReencoder}). 디코드는 메모리를 많이 써서 인스턴스당 동시 {@value #MAX_CONCURRENT}건까지만 처리하고, 짧게 기다려도 자리가 없으면 429 {@code TOO_MANY_REQUESTS}다.
 */
@Slf4j
@Component
public class ChallengePhotoProcessor {

    static final int MAX_EDGE = 1600;
    static final int MAX_CONCURRENT = 2;
    private static final long MAX_PIXELS = 50_000_000L;
    private static final long WAIT_SECONDS = 5;
    static final String FORMAT_MESSAGE = "JPEG, PNG 사진만 올릴 수 있습니다.";

    private final JpegReencoder reencoder = new JpegReencoder(MAX_EDGE, MAX_PIXELS, FORMAT_MESSAGE);
    private final Semaphore slots = new Semaphore(MAX_CONCURRENT);

    /** @return EXIF가 없는 JPEG 바이트 */
    public byte[] process(ValidatedImage upload) {
        try {
            if (!slots.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("challenge photo decode busy. limit={}", MAX_CONCURRENT);
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
        }
        try {
            return reencoder.reencode(upload);
        } finally {
            slots.release();
        }
    }
}
