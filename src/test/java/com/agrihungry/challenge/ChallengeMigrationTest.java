package com.agrihungry.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.util.List;
import org.flywaydb.core.Flyway;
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
 * {@code V202612091000__create_challenge.sql}(SCRUM-112)이 빈 DB와 기존 스키마(직전 마이그레이션까지, 회원 데이터가 있는 상태) 위에서 모두 적용되고, 테이블의 제약이 계약대로
 * 동작하는지 본다. 스키마 파일 합본은 {@code SchemaSqlTest}가 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
class ChallengeMigrationTest {

    private static final String PREVIOUS_VERSION = "202612081800";
    private static final String VERSION = "202612091000";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @BeforeEach
    void emptyDatabase() {
        flyway().cleanDisabled(false).load().clean();
    }

    @Test
    @DisplayName("빈 DB에 모든 마이그레이션을 적용하면 챌린지 테이블 네 개가 만들어지고 이력에 성공으로 남는다")
    void appliesOnEmptyDatabase() {
        flyway().load().migrate();

        assertThat(jdbc().queryForList(
                                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()"
                                        + " AND table_name LIKE 'challenge%' ORDER BY table_name",
                                String.class))
                .containsExactly(
                        "challenge", "challenge_checkin", "challenge_image_cleanup", "challenge_participation");
        assertThat(jdbc().queryForObject(
                                "SELECT success FROM flyway_schema_history WHERE version = ?", Boolean.class, VERSION))
                .isTrue();
    }

    @Test
    @DisplayName("이미지 정리 작업의 참조 확인용 인덱스: challenge.image_key와 challenge_checkin.image_key에 비유일 인덱스가 있다")
    void imageKeyIndexes() {
        flyway().load().migrate();

        assertThat(jdbc().queryForList(
                                "SELECT CONCAT(table_name, '.', index_name, '(', GROUP_CONCAT(column_name ORDER BY seq_in_index), ')')"
                                        + " FROM information_schema.statistics WHERE table_schema = DATABASE()"
                                        + " AND table_name LIKE 'challenge%' AND non_unique = 1 AND index_name LIKE '%image_key%'"
                                        + " GROUP BY table_name, index_name ORDER BY 1",
                                String.class))
                .containsExactly(
                        "challenge.idx_challenge_image_key(image_key)",
                        "challenge_checkin.idx_challenge_checkin_image_key(image_key)");
    }

    @Test
    @DisplayName("직전 버전까지 적용되어 회원이 있는 DB에도 적용되고, 기존 행은 그대로이며 새 테이블은 비어 있다")
    void appliesOnExistingSchema() {
        flyway().target(PREVIOUS_VERSION).load().migrate();
        long member = member("farmer@example.com", "farmer");
        assertThat(jdbc().queryForObject(
                                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
                                        + " AND table_name = 'challenge'",
                                Integer.class))
                .isZero();

        flyway().load().migrate();

        assertThat(jdbc().queryForObject("SELECT nickname FROM member WHERE id = ?", String.class, member))
                .isEqualTo("farmer");
        for (String table :
                List.of("challenge", "challenge_participation", "challenge_checkin", "challenge_image_cleanup")) {
            assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
                    .as(table)
                    .isZero();
        }
    }

    @Test
    @DisplayName("제약: 기간·목표 횟수·유형 CHECK, 중복 참여·같은 날 중복 인증 UNIQUE, 2단계 예약 FK")
    void constraints() {
        flyway().load().migrate();
        long admin = member("admin@example.com", "admin1");
        long farmer = member("farmer@example.com", "farmer");

        long challenge = challenge(admin, "CHECKIN", "2026-12-10", "2026-12-12", 3);
        assertThat(challenge(admin, "PRICE_GUESS", "2026-12-10", "2026-12-12", 1))
                .isNotEqualTo(challenge);
        assertRejected(() -> challenge(admin, "OTHER", "2026-12-10", "2026-12-12", 1), "ck_challenge_type");
        assertRejected(() -> challenge(admin, "CHECKIN", "2026-12-13", "2026-12-12", 1), "ck_challenge_period");
        assertRejected(() -> challenge(admin, "CHECKIN", "2026-12-10", "2026-12-12", 0), "ck_challenge_goal_count");
        challenge(admin, "CHECKIN", "2026-12-10", "2026-12-10", 1); // 시작일 = 종료일은 허용
        assertRejected(
                () -> jdbc().update(
                                "INSERT INTO challenge (type, title, description, start_date, end_date, goal_count,"
                                        + " item_id, created_by, created_at, updated_at)"
                                        + " VALUES ('PRICE_GUESS', 't', 'd', '2026-12-10', '2026-12-12', 1, 999999, ?,"
                                        + " NOW(6), NOW(6))",
                                admin),
                "fk_challenge_price_item");

        jdbc().update(
                        "INSERT INTO challenge_participation (challenge_id, member_id, joined_at, created_at, updated_at)"
                                + " VALUES (?, ?, NOW(6), NOW(6), NOW(6))",
                        challenge,
                        farmer);
        assertRejected(
                () -> jdbc().update(
                                "INSERT INTO challenge_participation (challenge_id, member_id, joined_at, created_at,"
                                        + " updated_at) VALUES (?, ?, NOW(6), NOW(6), NOW(6))",
                                challenge,
                                farmer),
                "uk_challenge_participation_challenge_id_member_id");
        long participation = jdbc().queryForObject("SELECT id FROM challenge_participation", Long.class);
        assertRejected(
                () -> jdbc().update(
                                "UPDATE challenge_participation SET quit_at = '2000-01-01' WHERE id = ?",
                                participation),
                "ck_challenge_participation_quit_at");

        checkin(participation, "2026-12-10");
        checkin(participation, "2026-12-11");
        assertRejected(
                () -> checkin(participation, "2026-12-10"), "uk_challenge_checkin_participation_id_checkin_date");

        // 회원·챌린지는 참여가 남아 있으면 지워지지 않는다(ON DELETE 절 없음).
        assertRejected(
                () -> jdbc().update("DELETE FROM challenge WHERE id = ?", challenge), "fk_challenge_participation");
        assertRejected(
                () -> jdbc().update("DELETE FROM challenge_participation WHERE id = ?", participation),
                "fk_challenge_checkin_participation");

        jdbc().update("INSERT INTO challenge_image_cleanup (storage, object_key, attempts, next_attempt_at, created_at)"
                + " VALUES ('PRIVATE', 'challenge-checkins/1/a.jpg', 0, NOW(6), NOW(6))");
        assertRejected(
                () -> jdbc().update(
                                "INSERT INTO challenge_image_cleanup (storage, object_key, attempts, next_attempt_at,"
                                        + " created_at) VALUES ('PRIVATE', 'challenge-checkins/1/a.jpg', 0, NOW(6),"
                                        + " NOW(6))"),
                "uk_challenge_image_cleanup_object_key");
        assertRejected(
                () -> jdbc().update(
                                "INSERT INTO challenge_image_cleanup (storage, object_key, attempts, next_attempt_at,"
                                        + " created_at) VALUES ('OTHER', 'x', 0, NOW(6), NOW(6))"),
                "ck_challenge_image_cleanup_storage");
    }

    private static void assertRejected(Runnable action, String constraint) {
        assertThatThrownBy(action::run).isInstanceOf(DataAccessException.class).hasMessageContaining(constraint);
    }

    private static long challenge(long admin, String type, String start, String end, int goal) {
        JdbcTemplate jdbc = jdbc();
        jdbc.update(
                "INSERT INTO challenge (type, title, description, start_date, end_date, goal_count, created_by,"
                        + " created_at, updated_at) VALUES (?, 't', 'd', ?, ?, ?, ?, NOW(6), NOW(6))",
                type,
                start,
                end,
                goal,
                admin);
        return jdbc.queryForObject("SELECT MAX(id) FROM challenge", Long.class);
    }

    private static void checkin(long participation, String date) {
        jdbc().update(
                        "INSERT INTO challenge_checkin (participation_id, checkin_date, created_at, updated_at)"
                                + " VALUES (?, ?, NOW(6), NOW(6))",
                        participation,
                        date);
    }

    private static long member(String email, String nickname) {
        JdbcTemplate jdbc = jdbc();
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at,"
                        + " updated_at) VALUES (?, 'x', ?, 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                email,
                nickname);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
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
