package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code V202612231800}(SCRUM-175)은 {@code post.view_count}를 기존 {@code post_daily_view} 행 수로 채운다. 행은 합성 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
class PostViewCountMigrationTest {

    private static final String PREVIOUS_VERSION = "202612231000";
    private static final String VERSION = "202612231800";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @BeforeEach
    void previousSchema() {
        flyway().cleanDisabled(false).load().clean();
        flyway().target(PREVIOUS_VERSION).load().migrate();
    }

    @Test
    @DisplayName("백필: 삭제 글·조회 없는 글까지 행 수와 같고 조회순(동률 포함)이 같으며 updated_at은 그대로, 음수는 거부한다")
    void backfillsViewCountFromRows() {
        JdbcTemplate jdbc = jdbc(MYSQL.getUsername());
        jdbc.update("INSERT INTO member (id, email, password_hash, nickname, role, status, created_at, updated_at)"
                + " VALUES (1, 'view@example.invalid', 'x', '조회', 'USER', 'ACTIVE', '2026-01-01', '2026-01-01')");
        // id, 작성일, 조회 행 수. 2·3은 조회 수와 작성 시각이 같아 id로 갈리고 5는 삭제 글이다.
        int[][] posts = {{1, 1, 2}, {2, 2, 1}, {3, 2, 1}, {4, 3, 0}, {5, 4, 3}};
        for (int[] post : posts) {
            jdbc.update(
                    "INSERT INTO post (id, member_id, category, title, content, deleted_at, created_at, updated_at)"
                            + " VALUES (?, 1, 'FREE', 't', 'c', ?, ?, ?)",
                    post[0],
                    post[0] == 5 ? "2026-02-01" : null,
                    "2026-01-0" + post[1],
                    "2026-01-0" + post[1]);
            for (int day = 1; day <= post[2]; day++) {
                jdbc.update(
                        "INSERT INTO post_daily_view (post_id, view_date, member_id, created_at) VALUES (?, ?, 1, ?)",
                        post[0],
                        "2026-01-1" + day,
                        "2026-01-1" + day);
            }
        }
        String byRows = "SELECT id FROM post p ORDER BY"
                + " (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id) DESC, created_at DESC, id DESC";
        List<Long> before = jdbc.queryForList(byRows, Long.class);
        List<String> updatedAt = jdbc.queryForList("SELECT updated_at FROM post ORDER BY id", String.class);

        flyway().load().migrate();

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post p WHERE p.view_count <>"
                                + " (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id)",
                        Long.class))
                .isZero();
        assertThat(jdbc.queryForList("SELECT view_count FROM post ORDER BY id", Long.class))
                .containsExactly(2L, 1L, 1L, 0L, 3L);
        assertThat(jdbc.queryForList(
                        "SELECT id FROM post ORDER BY view_count DESC, created_at DESC, id DESC", Long.class))
                .isEqualTo(before)
                .containsExactly(5L, 1L, 3L, 2L, 4L);
        assertThat(jdbc.queryForList("SELECT updated_at FROM post ORDER BY id", String.class))
                .isEqualTo(updatedAt);
        assertThatThrownBy(() -> jdbc.update("UPDATE post SET view_count = -1 WHERE id = 1"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_view_count");
    }

    @Test
    @DisplayName("ALTER 뒤 UPDATE가 실패하면 컬럼·CHECK와 실패 이력이 남고, 둘을 지우고 다시 적용하면 채워진다(docs/deployment 절차)")
    void recoversWhenBackfillFails() {
        JdbcTemplate jdbc = jdbc(MYSQL.getUsername());
        jdbc.update("INSERT INTO member (id, email, password_hash, nickname, role, status, created_at, updated_at)"
                + " VALUES (1, 'view@example.invalid', 'x', '조회', 'USER', 'ACTIVE', '2026-01-01', '2026-01-01')");
        jdbc.update("INSERT INTO post (id, member_id, category, title, content, created_at, updated_at)"
                + " VALUES (1, 1, 'FREE', 't', 'c', '2026-01-01', '2026-01-01')");
        jdbc.update("INSERT INTO post_daily_view (post_id, view_date, member_id, created_at)"
                + " VALUES (1, '2026-01-02', 1, '2026-01-02')");
        // 백필 UPDATE만 실패시킨다.
        JdbcTemplate root = jdbc("root");
        root.execute("CREATE TRIGGER block_backfill BEFORE UPDATE ON post FOR EACH ROW"
                + " SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'backfill blocked'");

        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("backfill blocked");

        assertThat(jdbc.queryForObject("SELECT view_count FROM post WHERE id = 1", Long.class))
                .isZero();
        root.execute("DROP TRIGGER block_backfill");
        // 실패 이력이 남아 있으면 원인을 없애도 다시 적용되지 않는다.
        assertThatThrownBy(() -> flyway().load().migrate()).isInstanceOf(FlywayException.class);

        jdbc.execute("ALTER TABLE post DROP CHECK ck_post_view_count, DROP COLUMN view_count");
        assertThat(jdbc.update("DELETE FROM flyway_schema_history WHERE version = ? AND success = 0", VERSION))
                .isEqualTo(1);
        flyway().load().migrate();

        assertThat(jdbc.queryForObject("SELECT view_count FROM post WHERE id = 1", Long.class))
                .isEqualTo(1);
    }

    private static JdbcTemplate jdbc(String username) {
        return new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), username, MYSQL.getPassword()));
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
    }
}
