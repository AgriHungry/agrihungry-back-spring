package com.agrihungry.post.config;

import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/** 최종 이미지 객체 키를 공개 URL로 바꾼다. 공개 URL 접두어가 설정되지 않으면 {@code null}이다(저장소 위치를 노출하지 않는다). */
@Component
public class ImageUrlResolver {

    private final String baseUrl;

    public ImageUrlResolver(CommunityProperties properties) {
        this.baseUrl = properties.imageBaseUrl();
    }

    public String url(String objectKey) {
        if (baseUrl == null || objectKey == null) {
            return null;
        }
        String key = objectKey;
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        if (key.isEmpty()) {
            return null;
        }
        // 브라우저가 정규화하는 "."·".." 경로 조각은 다른 객체를 가리킬 수 있으므로 URL을 만들지 않는다.
        for (String segment : key.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return null;
            }
        }
        return baseUrl + "/" + UriUtils.encodePath(key, StandardCharsets.UTF_8);
    }
}
