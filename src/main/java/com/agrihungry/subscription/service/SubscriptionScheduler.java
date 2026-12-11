package com.agrihungry.subscription.service;

import com.agrihungry.global.config.ConditionalOnServiceInstance;
import com.agrihungry.subscription.config.SubscriptionProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link SubscriptionCycle}을 주기적으로 실행한다. 구독이 켜진 서비스 인스턴스에서만 만들고, 스케줄링은 {@code SchedulingConfig}가 켠다. 스케줄러 스레드를 다른 정리 작업과 함께 쓰므로
 * 한 실행의 행 수를 제한한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnServiceInstance
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
@ConditionalOnProperty(
        name = SubscriptionProperties.SCHEDULER_ENABLED_PROPERTY,
        havingValue = "true",
        matchIfMissing = true)
public class SubscriptionScheduler {

    private final SubscriptionCycle cycle;

    @Scheduled(
            fixedDelayString = "${app.subscription.scheduler.interval:PT1M}",
            initialDelayString = "${app.subscription.scheduler.interval:PT1M}")
    void run() {
        try {
            cycle.runOnce();
        } catch (RuntimeException e) {
            log.warn(
                    "subscription cycle failed; will retry next run. cause={}",
                    e.getClass().getSimpleName());
        }
    }
}
