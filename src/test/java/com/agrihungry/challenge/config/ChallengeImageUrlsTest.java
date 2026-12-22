package com.agrihungry.challenge.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.image.ImageFormat;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.config.PostImageProperties;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.ImageUrlResolver;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 챌린지 이미지 키·URL 규칙(SCRUM-112): 공개 접두어, 앱 전달, 인증 사진(본인 경로). */
class ChallengeImageUrlsTest {

    private static final String KEY = "challenge-images/123e4567-e89b-42d3-a456-426614174000.png";

    private static ChallengeImageUrls urls(String delivery, String community, String postApi) {
        return new ChallengeImageUrls(
                new ImageDeliveryProperties(delivery),
                new ImageUrlResolver(new CommunityProperties(List.of(), community)),
                new PostImageProperties(null, null, null, postApi, null));
    }

    @Test
    @DisplayName("공개 접두어: 대표 이미지 URL은 접두어 + 키, 앱 전달 경로는 없다")
    void publicPrefix() {
        ChallengeImageUrls urls = urls(null, "https://img.example.test", null);

        assertThat(urls.coverAvailable()).isTrue();
        assertThat(urls.coverUrl(7, KEY)).isEqualTo("https://img.example.test/" + KEY);
        assertThat(urls.coverUrl(7, null)).isNull();
        assertThat(urls.deliverableCoverKey("123e4567-e89b-42d3-a456-426614174000.png"))
                .isEmpty();
    }

    @Test
    @DisplayName("앱 전달: 대표 이미지 URL은 API origin의 challenge-images 경로이고, 서비스가 만든 파일명만 키로 바꾼다")
    void appDelivery() {
        ChallengeImageUrls urls = urls("https://api.example.test", null, null);

        assertThat(urls.coverAvailable()).isTrue();
        assertThat(urls.coverUrl(7, KEY))
                .isEqualTo(
                        "https://api.example.test/api/v1/challenge-images/7/123e4567-e89b-42d3-a456-426614174000.png");
        assertThat(urls.coverUrl(7, "profile-images/1/x.png")).isNull();
        assertThat(urls.deliverableCoverKey("123e4567-e89b-42d3-a456-426614174000.png"))
                .contains(KEY);
        assertThat(urls.deliverableCoverKey("../secret.png")).isEmpty();
        assertThat(urls.deliverableCoverKey("123e4567-e89b-42d3-a456-426614174000.gif"))
                .isEmpty();
    }

    @Test
    @DisplayName("둘 다 없으면 대표 이미지 URL을 만들 수 없다(등록 때 저장 전에 503)")
    void unavailable() {
        ChallengeImageUrls urls = urls(null, null, null);

        assertThat(urls.coverAvailable()).isFalse();
        assertThat(urls.coverUrl(7, KEY)).isNull();
        assertThat(urls.checkinPhotoAvailable()).isFalse();
        assertThat(urls.checkinPhotoUrl(7, 9, "challenge-checkins/1/a.jpg")).isNull();
    }

    @Test
    @DisplayName("새 키는 추측할 수 없는 UUID이고 인증 사진은 참여 ID 아래의 .jpg다. 사진 URL은 본인 경로다")
    void keys() {
        ChallengeImageUrls urls = urls(null, null, "https://api.example.test");

        assertThat(urls.newCoverKey(ImageFormat.WEBP)).matches("challenge-images/[0-9a-f-]{36}\\.webp");
        String first = urls.newCheckinKey(42);
        assertThat(first).matches("challenge-checkins/42/[0-9a-f-]{36}\\.jpg");
        assertThat(urls.newCheckinKey(42)).isNotEqualTo(first);
        assertThat(urls.checkinPhotoUrl(7, 9, first))
                .isEqualTo("https://api.example.test/api/v1/challenges/7/checkins/9/image");
        assertThat(urls.checkinPhotoUrl(7, 9, null)).isNull();
    }
}
