package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator;
import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.config.ImageProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.member.repository.ProfileJdbcRepository;
import com.agrihungry.member.repository.ProfileJdbcRepository.ProfileImageLock;
import com.agrihungry.post.config.CommunityProperties;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** M-3·M-4 중 DB가 필요 없는 부분(공개 URL 미설정·저장소 쓰기 실패, 이전 객체 삭제 기록과 트랜잭션 경계). */
class ProfileImageServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1};

    private final ProfileJdbcRepository profiles = mock(ProfileJdbcRepository.class);
    private final ImageStorage storage = mock(ImageStorage.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ProfileImageCleanup cleanup = mock(ProfileImageCleanup.class);
    private final ImageUploadValidator validator =
            new ImageUploadValidator(new ImageProperties(1_000L, null, null, null));
    /** 트랜잭션 시작·커밋과 정리 호출의 순서. */
    private final List<String> events = new ArrayList<>();

    @Test
    @DisplayName("공개 URL 접두어가 없으면 저장소 호출 전에 503 IMAGE_STORAGE_UNAVAILABLE이다(200 null을 내리지 않는다)")
    void missingBaseUrlFailsBeforePut() {
        when(profiles.isActive(anyLong())).thenReturn(true);
        ProfileImageService service = service(null);

        assertThatThrownBy(() -> service.replace(1L, png()))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IMAGE_STORAGE_UNAVAILABLE));

        verifyNoInteractions(storage, tx);
        verify(profiles, never()).lockProfileImage(anyLong());
    }

    @Test
    @DisplayName("저장소 쓰기 실패는 503 IMAGE_STORAGE_UNAVAILABLE이고 트랜잭션을 시작하지 않는다")
    void storageFailureIs503() {
        when(profiles.isActive(anyLong())).thenReturn(true);
        doThrow(new ImageStorageException("boom")).when(storage).put(anyString(), any(), anyString());
        ProfileImageService service = service("https://img.example.test");

        assertThatThrownBy(() -> service.replace(1L, png()))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IMAGE_STORAGE_UNAVAILABLE));

        verifyNoInteractions(tx);
    }

    @Test
    @DisplayName("파일 검증이 활성 확인·저장소보다 먼저다")
    void validationFirst() {
        ProfileImageService service = service("https://img.example.test");

        assertThatThrownBy(() -> service.replace(1L, new MockMultipartFile("file", new byte[0])))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_IMAGE));

        verifyNoInteractions(profiles, storage, tx);
    }

    @Test
    @DisplayName("M-3: 이전 키 삭제 기록은 갱신과 같은 트랜잭션 안, 즉시 삭제는 커밋 뒤다")
    void replaceRecordsInsideTransaction() {
        activeWithImage("profile-images/1/old.png");
        runTransaction(null);

        service("https://img.example.test").replace(1L, png());

        assertThat(events).containsExactly("begin", "update", "record profile-images/1/old.png", "commit", "deleteNow");
        verify(storage, never()).delete(anyString());
    }

    @Test
    @DisplayName("M-4: 해제와 삭제 기록이 같은 트랜잭션이고 커밋 뒤에 즉시 삭제한다")
    void detachRecordsInsideTransaction() {
        activeWithImage("profile-images/1/old.png");
        runTransaction(null);

        service("https://img.example.test").detach(1L);

        assertThat(events).containsExactly("begin", "update", "record profile-images/1/old.png", "commit", "deleteNow");
    }

    @Test
    @DisplayName("삭제 기록이 실패하면 교체는 롤백이다: 새 객체만 보상 삭제하고 이전 객체는 지우지 않는다")
    void recordFailureRollsBack() {
        activeWithImage("profile-images/1/old.png");
        runTransaction(null);
        doThrow(new IllegalStateException("insert failed")).when(cleanup).record(anyLong(), anyString());

        assertThatThrownBy(() -> service("https://img.example.test").replace(1L, png()))
                .hasMessage("insert failed");

        ArgumentCaptor<String> uploaded = ArgumentCaptor.forClass(String.class);
        verify(storage).put(uploaded.capture(), any(), anyString());
        verify(storage).delete(uploaded.getValue());
        verify(storage, never()).delete("profile-images/1/old.png");
        verify(cleanup, never()).deleteNow(any());
    }

    @Test
    @DisplayName("커밋 결과가 불명확하면 어떤 객체도 바로 지우지 않는다(커밋됐다면 남은 기록을 작업자가 처리한다)")
    void unknownCommitDeletesNothing() {
        activeWithImage("profile-images/1/old.png");
        runTransaction(new TransactionSystemException("commit failed"));

        assertThatThrownBy(() -> service("https://img.example.test").replace(1L, png()))
                .isInstanceOf(TransactionSystemException.class);

        verify(storage, never()).delete(anyString());
        verify(cleanup, never()).deleteNow(any());
    }

    private void activeWithImage(String key) {
        when(profiles.isActive(1L)).thenReturn(true);
        when(profiles.lockProfileImage(1L))
                .thenReturn(Optional.of(new ProfileImageLock("ACTIVE", key, "https://img.example.test/" + key)));
        doAnswer(call -> events.add("update")).when(profiles).updateProfileImage(anyLong(), any(), any(), any());
        when(cleanup.record(anyLong(), anyString())).thenAnswer(call -> {
            events.add("record " + call.getArgument(1));
            return call.getArgument(1);
        });
        doAnswer(call -> events.add("deleteNow")).when(cleanup).deleteNow(any());
    }

    /** 본문을 실행한 뒤 커밋한다. {@code commitFailure}가 있으면 본문을 마친 뒤 그 예외를 던진다. */
    private void runTransaction(RuntimeException commitFailure) {
        when(tx.execute(any())).thenAnswer(call -> {
            events.add("begin");
            Object result =
                    call.<TransactionCallback<Object>>getArgument(0).doInTransaction(mock(TransactionStatus.class));
            if (commitFailure != null) {
                throw commitFailure;
            }
            events.add("commit");
            return result;
        });
    }

    private ProfileImageService service(String baseUrl) {
        ProfileImageUrls urls =
                new ProfileImageUrls(new ImageDeliveryProperties(null), new CommunityProperties(List.of(), baseUrl));
        return new ProfileImageService(profiles, validator, storage, urls, tx, Clock.systemUTC(), cleanup);
    }

    private static MockMultipartFile png() {
        return new MockMultipartFile("file", "a.png", "image/png", PNG);
    }
}
