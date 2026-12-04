package com.agrihungry.post.config;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 커뮤니티(W16) 설정. 시크릿은 없다.
 *
 * @param itemSource 게시글 품목을 어디서 읽는지({@code app.community.item-source}). {@value #ITEM_SOURCE_CONFIG}(기본, {@code items} 설정) 또는
 *     {@value #ITEM_SOURCE_PRICE_CATALOG}({@code price_item}). 그 밖의 값은 빈 값까지 기동 실패이고, 가격 카탈로그를 고르면 {@code items}는 비어 있어야 한다.
 * @param items W26 품목 카탈로그가 확정되기 전의 설정 기반 품목 목록. 기본은 빈 목록이며 운영 설정에 품목을 넣지 않는다.
 * @param imageBaseUrl 최종 이미지의 공개 URL 접두어(예: CDN 도메인). 비어 있으면 이미지 URL은 {@code null}로 내려가고 저장소 위치를 추측하지 않는다.
 */
@ConfigurationProperties(prefix = "app.community")
public record CommunityProperties(List<ItemFixture> items, String imageBaseUrl, String itemSource) {

    public static final String ITEM_SOURCE_CONFIG = "config";

    public static final String ITEM_SOURCE_PRICE_CATALOG = "price-catalog";

    public record ItemFixture(Long id, String name) {}

    /** 품목 출처를 지정하지 않은 구성(= {@value #ITEM_SOURCE_CONFIG}). */
    public CommunityProperties(List<ItemFixture> items, String imageBaseUrl) {
        this(items, imageBaseUrl, null);
    }

    @ConstructorBinding
    public CommunityProperties {
        items = items == null ? List.of() : List.copyOf(items);
        itemSource = itemSource == null ? ITEM_SOURCE_CONFIG : itemSource;
        if (!itemSource.equals(ITEM_SOURCE_CONFIG) && !itemSource.equals(ITEM_SOURCE_PRICE_CATALOG)) {
            throw new IllegalArgumentException(
                    "app.community.item-source는 config 또는 price-catalog여야 합니다: '" + itemSource + "'");
        }
        if (itemSource.equals(ITEM_SOURCE_PRICE_CATALOG) && !items.isEmpty()) {
            throw new IllegalArgumentException(
                    "app.community.item-source=price-catalog이면 app.community.items를 비워야 합니다(품목 출처는 하나).");
        }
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
