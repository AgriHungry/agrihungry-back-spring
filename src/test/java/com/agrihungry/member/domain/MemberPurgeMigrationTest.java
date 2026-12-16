package com.agrihungry.member.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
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

/** {@code V202612151000__add_member_purged_at.sql}(SCRUM-143)이 회원 데이터가 있는 직전 스키마에 적용되고 기존 행을 바꾸지 않는지 본다. */
@Testcontainers(disabledWithoutDocker = true)
class MemberPurgeMigrationTest {

    private static final String PREVIOUS_VERSION = "202612141000";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @Test
    @DisplayName("기존 활성·탈퇴 회원이 있는 DB에 적용되고 값은 그대로이며 purged_at은 NULL이다")
    void appliesOnExistingMembers() {
        flyway().target(PREVIOUS_VERSION).load().migrate();
        JdbcTemplate jdbc = jdbc();
        jdbc.update("INSERT INTO member (email, nickname, role, status, withdrawn_at, created_at, updated_at) VALUES"
                + " ('a@example.com', 'active', 'USER', 'ACTIVE', NULL, '2026-01-01', '2026-01-01'),"
                + " ('w@example.com', 'gone', 'USER', 'WITHDRAWN', '2026-01-02', '2026-01-01', '2026-01-02')");
        List<Map<String, Object>> before = jdbc.queryForList("SELECT * FROM member ORDER BY id");

        flyway().load().migrate();

        List<Map<String, Object>> after = jdbc.queryForList("SELECT * FROM member ORDER BY id");
        assertThat(after).hasSize(2).allSatisfy(row -> assertThat(row).containsEntry("purged_at", null));
        after.forEach(row -> row.remove("purged_at"));
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForObject(
                        "SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics"
                                + " WHERE table_schema = DATABASE() AND table_name = 'member'"
                                + " AND index_name = 'idx_member_status_purged_at_withdrawn_at'",
                        String.class))
                .isEqualTo("status,purged_at,withdrawn_at");
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
    }
}
