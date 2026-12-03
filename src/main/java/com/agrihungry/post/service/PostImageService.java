package com.agrihungry.post.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.PublicImageReader;
import com.agrihungry.image.PublicImageReader.Opened;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.post.config.PostImageUrls;
import com.agrihungry.post.repository.PostImageJdbcRepository;
import com.agrihungry.post.repository.PostImageJdbcRepository.CleanupReason;
import com.agrihungry.post.repository.PostImageJdbcRepository.ReadableImage;
import com.agrihungry.post.repository.PostJdbcRepository;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 게시글 이미지 임시 업로드(P-3)·취소(P-9)·읽기(W18, SCRUM-32, D11 작업 결정).
 *
 * <h2>업로드(P-3)</h2>
 *
 * <ol>
 *   <li>파일 검증(400 {@code INVALID_IMAGE}·413 {@code IMAGE_TOO_LARGE}) → 기능 켜짐 확인(아니면 503) → 트랜잭션 1: 회원 활성 확인(401) + 삭제 대기열에
 *       {@code UPLOAD_PENDING} 예약(처리 시각 = 지금 + {@link #RESERVATION_DELAY}).
 *   <li>비공개 버킷에 업로드(트랜잭션 밖). 실패하면 503이며 예약을 바로 처리 가능하게 바꾼다.
 *   <li>트랜잭션 2: 회원 활성 재확인 → 예약 소비({@code attempts = 0}일 때만) → 임시 행 INSERT(만료 = 지금 + 24h). 예약 소비와 행 INSERT가 같은
 *       트랜잭션이므로 "객체를 참조하는 행"과 "객체 삭제 예약"은 항상 정확히 하나만 남는다. 커밋 결과가 불확실해도 작업자는 참조 행이 없을 때만 지운다.
 * </ol>
 *
 * <h2>취소(P-9)</h2>
 *
 * 업로더 본인만. 회원 → 이미지 행 잠금 후 임시·만료 전이면 행 삭제 + {@code CANCELLED} 삭제 예약(같은 트랜잭션). 다른 회원의 것·없는 것·만료된 것은 404, 이미 첨부된 것은
 * 409 {@code IMAGE_ALREADY_ATTACHED}.
 *
 * <h2>읽기</h2>
 *
 * 미리보기는 업로더 본인의 만료 전 임시 업로드만, 공개 읽기는 살아 있는 게시글에 첨부된 이미지만 매 요청 DB로 확인한 뒤 저장소에서 읽는다. 레거시 공개 행은 앱 전달
 * ({@code app.image-delivery.base-url})이 켜졌을 때만 프로필 저장소(과거 공개 버킷)에서 {@link PublicImageReader}로 읽는다. HttpSession은 쓰지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostImageService {

    /** D11: 임시 업로드 보관 시간. */
    public static final Duration TEMPORARY_TTL = Duration.ofHours(24);

    /** 업로드 예약이 작업자에게 보이기까지의 시간. 업로드 최대 시간(R2 호출 제한 120초)보다 충분히 길다. */
    static final Duration RESERVATION_DELAY = Duration.ofHours(1);

    static final String KEY_PREFIX = "post-images/";

    private final PostJdbcRepository posts;
    private final PostImageJdbcRepository images;
    private final ImageUploadValidator validator;
    private final PostImageStorage storage;
    private final PostImageUrls urls;
    private final PublicImageReader publicReader;
    private final ImageDeliveryProperties delivery;
    private final TransactionTemplate tx;
    private final Clock clock;

    public record Uploaded(long imageId, String url, LocalDateTime expiresAt) {}

    /** 저장소 본문과 DB에 기록한(레거시는 서버가 판정한) 형식·길이. 호출자가 {@code body}를 닫는다. */
    public record ImageContent(long imageId, InputStream body, String contentType, long length) {}

    // ---------------------------------------------------------------- P-3

    public Uploaded upload(long memberId, MultipartFile file) {
        ValidatedImage image = validator.validate(file);
        if (!storage.configured() || !urls.available()) {
            log.warn("post image upload rejected: post image storage or public base url is not configured");
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        String key = KEY_PREFIX + UUID.randomUUID() + "." + image.format().extension();
        tx.executeWithoutResult(status -> {
            requireActive(memberId);
            LocalDateTime now = now();
            images.enqueueCleanup(key, CleanupReason.UPLOAD_PENDING, now.plus(RESERVATION_DELAY), now);
        });
        try {
            storage.put(key, image.bytes(), image.format().contentType());
        } catch (ImageStorageException e) {
            log.warn("post image upload failed. key={}", key, e);
            releaseReservation(key);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        try {
            return tx.execute(status -> {
                requireActive(memberId);
                if (images.consumeUploadReservation(key) != 1) {
                    // 업로드가 예약 지연보다 오래 걸려 작업자가 이미 가져갔다. 객체는 작업자가 지우므로 참조를 만들지 않는다.
                    log.warn("post image upload reservation already claimed by cleanup. key={}", key);
                    throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
                }
                LocalDateTime now = now();
                LocalDateTime expiresAt = now.plus(TEMPORARY_TTL);
                long id = images.insertTemporary(
                        memberId, key, image.format().contentType(), image.bytes().length, expiresAt, now);
                return new Uploaded(id, urls.previewUrl(id), expiresAt);
            });
        } catch (RuntimeException | Error e) {
            // 커밋됐다면 예약은 이미 소비되어 아무것도 바뀌지 않는다. 아니면 작업자가 참조 확인 뒤 객체를 지운다.
            releaseReservation(key);
            throw e;
        }
    }

    // ---------------------------------------------------------------- P-9

    public void cancel(long memberId, long imageId) {
        tx.executeWithoutResult(status -> {
            requireActive(memberId);
            ImageRow row = images.lock(imageId)
                    .filter(r -> r.memberId() != null && r.memberId() == memberId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND));
            // 잠금을 얻은 뒤의 시각으로 만료를 판정한다(잠금 대기 중 만료되면 만료).
            LocalDateTime now = now();
            if (!row.temporary()) {
                throw new BusinessException(ErrorCode.IMAGE_ALREADY_ATTACHED);
            }
            if (!row.expiresAt().isAfter(now)) {
                throw new BusinessException(ErrorCode.IMAGE_NOT_FOUND); // 만료 = 없음. 정리는 작업자 몫.
            }
            images.deleteImage(row.id());
            images.enqueueCleanup(row.objectKey(), CleanupReason.CANCELLED, now, now);
        });
    }

    // ---------------------------------------------------------------- 읽기

    /** 소유자 미리보기: 본인의 만료 전 임시 업로드만. 그 외는 모두 404. */
    public ImageContent preview(long memberId, long imageId) {
        LocalDateTime now = now();
        ImageRow row = images.readable(imageId)
                .map(ReadableImage::image)
                .filter(r -> r.temporary()
                        && r.privateStorage()
                        && r.memberId() != null
                        && r.memberId() == memberId
                        && r.expiresAt().isAfter(now))
                .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND));
        return open(row);
    }

    /** 공개 읽기 판정: 살아 있는(soft delete 안 된) 게시글에 첨부된 이미지만. 레거시 공개 행은 앱 전달이 꺼져 있으면 기존 공개 URL로 제공되므로 여기서는 404. */
    public ImageRow publicImage(long imageId) {
        return images.readable(imageId)
                .filter(r ->
                        !r.image().temporary() && r.postLive() && (r.image().privateStorage() || delivery.enabled()))
                .map(ReadableImage::image)
                .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND));
    }

    /** {@link #preview}·{@link #publicImage}가 허용한 행만 연다. */
    public ImageContent open(ImageRow row) {
        if (!row.privateStorage()) {
            // 레거시 키는 공개 접두어 뒤에 붙던 값이라 앞 슬래시를 같은 방식으로 버린다(ImageUrlResolver).
            Opened legacy = publicReader.open(row.objectKey().replaceFirst("^/+", ""));
            return new ImageContent(row.id(), legacy.body(), legacy.format().contentType(), legacy.length());
        }
        InputStream body;
        try {
            body = storage.open(row.objectKey()).orElseThrow(() -> {
                log.warn("post image object missing. id={} key={}", row.id(), row.objectKey());
                return new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
            });
        } catch (ImageStorageException e) {
            log.warn("post image read failed. id={}", row.id(), e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        return new ImageContent(row.id(), body, row.contentType(), row.byteSize());
    }

    // ---------------------------------------------------------------- 내부

    private void requireActive(long memberId) {
        posts.lockMember(memberId)
                .filter(PostJdbcRepository.MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
    }

    private void releaseReservation(String key) {
        try {
            tx.executeWithoutResult(status -> images.makeUploadReservationDue(key, now()));
        } catch (RuntimeException e) {
            log.warn("could not expedite upload reservation; cleanup will run after delay. key={}", key, e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
