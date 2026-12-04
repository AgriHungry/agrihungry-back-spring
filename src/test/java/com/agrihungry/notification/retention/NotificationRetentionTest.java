package com.agrihungry.notification.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.notification.repository.NotificationJdbcRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

/** 보관 기간 정리의 경계 계산·묶음 반복·상한·중복 실행·장애 처리(DB 없음). SQL 경계는 {@code NotificationRetentionIntegrationTest}. */
class NotificationRetentionTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 4, 15, 0, 0, 123_456_000);

    private final NotificationJdbcRepository repository = mock(NotificationJdbcRepository.class);

    private NotificationRetention retention(int batchSize, int maxBatches) {
        return new NotificationRetention(
                repository,
                new NotificationRetentionProperties(Duration.ofDays(90), Duration.ofHours(1), batchSize, maxBatches),
                Clock.fixed(Instant.parse("2026-12-04T06:00:00.123456789Z"), JpaAuditingConfig.KST));
    }

    @Test
    @DisplayName("경계: cutoff = 기준 시각 - 90일(마이크로초 그대로). 서버 시계는 KST·마이크로초로 자른다")
    void cutoffBoundary() {
        assertThat(NotificationRetention.cutoff(NOW, Duration.ofDays(90)))
                .isEqualTo(LocalDateTime.of(2026, 9, 5, 15, 0, 0, 123_456_000));
        when(repository.expiredIds(any(), anyInt())).thenReturn(List.of());
        NotificationRetention.Result result = retention(500, 20).purgeExpired();
        assertThat(result.cutoff()).isEqualTo(LocalDateTime.of(2026, 9, 5, 15, 0, 0, 123_456_000));
        assertThat(result.deleted()).isZero();
        assertThat(result.batches()).isZero();
        assertThat(result.remaining()).isFalse();
        verify(repository, never()).deleteExpired(any(), any());
    }

    @Test
    @DisplayName("묶음: 가득 찬 묶음이면 다음 묶음을 읽고, 덜 찬 묶음에서 멈춘다")
    void batchesUntilPartial() {
        LocalDateTime cutoff = NotificationRetention.cutoff(NOW, Duration.ofDays(90));
        when(repository.expiredIds(cutoff, 2)).thenReturn(List.of(1L, 2L), List.of(3L, 4L), List.of(5L));
        when(repository.deleteExpired(any(), eq(cutoff))).thenReturn(2, 2, 1);

        NotificationRetention.Result result = retention(2, 10).purgeExpired(NOW);

        assertThat(result).isEqualTo(new NotificationRetention.Result(false, cutoff, 5, 3, false));
        verify(repository).deleteExpired(List.of(1L, 2L), cutoff);
        verify(repository).deleteExpired(List.of(5L), cutoff);
        verify(repository, times(3)).expiredIds(cutoff, 2);
    }

    @Test
    @DisplayName("상한: 한 실행의 묶음 수를 넘지 않고 remaining=true로 알린다(다음 실행이 이어서)")
    void stopsAtMaxBatches() {
        when(repository.expiredIds(any(), eq(2))).thenReturn(List.of(1L, 2L));
        when(repository.deleteExpired(any(), any())).thenReturn(2);

        NotificationRetention.Result result = retention(2, 3).purgeExpired(NOW);

        assertThat(result.deleted()).isEqualTo(6);
        assertThat(result.batches()).isEqualTo(3);
        assertThat(result.remaining()).isTrue();
        verify(repository, times(3)).deleteExpired(any(), any());
    }

    @Test
    @DisplayName("다른 실행이 이미 지운 후보(0행)는 오류가 아니다")
    void concurrentlyDeletedCandidatesAreFine() {
        when(repository.expiredIds(any(), eq(2))).thenReturn(List.of(1L, 2L), List.of());
        when(repository.deleteExpired(any(), any())).thenReturn(0);
        NotificationRetention.Result result = retention(2, 10).purgeExpired(NOW);
        assertThat(result.deleted()).isZero();
        assertThat(result.batches()).isEqualTo(1);
        assertThat(result.remaining()).isFalse();
    }

    @Test
    @DisplayName("장애: 중간 묶음 실패는 그대로 전하고(앞 묶음은 이미 커밋) 실행 표시를 풀어 다음 실행이 가능하다")
    void failurePropagatesAndReleasesGuard() {
        when(repository.expiredIds(any(), eq(2))).thenReturn(List.of(1L, 2L));
        when(repository.deleteExpired(any(), any()))
                .thenReturn(2)
                .thenThrow(new CannotAcquireLockException("lock wait timeout"));
        NotificationRetention retention = retention(2, 10);

        assertThatThrownBy(() -> retention.purgeExpired(NOW)).isInstanceOf(CannotAcquireLockException.class);

        when(repository.expiredIds(any(), eq(2))).thenReturn(List.of());
        NotificationRetention.Result next = retention.purgeExpired(NOW);
        assertThat(next.skipped()).isFalse();
        assertThat(next.deleted()).isZero();
    }

    @Test
    @DisplayName("같은 인스턴스에서 실행이 겹치면 나중 실행은 건너뛴다")
    void overlappingRunIsSkipped() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(repository.expiredIds(any(), eq(2))).thenAnswer(invocation -> {
            inside.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        NotificationRetention retention = retention(2, 10);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<NotificationRetention.Result> first = pool.submit(() -> retention.purgeExpired(NOW));
            assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();

            NotificationRetention.Result second = retention.purgeExpired(NOW);
            assertThat(second.skipped()).isTrue();
            assertThat(second.cutoff()).isNull();

            release.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS).skipped()).isFalse();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        verify(repository, times(1)).expiredIds(any(), anyInt());
    }

    @Test
    @DisplayName("스케줄러는 실패를 삼키고 다음 간격에 다시 시도한다")
    void schedulerSwallowsFailure() {
        when(repository.expiredIds(any(), anyInt())).thenThrow(new CannotAcquireLockException("down"));
        NotificationRetentionScheduler scheduler = new NotificationRetentionScheduler(retention(2, 10));
        scheduler.run();
        scheduler.run();
        verify(repository, times(2)).expiredIds(any(), anyInt());
    }
}
