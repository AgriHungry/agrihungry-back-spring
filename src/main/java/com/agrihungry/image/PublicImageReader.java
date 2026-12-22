package com.agrihungry.image;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.config.ImageProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorage.StoredObject;
import com.agrihungry.image.storage.ImageStorageException;
import java.io.IOException;
import java.io.PushbackInputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 형식·길이 기록이 DB에 없는 객체(프로필 이미지, 레거시 게시글 이미지)를 앱 전달용으로 연다. 호출자가 DB로 공개 대상임을 확인한 키만 넘긴다.
 *
 * <ul>
 *   <li>길이가 0 이하이거나 {@code app.image.max-bytes}를 넘으면, 또는 앞부분 시그니처가 JPEG·PNG·WebP가 아니면 내보내지 않고 404 {@code IMAGE_NOT_FOUND}다.
 *       객체에 붙은 Content-Type·확장자는 믿지 않는다.
 *   <li>없는 객체는 404, 저장소 읽기 실패·미설정은 503 {@code IMAGE_STORAGE_UNAVAILABLE}이다. 객체를 지우거나 고치지 않는다.
 * </ul>
 */
@Slf4j
@Component
public class PublicImageReader {

    private static final int SIGNATURE_LENGTH = 12;

    private final ImageStorage storage;
    private final long maxBytes;

    public PublicImageReader(ImageStorage storage, ImageProperties properties) {
        this.storage = storage;
        this.maxBytes = properties.maxBytes();
    }

    /** 호출자가 {@code body}를 닫는다. */
    public record Opened(PushbackInputStream body, ImageFormat format, long length) {}

    public Opened open(String key) {
        StoredObject object;
        try {
            object = storage.open(key).orElseThrow(() -> {
                log.warn("public image object missing. key={}", key);
                return notFound();
            });
        } catch (ImageStorageException e) {
            log.warn("public image read failed. key={}", key, e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        PushbackInputStream body = new PushbackInputStream(object.body(), SIGNATURE_LENGTH);
        boolean opened = false;
        try {
            if (object.length() <= 0 || object.length() > maxBytes) {
                log.warn("public image object size rejected. key={} length={}", key, object.length());
                throw notFound();
            }
            byte[] head = body.readNBytes(SIGNATURE_LENGTH);
            ImageFormat format = ImageFormat.sniff(head).orElseThrow(() -> {
                log.warn("public image object is not an allowed image. key={}", key);
                return notFound();
            });
            body.unread(head);
            opened = true;
            return new Opened(body, format, object.length());
        } catch (IOException e) {
            log.warn("public image read failed. key={}", key, e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        } finally {
            if (!opened) {
                close(body, key);
            }
        }
    }

    private static void close(PushbackInputStream body, String key) {
        try {
            body.close();
        } catch (IOException e) {
            log.warn("could not close rejected image stream. key={}", key, e);
        }
    }

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
    }
}
