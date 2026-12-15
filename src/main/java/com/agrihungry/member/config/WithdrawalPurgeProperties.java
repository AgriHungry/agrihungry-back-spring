package com.agrihungry.member.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 탈퇴 회원 개인정보 정리 설정({@code app.member.withdrawal-purge.*}). 켜기 여부({@code enabled}, 기본 꺼짐)와 실행 시각({@code cron})은 빈의 조건과
 * {@code @Scheduled}가 직접 읽는다. 여기의 값은 꺼져 있어도 기동 시 검증한다.
 *
 * @param retention 탈퇴 뒤 보관 기간. 기본 30일(2026-12-15 요청자 결정). 1일 이상
 * @param batchSize 한 번 실행할 때 처리하는 회원 수의 상한
 */
@ConfigurationProperties(prefix = "app.member.withdrawal-purge")
public record WithdrawalPurgeProperties(
        @DefaultValue("P30D") Duration retention,
        @DefaultValue("500") int batchSize) {

    static final Duration MIN_RETENTION = Duration.ofDays(1);
    static final int MAX_BATCH_SIZE = 5_000;

    public WithdrawalPurgeProperties {
        if (retention == null || retention.compareTo(MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("app.member.withdrawal-purge.retention은 1일 이상이어야 합니다.");
        }
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "app.member.withdrawal-purge.batch-size는 1~" + MAX_BATCH_SIZE + "이어야 합니다.");
        }
    }
}
