package com.agrihungry.challenge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.challenge.config.CheckinPhotoStorage;
import com.agrihungry.challenge.mapper.ChallengeImageCleanupMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 챌린지 이미지 정리 작업이 설정되지 않은 저장소의 항목을 가져가지 않는 규칙(DB 없이). SQL은 {@code ChallengeApiIntegrationTest}가 실제 DB로 검증한다. */
class ChallengeImageCleanupTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneId.of("Asia/Seoul"));

    private final ChallengeImageCleanupMapper queue = mock(ChallengeImageCleanupMapper.class);
    private final ChallengeMapper challenges = mock(ChallengeMapper.class);
    private final ImageStorage publicStorage = mock(ImageStorage.class);
    private final PostImageStorage privateStorage = mock(PostImageStorage.class);
    private final CheckinPhotoStorage checkinPhotos = mock(CheckinPhotoStorage.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ChallengeImageCleanup cleanup =
            new ChallengeImageCleanup(queue, challenges, publicStorage, privateStorage, checkinPhotos, tx, CLOCK);

    private void transactionsRun() {
        when(tx.execute(any()))
                .thenAnswer(call -> call.<TransactionCallback<Object>>getArgument(0)
                        .doInTransaction(mock(TransactionStatus.class)));
    }

    @Test
    @DisplayName("두 저장소가 모두 꺼져 있으면 항목을 가져가지 않는다(DB도 건드리지 않는다)")
    void nothingConfigured() {
        when(publicStorage.configured()).thenReturn(false);
        when(privateStorage.configured()).thenReturn(false);

        assertThat(cleanup.processDue(20)).isZero();

        verifyNoInteractions(queue, tx);
    }

    @Test
    @DisplayName("저장소마다 따로 판단한다: 공개만 켜져 있으면 PUBLIC 항목만, 비공개만 켜져 있으면 PRIVATE 항목만 가져간다")
    void eachStorageJudgedSeparately() {
        transactionsRun();
        when(queue.lockNextDue(any(), anyList())).thenReturn(Optional.empty());

        when(publicStorage.configured()).thenReturn(true);
        when(privateStorage.configured()).thenReturn(false);
        cleanup.processDue(20);
        verify(queue).lockNextDue(any(), eq(List.of("PUBLIC")));

        when(publicStorage.configured()).thenReturn(false);
        when(privateStorage.configured()).thenReturn(true);
        cleanup.processDue(20);
        verify(queue).lockNextDue(any(), eq(List.of("PRIVATE")));

        when(publicStorage.configured()).thenReturn(true);
        when(privateStorage.configured()).thenReturn(true);
        cleanup.processDue(20);
        verify(queue).lockNextDue(any(), eq(List.of("PUBLIC", "PRIVATE")));
        verify(queue, never()).claim(org.mockito.ArgumentMatchers.anyLong(), any());
    }
}
