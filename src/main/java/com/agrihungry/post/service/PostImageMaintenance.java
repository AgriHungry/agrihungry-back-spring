package com.agrihungry.post.service;

import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.post.repository.PostImageJdbcRepository;
import com.agrihungry.post.repository.PostImageJdbcRepository.CleanupClaim;
import com.agrihungry.post.repository.PostImageJdbcRepository.CleanupReason;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 게시글 이미지 만료 정리와 비공개 버킷 객체 삭제(D11). 여러 인스턴스가 동시에 돌아도 {@code FOR UPDATE SKIP LOCKED}로 같은 행을 나눠 갖지 않는다.
 *
 * <ul>
 *   <li>{@link #expireTemporary}: 만료된 임시 업로드 행을 잠가 지우고 같은 트랜잭션에서 {@code EXPIRED} 삭제 예약을 넣는다. 첨부(P-4·P-5)·취소(P-9)가 같은 행을 잡고 있으면
 *       건너뛴다.
 *   <li>{@link #processCleanup}: 처리 시각이 된 삭제 항목을 가져간다. 같은 키를 참조하는 {@code post_image} 행이 있으면 객체를 지우지 않고 항목만 버린다(커밋 결과가 불확실했던
 *       경우 포함). 아니면 시도 횟수를 올리고 임대 시각까지 미룬 뒤 커밋하고, 트랜잭션 밖에서 저장소 삭제(없는 키도 성공) → 항목 삭제. 실패하면 지수 백오프(최대 6시간)로 다시
 *       시도한다.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PostImageMaintenance {

    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration MAX_BACKOFF = Duration.ofHours(6);

    private final PostImageJdbcRepository images;
    private final PostImageStorage storage;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** @return 정리한 임시 업로드 수 */
    public int expireTemporary(int limit) {
        Integer expired = tx.execute(status -> {
            LocalDateTime now = now();
            List<ImageRow> rows = images.lockExpiredTemporary(now, limit);
            for (ImageRow row : rows) {
                images.deleteImage(row.id());
                images.enqueueCleanup(row.objectKey(), CleanupReason.EXPIRED, now, now);
            }
            return rows.size();
        });
        return expired == null ? 0 : expired;
    }

    /** @return 저장소에서 지운 객체 수 */
    public int processCleanup(int limit) {
        if (!storage.configured()) {
            return 0;
        }
        List<CleanupClaim> claimed = tx.execute(status -> {
            LocalDateTime now = now();
            List<CleanupClaim> out = new ArrayList<>();
            for (CleanupClaim due : images.lockDueCleanup(now, limit)) {
                if (images.isReferenced(due.objectKey())) {
                    log.warn("skip deleting referenced post image object. key={}", due.objectKey());
                    images.deleteCleanup(due.id());
                    continue;
                }
                images.claimCleanup(due.id(), now.plus(LEASE));
                out.add(new CleanupClaim(due.id(), due.objectKey(), due.attempts() + 1));
            }
            return out;
        });
        int deleted = 0;
        for (CleanupClaim claim : claimed == null ? List.<CleanupClaim>of() : claimed) {
            try {
                storage.delete(claim.objectKey());
            } catch (RuntimeException e) {
                log.warn("post image object delete failed; will retry. key={}", claim.objectKey(), e);
                recordFailure(claim, e);
                continue;
            }
            try {
                tx.executeWithoutResult(status -> images.deleteCleanup(claim.id()));
                deleted++;
            } catch (RuntimeException e) {
                // 객체는 지워졌고 항목은 임대가 끝나면 다시 처리된다(없는 키 삭제는 성공이므로 멱등).
                log.warn("cleanup row removal failed after object delete. id={}", claim.id(), e);
            }
        }
        return deleted;
    }

    static Duration backoff(int attempts) {
        Duration delay = Duration.ofMinutes(1L << Math.min(Math.max(attempts, 0), 9));
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    private void recordFailure(CleanupClaim claim, RuntimeException e) {
        try {
            tx.executeWithoutResult(status -> images.recordCleanupFailure(
                    claim.id(), e.getClass().getSimpleName(), now().plus(backoff(claim.attempts()))));
        } catch (RuntimeException ignored) {
            log.warn("could not record cleanup failure; lease expiry will retry. id={}", claim.id());
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
