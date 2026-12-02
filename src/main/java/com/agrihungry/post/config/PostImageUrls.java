package com.agrihungry.post.config;

import com.agrihungry.image.config.PostImageProperties;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import org.springframework.stereotype.Component;

/**
 * 게시글 이미지 URL.
 *
 * <ul>
 *   <li>{@code LEGACY_PUBLIC} 행: 기존 {@link ImageUrlResolver}(공개 접두어 + object_key) 동작 그대로.
 *   <li>{@code PRIVATE} 행: 비공개 버킷 객체는 직접 노출하지 않는다. 첨부는 공개 읽기 경로 {@code /api/v1/post-images/{id}/content}, 임시 업로드는 소유자
 *       미리보기 경로 {@code /api/v1/post-images/{id}/preview}. 접두어는 설정한 API origin({@code app.post-image.public-base-url})이며 비어 있으면
 *       {@code null}이다.
 * </ul>
 */
@Component
public class PostImageUrls {

    static final String PATH = "/api/v1/post-images/";

    private final ImageUrlResolver legacy;
    private final String apiBaseUrl;

    public PostImageUrls(ImageUrlResolver legacy, PostImageProperties properties) {
        this.legacy = legacy;
        this.apiBaseUrl = properties.publicBaseUrl();
    }

    public String url(long imageId, String storage, String objectKey) {
        return ImageRow.PRIVATE.equals(storage) ? contentUrl(imageId) : legacy.url(objectKey);
    }

    public String contentUrl(long imageId) {
        return apiBaseUrl == null ? null : apiBaseUrl + PATH + imageId + "/content";
    }

    public String previewUrl(long imageId) {
        return apiBaseUrl == null ? null : apiBaseUrl + PATH + imageId + "/preview";
    }

    /** API origin이 설정되어 있어 비공개 이미지 URL을 만들 수 있는지. */
    public boolean available() {
        return apiBaseUrl != null;
    }
}
