package com.agrihungry.auth.session;

import com.agrihungry.auth.mapper.SessionCleanupMapper;
import com.agrihungry.auth.mapper.SessionCleanupMapper.Entry;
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
 * 탈퇴 회원의 Redis 인증 세션 정리(35 API 명세 v2 §2 탈퇴 처리). 인증 차단은 커밋된 {@code WITHDRAWN}이 이미 하므로, 여기서는 남은 키를 지운다.
 *
 * <ol>
 *   <li>{@link #record}: 회원을 탈퇴시키는 <b>같은 트랜잭션</b>에서 정리 의도를 넣는다. 둘은 함께 커밋되거나 함께 사라진다.
 *   <li>{@link #purgeNow}: 커밋 뒤 바로 한 묶음을 지운다. 예외를 던지지 않으므로 탈퇴 결과에 영향이 없다.
 *   <li>{@link #processDue}: 남은 항목을 주기적으로 다시 시도한다. 실패하면 지수 백오프(최대 1시간)로 횟수 제한 없이 미룬다.
 * </ol>
 *
 * 한 번의 처리: 짧은 트랜잭션에서 잠그고 시도 횟수를 올려 임대한 뒤 커밋 → 회원이 활성이 아닌지 확인 → 트랜잭션 밖에서 최대 {@link #SESSIONS_PER_BATCH}개
 * 삭제({@link AuthSessionStore#purgeMember}) → 세션 목록이 비었으면 항목 삭제, 남았으면 임대 해제. 어느 단계에서 프로세스·DB·Redis가 실패하거나 Redis 응답을 잃어도
 * 항목이 남아 다시 처리되며, 삭제는 다시 실행해도 안전하다. 여러 인스턴스는 {@code SKIP LOCKED}로 나눠 갖고, 임대가 끝난 항목을 두 작업자가 겹쳐 처리해도 결과가 같다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WithdrawnSessionCleanup {

    static final Duration LEASE = Duration.ofMinutes(1);
    static final Duration MAX_BACKOFF = Duration.ofHours(1);

    /** Redis 스크립트 한 번이 지우는 세션 수의 상한. */
    static final int SESSIONS_PER_BATCH = 100;

    private final SessionCleanupMapper queue;
    private final AuthSessionStore sessions;
    private final TransactionTemplate tx;
    private final Clock clock;

    private enum Result {
        COMPLETED,
        PROGRESSED,
        DROPPED,
        FAILED
    }

    /** 정리 의도를 기록한다. 호출자의 탈퇴 트랜잭션 안에서 부른다. */
    public void record(long memberId) {
        queue.enqueue(memberId, now());
    }

    /** 커밋 뒤의 즉시 시도(한 묶음). 실패는 대기열에 남기고 삼킨다. */
    public void purgeNow(long memberId) {
        try {
            claim(now -> queue.lockDue(memberId, now)).ifPresent(this::purge);
        } catch (RuntimeException e) {
            log.warn(
                    "session cleanup deferred to worker. memberId={} cause={}",
                    memberId,
                    e.getClass().getSimpleName());
        }
    }

    /**
     * 처리 시각이 된 항목을 하나씩 가져와 한 묶음씩 처리한다. Redis 실패가 한 번 나면 이번 실행을 멈춘다(장애 중에 남은 항목마다 시간 초과를 기다리지 않는다).
     *
     * @param maxBatches 이번 실행에서 처리할 묶음 수의 상한
     * @return 정리를 끝낸 회원 수
     */
    public int processDue(int maxBatches) {
        int completed = 0;
        for (int i = 0; i < maxBatches; i++) {
            Optional<Entry> entry = claim(queue::lockNextDue);
            if (entry.isEmpty()) {
                break;
            }
            Result result = purge(entry.get());
            if (result == Result.FAILED) {
                break;
            }
            if (result == Result.COMPLETED) {
                completed++;
            }
        }
        return completed;
    }

    static Duration backoff(int attempts) {
        Duration delay = Duration.ofMinutes(1L << Math.min(Math.max(attempts, 0), 6));
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    /** 잠근 항목을 임대하고 커밋한다. 돌려주는 {@code attempts}는 이번 시도를 포함한다. */
    private Optional<Entry> claim(Function<LocalDateTime, Optional<Entry>> lock) {
        return tx.execute(status -> {
            LocalDateTime now = now();
            return lock.apply(now).map(due -> {
                queue.claim(due.id(), now.plus(LEASE));
                return new Entry(due.id(), due.memberId(), due.attempts() + 1);
            });
        });
    }

    /** 예외를 던지지 않는다. */
    private Result purge(Entry entry) {
        long remaining;
        try {
            if (inShortTx(() -> queue.isActiveMember(entry.memberId()))) {
                // 탈퇴와 같은 트랜잭션에서만 기록하므로 정상 경로에는 없다. 활성 계정의 세션은 건드리지 않는다.
                log.error("drop session cleanup of an active member. memberId={}", entry.memberId());
                runInShortTx(() -> queue.delete(entry.id()));
                return Result.DROPPED;
            }
            remaining = sessions.purgeMember(entry.memberId(), SESSIONS_PER_BATCH);
        } catch (RuntimeException e) {
            log.warn(
                    "session cleanup failed; will retry. memberId={} attempts={} cause={}",
                    entry.memberId(),
                    entry.attempts(),
                    e.getClass().getSimpleName());
            recordFailure(entry, e);
            return Result.FAILED;
        }
        try {
            if (remaining > 0) {
                runInShortTx(() -> queue.release(entry.id(), now()));
                return Result.PROGRESSED;
            }
            runInShortTx(() -> queue.delete(entry.id()));
            return Result.COMPLETED;
        } catch (RuntimeException e) {
            // Redis 삭제는 적용됐고 항목은 임대가 끝나면 다시 처리된다.
            log.warn(
                    "session cleanup bookkeeping failed. memberId={} cause={}",
                    entry.memberId(),
                    e.getClass().getSimpleName());
            return Result.FAILED;
        }
    }

    private void recordFailure(Entry entry, RuntimeException failure) {
        try {
            runInShortTx(() -> queue.recordFailure(
                    entry.id(), failure.getClass().getSimpleName(), now().plus(backoff(entry.attempts()))));
        } catch (RuntimeException e) {
            log.warn(
                    "could not record session cleanup failure; lease expiry will retry. memberId={} cause={}",
                    entry.memberId(),
                    e.getClass().getSimpleName());
        }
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
