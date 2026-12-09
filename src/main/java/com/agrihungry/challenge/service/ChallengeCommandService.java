package com.agrihungry.challenge.service;

import com.agrihungry.challenge.config.ChallengeImageUrls;
import com.agrihungry.challenge.domain.ChallengeCreateCommand;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeDetail;
import com.agrihungry.challenge.mapper.ChallengeCheckinMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper.ChallengeState;
import com.agrihungry.challenge.mapper.ChallengeMapper.GeneratedKey;
import com.agrihungry.challenge.service.ChallengeImageCleanup.Recorded;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.post.domain.Viewer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 챌린지 등록·삭제(CH-1·CH-4). 호출 권한(ADMIN)은 컨트롤러의 {@code @PreAuthorize}가 확인한다.
 *
 * <p>등록은 {@code ProfileImageService}와 같은 순서다: 대표 이미지 검증(400 {@code INVALID_IMAGE}·413) → 공개 URL을 만들 수 있는지 확인(불가면 503
 * {@code IMAGE_STORAGE_UNAVAILABLE}) → 트랜잭션 밖에서 새 키로 업로드(실패 503) → 트랜잭션에서 행 삽입. 트랜잭션 본문이 끝나기 전에 실패하면 올린 객체를 지운다.
 *
 * <p>삭제는 soft delete다. 같은 트랜잭션에서 대표 이미지 연결을 끊고 삭제를 기록하며({@link ChallengeImageCleanup}) 커밋 뒤 대표 이미지 한 개를 지운다. 참여자의 인증 사진은 같은
 * 트랜잭션에서 삭제를 기록하고 {@code image_key}를 비운 뒤(인증 행·메모는 남는다) 저장소 삭제를 스케줄러에 맡긴다(사진이 많아도 요청이 저장소를 기다리지 않는다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChallengeCommandService {

    private final ChallengeMapper challenges;
    private final ChallengeCheckinMapper checkins;
    private final ChallengeQueryService queries;
    private final ImageUploadValidator validator;
    private final ImageStorage storage;
    private final ChallengeImageUrls imageUrls;
    private final ChallengeImageCleanup cleanup;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** CH-1. @param image 대표 이미지. 없으면 {@code null} */
    public ChallengeDetail create(Viewer admin, ChallengeCreateCommand command, MultipartFile image) {
        ValidatedImage validated = image == null ? null : validator.validate(image);
        String key = null;
        if (validated != null) {
            if (!imageUrls.coverAvailable() || !storage.configured()) {
                log.warn("challenge image upload rejected: image storage or url base is not configured");
                throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
            }
            key = imageUrls.newCoverKey(validated.format());
            try {
                storage.put(key, validated.bytes(), validated.format().contentType());
            } catch (ImageStorageException e) {
                log.warn("challenge image upload failed. key={}", key, e);
                throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
            }
        }
        String uploadedKey = key;
        LocalDateTime now = now();
        long id = UploadedObject.commitOrDiscard(tx, uploadedKey, () -> storage.delete(uploadedKey), () -> {
            GeneratedKey generated = new GeneratedKey();
            challenges.insertCheckin(
                    generated,
                    command.title(),
                    command.description(),
                    uploadedKey,
                    command.startDate(),
                    command.endDate(),
                    command.goalCount(),
                    admin.memberId(),
                    now);
            return generated.getId();
        });
        return queries.detail(id, admin);
    }

    /** CH-4. 없거나 이미 삭제된 챌린지는 404 {@code CHALLENGE_NOT_FOUND}. */
    public void delete(long challengeId) {
        Recorded cover = tx.execute(status -> {
            ChallengeState state = challenges
                    .lockExclusive(challengeId)
                    .filter(found -> found.deletedAt() == null)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
            LocalDateTime now = now();
            // 참여자의 인증 사진은 정리 대상에 기록만 하고 키를 비운다(저장소 삭제는 스케줄러가 한다). 인증 행·메모는 남겨 CH-7의 인증 수가 그대로다.
            checkins.enqueueCleanupByChallenge(challengeId, cleanup.checkinStorage(), now);
            checkins.clearImageKeysByChallenge(challengeId, now);
            challenges.markDeleted(challengeId, now);
            return cleanup.record(ChallengeImageCleanup.PUBLIC, state.imageKey());
        });
        cleanup.deleteNow(cover);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
