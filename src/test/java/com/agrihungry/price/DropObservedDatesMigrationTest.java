package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code V202612231000}(SCRUM-175)은 원천 시장의 관측일 두 컬럼이 모두 NULL일 때만 지운다. 값이 있으면 실패하고 아무것도 지우지
 * 않는다. 지운 컬럼에 걸려 있던 컬럼 단위 권한의 동작도 함께 본다. 행은 합성 값이다.
 */
@Testcontainers(disabledWithoutDocker = true)
class DropObservedDatesMigrationTest {

    private static final String PREVIOUS_VERSION = "202612151000";
    private static final String VERSION = "202612231000";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @BeforeEach
    void previousSchema() {
        flyway().cleanDisabled(false).load().clean();
        flyway().target(PREVIOUS_VERSION).load().migrate();
        jdbc().update("INSERT INTO price_source_market (id, region_id, market_code, market_code_status,"
                + " source_market_name, created_at, updated_at) VALUES"
                + " (1, 101, '0001', 'CONFIRMED', '합성시장', '2026-01-02', '2026-01-02'),"
                + " (2, 101, NULL, 'UNKNOWN', '합성시장', '2026-01-02', '2026-01-02')");
    }

    @Test
    @DisplayName("두 컬럼이 모두 NULL이면 컬럼과 관측일 CHECK만 지우고 기존 행의 나머지 값은 그대로다")
    void dropsEmptyColumns() {
        List<Map<String, Object>> before = markets();
        before.forEach(row -> {
            row.remove("first_observed_date");
            row.remove("last_observed_date");
        });

        flyway().load().migrate();

        assertThat(markets()).isEqualTo(before);
        assertThat(observedColumns()).isEmpty();
        assertThat(checks())
                .containsExactly("ck_price_source_market_code_status", "ck_price_source_market_name_not_blank");
    }

    @ParameterizedTest
    @ValueSource(strings = {"first_observed_date", "last_observed_date"})
    @DisplayName("한 컬럼에라도 값이 있으면 실패하고 컬럼·값·CHECK가 그대로이며, 값을 비우고 실패 이력을 지우면 적용된다")
    void stopsWhenAnyValueExists(String column) {
        jdbc().update("UPDATE price_source_market SET " + column + " = '2026-01-02' WHERE id = 2");
        List<Map<String, Object>> before = markets();

        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(VERSION)
                .hasMessageContaining("ck_price_source_market_observed_unused");

        assertThat(markets()).isEqualTo(before);
        assertThat(observedColumns()).containsExactly("first_observed_date", "last_observed_date");
        assertThat(checks())
                .containsExactly(
                        "ck_price_source_market_code_status",
                        "ck_price_source_market_name_not_blank",
                        "ck_price_source_market_observed");

        jdbc().update("UPDATE price_source_market SET " + column + " = NULL");
        assertThat(jdbc().update("DELETE FROM flyway_schema_history WHERE version = ? AND success = 0", VERSION))
                .isEqualTo(1);
        flyway().load().migrate();

        assertThat(observedColumns()).isEmpty();
    }

    @Test
    @DisplayName("지울 컬럼에 컬럼 단위 UPDATE 권한이 있어도 삭제되고, 권한 항목은 남아 REVOKE로 지울 수 있다")
    void columnGrantsSurviveDropUntilRevoked() {
        JdbcTemplate root = jdbc("root");
        String table = MYSQL.getDatabaseName() + ".price_source_market";
        root.execute("CREATE USER 'loader'@'%' IDENTIFIED BY '" + MYSQL.getPassword() + "'");
        try {
            root.execute("GRANT SELECT, INSERT, UPDATE (first_observed_date, last_observed_date, updated_at) ON "
                    + table + " TO 'loader'@'%'");

            flyway().load().migrate();

            assertThat(grants(root))
                    .anyMatch(g -> g.contains("`first_observed_date`") && g.contains("`last_observed_date`"));
            JdbcTemplate loader = jdbc("loader");
            assertThat(loader.update("INSERT INTO price_source_market (region_id, market_code, market_code_status,"
                            + " source_market_name, created_at, updated_at)"
                            + " VALUES (101, '0002', 'CONFIRMED', '합성시장2', NOW(6), NOW(6))"))
                    .isEqualTo(1);
            assertThat(loader.update("UPDATE price_source_market SET updated_at = NOW(6) WHERE id = 1"))
                    .isEqualTo(1);

            root.execute("REVOKE UPDATE (first_observed_date, last_observed_date, updated_at) ON " + table
                    + " FROM 'loader'@'%'");

            assertThat(grants(root)).noneMatch(g -> g.contains("UPDATE") || g.contains("observed"));
            assertThat(root.queryForObject("SELECT COUNT(*) FROM mysql.columns_priv WHERE User = 'loader'", Long.class))
                    .isZero();
        } finally {
            root.execute("DROP USER 'loader'@'%'");
        }
    }

    private static List<String> grants(JdbcTemplate root) {
        return root.queryForList("SHOW GRANTS FOR 'loader'@'%'", String.class);
    }

    private List<Map<String, Object>> markets() {
        return jdbc().queryForList("SELECT * FROM price_source_market ORDER BY id");
    }

    private List<String> observedColumns() {
        return jdbc().queryForList(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                                + " AND table_name = 'price_source_market' AND column_name LIKE '%observed%'"
                                + " ORDER BY ordinal_position",
                        String.class);
    }

    private List<String> checks() {
        return jdbc().queryForList(
                        "SELECT constraint_name FROM information_schema.table_constraints"
                                + " WHERE table_schema = DATABASE() AND table_name = 'price_source_market'"
                                + " AND constraint_type = 'CHECK' ORDER BY constraint_name",
                        String.class);
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
    }

    private static JdbcTemplate jdbc() {
        return jdbc(MYSQL.getUsername());
    }

    private static JdbcTemplate jdbc(String username) {
        return new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), username, MYSQL.getPassword()));
    }
}
