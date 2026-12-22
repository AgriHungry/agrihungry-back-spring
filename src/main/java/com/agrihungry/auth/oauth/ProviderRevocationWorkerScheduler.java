package com.agrihungry.auth.oauth;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * {@link ProviderRevocationWorker}를 주기적으로 실행한다. {@link ProviderRevocationWorkerConfig}가 작업자를 켰을 때만 만든다. 간격은 ISO-8601 기간이다. 스케줄러
 * 스레드를 다른 정리 작업과 함께 쓰므로 한 실행의 행 수를 제한한다.
 */
@Slf4j
@RequiredArgsConstructor
public class ProviderRevocationWorkerScheduler {

    private final ProviderRevocationWorker worker;
    private final int maxBatch;

    @Scheduled(
            fixedDelayString = "${app.oauth.revocation.worker.interval:PT1M}",
            initialDelayString = "${app.oauth.revocation.worker.interval:PT1M}")
    void run() {
        try {
            int claimed = worker.processDue(maxBatch);
            if (claimed > 0) {
                log.info("provider revocation worker run. claimedRows={}", claimed);
            }
        } catch (RuntimeException e) {
            log.warn(
                    "provider revocation worker failed; will retry next run. cause={}",
                    e.getClass().getSimpleName());
        }
    }
}
