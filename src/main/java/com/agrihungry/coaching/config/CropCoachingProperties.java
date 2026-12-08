package com.agrihungry.coaching.config;

import com.agrihungry.ai.AiImage;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI-2 사진 코칭의 설정({@code app.ai.crop-coaching.*}). 스위치·모델·하루 횟수·프롬프트는 용도 설정({@code app.ai.profiles.crop-coaching})에 있다.
 *
 * @param maxImageBytes 올릴 수 있는 사진의 최대 바이트(같은 값은 허용). {@code app.image.max-bytes}보다 클 수 없다(작은 쪽 적용)
 * @param maxImagePixels 디코드하기 전에 거절하는 픽셀 수(가로×세로) 상한
 * @param maxEdge 모델에 보낼 사진의 긴 변 상한(px)
 * @param imageDetail 제공처의 {@code image_url.detail}
 * @param confirmTokenTtl 확인 토큰의 수명
 * @param maxConcurrentDecodes 동시에 처리하는 사진 수의 상한(인스턴스당). 자리가 없으면 기다리지 않고 거절한다
 */
@ConfigurationProperties(prefix = "app.ai.crop-coaching")
public record CropCoachingProperties(
        @DefaultValue("10000000") long maxImageBytes,
        @DefaultValue("50000000") long maxImagePixels,
        @DefaultValue("768") int maxEdge,
        @DefaultValue("low") AiImage.Detail imageDetail,
        @DefaultValue("10m") Duration confirmTokenTtl,
        @DefaultValue("2") int maxConcurrentDecodes) {

    public CropCoachingProperties {
        require(maxImageBytes > 0, "max-image-bytes는 양수여야 합니다.");
        require(maxImagePixels > 0, "max-image-pixels는 양수여야 합니다.");
        require(maxEdge >= 64 && maxEdge <= 2048, "max-edge는 64~2048이어야 합니다.");
        require(imageDetail != null, "image-detail이 필요합니다.");
        require(confirmTokenTtl != null && confirmTokenTtl.toSeconds() >= 1, "confirm-token-ttl은 1초 이상이어야 합니다.");
        require(maxConcurrentDecodes >= 1, "max-concurrent-decodes는 1 이상이어야 합니다.");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException("app.ai.crop-coaching." + message);
        }
    }
}
