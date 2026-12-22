package com.agrihungry.challenge.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link ChallengeImageCleanup}의 재시도를 주기적으로 실행한다(SCRUM-112). 프로필 이미지 정리와 같은 설정({@code app.profile-image.cleanup.enabled}·{@code interval})을
 * 따른다: 복원본·복제본 DB로 띄울 때 끄는 스위치가 하나이기 때문이다. 커밋 직후의 즉시 삭제는 이 설정과 무관하다. 스케줄링은
 * {@link com.agrihungry.global.config.SchedulingConfig}가 서비스 인스턴스에서만 켠다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "app.profile-image.cleanup",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ChallengeImageCleanupScheduler {

    static final int BATCH_SIZE = 20;

    private final ChallengeImageCleanup cleanup;

    @Scheduled(
            fixedDelayString = "${app.profile-image.cleanup.interval:PT1M}",
            initialDelayString = "${app.profile-image.cleanup.interval:PT1M}")
    void run() {
        try {
            int deleted = cleanup.processDue(BATCH_SIZE);
            if (deleted > 0) {
                log.info("challenge image cleanup. deleted={}", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("challenge image cleanup failed; will retry next run", e);
        }
    }
}
