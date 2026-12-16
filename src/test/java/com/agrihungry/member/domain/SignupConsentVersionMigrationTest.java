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

/** {@code V202612031000}이 기존 동의 기록을 바꾸지 않고, 버전을 소급하지 않으며, 이전 앱의 INSERT를 막지 않는지 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
class SignupConsentVersionMigrationTest {

    private static final String PREVIOUS_VERSION = "202612021000";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci");

    @Test
    @DisplayName("기존 동의 행은 값 그대로 남고 문서 버전은 NULL이며, 버전 컬럼 없는 INSERT도 NULL이 된다")
    void migration_preservesExistingConsent_withoutBackfill() {
        JdbcTemplate jdbc = new JdbcTemplate(
                new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        flyway().target(PREVIOUS_VERSION).load().migrate();
        insertMemberWithConsent(jdbc, 1, "before@example.com", "이전회원");
        Map<String, Object> before = consentOf(jdbc, 1);

        flyway().load().migrate();

        Map<String, Object> after = consentOf(jdbc, 1);
        assertThat(after).containsAllEntriesOf(before);
        assertThat(after).containsEntry("document_version", null);

        // 앱만 이전 버전으로 되돌린 경우: 새 컬럼을 모르는 INSERT가 그대로 성공한다.
        insertMemberWithConsent(jdbc, 2, "rollback@example.com", "이전앱");
        assertThat(consentOf(jdbc, 2)).containsEntry("document_version", null);

        List<Map<String, Object>> column = jdbc.queryForList(
                "SELECT IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()"
                        + " AND TABLE_NAME = 'member_signup_consent' AND COLUMN_NAME = 'document_version'");
        assertThat(column).singleElement().satisfies(row -> {
            assertThat(row.get("IS_NULLABLE")).isEqualTo("YES");
            assertThat(row.get("COLUMN_DEFAULT")).isNull();
        });
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
    }

    private static void insertMemberWithConsent(JdbcTemplate jdbc, long id, String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (id, email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'USER', 'ACTIVE', NOW(6), NOW(6))",
                id,
                email,
                nickname);
        jdbc.update(
                "INSERT INTO member_signup_consent (member_id, terms_accepted, privacy_accepted, marketing_accepted,"
                        + " accepted_at, created_at, updated_at) VALUES (?, 1, 1, 0, '2026-12-01 09:00:00.123456',"
                        + " '2026-12-01 09:00:00.123456', '2026-12-01 09:00:00.123456')",
                id);
    }

    private static Map<String, Object> consentOf(JdbcTemplate jdbc, long memberId) {
        return jdbc.queryForMap("SELECT * FROM member_signup_consent WHERE member_id = ?", memberId);
    }
}
