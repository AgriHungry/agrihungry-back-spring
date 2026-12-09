package com.agrihungry.challenge.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.challenge.config.CheckinPhotoStorage.Backing;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.ImageUrlResolver;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 인증 사진 저장소 선택 규칙(기동 시 한 번). */
class CheckinPhotoStorageTest {

    private final PostImageStorage post = mock(PostImageStorage.class);
    private final ImageStorage image = mock(ImageStorage.class);

    private CheckinPhotoStorage storage(boolean postOn, boolean imageOn, String delivery, String publicPrefix) {
        when(post.configured()).thenReturn(postOn);
        when(image.configured()).thenReturn(imageOn);
        return new CheckinPhotoStorage(
                post,
                image,
                new ImageDeliveryProperties(delivery),
                new ImageUrlResolver(new CommunityProperties(List.of(), publicPrefix)));
    }

    @Test
    @DisplayName("PostImageStorage가 설정돼 있으면 항상 그것을 쓴다(이미지 저장소 구성과 무관)")
    void postImageWins() {
        assertThat(storage(true, true, "https://api.example.test", null).backing())
                .isEqualTo(Backing.POST_IMAGE);
        assertThat(storage(true, true, null, "https://img.example.test").backing())
                .isEqualTo(Backing.POST_IMAGE);
        assertThat(storage(true, false, null, null).cleanupStorage()).isEqualTo("PRIVATE");
    }

    @Test
    @DisplayName("PostImageStorage가 없고 ImageStorage가 설정됨 + 앱 전달 켜짐 + 공개 접두어 없음이면 ImageStorage(대기열 PUBLIC)")
    void privateDeliveryUsesImageStorage() {
        CheckinPhotoStorage storage = storage(false, true, "https://api.example.test", null);

        assertThat(storage.backing()).isEqualTo(Backing.IMAGE);
        assertThat(storage.cleanupStorage()).isEqualTo("PUBLIC");
        assertThat(storage.configured()).isTrue();
        storage.put("challenge-checkins/1/a.jpg", new byte[] {1}, "image/jpeg");
        org.mockito.Mockito.verify(image).put("challenge-checkins/1/a.jpg", new byte[] {1}, "image/jpeg");
        storage.delete("challenge-checkins/1/a.jpg");
        org.mockito.Mockito.verify(image).delete("challenge-checkins/1/a.jpg");
    }

    @Test
    @DisplayName("공개 접두어로 읽히는 구성이거나 앱 전달이 꺼져 있거나 이미지 저장소가 꺼져 있으면 쓰지 않는다(업로드 503)")
    void otherwiseNone() {
        for (CheckinPhotoStorage storage : List.of(
                storage(false, true, null, "https://img.example.test"),
                storage(false, true, null, null),
                storage(false, false, "https://api.example.test", null),
                storage(false, false, null, null))) {
            assertThat(storage.backing()).isEqualTo(Backing.NONE);
            assertThat(storage.configured()).isFalse();
            assertThat(storage.open("challenge-checkins/1/a.jpg")).isEmpty();
        }
    }
}
