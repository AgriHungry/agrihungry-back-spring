package com.agrihungry.image.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalDirectoryImageStorageTest {

    @TempDir
    Path root;

    @Test
    @DisplayName("키 경로에 쓰고 덮어쓰며, 삭제는 없는 키도 성공이다")
    void putOverwriteDelete() throws Exception {
        LocalDirectoryImageStorage storage = new LocalDirectoryImageStorage(root);
        storage.put("profile-images/1/a.png", new byte[] {1, 2}, "image/png");
        storage.put("profile-images/1/a.png", new byte[] {3}, "image/png");
        Path file = root.resolve("profile-images/1/a.png");
        assertThat(Files.readAllBytes(file)).containsExactly(3);
        try (var leftovers = Files.list(file.getParent())) {
            assertThat(leftovers).containsExactly(file); // 임시 파일이 남지 않는다
        }
        storage.delete("profile-images/1/a.png");
        assertThat(file).doesNotExist();
        storage.delete("profile-images/1/a.png");
    }

    @Test
    @DisplayName("루트 밖을 가리키는 키는 거부한다")
    void rejectsEscapingKeys() {
        LocalDirectoryImageStorage storage = new LocalDirectoryImageStorage(root.resolve("store"));
        for (String key : new String[] {"../x.png", "a/../../x.png", "/etc/x.png", "a\\..\\x.png", "", "."}) {
            assertThatThrownBy(() -> storage.put(key, new byte[] {1}, "image/png"))
                    .as(key)
                    .isInstanceOf(ImageStorageException.class);
            assertThatThrownBy(() -> storage.delete(key)).as(key).isInstanceOf(ImageStorageException.class);
        }
        assertThat(root.resolve("x.png")).doesNotExist();
    }

    @Test
    @DisplayName("미설정 저장소는 아무 데도 쓰지 않고 실패한다")
    void unconfiguredFails() {
        UnconfiguredImageStorage storage = new UnconfiguredImageStorage();
        assertThatThrownBy(() -> storage.put("k", new byte[] {1}, "image/png"))
                .isInstanceOf(ImageStorageException.class);
        assertThatThrownBy(() -> storage.delete("k")).isInstanceOf(ImageStorageException.class);
    }
}
