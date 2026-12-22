package com.agrihungry.image.storage;

import java.io.InputStream;
import java.util.Optional;

/**
 * 프로필(·레거시 게시글) 이미지 객체 저장소 포트(R2 등). 키는 호출자가 정하며 같은 키에 다시 쓰면 덮어쓴다.
 *
 * <p>DB 트랜잭션 안에서 호출하지 않는다. 업로드는 트랜잭션 전에, 삭제는 커밋 뒤에 한다. 실패하면 {@link ImageStorageException}을 던진다.
 */
public interface ImageStorage {

    /** 객체 본문과 저장소가 알려 준 길이. */
    record StoredObject(InputStream body, long length) {}

    /** 저장소가 설정되어 있는지. {@code false}면 삭제 대기열 작업자가 항목을 가져가지 않는다(지울 수 없는 시도를 반복하지 않는다). */
    default boolean configured() {
        return true;
    }

    void put(String key, byte[] bytes, String contentType);

    /** 앱 전달용 읽기. 없으면 빈 값. 호출자가 본문 스트림을 닫는다. 호출 전에 DB로 공개 대상인지 확인해야 한다. */
    Optional<StoredObject> open(String key);

    /** 없는 키는 성공으로 본다. */
    void delete(String key);
}
