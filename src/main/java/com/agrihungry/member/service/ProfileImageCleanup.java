package com.agrihungry.member.service;

import com.agrihungry.image.CleanupRetryPolicy;
import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.member.repository.ProfileImageCleanupJdbcRepository;
import com.agrihungry.member.repository.ProfileImageCleanupJdbcRepository.PendingDelete;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결을 해제한 프로필 이미지 객체의 삭제 기록과 재시도(API v2 §2 "DB 연결 해제와 파일 정리 작업 기록을 함께 커밋하고 R2 삭제를 재시도", D11).
 *
 * <ol>
 *   <li>{@link #schedule}: 연결을 해제하는 트랜잭션 안에서 기록한다. 커밋되면 해제와 기록이 함께 남고, 롤백되면 둘 다 없다.
 *   <li>{@link #deleteNow}: 커밋 뒤 요청 스레드에서 한 번 시도한다. 실패해도 예외를 내지 않는다.
 *   <li>{@link #processDue}: 작업자가 남은 항목을 {@code FOR UPDATE SKIP LOCKED}로 가져가 임대한 뒤 트랜잭션 밖에서 삭제(없는 키도 성공)한다. 실패하면 지수 백오프로
 *       계속 재시도한다({@link CleanupRetryPolicy}).
 * </ol>
 *
 * 가져갈 때 그 키가 회원의 현재 이미지이면 객체를 지우지 않고 항목만 버린다. 저장소가 미설정({@code none})이면 항목을 건드리지 않고 남긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProfileImageCleanup {

    private final ProfileImageCleanupJdbcRepository queue;
    private final ImageStorage storage;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** 연결 해제 트랜잭션 안에서만 부른다. 이 회원 접두어 밖의 키(서비스 소유가 아님)와 {@code null}은 기록하지 않는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void schedule(long memberId, String key) {
        if (key == null) {
            return;
        }
        if (!key.startsWith(ProfileImageUrls.ownedPrefix(memberId))) {
            log.warn("skip deleting profile image outside owned prefix. memberId={} key={}", memberId, key);
            return;
        }
        queue.enqueue(memberId, key, now());
    }

    /** 해제 커밋 뒤의 즉시 시도. 기록이 없는 키는 아무것도 하지 않으며, 어떤 실패도 호출자에게 전파하지 않는다. */
    public void deleteNow(String key) {
        if (key == null || !storage.configured()) {
            return;
        }
        try {
            PendingDelete claimed = tx.execute(
                    status -> queue.lockDueByKey(key, now()).map(this::claim).orElse(null));
            if (claimed != null) {
                attempt(claimed);
            }
        } catch (RuntimeException e) {
            log.warn("profile image delete could not start; the worker will retry. key={}", key, e);
        }
    }

    /** @return 저장소에서 지운 객체 수 */
    public int processDue(int limit) {
        if (!storage.configured()) {
            return 0;
        }
        List<PendingDelete> claimed = tx.execute(status -> queue.lockDue(now(), limit).stream()
                .map(this::claim)
                .filter(Objects::nonNull)
                .toList());
        int deleted = 0;
        for (PendingDelete pending : claimed == null ? List.<PendingDelete>of() : claimed) {
            if (attempt(pending)) {
                deleted++;
            }
        }
        return deleted;
    }

    /** 잠근 항목을 임대한다. 현재 이미지를 가리키면 항목을 버리고 {@code null}을 돌려준다. */
    private PendingDelete claim(PendingDelete due) {
        if (queue.isCurrentImage(due.memberId(), due.objectKey())) {
            log.warn("skip deleting referenced profile image object. key={}", due.objectKey());
            queue.delete(due.id());
            return null;
        }
        queue.claim(due.id(), now().plus(CleanupRetryPolicy.LEASE));
        return new PendingDelete(due.id(), due.memberId(), due.objectKey(), due.attempts() + 1);
    }

    private boolean attempt(PendingDelete claimed) {
        try {
            storage.delete(claimed.objectKey());
        } catch (RuntimeException e) {
            log.warn(
                    "profile image delete failed; will retry. key={} attempts={}",
                    claimed.objectKey(),
                    claimed.attempts(),
                    e);
            recordFailure(claimed, e);
            return false;
        }
        try {
            tx.executeWithoutResult(status -> queue.delete(claimed.id()));
        } catch (RuntimeException e) {
            // 객체는 지워졌고 항목은 임대가 끝나면 다시 처리된다(없는 키 삭제는 성공이므로 멱등).
            log.warn("cleanup row removal failed after object delete. id={}", claimed.id(), e);
        }
        return true;
    }

    private void recordFailure(PendingDelete claimed, RuntimeException failure) {
        try {
            tx.executeWithoutResult(status -> queue.recordFailure(
                    claimed.id(),
                    failure.getClass().getSimpleName(),
                    now().plus(CleanupRetryPolicy.backoff(claimed.attempts()))));
        } catch (RuntimeException e) {
            log.warn("could not record cleanup failure; lease expiry will retry. id={}", claimed.id(), e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
