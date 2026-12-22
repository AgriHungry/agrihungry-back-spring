package com.agrihungry.auth.session;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link WithdrawnSessionCleanup}의 재시도를 주기적으로 실행한다. {@code app.auth.session-cleanup.enabled=false}면 빈이 없다(테스트, 복원본·복제본). 커밋 직후의 즉시
 * 시도는 이 설정과 무관하다. 간격은 ISO-8601 기간이다. 스케줄링은 {@link com.agrihungry.global.config.SchedulingConfig}의 {@code @EnableScheduling}이 켠다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "app.auth.session-cleanup",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class WithdrawnSessionCleanupScheduler {

    /** 한 실행의 묶음 수 상한. 스케줄러 스레드를 이미지 정리와 함께 쓰므로 작게 둔다. */
    static final int MAX_BATCHES = 20;

    private final WithdrawnSessionCleanup cleanup;

    @Scheduled(
            fixedDelayString = "${app.auth.session-cleanup.interval:PT1M}",
            initialDelayString = "${app.auth.session-cleanup.interval:PT1M}")
    void run() {
        try {
            int completed = cleanup.processDue(MAX_BATCHES);
            if (completed > 0) {
                log.info("withdrawn session cleanup. completedMembers={}", completed);
            }
        } catch (RuntimeException e) {
            log.warn(
                    "withdrawn session cleanup failed; will retry next run. cause={}",
                    e.getClass().getSimpleName());
        }
    }
}
