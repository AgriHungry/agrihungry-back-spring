package com.agrihungry.post.service;

import com.agrihungry.image.config.PostImageProperties;
import com.agrihungry.image.storage.PostImageStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link PostImageMaintenance}를 주기적으로 실행한다. {@code app.post-image.maintenance.enabled=false}면 빈이 없고(테스트), 저장소가 꺼져 있으면 아무것도
 * 하지 않는다. 간격은 ISO-8601 기간(예: {@code PT1M})이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "app.post-image.maintenance",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class PostImageMaintenanceScheduler {

    private final PostImageMaintenance maintenance;
    private final PostImageStorage storage;
    private final PostImageProperties properties;

    @Scheduled(
            fixedDelayString = "${app.post-image.maintenance.interval:PT1M}",
            initialDelayString = "${app.post-image.maintenance.interval:PT1M}")
    void run() {
        if (!storage.configured()) {
            return;
        }
        int batch = properties.maintenance().batchSize();
        try {
            int expired = maintenance.expireTemporary(batch);
            int deleted = maintenance.processCleanup(batch);
            if (expired > 0 || deleted > 0) {
                log.info("post image maintenance. expired={} deleted={}", expired, deleted);
            }
        } catch (RuntimeException e) {
            log.warn("post image maintenance failed; will retry next run", e);
        }
    }
}
