package com.agrihungry.image.storage;

import java.io.InputStream;
import java.util.Optional;

/**
 * 비공개 게시글 이미지 버킷 포트(P-3·P-9·P-4·P-5). 프로필 저장소({@link ImageStorage})와 별개의 빈이며 버킷은 앱 전달 구성에서만 같을 수 있다. 객체는 공개 URL로 노출하지 않고 API 경로가 DB
 * 확인 뒤에만 읽어 전달한다.
 *
 * <p>DB 트랜잭션 안에서 호출하지 않는다. 실패는 {@link ImageStorageException}이다.
 */
public interface PostImageStorage {

    /** 저장소가 설정되어 있는지. {@code false}면 업로드를 시작하지 않는다(정리 대기열에 지울 수 없는 항목을 만들지 않는다). */
    default boolean configured() {
        return true;
    }

    void put(String key, byte[] bytes, String contentType);

    /** 객체 본문. 없으면 빈 값. 호출자가 스트림을 닫는다. */
    Optional<InputStream> open(String key);

    /** 없는 키는 성공으로 본다(정리 재시도 멱등). */
    void delete(String key);
}
