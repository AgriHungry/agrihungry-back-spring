package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.agrihungry.post.config.CommunityProperties;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

/** M-3 실패 경로 중 DB가 필요 없는 부분(공개 URL 미설정·저장소 쓰기 실패). */
class ProfileImageServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1};

    private final ProfileJdbcRepository profiles = mock(ProfileJdbcRepository.class);
    private final ImageStorage storage = mock(ImageStorage.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ProfileImageCleanup cleanup = mock(ProfileImageCleanup.class);
    private final ImageUploadValidator validator =
            new ImageUploadValidator(new ImageProperties(1_000L, null, null, null));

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

    private ProfileImageService service(String baseUrl) {
        ProfileImageUrls urls =
                new ProfileImageUrls(new ImageDeliveryProperties(null), new CommunityProperties(List.of(), baseUrl));
        return new ProfileImageService(profiles, validator, storage, cleanup, urls, tx, Clock.systemUTC());
    }

    private static MockMultipartFile png() {
        return new MockMultipartFile("file", "a.png", "image/png", PNG);
    }
}
