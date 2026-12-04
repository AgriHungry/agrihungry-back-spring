package com.agrihungry.notification.retention;

import com.agrihungry.notification.repository.NotificationJdbcRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 보관 기간이 지난 알림을 지운다(개발·테스트 전용, {@link NotificationRetentionGate}). 읽음 여부와 대상 삭제 여부와 관계없이 생성 시각만 본다.
 *
 * <ul>
 *   <li><b>경계</b>: 기준 시각 {@code now}(서버 시계, KST, 마이크로초)에서 {@code cutoff = now - retention}. {@code created_at < cutoff}만 지우고
 *       {@code created_at = cutoff}는 남긴다. 즉 생성 후 정확히 90일인 알림은 그 실행에서 남는다.
 *   <li><b>묶음</b>: 후보 ID를 잠금 없이 {@code (created_at, id)} 인덱스로 읽고, 그 ID만 기본 키로 지운다(조건 재확인). 묶음마다 자동 커밋이라 실패해도 앞 묶음은
 *       유지되고 다음 실행이 이어서 지운다. 트랜잭션을 열지 않는다.
 *   <li><b>동시 실행</b>: 같은 인스턴스에서 겹치면 나중 실행은 건너뛴다. 다른 인스턴스와 겹쳐도 같은 행을 두 번 지우지 않고(조건 재확인, 0행) 결과는 같다.
 *   <li><b>장애</b>: 예외는 호출자에게 그대로 전한다. 스케줄러는 기록만 하고 다음 간격에 다시 시도한다.
 *   <li>실행 사이에는 90일이 지난 알림이 최대 한 간격 동안 목록·미읽음 수에 남을 수 있다. API는 보관 기간으로 거르지 않는다(운영 미확정 정책을 조회에 적용하지 않기 위해).
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "app.notification.retention", name = "enabled", havingValue = "true")
public class NotificationRetention {

    private final NotificationJdbcRepository notifications;
    private final NotificationRetentionProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    public NotificationRetention(
            NotificationJdbcRepository notifications, NotificationRetentionProperties properties, Clock clock) {
        this.notifications = notifications;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 한 번의 실행 결과.
     *
     * @param skipped 같은 인스턴스의 다른 실행이 진행 중이라 건너뛰었으면 true
     * @param cutoff 이 시각보다 먼저 생성된 알림을 지웠다(건너뛰었으면 null)
     * @param deleted 실제로 지운 행 수
     * @param batches 실행한 묶음 수
     * @param remaining 묶음 상한에 걸려 남은 후보가 있을 수 있으면 true(다음 실행이 이어서 지운다)
     */
    public record Result(boolean skipped, LocalDateTime cutoff, int deleted, int batches, boolean remaining) {

        static Result skippedRun() {
            return new Result(true, null, 0, 0, false);
        }
    }

    /** 서버 시계 기준으로 정리한다. */
    public Result purgeExpired() {
        return purgeExpired(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
    }

    /** 주어진 기준 시각으로 정리한다(테스트가 경계를 고정할 수 있게 공개). */
    public Result purgeExpired(LocalDateTime now) {
        if (!running.compareAndSet(false, true)) {
            return Result.skippedRun();
        }
        try {
            LocalDateTime cutoff = cutoff(now, properties.retention());
            int deleted = 0;
            int batches = 0;
            while (batches < properties.maxBatchesPerRun()) {
                List<Long> ids = notifications.expiredIds(cutoff, properties.batchSize());
                if (ids.isEmpty()) {
                    return new Result(false, cutoff, deleted, batches, false);
                }
                deleted += notifications.deleteExpired(ids, cutoff);
                batches++;
                if (ids.size() < properties.batchSize()) {
                    return new Result(false, cutoff, deleted, batches, false);
                }
            }
            return new Result(false, cutoff, deleted, batches, true);
        } finally {
            running.set(false);
        }
    }

    /** 이 시각보다 먼저 생성된 알림(같은 시각 제외)이 정리 대상이다. KST는 일광 절약 시간이 없어 90일 = 90 × 24시간이다. */
    public static LocalDateTime cutoff(LocalDateTime now, Duration retention) {
        return now.minus(retention);
    }
}
