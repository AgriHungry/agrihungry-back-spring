package com.agrihungry.member.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link WithdrawnMemberPurge}를 하루 한 번 실행한다. {@code app.member.withdrawal-purge.enabled=true}일 때만 빈이 있다. 스케줄링은
 * {@link com.agrihungry.global.config.SchedulingConfig}가 서비스 인스턴스에서만 켠다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.member.withdrawal-purge", name = "enabled", havingValue = "true")
public class WithdrawnMemberPurgeScheduler {

    private final WithdrawnMemberPurge purge;

    @Scheduled(cron = "${app.member.withdrawal-purge.cron:0 30 4 * * *}", zone = "Asia/Seoul")
    void run() {
        try {
            WithdrawnMemberPurge.Result result = purge.purgeDue();
            if (!result.purged().isEmpty() || !result.failed().isEmpty()) {
                log.info(
                        "withdrawn member purge. purged={} memberIds={} failed={} failedMemberIds={}",
                        result.purged().size(),
                        result.purged(),
                        result.failed().size(),
                        result.failed());
            }
        } catch (RuntimeException e) {
            log.warn(
                    "withdrawn member purge failed; will retry next run. cause={}",
                    e.getClass().getSimpleName());
        }
    }
}
