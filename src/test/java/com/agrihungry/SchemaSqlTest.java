package com.agrihungry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 제출용 {@code docs/db/schema.sql}이 Flyway 마이그레이션과 어긋나지 않는지 본다(SCRUM-56). DB·컨테이너를 쓰지 않는다. */
class SchemaSqlTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
    private static final Path HEADER = Path.of("scripts/docs/schema-sql-header.sql");
    private static final Path SCHEMA = Path.of("docs/db/schema.sql");

    @Test
    @DisplayName("docs/db/schema.sql은 머리말과 마이그레이션 전체를 버전 순서로 이어 붙인 것과 같다")
    void schemaSqlMatchesMigrations() throws IOException {
        List<Path> files;
        try (Stream<Path> entries = Files.list(MIGRATIONS)) {
            files = entries.sorted().toList();
        }
        assertThat(files).isNotEmpty();

        StringBuilder expected = new StringBuilder(read(HEADER));
        for (Path file : files) {
            String name = file.getFileName().toString();
            assertThat(name).as("이름 순서가 버전 순서인 V 파일만 이어 붙일 수 있다").matches("V\\d{12}__\\w+\\.sql");
            String sql = read(file);
            assertThat(sql).as("%s: Flyway 자리표시자", name).doesNotContain("${");
            expected.append("\n-- ===== ").append(name).append(" =====\n").append(sql);
        }

        assertThat(Files.readString(SCHEMA))
                .as("docs/db/schema.sql이 마이그레이션과 다르다. 다시 만든다: bash scripts/docs/build-schema-sql.sh")
                .isEqualTo(expected.toString());
    }

    /** Windows 체크아웃(core.autocrlf)의 CRLF는 합본을 만드는 스크립트처럼 LF로 읽는다. */
    private static String read(Path path) throws IOException {
        return Files.readString(path).replace("\r\n", "\n");
    }
}
