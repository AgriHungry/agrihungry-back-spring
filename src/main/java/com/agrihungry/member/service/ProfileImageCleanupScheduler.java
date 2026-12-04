package com.agrihungry.member.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link ProfileImageCleanup#processDue}를 주기적으로 실행한다. 별도 설정 없이 켜져 있고, 저장소가 {@code none}이면 아무것도 하지 않는다.
 * {@code app.image.cleanup.enabled=false}면 빈이 없다(테스트). 스케줄링 활성화는 {@code PostImageConfig}의 {@code @EnableScheduling}이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.image.cleanup", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ProfileImageCleanupScheduler {

    private static final int BATCH_SIZE = 100;

    private final ProfileImageCleanup cleanup;

    @Scheduled(
            fixedDelayString = "${app.image.cleanup.interval:PT1M}",
            initialDelayString = "${app.image.cleanup.interval:PT1M}")
    void run() {
        try {
            int deleted = cleanup.processDue(BATCH_SIZE);
            if (deleted > 0) {
                log.info("profile image cleanup. deleted={}", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("profile image cleanup failed; will retry next run", e);
        }
    }
}
