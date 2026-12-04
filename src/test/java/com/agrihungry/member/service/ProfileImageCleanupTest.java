package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.UnconfiguredImageStorage;
import com.agrihungry.member.repository.ProfileImageCleanupJdbcRepository;
import com.agrihungry.member.repository.ProfileImageCleanupJdbcRepository.PendingDelete;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 프로필 이미지 삭제 기록 처리 중 DB 없이 확인할 수 있는 판정과 스케줄러 배선. 잠금·커밋 동작은 {@code ProfileImageApiIntegrationTest}가 본다. */
class ProfileImageCleanupTest {

    private static final String KEY = "profile-images/7/a.png";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 4, 0, 0);

    private final ProfileImageCleanupJdbcRepository queue = mock(ProfileImageCleanupJdbcRepository.class);
    private final ImageStorage storage = mock(ImageStorage.class);
    private final ProfileImageCleanup cleanup = cleanup(storage);

    @Test
    @DisplayName("서비스 소유가 아닌 키와 null은 기록하지 않는다")
    void onlyOwnedKeysAreRecorded() {
        cleanup.schedule(7L, null);
        cleanup.schedule(7L, "profile-images/8/a.png");
        cleanup.schedule(7L, "post-images/a.png");
        verifyNoInteractions(queue);

        cleanup.schedule(7L, KEY);
        verify(queue).enqueue(7L, KEY, NOW);
    }

    @Test
    @DisplayName("삭제 성공이면 기록을 지운다")
    void successRemovesRecord() {
        when(storage.configured()).thenReturn(true);
        when(queue.lockDueByKey(KEY, NOW)).thenReturn(Optional.of(new PendingDelete(1, 7, KEY, 0)));

        cleanup.deleteNow(KEY);

        verify(queue).claim(1, NOW.plusMinutes(5));
        verify(storage).delete(KEY);
        verify(queue).delete(1);
    }

    @Test
    @DisplayName("삭제 실패는 예외 클래스명과 2^시도분 뒤의 재시도 시각을 남기고 기록을 유지한다(최대 6시간)")
    void failureSchedulesRetry() {
        when(storage.configured()).thenReturn(true);
        doThrow(new ImageStorageException("boom")).when(storage).delete(KEY);
        when(queue.lockDue(NOW, 10))
                .thenReturn(List.of(new PendingDelete(1, 7, KEY, 2), new PendingDelete(2, 7, KEY, 40)));

        assertThat(cleanup.processDue(10)).isZero();

        verify(queue).recordFailure(1, "ImageStorageException", NOW.plusMinutes(8));
        verify(queue).recordFailure(2, "ImageStorageException", NOW.plusHours(6));
        verify(queue, never()).delete(anyLong());
    }

    @Test
    @DisplayName("현재 이미지를 가리키는 기록은 저장소를 부르지 않고 버린다")
    void referencedRecordIsDropped() {
        when(storage.configured()).thenReturn(true);
        when(queue.lockDue(NOW, 10)).thenReturn(List.of(new PendingDelete(1, 7, KEY, 0)));
        when(queue.isCurrentImage(7, KEY)).thenReturn(true);

        assertThat(cleanup.processDue(10)).isZero();

        verify(storage, never()).delete(any());
        verify(queue).delete(1);
        verify(queue, never()).claim(anyLong(), any());
    }

    @Test
    @DisplayName("저장소가 미설정이면 대기열을 읽지도 바꾸지도 않는다")
    void unconfiguredStorageLeavesQueue() {
        ProfileImageCleanup off = cleanup(new UnconfiguredImageStorage());

        off.deleteNow(KEY);
        assertThat(off.processDue(10)).isZero();

        verifyNoInteractions(queue);
    }

    @Test
    @DisplayName("해제가 커밋된 뒤의 즉시 시도는 DB 오류를 호출자에게 전파하지 않는다")
    void deleteNowNeverThrows() {
        when(storage.configured()).thenReturn(true);
        when(queue.lockDueByKey(KEY, NOW)).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatCode(() -> cleanup.deleteNow(KEY)).doesNotThrowAnyException();

        verify(storage, never()).delete(any());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}

    @Test
    @DisplayName("스케줄러는 설정이 없으면 켜져 간격마다 작업을 부르고, app.image.cleanup.enabled=false면 없다")
    void schedulerWiring() {
        ProfileImageCleanup target = mock(ProfileImageCleanup.class);
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(ProfileImageCleanup.class, () -> target)
                .withUserConfiguration(Scheduling.class, ProfileImageCleanupScheduler.class);

        runner.withPropertyValues("app.image.cleanup.interval=PT0.05S").run(context -> {
            assertThat(context).hasSingleBean(ProfileImageCleanupScheduler.class);
            verify(target, timeout(5_000).atLeastOnce()).processDue(100);
        });
        runner.withPropertyValues("app.image.cleanup.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ProfileImageCleanupScheduler.class));
    }

    private ProfileImageCleanup cleanup(ImageStorage target) {
        return new ProfileImageCleanup(
                queue,
                target,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));
    }
}
