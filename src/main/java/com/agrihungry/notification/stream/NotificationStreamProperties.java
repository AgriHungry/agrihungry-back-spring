package com.agrihungry.notification.stream;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * N-5 SSE의 시간·자원 상한.
 *
 * @param heartbeat 마지막 쓰기 뒤 이 시간이 지나면 comment를 보낸다. 끊어진 연결도 이 쓰기에서 드러난다
 * @param revalidate 열린 연결의 인증 상태(Redis 세션·회원)를 다시 확인하는 간격
 * @param staleAfter 인증 확인이 이 시간 동안 한 번도 성공하지 못하면 닫는다(저장소가 오류 없이 멈춘 경우)
 * @param tick 만료·정지·예정 작업을 살피는 간격
 * @param maxConnections 인스턴스 전체 동시 연결 상한
 * @param maxPerMember 회원당 동시 연결 상한
 * @param workers 인증 확인과 전송을 맡는 고정 스레드 수(타이머 스레드 1개는 별도)
 */
@Validated
@ConfigurationProperties(prefix = "app.notification.stream")
public record NotificationStreamProperties(
        @DefaultValue("15s") @NotNull Duration heartbeat,
        @DefaultValue("5s") @NotNull Duration revalidate,
        @DefaultValue("15s") @NotNull Duration staleAfter,
        @DefaultValue("1s") @NotNull Duration tick,
        @DefaultValue("200") @Min(1) int maxConnections,
        @DefaultValue("5") @Min(1) int maxPerMember,
        @DefaultValue("4") @Min(1) int workers) {

    @AssertTrue(message = "app.notification.stream: 시간 값은 1ms 이상이고 stale-after는 revalidate + tick보다 커야 합니다.")
    public boolean isTimingValid() {
        if (heartbeat == null || revalidate == null || staleAfter == null || tick == null) {
            return true; // @NotNull이 보고한다.
        }
        return heartbeat.toMillis() > 0
                && revalidate.toMillis() > 0
                && tick.toMillis() > 0
                && staleAfter.compareTo(revalidate.plus(tick)) > 0;
    }
}
