package com.agrihungry.challenge.service;

import com.agrihungry.challenge.config.ChallengeImageUrls;
import com.agrihungry.challenge.config.CheckinPhotoStorage;
import com.agrihungry.challenge.domain.ChallengeStatus;
import com.agrihungry.challenge.domain.CheckinPatchCommand;
import com.agrihungry.challenge.dto.ChallengeResponses.Checkin;
import com.agrihungry.challenge.dto.ChallengeResponses.CheckinList;
import com.agrihungry.challenge.mapper.ChallengeCheckinMapper;
import com.agrihungry.challenge.mapper.ChallengeCheckinMapper.CheckinRow;
import com.agrihungry.challenge.mapper.ChallengeCheckinMapper.OwnedCheckin;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper.ChallengeRow;
import com.agrihungry.challenge.mapper.ChallengeMapper.ChallengeState;
import com.agrihungry.challenge.mapper.ChallengeMapper.GeneratedKey;
import com.agrihungry.challenge.mapper.ChallengeParticipationMapper;
import com.agrihungry.challenge.mapper.ChallengeParticipationMapper.ParticipationRow;
import com.agrihungry.challenge.service.ChallengeImageCleanup.Recorded;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageFormat;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import com.agrihungry.image.storage.ImageStorageException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 챌린지 인증(CH-8~CH-11). 인증은 참여 중(그만두지 않음)인 회원이, 챌린지가 ONGOING인 날에만, 하루 1회 한다. 날짜는 서버의 오늘(KST)이다. 메모·사진은 본인 API로만 내려간다.
 *
 * <h2>순서(CH-9·CH-10)</h2>
 *
 * <ol>
 *   <li>입력(메모·사진 형식·크기) 검증 → 읽기 전용 사전 확인(챌린지·참여·진행·오늘 인증) → 사진이 있으면 서버가 다시 인코딩해(EXIF 제거) <b>비공개 저장소</b>({@link CheckinPhotoStorage}가 기동 때 고른다)에 추측할 수 없는 키로 올린다.
 *   <li>트랜잭션: 회원(공유) → 챌린지(공유) → 참여(배타) → 인증 순으로 잠그고 상태를 다시 확인한 뒤 쓴다. 같은 날 두 번째 인증은 409 {@code ALREADY_CHECKED_IN}이며 유니크 제약이 최종
 *       방어선이다(위반은 500이 아니라 같은 응답). 본문이 끝나기 전에 실패하면 올린 객체를 지운다.
 *   <li>교체·삭제로 연결이 끊긴 이전 사진은 같은 트랜잭션에서 삭제를 기록하고({@link ChallengeImageCleanup}) 커밋 뒤 지운다.
 * </ol>
 *
 * <p>남의 인증·다른 챌린지의 인증 ID는 404 {@code CHECKIN_NOT_FOUND}다. 삭제된 챌린지는 모두 404 {@code CHALLENGE_NOT_FOUND}다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChallengeCheckinService {

    private final ChallengeMapper challenges;
    private final ChallengeParticipationMapper participations;
    private final ChallengeCheckinMapper checkins;
    private final ImageUploadValidator validator;
    private final ChallengePhotoProcessor photos;
    private final CheckinPhotoStorage photoStorage;
    private final ChallengeImageUrls imageUrls;
    private final ChallengeImageCleanup cleanup;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** 인증 사진 본문. */
    public record Photo(byte[] bytes) {}

    /** CH-8. 그만둔 회원도 자기 기록을 본다. 참여 행이 아예 없으면 404 {@code CHALLENGE_NOT_JOINED}. */
    @Transactional(readOnly = true)
    public CheckinList list(long memberId, long challengeId) {
        ChallengeRow row = challenges
                .selectOne(challengeId, memberId, LocalDate.now(clock))
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
        if (row.myParticipationId() == null) {
            throw new BusinessException(ErrorCode.CHALLENGE_NOT_JOINED);
        }
        return new CheckinList(checkins.selectByParticipation(row.myParticipationId()).stream()
                .map(checkin -> toResponse(challengeId, checkin))
                .toList());
    }

    /** CH-9. @param image 사진. 없으면 {@code null} */
    public Checkin create(long memberId, long challengeId, String memo, MultipartFile image) {
        ValidatedImage validated = validatePhoto(image);
        LocalDate today = LocalDate.now(clock);
        // 사전 확인: 불필요한 사진 처리·업로드를 하지 않는다. 같은 판단을 트랜잭션에서 잠그고 다시 한다.
        ChallengeRow row = challenges
                .selectOne(challengeId, memberId, today)
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
        if (row.myParticipationId() == null || row.myQuitAt() != null) {
            throw new BusinessException(ErrorCode.CHALLENGE_NOT_JOINED);
        }
        requireOngoing(row.startDate(), row.endDate(), today);
        if (row.myCheckedInToday()) {
            throw new BusinessException(ErrorCode.ALREADY_CHECKED_IN);
        }
        String key = upload(validated, row.myParticipationId());
        try {
            CheckinRow created = UploadedObject.commitOrDiscard(tx, key, () -> photoStorage.delete(key), () -> {
                requireActiveMember(memberId);
                ChallengeState challenge = requireChallenge(challengeId);
                ParticipationRow participation = participations
                        .lock(challengeId, memberId)
                        .filter(found -> found.quitAt() == null)
                        .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_JOINED));
                LocalDate date = LocalDate.now(clock);
                requireOngoing(challenge.startDate(), challenge.endDate(), date);
                if (checkins.countOnDate(participation.id(), date) > 0) {
                    throw new BusinessException(ErrorCode.ALREADY_CHECKED_IN);
                }
                GeneratedKey generated = new GeneratedKey();
                LocalDateTime now = now();
                checkins.insert(generated, participation.id(), date, memo, key, now);
                // 응답은 넣은 값으로 만든다. 커밋 뒤에 다시 읽으면 그 사이 삭제(CH-11)·탈퇴와 겹쳐 500이 날 수 있다.
                return new CheckinRow(generated.getId(), date, memo, key, now, now);
            });
            return toResponse(challengeId, created);
        } catch (DuplicateKeyException e) {
            // 유니크 제약(participation_id, checkin_date)이 막은 동시 요청. 잠금 안의 확인이 먼저 막으므로 최종 방어선이다.
            throw new BusinessException(ErrorCode.ALREADY_CHECKED_IN);
        }
    }

    /** CH-10. @param image 새 사진. 없으면 {@code null} */
    public Checkin update(
            long memberId, long challengeId, long checkinId, CheckinPatchCommand command, MultipartFile image) {
        ValidatedImage validated = validatePhoto(image);
        LocalDate today = LocalDate.now(clock);
        ChallengeState challenge = challenges
                .selectOne(challengeId, memberId, today)
                .filter(found -> found.deletedAt() == null)
                .map(found -> new ChallengeState(
                        found.id(), found.startDate(), found.endDate(), found.goalCount(), null, null))
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
        OwnedCheckin owned = checkins.selectOwned(checkinId, challengeId, memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHECKIN_NOT_FOUND));
        requireEditable(owned, challenge, today);
        String key = upload(validated, owned.participationId());
        Recorded[] previous = new Recorded[1];
        CheckinRow updated = UploadedObject.commitOrDiscard(tx, key, () -> photoStorage.delete(key), () -> {
            requireActiveMember(memberId);
            ChallengeState locked = requireChallenge(challengeId);
            OwnedCheckin current = checkins.lockOwned(checkinId, challengeId, memberId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CHECKIN_NOT_FOUND));
            requireEditable(current, locked, LocalDate.now(clock));
            if (!command.memoPresent() && key == null && !command.removeImage()) {
                return toRow(current); // 바꿀 것이 없다.
            }
            String memo = command.memoPresent() ? command.memo() : current.memo();
            String imageKey = key != null ? key : command.removeImage() ? null : current.imageKey();
            LocalDateTime now = now();
            checkins.update(checkinId, memo, imageKey, now);
            if (current.imageKey() != null && !current.imageKey().equals(imageKey)) {
                previous[0] = cleanup.recordCheckinPhoto(current.imageKey());
            }
            // 응답은 같은 트랜잭션에서 쓴 값으로 만든다(커밋 뒤 재조회가 삭제와 겹쳐 404·500이 나지 않게).
            return new CheckinRow(current.id(), current.checkinDate(), memo, imageKey, current.createdAt(), now);
        });
        cleanup.deleteNow(previous[0]);
        return toResponse(challengeId, updated);
    }

    /** CH-11. */
    public void delete(long memberId, long challengeId, long checkinId) {
        Recorded previous = tx.execute(status -> {
            requireActiveMember(memberId);
            ChallengeState challenge = requireChallenge(challengeId);
            OwnedCheckin current = checkins.lockOwned(checkinId, challengeId, memberId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CHECKIN_NOT_FOUND));
            requireEditable(current, challenge, LocalDate.now(clock));
            checkins.delete(checkinId);
            return cleanup.recordCheckinPhoto(current.imageKey());
        });
        cleanup.deleteNow(previous);
    }

    /**
     * 본인 인증 사진 읽기. 그만둔 회원도 자기 기록은 본다. 사진이 없으면 404 {@code IMAGE_NOT_FOUND}. DB 조회(문장마다 짧게 끝나는 자동 커밋)를 마친 뒤에 저장소를 읽는다:
     * {@link CheckinPhotoStorage} 계약상 DB 트랜잭션 안에서 부르지 않는다.
     */
    public Photo photo(long memberId, long challengeId, long checkinId) {
        challenges
                .selectOne(challengeId, memberId, LocalDate.now(clock))
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
        OwnedCheckin owned = checkins.selectOwned(checkinId, challengeId, memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHECKIN_NOT_FOUND));
        if (owned.imageKey() == null) {
            throw new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
        }
        try (InputStream body = photoStorage
                .open(owned.imageKey())
                .orElseThrow(() -> new BusinessException(ErrorCode.IMAGE_NOT_FOUND))) {
            return new Photo(body.readAllBytes());
        } catch (ImageStorageException | IOException e) {
            log.warn("challenge photo read failed. checkinId={}", checkinId, e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
    }

    /**
     * 인증 사진은 JPEG·PNG만 받는다(WebP는 JDK가 디코드하지 못한다). 형식 안내는 {@code CoachingImageProcessor}처럼 이 기능의 문구를 넘기고, WebP는 다른 확인보다 먼저 400
     * {@code INVALID_IMAGE}로 거절한다.
     */
    private ValidatedImage validatePhoto(MultipartFile image) {
        if (image == null) {
            return null;
        }
        ValidatedImage validated = validator.validate(image, Long.MAX_VALUE, ChallengePhotoProcessor.FORMAT_MESSAGE);
        if (validated.format() == ImageFormat.WEBP) {
            throw new BusinessException(ErrorCode.INVALID_IMAGE, ChallengePhotoProcessor.FORMAT_MESSAGE);
        }
        return validated;
    }

    /** 사진을 다시 인코딩해 올린다. 사진이 없으면 {@code null}. 저장소가 꺼져 있으면 503 {@code IMAGE_STORAGE_UNAVAILABLE}. */
    private String upload(ValidatedImage validated, long participationId) {
        if (validated == null) {
            return null;
        }
        if (!photoStorage.configured() || !imageUrls.checkinPhotoAvailable()) {
            log.warn(
                    "challenge photo upload rejected: check-in photo storage is not configured (no PostImageStorage, and no ImageStorage with private delivery)");
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        byte[] jpeg = photos.process(validated);
        String key = imageUrls.newCheckinKey(participationId);
        try {
            photoStorage.put(key, jpeg, "image/jpeg");
        } catch (ImageStorageException e) {
            log.warn("challenge photo upload failed. key={}", key, e);
            throw new BusinessException(ErrorCode.IMAGE_STORAGE_UNAVAILABLE);
        }
        return key;
    }

    /** CH-10·CH-11 조건: 그만둔 상태면 {@code CHALLENGE_NOT_JOINED}, 진행 중이 아니면 {@code CHALLENGE_NOT_ONGOING}. */
    private static void requireEditable(OwnedCheckin owned, ChallengeState challenge, LocalDate today) {
        if (owned.quitAt() != null) {
            throw new BusinessException(ErrorCode.CHALLENGE_NOT_JOINED);
        }
        requireOngoing(challenge.startDate(), challenge.endDate(), today);
    }

    private static void requireOngoing(LocalDate start, LocalDate end, LocalDate today) {
        if (ChallengeStatus.of(start, end, today) != ChallengeStatus.ONGOING) {
            throw new BusinessException(ErrorCode.CHALLENGE_NOT_ONGOING);
        }
    }

    private void requireActiveMember(long memberId) {
        if (!"ACTIVE".equals(participations.lockMemberStatus(memberId).orElse(null))) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
    }

    private ChallengeState requireChallenge(long challengeId) {
        return challenges
                .lockShared(challengeId)
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
    }

    private Checkin toResponse(long challengeId, CheckinRow row) {
        return new Checkin(
                row.id(),
                row.checkinDate().toString(),
                row.memo(),
                imageUrls.checkinPhotoUrl(challengeId, row.id(), row.imageKey()),
                ChallengeQueryService.format(row.createdAt()),
                ChallengeQueryService.format(row.updatedAt()));
    }

    private static CheckinRow toRow(OwnedCheckin owned) {
        return new CheckinRow(
                owned.id(), owned.checkinDate(), owned.memo(), owned.imageKey(), owned.createdAt(), owned.updatedAt());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
