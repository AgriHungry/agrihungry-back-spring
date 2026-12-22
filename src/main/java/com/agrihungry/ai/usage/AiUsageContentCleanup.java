package com.agrihungry.ai.usage;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.mapper.AiUsageLogMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 보관 기간(기본 30일)이 지난 질문·답 원문을 지운다. 행과 토큰 수·상태 등은 남긴다. {@code created_at < 지금 - 보관 기간}만 지우므로 정확히 30일인 행은 다음 실행까지
 * 남는다. 묶음마다 자동 커밋이다. 스케줄은 서비스 인스턴스에서만 돈다({@link com.agrihungry.global.config.SchedulingConfig}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "app.ai.usage-log",
        name = "cleanup-enabled",
        havingValue = "true",
        matchIfMissing = true)
public class AiUsageContentCleanup {

    static final int BATCH_SIZE = 500;
    private static final int MAX_BATCHES_PER_RUN = 20;

    private final AiUsageLogMapper logs;
    private final AiProperties properties;
    private final Clock clock;

    /** @return 원문을 지운 행 수 */
    public int purgeExpired() {
        LocalDateTime cutoff = LocalDateTime.now(clock)
                .truncatedTo(ChronoUnit.MICROS)
                .minus(properties.usageLog().contentRetention());
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
            int cleared = logs.clearContent(cutoff, BATCH_SIZE);
            total += cleared;
            if (cleared < BATCH_SIZE) {
                break;
            }
        }
        return total;
    }

    @Scheduled(
            fixedDelayString = "${app.ai.usage-log.cleanup-interval:PT1H}",
            initialDelayString = "${app.ai.usage-log.cleanup-interval:PT1H}")
    void run() {
        try {
            int cleared = purgeExpired();
            if (cleared > 0) {
                log.info("ai usage content cleanup. cleared={}", cleared);
            }
        } catch (RuntimeException e) {
            log.warn(
                    "ai usage content cleanup failed; will retry next run. cause={}",
                    e.getClass().getName());
        }
    }
}
