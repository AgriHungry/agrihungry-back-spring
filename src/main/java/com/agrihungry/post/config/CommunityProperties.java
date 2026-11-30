package com.agrihungry.post.config;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 커뮤니티(W16) 설정. 시크릿은 없다.
 *
 * @param items W26 품목 카탈로그가 확정되기 전의 설정 기반 품목 목록. 기본은 빈 목록이며 운영 설정에 품목을 넣지 않는다.
 * @param imageBaseUrl 최종 이미지의 공개 URL 접두어(예: CDN 도메인). 비어 있으면 이미지 URL은 {@code null}로 내려가고 저장소 위치를 추측하지 않는다.
 */
@ConfigurationProperties(prefix = "app.community")
public record CommunityProperties(List<ItemFixture> items, String imageBaseUrl) {

    public record ItemFixture(Long id, String name) {}

    public CommunityProperties {
        items = items == null ? List.of() : List.copyOf(items);
        Set<Long> seen = new HashSet<>();
        for (ItemFixture item : items) {
            if (item.id() == null || item.id() <= 0 || !seen.add(item.id())) {
                throw new IllegalArgumentException("app.community.items: id는 양수이고 중복될 수 없습니다.");
            }
            if (item.name() == null || item.name().isBlank()) {
                throw new IllegalArgumentException("app.community.items: name이 비어 있습니다.");
            }
        }
        if (imageBaseUrl == null || imageBaseUrl.isBlank()) {
            imageBaseUrl = null;
        } else {
            String trimmed = imageBaseUrl.strip();
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            imageBaseUrl = validatedBaseUrl(trimmed);
        }
    }

    /** 공개 http(s) URL만 허용한다: 호스트 필수, userinfo·query·fragment 금지. */
    private static String validatedBaseUrl(String value) {
        String message =
                "app.community.image-base-url은 호스트가 있는 공개 http(s) URL이어야 하며 userinfo·query·fragment를 둘 수 없습니다.";
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(message, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (!(scheme.equals("https") || scheme.equals("http"))
                || host == null
                || host.isEmpty()
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }
}
