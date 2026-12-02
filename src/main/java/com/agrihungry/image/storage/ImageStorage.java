package com.agrihungry.image.storage;

/**
 * 최종 이미지 객체 저장소 포트(R2 등). 키는 호출자가 정하며 같은 키에 다시 쓰면 덮어쓴다.
 *
 * <p>DB 트랜잭션 안에서 호출하지 않는다. 업로드는 트랜잭션 전에, 삭제는 커밋 뒤에 한다. 실패하면 {@link ImageStorageException}을 던진다.
 */
public interface ImageStorage {

    void put(String key, byte[] bytes, String contentType);

    /** 없는 키는 성공으로 본다. */
    void delete(String key);
}
