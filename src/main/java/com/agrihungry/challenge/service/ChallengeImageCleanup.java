package com.agrihungry.challenge.service;

import com.agrihungry.challenge.config.ChallengeImageUrls;
import com.agrihungry.challenge.config.CheckinPhotoStorage;
import com.agrihungry.challenge.mapper.ChallengeImageCleanupMapper;
import com.agrihungry.challenge.mapper.ChallengeImageCleanupMapper.Entry;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결이 끊긴 챌린지 이미지 객체의 정리(SCRUM-112). 대기열의 {@code storage}는 "어느 저장소 객체인가"다: {@code PUBLIC} = {@link ImageStorage}, {@code PRIVATE} =
 * {@link PostImageStorage}. 대표 이미지는 항상 PUBLIC, 인증 사진은 {@link CheckinPhotoStorage}가 고른 저장소를 따른다(게시글 이미지 저장소가 없을 때는 PUBLIC에 인증 사진이
 * 있을 수 있다. 이름이 뜻과 어긋나지만 스키마를 바꾸지 않으려는 선택이며, 객체가 공개 URL로 노출된다는 뜻이 아니다).
 * 흐름은 {@link com.agrihungry.member.service.ProfileImageCleanup}과 같다.
 *
 * <ol>
 *   <li>{@link #record}: 연결을 끊는 <b>같은 트랜잭션</b>(사진 교체·삭제, 인증 삭제, 챌린지 삭제, 회원 탈퇴)에서 삭제를 대기열에 넣는다. 함께 커밋되거나 함께 사라진다.
 *   <li>{@link #deleteNow}: 커밋 뒤 바로 한 번 지운다. 예외를 던지지 않으므로 응답에 영향이 없다.
 *   <li>{@link #processDue}: 남은 항목을 주기적으로 다시 시도한다. 실패하면 지수 백오프(최대 6시간)로 횟수 제한 없이 미룬다.
 * </ol>
 *
 * 지우기 전에 이 서비스가 만드는 키 접두어인지, 그 키를 지금 챌린지·인증이 가리키지 않는지 다시 확인한다(가리키면 항목만 버린다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeImageCleanup {

    public static final String PUBLIC = "PUBLIC";
    public static final String PRIVATE = "PRIVATE";

    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration MAX_BACKOFF = Duration.ofHours(6);

    /** 기록한 삭제 항목. 커밋 뒤 {@link #deleteNow}에 넘긴다. */
    public record Recorded(String storage, String key) {}

    private final ChallengeImageCleanupMapper queue;
    private final ChallengeMapper challenges;
    private final ImageStorage publicStorage;
    private final PostImageStorage privateStorage;
    private final CheckinPhotoStorage checkinPhotos;
    private final TransactionTemplate tx;
    private final Clock clock;

    /**
     * 객체 삭제를 기록한다. 호출자의 트랜잭션 안에서 부른다. 이 서비스가 만드는 키 접두어가 아니면 기록하지 않는다.
     *
     * @return 기록한 항목. 기록하지 않았으면 {@code null}
     */
    public Recorded record(String storage, String key) {
        if (key == null) {
            return null;
        }
        if (!owned(storage, key)) {
            log.warn("skip deleting challenge image outside owned prefix. storage={} key={}", storage, key);
            return null;
        }
        queue.enqueue(storage, key, now());
        return new Recorded(storage, key);
    }

    /** 인증 사진 삭제를 기록한다. 대기열 저장소 값은 사진이 실제로 들어 있는 저장소를 따른다({@link CheckinPhotoStorage#cleanupStorage()}). */
    public Recorded recordCheckinPhoto(String key) {
        return record(checkinPhotos.cleanupStorage(), key);
    }

    /** 인증 사진 삭제 기록에 쓰는 저장소 값(챌린지 삭제의 일괄 기록용). */
    public String checkinStorage() {
        return checkinPhotos.cleanupStorage();
    }

    /** 커밋 뒤의 즉시 삭제. 실패는 대기열에 남기고 삼킨다. */
    public void deleteNow(Collection<Recorded> recorded) {
        for (Recorded item : recorded) {
            deleteNow(item);
        }
    }

    public void deleteNow(Recorded recorded) {
        if (recorded == null || !configured(recorded.storage())) {
            return;
        }
        try {
            claim(now -> queue.lockDue(recorded.key(), now)).ifPresent(this::delete);
        } catch (RuntimeException e) {
            log.warn("challenge image cleanup deferred to worker. key={}", recorded.key(), e);
        }
    }

    /**
     * 처리 시각이 된 항목을 하나씩 가져와 지운다(임대는 항목마다 새로 잡는다).
     *
     * @return 저장소에서 지운 객체 수
     */
    public int processDue(int limit) {
        // 설정되지 않은 저장소의 항목은 가져가지 않는다(ProfileImageCleanup과 같다). 가져가 봐야 매번 실패해 임대·백오프만 소모한다. 저장소마다 따로 판단한다.
        List<String> storages =
                Stream.of(PUBLIC, PRIVATE).filter(this::configured).toList();
        if (storages.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int i = 0; i < limit; i++) {
            Optional<Entry> entry = claim(now -> queue.lockNextDue(now, storages));
            if (entry.isEmpty()) {
                break;
            }
            if (delete(entry.get())) {
                deleted++;
            }
        }
        return deleted;
    }

    static Duration backoff(int attempts) {
        Duration delay = Duration.ofMinutes(1L << Math.min(Math.max(attempts, 0), 9));
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    private Optional<Entry> claim(Function<LocalDateTime, Optional<Entry>> lock) {
        return tx.execute(status -> {
            LocalDateTime now = now();
            return lock.apply(now).map(due -> {
                queue.claim(due.id(), now.plus(LEASE));
                return new Entry(due.id(), due.storage(), due.objectKey(), due.attempts() + 1);
            });
        });
    }

    /** @return 저장소에서 지웠으면 {@code true}. 예외를 던지지 않는다 */
    private boolean delete(Entry entry) {
        try {
            if (!owned(entry.storage(), entry.objectKey())
                    || inShortTx(() -> challenges.isImageKeyReferenced(entry.objectKey()))) {
                log.warn("drop cleanup of referenced or unowned challenge image. key={}", entry.objectKey());
                runInShortTx(() -> queue.delete(entry.id()));
                return false;
            }
            if (!configured(entry.storage())) {
                throw new IllegalStateException("storage not configured");
            }
            if (PUBLIC.equals(entry.storage())) {
                publicStorage.delete(entry.objectKey());
            } else {
                privateStorage.delete(entry.objectKey());
            }
        } catch (RuntimeException e) {
            log.warn("challenge image delete failed; will retry. key={}", entry.objectKey(), e);
            recordFailure(entry, e);
            return false;
        }
        try {
            runInShortTx(() -> queue.delete(entry.id()));
        } catch (RuntimeException e) {
            // 객체는 지워졌고 항목은 임대가 끝나면 다시 처리된다(없는 키 삭제는 성공이므로 멱등).
            log.warn("cleanup row removal failed after object delete. id={}", entry.id(), e);
        }
        return true;
    }

    private void recordFailure(Entry entry, RuntimeException failure) {
        try {
            runInShortTx(() -> queue.recordFailure(
                    entry.id(), failure.getClass().getSimpleName(), now().plus(backoff(entry.attempts()))));
        } catch (RuntimeException e) {
            log.warn("could not record cleanup failure; lease expiry will retry. id={}", entry.id(), e);
        }
    }

    private boolean configured(String storage) {
        return PUBLIC.equals(storage) ? publicStorage.configured() : privateStorage.configured();
    }

    private static boolean owned(String storage, String key) {
        return switch (storage) {
            // PUBLIC은 이미지 저장소(ImageStorage) 객체라는 뜻이다. 공개 여부가 아니다. 대표 이미지가 있고, 비공개 전달 구성에서는 인증 사진도 여기에 있다.
            case PUBLIC ->
                key.startsWith(ChallengeImageUrls.COVER_KEY_PREFIX)
                        || key.startsWith(ChallengeImageUrls.CHECKIN_KEY_PREFIX);
            case PRIVATE -> key.startsWith(ChallengeImageUrls.CHECKIN_KEY_PREFIX);
            default -> false;
        };
    }

    /** 가져가기 뒤의 DB 호출은 문장마다 짧은 트랜잭션으로 실행한다(탈퇴처럼 동기화만 켜진 범위에서 커넥션이 오래 잡히지 않게). */
    private <T> T inShortTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    private void runInShortTx(Runnable work) {
        inShortTx(() -> {
            work.run();
            return null;
        });
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
