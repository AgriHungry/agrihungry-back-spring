package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/** {@code V202612232000}(SCRUM-176)은 기존 글·댓글의 {@code idempotency_key}를 NULL로 둔다. 행은 합성 값이다. */
@Testcontainers(disabledWithoutDocker = true)
class IdempotencyKeyMigrationTest {

    private static final String PREVIOUS_VERSION = "202612231800";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @Test
    @DisplayName("기존 행은 NULL이고, NULL을 모르는 이전 INSERT도 여러 번 들어간다")
    void existingRowsStayNull() {
        flyway().target(PREVIOUS_VERSION).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(
                new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        jdbc.update("INSERT INTO member (id, email, password_hash, nickname, role, status, created_at, updated_at)"
                + " VALUES (1, 'key@example.invalid', 'x', '키', 'USER', 'ACTIVE', '2026-01-01', '2026-01-01')");
        String insertPost = "INSERT INTO post (member_id, category, title, content, created_at, updated_at)"
                + " VALUES (1, 'FREE', 't', 'c', '2026-01-01', '2026-01-01')";
        jdbc.update(insertPost);
        jdbc.update("INSERT INTO comment (post_id, member_id, content, created_at, updated_at)"
                + " SELECT id, 1, 'c', '2026-01-01', '2026-01-01' FROM post");

        flyway().load().migrate();
        jdbc.update(insertPost);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post WHERE idempotency_key IS NULL", Long.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM comment WHERE idempotency_key IS NULL", Long.class))
                .isEqualTo(1);
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
    }
}
