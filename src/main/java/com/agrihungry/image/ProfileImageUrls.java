package com.agrihungry.image;

import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.config.ImageUrlResolver;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 프로필 이미지 URL과 객체 키의 대응(SCRUM-32).
 *
 * <ul>
 *   <li>앱 전달이 꺼져 있으면 기존 동작: 업로드는 공개 접두어 + 키, 읽기는 저장된 {@code profile_image_url} 그대로.
 *   <li>켜져 있으면 서비스 소유 키({@code profile-images/{memberId}/{UUID}.{ext}})가 있는 행은 저장된 URL(과거 공개 접두어 포함)과 무관하게
 *       {@code {base}/api/v1/profile-images/{memberId}/{UUID}.{ext}}로 읽는다. DB를 고치지 않는다. 키가 없거나 형식이 다른 행의 URL은 서비스 객체인지 알 수 없으므로
 *       그대로 둔다.
 * </ul>
 */
@Component
public class ProfileImageUrls {

    public static final String PATH = "/api/v1/profile-images/";

    private static final String KEY_PREFIX = "profile-images/";
    private static final Pattern FILE_NAME =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(?:jpg|png|webp)");

    private final ImageDeliveryProperties delivery;
    private final ImageUrlResolver publicUrls;

    public ProfileImageUrls(ImageDeliveryProperties delivery, CommunityProperties community) {
        if (delivery.enabled() && community.imageBaseUrl() != null) {
            throw new IllegalStateException(
                    "app.image-delivery.base-url(비공개 버킷 앱 전달)과 app.community.image-base-url(공개 접두어)은 함께 설정할 수 없습니다.");
        }
        this.delivery = delivery;
        this.publicUrls = new ImageUrlResolver(community);
    }

    /** 이 회원의 프로필 객체 키 접두어. */
    public static String ownedPrefix(long memberId) {
        return KEY_PREFIX + memberId + "/";
    }

    /** 새로 업로드한 키의 URL. 만들 수 없으면 {@code null}. */
    public String forUpload(long memberId, String key) {
        return delivery.enabled() ? deliveryUrl(memberId, key).orElse(null) : publicUrls.url(key);
    }

    /** 응답에 내릴 URL. */
    public String read(long memberId, String key, String storedUrl) {
        return delivery.enabled() ? deliveryUrl(memberId, key).orElse(storedUrl) : storedUrl;
    }

    /** 앱 전달 경로의 파일명을 객체 키로 바꾼다. 전달이 꺼져 있거나 서비스가 만드는 파일명 형식이 아니면 빈 값이다. */
    public Optional<String> deliverableKey(long memberId, String fileName) {
        if (!delivery.enabled() || !FILE_NAME.matcher(fileName).matches()) {
            return Optional.empty();
        }
        return Optional.of(ownedPrefix(memberId) + fileName);
    }

    private Optional<String> deliveryUrl(long memberId, String key) {
        String prefix = ownedPrefix(memberId);
        if (key == null || !key.startsWith(prefix)) {
            return Optional.empty();
        }
        String fileName = key.substring(prefix.length());
        return FILE_NAME.matcher(fileName).matches()
                ? Optional.of(delivery.baseUrl() + PATH + memberId + "/" + fileName)
                : Optional.empty();
    }
}
