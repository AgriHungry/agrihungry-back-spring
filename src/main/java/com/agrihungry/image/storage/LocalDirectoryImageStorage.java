package com.agrihungry.image.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * 로컬 개발 전용 저장소. 설정한 루트 아래에 키 경로 그대로 파일을 쓴다. 디렉터리를 정적으로 서빙하지 않으며(DB를 확인하는 앱 전달 경로만 읽는다) Content-Type은 보관하지 않는다.
 *
 * <p>키가 루트 밖을 가리키면(절대 경로, {@code ..}) 거부한다.
 */
public class LocalDirectoryImageStorage implements ImageStorage {

    private final Path root;

    public LocalDirectoryImageStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                Files.write(temp, bytes);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new ImageStorageException("local image write failed", e);
        }
    }

    @Override
    public Optional<StoredObject> open(String key) {
        Path target = resolve(key);
        try {
            long length = Files.size(target);
            return Optional.of(new StoredObject(Files.newInputStream(target), length));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new ImageStorageException("local image read failed", e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            throw new ImageStorageException("local image delete failed", e);
        }
    }

    /** 루트 밖을 가리키는 키를 거부하고 파일 경로를 돌려준다. {@link LocalDirectoryPostImageStorage}도 쓴다. */
    Path resolve(String key) {
        if (key == null || key.isEmpty() || key.startsWith("/") || key.contains("\\")) {
            throw new ImageStorageException("invalid image key");
        }
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw new ImageStorageException("invalid image key");
        }
        return target;
    }
}
