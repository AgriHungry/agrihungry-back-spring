package com.agrihungry.image.storage;

import java.util.Optional;

/** 저장소가 설정되지 않았을 때의 기본값. 아무 곳에도 쓰지 않고 실패한다. */
public class UnconfiguredImageStorage implements ImageStorage {

    private static final String MESSAGE = "image storage is not configured (app.image.storage)";

    @Override
    public boolean configured() {
        return false;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        throw new ImageStorageException(MESSAGE);
    }

    @Override
    public Optional<StoredObject> open(String key) {
        throw new ImageStorageException(MESSAGE);
    }

    @Override
    public void delete(String key) {
        throw new ImageStorageException(MESSAGE);
    }
}
