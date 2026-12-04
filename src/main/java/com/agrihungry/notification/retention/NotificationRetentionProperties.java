package com.agrihungry.notification.retention;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 알림 보관 기간 정리 설정({@code app.notification.retention.*}). 켜기 여부({@code enabled})는 {@link NotificationRetentionGate}가 엄격하게 해석하므로
 * 여기에는 두지 않는다. 값은 꺼져 있어도 기동 시 검증한다.
 *
 * @param retention 보관 기간. 기본 90일(2026-12-04 요청자 결정의 <b>개발 기준</b>). 운영 보관 기간은 D25와 함께 별도로 확인한다. 생성 시각이 {@code 지금 -
 *     retention}보다 이른 알림(같은 시각 제외)을 지운다
 * @param interval 정리 실행 간격(이전 실행이 끝난 뒤부터). 첫 실행도 기동 후 이 간격 뒤다
 * @param batchSize 한 묶음(자동 커밋 DELETE 한 번)에 지우는 최대 행 수. 잠금 범위와 트랜잭션 크기를 작게 유지한다
 * @param maxBatchesPerRun 한 번 실행할 때 최대 묶음 수. 남은 행은 다음 실행에서 이어서 지운다(공유 스케줄러 스레드를 오래 잡지 않도록)
 */
@ConfigurationProperties(prefix = "app.notification.retention")
public record NotificationRetentionProperties(
        @DefaultValue("P90D") Duration retention,
        @DefaultValue("PT1H") Duration interval,
        @DefaultValue("500") int batchSize,
        @DefaultValue("20") int maxBatchesPerRun) {

    static final Duration MIN_RETENTION = Duration.ofDays(1);
    static final Duration MIN_INTERVAL = Duration.ofMinutes(1);
    static final int MAX_BATCH_SIZE = 1_000;
    static final int MAX_BATCHES_PER_RUN = 1_000;

    public NotificationRetentionProperties {
        if (retention == null || retention.compareTo(MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("app.notification.retention.retention은 1일 이상이어야 합니다.");
        }
        if (interval == null || interval.compareTo(MIN_INTERVAL) < 0) {
            throw new IllegalArgumentException("app.notification.retention.interval은 1분 이상이어야 합니다.");
        }
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "app.notification.retention.batch-size는 1~" + MAX_BATCH_SIZE + "이어야 합니다.");
        }
        if (maxBatchesPerRun < 1 || maxBatchesPerRun > MAX_BATCHES_PER_RUN) {
            throw new IllegalArgumentException(
                    "app.notification.retention.max-batches-per-run은 1~" + MAX_BATCHES_PER_RUN + "이어야 합니다.");
        }
    }
}
