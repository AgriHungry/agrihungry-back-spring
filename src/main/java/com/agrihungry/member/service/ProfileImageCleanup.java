package com.agrihungry.member.service;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper.Entry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 교체·해제로 연결이 끊긴 프로필 이미지 객체의 정리(35 API 명세 v2 M-3·M-4, 15 D11).
 *
 * <ol>
 *   <li>{@link #record}: 회원 행의 키를 바꾸는 <b>같은 트랜잭션</b>에서 이전 키를 대기열에 넣는다. 연결 해제와 기록은 함께 커밋되거나 함께 사라진다.
 *   <li>{@link #deleteNow}: 커밋 뒤 바로 한 번 지운다. 예외를 던지지 않으므로 요청 응답에 영향이 없다.
 *   <li>{@link #processDue}: 남은 항목을 주기적으로 다시 시도한다. 실패하면 지수 백오프(최대 6시간)로 횟수 제한 없이 미룬다.
 * </ol>
 *
 * 한 항목의 처리: 짧은 트랜잭션에서 잠그고 시도 횟수를 올려 임대한 뒤 커밋 → 소유 접두어와 현재 참조 확인 → 트랜잭션 밖에서 저장소 삭제(없는 키도 성공) → 항목 삭제. 어느 단계에서 프로세스나 DB가
 * 실패해도 항목이 남아 임대가 끝나면 다시 처리된다. 저장소가 미설정이면 가져가지 않고 기록만 남긴다. 여러 인스턴스는 {@code SKIP LOCKED}로 나눠 갖는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProfileImageCleanup {

    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration MAX_BACKOFF = Duration.ofHours(6);

    private final ProfileImageCleanupMapper queue;
    private final ImageStorage storage;
    private final TransactionTemplate tx;
    private final Clock clock;

    /**
     * 연결이 끊기는 객체의 삭제를 기록한다. 호출자의 트랜잭션 안에서 부른다. 이 회원 접두어 아래의 서비스 소유 키만 기록한다.
     *
     * @param key 이전 객체 키. {@code null}이면 소유 객체가 없다
     * @return 기록한 키. 기록하지 않았으면 {@code null}
     */
    public String record(long memberId, String key) {
        if (key == null) {
            return null;
        }
        if (!owned(memberId, key)) {
            log.warn("skip deleting profile image outside owned prefix. memberId={} key={}", memberId, key);
            return null;
        }
        queue.enqueue(memberId, key, now());
        return key;
    }

    /**
     * 커밋 뒤의 즉시 삭제. 실패는 대기열에 남기고 삼킨다.
     *
     * @param recordedKey {@link #record}가 돌려준 값. {@code null}이면 아무것도 하지 않는다
     */
    public void deleteNow(String recordedKey) {
        if (recordedKey == null || !storage.configured()) {
            return;
        }
        try {
            claim(now -> queue.lockDue(recordedKey, now)).ifPresent(this::delete);
        } catch (RuntimeException e) {
            log.warn("profile image cleanup deferred to worker. key={}", recordedKey, e);
        }
    }

    /**
     * 처리 시각이 된 항목을 하나씩 가져와 지운다(임대는 항목마다 새로 잡는다).
     *
     * @return 저장소에서 지운 객체 수
     */
    public int processDue(int limit) {
        if (!storage.configured()) {
            return 0;
        }
        int deleted = 0;
        for (int i = 0; i < limit; i++) {
            Optional<Entry> entry = claim(queue::lockNextDue);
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

    /** 잠근 항목을 임대하고 커밋한다. 돌려주는 {@code attempts}는 이번 시도를 포함한다. */
    private Optional<Entry> claim(Function<LocalDateTime, Optional<Entry>> lock) {
        return tx.execute(status -> {
            LocalDateTime now = now();
            return lock.apply(now).map(due -> {
                queue.claim(due.id(), now.plus(LEASE));
                return new Entry(due.id(), due.memberId(), due.objectKey(), due.attempts() + 1);
            });
        });
    }

    /** @return 저장소에서 지웠으면 {@code true}. 예외를 던지지 않는다 */
    private boolean delete(Entry entry) {
        try {
            if (!owned(entry.memberId(), entry.objectKey())
                    || inShortTx(() -> queue.isReferenced(entry.memberId(), entry.objectKey()))) {
                log.warn("drop cleanup of referenced or unowned profile image. key={}", entry.objectKey());
                runInShortTx(() -> queue.delete(entry.id()));
                return false;
            }
            storage.delete(entry.objectKey());
        } catch (RuntimeException e) {
            log.warn("profile image delete failed; will retry. key={}", entry.objectKey(), e);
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

    private static boolean owned(long memberId, String key) {
        return key.startsWith(ProfileImageUrls.ownedPrefix(memberId));
    }

    /**
     * 가져가기 뒤의 DB 호출은 문장마다 짧은 트랜잭션으로 실행한다. 탈퇴({@code NEVER})처럼 동기화만 켜진 범위에서 매퍼를 그대로 부르면 커넥션이 범위가 끝날 때까지 반환되지
     * 않는다({@code docs/db/mybatis.md} 9.1).
     */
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
