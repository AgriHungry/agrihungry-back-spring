package com.agrihungry.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.config.ImageProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.member.repository.ProfileJdbcRepository;
import com.agrihungry.member.service.ProfileImageDeliveryService;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.PostImageUrls;
import com.agrihungry.post.repository.PostImageJdbcRepository;
import com.agrihungry.post.repository.PostImageJdbcRepository.ReadableImage;
import com.agrihungry.post.repository.PostJdbcRepository;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import com.agrihungry.post.service.PostImageService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** 공개·소유자 읽기의 허용 판정(DB 없이). 거부되는 요청은 저장소를 건드리지 않아야 한다. SQL과 HTTP는 {@code ImageDeliveryIntegrationTest}. */
class ImageDeliveryBoundaryTest {

    private static final String API = "https://api.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 9, 0);
    private static final long OWNER = 1;

    private final ProfileJdbcRepository profiles = mock(ProfileJdbcRepository.class);
    private final PostImageJdbcRepository images = mock(PostImageJdbcRepository.class);
    private final ImageStorage profileStorage = mock(ImageStorage.class);
    private final PostImageStorage postStorage = mock(PostImageStorage.class);
    private final PublicImageReader reader =
            new PublicImageReader(profileStorage, new ImageProperties(1_000L, null, null, null));

    private ProfileImageDeliveryService profileDelivery(String base) {
        ProfileImageUrls urls =
                new ProfileImageUrls(new ImageDeliveryProperties(base), new CommunityProperties(List.of(), null));
        return new ProfileImageDeliveryService(profiles, urls, reader);
    }

    private PostImageService postImages(String deliveryBase) {
        return new PostImageService(
                mock(PostJdbcRepository.class),
                images,
                mock(ImageUploadValidator.class),
                postStorage,
                mock(PostImageUrls.class),
                reader,
                new ImageDeliveryProperties(deliveryBase),
                mock(TransactionTemplate.class),
                Clock.fixed(Instant.parse("2026-11-20T09:00:00Z"), ZoneOffset.UTC));
    }

    private void row(long id, Long postId, String storage, LocalDateTime expiresAt, boolean postLive) {
        ImageRow image = new ImageRow(
                id,
                postId,
                OWNER,
                "post-images/" + id + ".png",
                storage,
                "image/png",
                3,
                postId == null ? null : 1,
                expiresAt,
                NOW);
        when(images.readable(id)).thenReturn(Optional.of(new ReadableImage(image, postLive)));
    }

    @Test
    @DisplayName("게시글 공개 읽기: 임시(만료 여부 무관)·삭제된 글·없는 ID는 404, 살아 있는 글의 첨부만 허용하며 레거시는 앱 전달일 때만이다")
    void publicPostImageBoundary() {
        row(1, null, "PRIVATE", NOW.plusHours(1), false);
        row(2, null, "PRIVATE", NOW.minusHours(1), false);
        row(3, 10L, "PRIVATE", null, false);
        row(4, 10L, "PRIVATE", null, true);
        row(5, 10L, "LEGACY_PUBLIC", null, true);
        row(6, 10L, "LEGACY_PUBLIC", null, false);

        for (String delivery : new String[] {null, API}) {
            PostImageService service = postImages(delivery);
            for (long id : new long[] {1, 2, 3, 6, 99}) {
                assertNotFound(() -> service.publicImage(id));
            }
            assertThat(service.publicImage(4).id()).isEqualTo(4);
        }
        assertNotFound(() -> postImages(null).publicImage(5));
        assertThat(postImages(API).publicImage(5).id()).isEqualTo(5);
        verifyNoInteractions(postStorage, profileStorage);
    }

    @Test
    @DisplayName("임시 미리보기: 업로더의 만료 전 임시만 열고, 다른 회원·만료 정각·첨부된 이미지는 앱 전달이어도 404다")
    void previewStaysOwnerOnly() {
        row(1, null, "PRIVATE", NOW.plusHours(1), false);
        row(2, null, "PRIVATE", NOW, false);
        row(4, 10L, "PRIVATE", null, true);
        row(5, 10L, "LEGACY_PUBLIC", null, true);
        PostImageService service = postImages(API);

        assertNotFound(() -> service.preview(OWNER + 1, 1));
        assertNotFound(() -> service.preview(OWNER, 2));
        assertNotFound(() -> service.preview(OWNER, 4));
        assertNotFound(() -> service.preview(OWNER, 5));
        verifyNoInteractions(postStorage, profileStorage);
    }

    @Test
    @DisplayName("프로필 전달: 활성 회원의 현재 키와 정확히 같은 파일만 허용하고, 전달이 꺼져 있으면 DB도 보지 않는다")
    void profileBoundary() {
        String key = "profile-images/7/" + FILE;
        when(profiles.activeProfileImageKey(7)).thenReturn(Optional.of(key));
        when(profiles.activeProfileImageKey(8)).thenReturn(Optional.empty());

        assertThat(profileDelivery(API).publicKey(7, FILE)).isEqualTo(key);
        assertNotFound(() -> profileDelivery(API).publicKey(8, FILE));
        assertNotFound(() -> profileDelivery(API).publicKey(7, "11111111-1111-1111-1111-111111111111.png"));
        assertNotFound(() -> profileDelivery(API).publicKey(7, "../8/" + FILE));
        verifyNoInteractions(profileStorage);

        ProfileJdbcRepository untouched = mock(ProfileJdbcRepository.class);
        ProfileImageDeliveryService off = new ProfileImageDeliveryService(
                untouched,
                new ProfileImageUrls(new ImageDeliveryProperties(null), new CommunityProperties(List.of(), null)),
                reader);
        assertNotFound(() -> off.publicKey(7, FILE));
        verifyNoInteractions(untouched);
    }

    private static void assertNotFound(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IMAGE_NOT_FOUND));
    }
}
