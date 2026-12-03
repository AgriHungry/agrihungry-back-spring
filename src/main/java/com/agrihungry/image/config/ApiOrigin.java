package com.agrihungry.image.config;

import java.net.URI;
import java.util.Locale;

/** 응답 URL 접두어로 쓰는 API 서버 공개 origin의 검증·정규화. */
final class ApiOrigin {

    private ApiOrigin() {}

    /** @return 끝 슬래시를 없앤 origin. 값이 비어 있으면 {@code null} */
    static String normalize(String value, String property) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String message = property + "은 호스트가 있는 http(s) origin이어야 하며 경로·userinfo·query·fragment를 둘 수 없습니다.";
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(message);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath();
        if (!(scheme.equals("https") || scheme.equals("http"))
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !(path == null || path.isEmpty())) {
            throw new IllegalArgumentException(message);
        }
        return trimmed;
    }
}
