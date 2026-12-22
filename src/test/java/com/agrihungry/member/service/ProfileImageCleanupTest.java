package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.UnconfiguredImageStorage;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper.Entry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 이전 프로필 이미지 객체 정리의 기록·임대·재시도 규칙(DB 없이). SQL과 실제 트랜잭션은 {@code ProfileImageApiIntegrationTest}가 검증한다. */
class ProfileImageCleanupTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
    private static final String KEY = "profile-images/1/old.png";

    private final ProfileImageCleanupMapper queue = mock(ProfileImageCleanupMapper.class);
    private final ImageStorage storage = mock(ImageStorage.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ProfileImageCleanup cleanup = new ProfileImageCleanup(queue, storage, tx, CLOCK);
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(storage.configured()).thenReturn(true);
        when(tx.execute(any())).thenAnswer(call -> {
            events.add("begin");
            Object result =
                    call.<TransactionCallback<Object>>getArgument(0).doInTransaction(mock(TransactionStatus.class));
            events.add("commit");
            return result;
        });
        doAnswer(call -> events.add("claim")).when(queue).claim(anyLong(), any());
        doAnswer(call -> events.add("delete object")).when(storage).delete(anyString());
        doAnswer(call -> events.add("delete row")).when(queue).delete(anyLong());
    }

    @Test
    @DisplayName("기록: 이 회원 접두어의 키만 넣는다. 키가 없거나 다른 회원 접두어면 넣지 않는다")
    void recordsOwnedKeysOnly() {
        assertThat(cleanup.record(1L, KEY)).isEqualTo(KEY);
        assertThat(cleanup.record(1L, null)).isNull();
        assertThat(cleanup.record(1L, "profile-images/10/other.png")).isNull();
        assertThat(cleanup.record(1L, "post-images/a.png")).isNull();

        verify(queue).enqueue(1L, KEY, NOW);
        verify(queue, times(1)).enqueue(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("즉시 삭제: 임대를 커밋한 뒤 트랜잭션 밖에서 객체를 지우고, 앞뒤의 DB 호출은 각자 짧은 트랜잭션이다")
    void deleteNowClaimsThenDeletes() {
        when(queue.lockDue(KEY, NOW)).thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)));

        cleanup.deleteNow(KEY);

        assertThat(events)
                .containsExactly(
                        "begin",
                        "claim",
                        "commit",
                        "begin",
                        "commit",
                        "delete object",
                        "begin",
                        "delete row",
                        "commit");
        verify(queue).claim(7L, NOW.plus(ProfileImageCleanup.LEASE));
    }

    @Test
    @DisplayName("즉시 삭제: 다른 작업자가 이미 가져갔으면 저장소를 호출하지 않는다. 키가 없으면 아무것도 하지 않는다")
    void deleteNowSkipsWhenNotClaimable() {
        when(queue.lockDue(KEY, NOW)).thenReturn(Optional.empty());

        cleanup.deleteNow(null);
        cleanup.deleteNow(KEY);

        verify(storage, never()).delete(anyString());
        verify(tx, times(1)).execute(any());
    }

    @Test
    @DisplayName("저장소가 미설정이면 기록을 가져가지 않고 그대로 둔다")
    void unconfiguredStorageKeepsRecords() {
        ProfileImageCleanup disabled = new ProfileImageCleanup(queue, new UnconfiguredImageStorage(), tx, CLOCK);

        disabled.deleteNow(KEY);

        assertThat(disabled.processDue(10)).isZero();
        verifyNoInteractions(queue, tx);
    }

    @Test
    @DisplayName("삭제 실패: 예외를 던지지 않고 예외 종류와 백오프 뒤의 시각을 기록하며 기록을 남긴다")
    void failureIsRecordedForRetry() {
        when(queue.lockDue(KEY, NOW)).thenReturn(Optional.of(new Entry(7L, 1L, KEY, 2)));
        doThrow(new ImageStorageException("secret detail")).when(storage).delete(KEY);

        cleanup.deleteNow(KEY);

        verify(queue).recordFailure(7L, "ImageStorageException", NOW.plusMinutes(8));
        verify(queue, never()).delete(anyLong());
    }

    @Test
    @DisplayName("DB 실패: 임대·실패 기록이 실패해도 요청 흐름에 예외가 나가지 않는다")
    void databaseFailuresDoNotEscapeDeleteNow() {
        when(queue.lockDue(KEY, NOW))
                .thenThrow(new TransientDataAccessResourceException("down"))
                .thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)));
        cleanup.deleteNow(KEY);
        verify(storage, never()).delete(anyString());

        doThrow(new ImageStorageException("boom")).when(storage).delete(KEY);
        doThrow(new TransientDataAccessResourceException("down"))
                .when(queue)
                .recordFailure(anyLong(), anyString(), any());
        cleanup.deleteNow(KEY);
        verify(queue, never()).delete(anyLong());
    }

    @Test
    @DisplayName("참조 확인: 회원이 가리키는 객체와 소유 접두어 밖의 기록은 객체를 지우지 않고 버린다")
    void referencedOrUnownedObjectsAreKept() {
        when(queue.lockNextDue(NOW))
                .thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)))
                .thenReturn(Optional.of(new Entry(8L, 1L, "profile-images/2/other.png", 0)))
                .thenReturn(Optional.empty());
        when(queue.isReferenced(1L, KEY)).thenReturn(true);

        assertThat(cleanup.processDue(10)).isZero();

        verify(storage, never()).delete(anyString());
        verify(queue).delete(7L);
        verify(queue).delete(8L);
    }

    @Test
    @DisplayName("참조 확인이 실패하면 지우지 않고 다시 시도하도록 남긴다")
    void referenceCheckFailureKeepsObject() {
        when(queue.lockNextDue(NOW))
                .thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)))
                .thenReturn(Optional.empty());
        when(queue.isReferenced(1L, KEY)).thenThrow(new TransientDataAccessResourceException("down"));

        assertThat(cleanup.processDue(10)).isZero();

        verify(storage, never()).delete(anyString());
        verify(queue).recordFailure(7L, "TransientDataAccessResourceException", NOW.plusMinutes(2));
    }

    @Test
    @DisplayName("작업: 한 항목의 실패가 다음 항목을 막지 않고, 항목마다 따로 임대한다")
    void processContinuesAfterFailure() {
        String other = "profile-images/2/old.png";
        when(queue.lockNextDue(NOW))
                .thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)))
                .thenReturn(Optional.of(new Entry(8L, 2L, other, 0)))
                .thenReturn(Optional.empty());
        doThrow(new ImageStorageException("boom")).when(storage).delete(KEY);

        assertThat(cleanup.processDue(10)).isEqualTo(1);

        verify(queue).recordFailure(7L, "ImageStorageException", NOW.plusMinutes(2));
        verify(queue).delete(8L);
        verify(queue, times(3)).lockNextDue(NOW);
    }

    @Test
    @DisplayName("작업: 한 번의 실행은 한도까지만 가져간다. 객체 삭제 뒤 기록 제거가 실패해도 삭제로 센다")
    void processHonorsLimit() {
        when(queue.lockNextDue(NOW)).thenReturn(Optional.of(new Entry(7L, 1L, KEY, 0)));
        doThrow(new TransientDataAccessResourceException("down")).when(queue).delete(7L);

        assertThat(cleanup.processDue(3)).isEqualTo(3);

        verify(storage, times(3)).delete(KEY);
        verify(queue, never()).recordFailure(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("백오프: 2^attempts분, 최대 6시간")
    void backoffIsCapped() {
        assertThat(ProfileImageCleanup.backoff(1)).isEqualTo(Duration.ofMinutes(2));
        assertThat(ProfileImageCleanup.backoff(8)).isEqualTo(Duration.ofMinutes(256));
        assertThat(ProfileImageCleanup.backoff(9)).isEqualTo(Duration.ofHours(6));
        assertThat(ProfileImageCleanup.backoff(Integer.MAX_VALUE)).isEqualTo(Duration.ofHours(6));
    }
}
