package com.agrihungry.image.storage;

/** 저장소 쓰기·삭제 실패. 이미지 서비스가 503 {@code IMAGE_STORAGE_UNAVAILABLE}로 바꾸거나(업로드) 삭제 대기열에 남겨 재시도한다(커밋 뒤 삭제). */
public class ImageStorageException extends RuntimeException {

    public ImageStorageException(String message) {
        super(message);
    }

    public ImageStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
