package com.agrihungry.notification.retention;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link NotificationRetention}을 주기적으로 실행한다. {@code app.notification.retention.enabled=true}(개발·테스트 전용, {@link
 * NotificationRetentionGate})일 때만 빈이 있다. 스케줄링은 {@link com.agrihungry.global.config.SchedulingConfig}의 {@code @EnableScheduling}이
 * 켠다. 실패는 기록만 하고 다음 간격에 다시 시도한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.notification.retention", name = "enabled", havingValue = "true")
public class NotificationRetentionScheduler {

    private final NotificationRetention retention;

    @Scheduled(
            fixedDelayString = "${app.notification.retention.interval:PT1H}",
            initialDelayString = "${app.notification.retention.interval:PT1H}")
    void run() {
        try {
            NotificationRetention.Result result = retention.purgeExpired();
            if (result.skipped()) {
                log.info("notification retention skipped; previous run still in progress");
            } else if (result.deleted() > 0 || result.remaining()) {
                log.info(
                        "notification retention. cutoff={} deleted={} batches={} remaining={}",
                        result.cutoff(),
                        result.deleted(),
                        result.batches(),
                        result.remaining());
            }
        } catch (RuntimeException e) {
            log.warn("notification retention failed; will retry next run", e);
        }
    }
}
