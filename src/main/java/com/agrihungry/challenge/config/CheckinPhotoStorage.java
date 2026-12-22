package com.agrihungry.challenge.config;

import com.agrihungry.challenge.service.ChallengeImageCleanup;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorage.StoredObject;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.post.config.ImageUrlResolver;
import java.io.InputStream;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 챌린지 인증 사진을 넣는 저장소(SCRUM-112). 인증 사진은 본인 전용이라 <b>주소만으로 읽히는 버킷에 두지 않는다</b>. 기동 시 한 번 정한다.
 *
 * <ol>
 *   <li>{@link PostImageStorage}(비공개 게시글 이미지 저장소, {@code app.post-image.storage})가 설정돼 있으면 그것을 쓴다.
 *   <li>아니면 {@link ImageStorage}(프로필·대표 이미지 저장소, {@code app.image.storage})가 설정돼 있고, 그 버킷의 객체가 공개 URL로 직접 노출되지 않는 구성일 때 그것을 쓴다:
 *       앱 경로 전달이 켜져 있고({@code app.image-delivery.base-url}) 공개 접두어가 비어 있다({@code app.community.image-base-url}). 이 구성의 공개 전달은 DB가
 *       가리키는 키(프로필 이미지, 레거시 게시글 이미지, 챌린지 대표 이미지)만 내보내므로 인증 사진 키는 어떤 공개 경로로도 나가지 않는다. 버킷의 공개 접근(r2.dev·custom
 *       domain)이 실제로 꺼져 있는지는 앱이 확인할 수 없다.
 *   <li>둘 다 아니면 업로드는 503 {@code IMAGE_STORAGE_UNAVAILABLE}이다(공개 버킷 구성에서는 {@code ImageStorage}에 넣지 않는다).
 * </ol>
 *
 * 정리 대기열({@code challenge_image_cleanup.storage})의 값은 "어느 저장소 객체인가"다: {@link PostImageStorage}는 {@code PRIVATE}, {@link ImageStorage}는
 * {@code PUBLIC}이다. 이름이 뜻과 어긋나지만(PUBLIC은 저장소 종류이지 객체의 공개 여부가 아니다) 스키마(CHECK)를 바꾸지 않으려는 선택이다. {@link #cleanupStorage()}가 인증 사진이 들어
 * 있는 쪽을 돌려준다. 선택은 기동 때 고정되므로, 운영 중 설정을 바꾸면 이미 올린 사진을 읽지 못한다(이전이 필요하다).
 *
 * <p>DB 트랜잭션 안에서 호출하지 않는다.
 */
@Slf4j
@Component
public class CheckinPhotoStorage {

    /** 선택 결과. */
    public enum Backing {
        POST_IMAGE,
        IMAGE,
        NONE
    }

    private final PostImageStorage postImages;
    private final ImageStorage images;
    private final Backing backing;

    public CheckinPhotoStorage(
            PostImageStorage postImages,
            ImageStorage images,
            ImageDeliveryProperties delivery,
            ImageUrlResolver publicUrls) {
        this.postImages = postImages;
        this.images = images;
        this.backing = choose(postImages.configured(), images.configured(), delivery.enabled(), publicUrls);
        log.info("challenge check-in photo storage: {}", backing);
    }

    private static Backing choose(
            boolean postConfigured, boolean imageConfigured, boolean delivery, ImageUrlResolver publicUrls) {
        if (postConfigured) {
            return Backing.POST_IMAGE;
        }
        boolean notDirectlyPublic = delivery && publicUrls.url(ChallengeImageUrls.CHECKIN_KEY_PREFIX + "x") == null;
        return imageConfigured && notDirectlyPublic ? Backing.IMAGE : Backing.NONE;
    }

    public Backing backing() {
        return backing;
    }

    /** 고른 저장소가 지금 쓸 수 있는지. 고른 저장소가 없으면 {@code false}. */
    public boolean configured() {
        return switch (backing) {
            case POST_IMAGE -> postImages.configured();
            case IMAGE -> images.configured();
            case NONE -> false;
        };
    }

    /** 정리 대기열에 적는 저장소 값. {@link ChallengeImageCleanup#PRIVATE}(게시글 이미지 저장소) 또는 {@link ChallengeImageCleanup#PUBLIC}(이미지 저장소). */
    public String cleanupStorage() {
        return backing == Backing.IMAGE ? ChallengeImageCleanup.PUBLIC : ChallengeImageCleanup.PRIVATE;
    }

    public void put(String key, byte[] bytes, String contentType) {
        switch (backing) {
            case POST_IMAGE -> postImages.put(key, bytes, contentType);
            case IMAGE -> images.put(key, bytes, contentType);
            case NONE -> throw new IllegalStateException("check-in photo storage is not configured");
        }
    }

    /** 호출자가 스트림을 닫는다. */
    public Optional<InputStream> open(String key) {
        return switch (backing) {
            case POST_IMAGE -> postImages.open(key);
            case IMAGE -> images.open(key).map(StoredObject::body);
            case NONE -> Optional.empty();
        };
    }

    public void delete(String key) {
        switch (backing) {
            case POST_IMAGE -> postImages.delete(key);
            case IMAGE -> images.delete(key);
            case NONE -> {}
        }
    }
}
