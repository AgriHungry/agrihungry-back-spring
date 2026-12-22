package com.agrihungry.image.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 로컬 개발 전용 게시글 이미지 저장소({@code local} 프로필). 쓰기·삭제·경로 검증은 {@link LocalDirectoryImageStorage}에 위임한다. 프로필 저장소와 같은 타입
 * 빈으로 잡히지 않도록 상속하지 않고 감싼다.
 */
public class LocalDirectoryPostImageStorage implements PostImageStorage {

    private final LocalDirectoryImageStorage delegate;

    public LocalDirectoryPostImageStorage(Path root) {
        this.delegate = new LocalDirectoryImageStorage(root);
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        delegate.put(key, bytes, contentType);
    }

    @Override
    public Optional<InputStream> open(String key) {
        try {
            return Optional.of(Files.newInputStream(delegate.resolve(key)));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new ImageStorageException("local image read failed", e);
        }
    }

    @Override
    public void delete(String key) {
        delegate.delete(key);
    }
}
