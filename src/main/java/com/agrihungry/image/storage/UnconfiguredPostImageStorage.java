package com.agrihungry.image.storage;

import java.io.InputStream;
import java.util.Optional;

/** 게시글 이미지 기능이 꺼져 있을 때(기본). 아무 데도 쓰지 않고 실패한다. */
public class UnconfiguredPostImageStorage implements PostImageStorage {

    private static final String MESSAGE = "post image storage is not configured (app.post-image.storage)";

    @Override
    public boolean configured() {
        return false;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        throw new ImageStorageException(MESSAGE);
    }

    @Override
    public Optional<InputStream> open(String key) {
        throw new ImageStorageException(MESSAGE);
    }

    @Override
    public void delete(String key) {
        throw new ImageStorageException(MESSAGE);
    }
}
