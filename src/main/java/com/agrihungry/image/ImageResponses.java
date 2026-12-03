package com.agrihungry.image;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** 이미지 바이트 응답의 공통 헤더. */
public final class ImageResponses {

    /** 공개 이미지: 캐시는 하되 매번 서버(DB 상태 확인)에 재검증한다. 삭제·해제가 다음 요청부터 반영된다. */
    public static final String PUBLIC_REVALIDATE = "public, no-cache";

    private ImageResponses() {}

    /**
     * 서버가 판정·기록한 형식만 Content-Type으로 쓰고 {@code nosniff}·{@code sandbox} CSP·inline 파일명을 붙인다. 파일명은 객체 키가 아니라 {@code name}으로
     * 만든다.
     */
    public static ResponseEntity.BodyBuilder ok(String contentType, long length, String name) {
        MediaType type = MediaType.parseMediaType(contentType);
        return ResponseEntity.ok()
                .contentType(type)
                .contentLength(length)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("Cross-Origin-Resource-Policy", "cross-origin")
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                                .filename(name + "." + type.getSubtype())
                                .build()
                                .toString());
    }
}
