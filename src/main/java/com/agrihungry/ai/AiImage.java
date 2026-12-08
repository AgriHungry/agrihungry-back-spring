package com.agrihungry.ai;

import java.util.Set;

/**
 * 모델에 보낼 사진(바이트 + MIME). 어디에도 저장하거나 기록하지 않는다. 내용 검사·위치정보(EXIF) 제거·크기 축소는 이 모듈이 하지 않으므로 넘기는 기능이 먼저 한다.
 */
public record AiImage(byte[] data, String mimeType) {

    private static final Set<String> MIME_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");

    public AiImage {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("image data is empty");
        }
        if (mimeType == null || !MIME_TYPES.contains(mimeType)) {
            throw new IllegalArgumentException("unsupported image type");
        }
        data = data.clone();
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    @Override
    public String toString() {
        return "AiImage[mimeType=" + mimeType + ", bytes=" + data.length + "]";
    }
}
