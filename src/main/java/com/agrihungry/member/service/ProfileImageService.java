package com.agrihungry.member.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.member.repository.ProfileJdbcRepository;
import com.agrihungry.member.repository.ProfileJdbcRepository.ProfileImageLock;
import com.agrihungry.post.config.ImageUrlResolver;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 프로필 이미지 교체·해제(M-3·M-4, W18 SCRUM-32). 회원당 한 장이다.
 *
 * <h2>순서</h2>
 *
 * <ol>
 *   <li>파일 검증(400 {@code INVALID_IMAGE}·413 {@code IMAGE_TOO_LARGE}) → 활성 확인(401) → 공개 URL 생성 가능 확인(불가면 503
 *       {@code IMAGE_STORAGE_UNAVAILABLE}). 모두 저장소 호출 전에 끝낸다. 성공 응답의 URL은 항상 null이 아니다.
 *   <li>저장소 미설정·쓰기 실패는 503 {@code IMAGE_STORAGE_UNAVAILABLE}이다. 변환은 이 서비스에서만 하며 전역 처리기를 두지 않는다.
 *   <li>새 객체를 <b>트랜잭션 밖에서</b> 새 키({@code profile-images/{memberId}/{UUID}.{ext}})로 올린다. 업로드 동안 회원 행을 잠그지 않는다.
 *   <li>트랜잭션: 회원 행 {@code FOR UPDATE} → 활성 재확인 → 키·공개 URL 갱신. 동시 교체·탈퇴와 직렬화된다.
 *   <li>커밋 뒤 이전 객체를 지운다. 실패해도 응답은 성공이며 고아 객체로 로그만 남긴다(정리 주기는 D11).
 * </ol>
 *
 * 트랜잭션 본문이 끝나기 전에 실패하면(롤백 확정) 새 객체를 지운다. 본문을 마친 뒤 커밋 단계에서 실패하면 커밋 여부를 알 수 없으므로, DB가 가리킬 수도 있는 새 객체를
 * 지우지 않고 고아 후보로 로그만 남긴다(참조 중인 객체 삭제보다 고아가 안전하다). 이전 객체 정리·고아 복구 정책은 D11 결정 사항이다.
 *
 * <p>공개 URL은 게시글 이미지와 같은 {@link ImageUrlResolver}(app.community.image-base-url)로 만든다. 접두어 형식 오류는 기동 시
 * {@code CommunityProperties}가 거부하고, 비어 있으면 위 503이다.
 *
 * <p>M-4(해제)는 DB만 바꾸고 204다. 커밋 뒤 저장소 삭제 실패(미설정 포함)는 고아로 기록할 뿐 응답에 영향을 주지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileImageService {

    static final String KEY_PREFIX = "profile-images/";

    private final ProfileJdbcRepository profiles;
    private final ImageUploadValidator validator;
    private final ImageStorage storage;
    private final ImageUrlResolver urls;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** M-3. 새 공개 URL(항상 null 아님)을 돌려준다. */
    public String replace(long memberId, MultipartFile file) {
        ValidatedImage image = validator.validate(file);
        if (!profiles.isActive(memberId)) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        String key =
                ownedPrefix(memberId) + UUID.randomUUID() + "." + image.format().extension();
        String url = urls.url(key);
        if (url == null) {
            // 공개 URL 접두어(app.community.image-base-url) 미설정. 성공 응답에 null URL을 내리지 않도록 저장소 호출 전에 실패한다.
            log.warn("profile image upload rejected: public image base url is not configured");
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        try {
            storage.put(key, image.bytes(), image.format().contentType());
        } catch (ImageStorageException e) {
            log.warn("profile image upload failed. key={}", key, e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        String previousKey = commitOrDiscard(key, () -> {
            ProfileImageLock current = lockActive(memberId);
            profiles.updateProfileImage(memberId, key, url, now());
            return current.imageKey();
        });
        deleteQuietly(memberId, previousKey);
        return url;
    }

    /** M-4. 이미지가 없어도 성공(멱등)이다. */
    public void detach(long memberId) {
        String previousKey = tx.execute(status -> {
            ProfileImageLock current = lockActive(memberId);
            if (current.imageKey() == null && current.imageUrl() == null) {
                return null;
            }
            profiles.updateProfileImage(memberId, null, null, now());
            return current.imageKey();
        });
        deleteQuietly(memberId, previousKey);
    }

    private ProfileImageLock lockActive(long memberId) {
        return profiles.lockProfileImage(memberId)
                .filter(ProfileImageLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
    }

    private <T> T commitOrDiscard(String uploadedKey, Supplier<T> work) {
        AtomicBoolean bodyCompleted = new AtomicBoolean();
        try {
            return tx.execute(status -> {
                T result = work.get();
                bodyCompleted.set(true);
                return result;
            });
        } catch (RuntimeException | Error e) {
            if (bodyCompleted.get()) {
                log.warn("profile image commit outcome unknown; keeping uploaded object. key={}", uploadedKey);
            } else {
                try {
                    storage.delete(uploadedKey);
                } catch (RuntimeException deleteFailure) {
                    e.addSuppressed(deleteFailure);
                    log.warn("orphan profile image after rollback. key={}", uploadedKey, deleteFailure);
                }
            }
            throw e;
        }
    }

    /** 이 회원 접두어 아래의 서비스 소유 키만 지운다. 실패는 고아 객체로 기록하고 삼킨다. */
    private void deleteQuietly(long memberId, String key) {
        if (key == null) {
            return;
        }
        if (!key.startsWith(ownedPrefix(memberId))) {
            log.warn("skip deleting profile image outside owned prefix. memberId={} key={}", memberId, key);
            return;
        }
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("orphan profile image; delete failed after commit. key={}", key, e);
        }
    }

    private static String ownedPrefix(long memberId) {
        return KEY_PREFIX + memberId + "/";
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
