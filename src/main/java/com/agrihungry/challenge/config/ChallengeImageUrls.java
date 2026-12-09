package com.agrihungry.challenge.config;

import com.agrihungry.image.ImageFormat;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.image.config.PostImageProperties;
import com.agrihungry.post.config.ImageUrlResolver;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 챌린지 이미지의 객체 키와 URL(SCRUM-112).
 *
 * <ul>
 *   <li><b>대표 이미지</b>(공개, {@code ImageStorage}): 키 {@code challenge-images/{UUID}.{ext}}. 앱 전달({@code app.image-delivery.base-url})이 켜져
 *       있으면 {@code {base}/api/v1/challenge-images/{challengeId}/{UUID}.{ext}}, 아니면 공개 접두어({@code app.community.image-base-url}) + 키다. 둘 다 없으면
 *       URL을 만들 수 없어 등록 때 저장 전에 503 {@code IMAGE_STORAGE_UNAVAILABLE}이다.
 *   <li><b>인증 사진</b>(본인 전용, {@link CheckinPhotoStorage}가 고른 비공개 저장소): 키 {@code challenge-checkins/{participationId}/{UUID}.jpg}. URL은
 *       {@code {app.post-image.public-base-url 또는 app.image-delivery.base-url}/api/v1/challenges/{challengeId}/checkins/{checkinId}/image}이며 Bearer가 필요한 본인 경로다.
 * </ul>
 */
@Component
public class ChallengeImageUrls {

    public static final String COVER_KEY_PREFIX = "challenge-images/";
    public static final String CHECKIN_KEY_PREFIX = "challenge-checkins/";
    public static final String COVER_PATH = "/api/v1/challenge-images/";

    private static final Pattern COVER_FILE_NAME =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(?:jpg|png|webp)");

    private final ImageDeliveryProperties delivery;
    private final ImageUrlResolver publicUrls;
    private final String apiBaseUrl;

    public ChallengeImageUrls(
            ImageDeliveryProperties delivery, ImageUrlResolver publicUrls, PostImageProperties postImages) {
        this.delivery = delivery;
        this.publicUrls = publicUrls;
        // 게시글 이미지 저장소가 없으면(비공개 전달 구성의 ImageStorage에 인증 사진을 두는 경우) 앱 전달 origin이 API origin이다.
        this.apiBaseUrl = postImages.publicBaseUrl() != null ? postImages.publicBaseUrl() : delivery.baseUrl();
    }

    public String newCoverKey(ImageFormat format) {
        return COVER_KEY_PREFIX + UUID.randomUUID() + "." + format.extension();
    }

    /** 대표 이미지의 URL을 만들 수 있는지(공개 접두어 또는 앱 전달). */
    public boolean coverAvailable() {
        return delivery.enabled() || publicUrls.url(COVER_KEY_PREFIX + "x") != null;
    }

    /** 응답에 내릴 대표 이미지 URL. 키가 없거나 만들 수 없으면 {@code null}. */
    public String coverUrl(long challengeId, String key) {
        if (key == null) {
            return null;
        }
        if (delivery.enabled()) {
            return key.startsWith(COVER_KEY_PREFIX)
                            && COVER_FILE_NAME.matcher(fileName(key)).matches()
                    ? delivery.baseUrl() + COVER_PATH + challengeId + "/" + fileName(key)
                    : null;
        }
        return publicUrls.url(key);
    }

    /** 앱 전달 경로의 파일명을 대표 이미지 키로 바꾼다. 전달이 꺼져 있거나 서비스가 만드는 파일명 형식이 아니면 빈 값이다. */
    public Optional<String> deliverableCoverKey(String fileName) {
        if (!delivery.enabled() || !COVER_FILE_NAME.matcher(fileName).matches()) {
            return Optional.empty();
        }
        return Optional.of(COVER_KEY_PREFIX + fileName);
    }

    public String newCheckinKey(long participationId) {
        return CHECKIN_KEY_PREFIX + participationId + "/" + UUID.randomUUID() + ".jpg";
    }

    /** 인증 사진 URL(본인 경로)을 만들 수 있는지. 비공개 저장소를 켜면 항상 있다. */
    public boolean checkinPhotoAvailable() {
        return apiBaseUrl != null;
    }

    public String checkinPhotoUrl(long challengeId, long checkinId, String key) {
        if (key == null || apiBaseUrl == null) {
            return null;
        }
        return apiBaseUrl + "/api/v1/challenges/" + challengeId + "/checkins/" + checkinId + "/image";
    }

    private static String fileName(String key) {
        return key.substring(key.lastIndexOf('/') + 1);
    }
}
