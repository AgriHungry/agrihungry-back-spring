package com.agrihungry.member.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link ProfileImageCleanup}의 재시도를 주기적으로 실행한다. {@code app.profile-image.cleanup.enabled=false}면 빈이 없다(테스트, 복원본·복제본). 커밋 직후의 즉시
 * 삭제는 이 설정과 무관하다. 저장소가 꺼져 있으면 아무것도 하지 않는다. 간격은 ISO-8601 기간이다. 스케줄링은
 * {@link com.agrihungry.global.config.SchedulingConfig}의 {@code @EnableScheduling}이 켠다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "app.profile-image.cleanup",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ProfileImageCleanupScheduler {

    /** 스케줄러 스레드를 게시글 이미지 정리와 함께 쓰므로, 저장소가 시간 초과를 거듭해도 한 번의 실행이 길어지지 않게 작게 둔다. */
    static final int BATCH_SIZE = 20;

    private final ProfileImageCleanup cleanup;

    @Scheduled(
            fixedDelayString = "${app.profile-image.cleanup.interval:PT1M}",
            initialDelayString = "${app.profile-image.cleanup.interval:PT1M}")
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
