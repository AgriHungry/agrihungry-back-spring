package com.agrihungry.price.load.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 적재 쓰기 매퍼는 매퍼 스캔 때문에 공개지만 적재 패키지 전용이다(DB 없음, main 소스를 읽는다). */
class PriceWriteMapperUsageTest {

    private static final Path MAIN = Path.of("src/main/java");

    @Test
    @DisplayName("main에서 price.load.mapper를 참조하는 파일은 price/load 아래뿐이다")
    void onlyTheLoadPackageUsesTheWriteMapper() throws IOException {
        List<String> users;
        try (Stream<Path> files = Files.walk(MAIN)) {
            users = files.filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> read(file).contains("com.agrihungry.price.load.mapper"))
                    .map(file -> MAIN.relativize(file).toString().replace('\\', '/'))
                    .toList();
        }

        assertThat(users)
                .contains("com/agrihungry/price/load/PriceLoadConfiguration.java")
                .allMatch(file -> file.startsWith("com/agrihungry/price/load/"));
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
