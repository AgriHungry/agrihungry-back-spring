package com.agrihungry.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/** {@code V202612051000}은 이미 같은 키의 카탈로그 행이 있는 DB에서 실패하고 기존 행을 바꾸지 않는다. 기존 행은 합성 값이다. */
@Testcontainers(disabledWithoutDocker = true)
class ServiceCatalogMigrationTest {

    private static final String PREVIOUS_VERSION = "202612041600";
    private static final String SEED_VERSION = "202612051000";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withStartupTimeoutSeconds(300);

    @BeforeEach
    void previousSchema() {
        flyway().cleanDisabled(false).load().clean();
        flyway().target(PREVIOUS_VERSION).load().migrate();
    }

    @Test
    @DisplayName("같은 지역코드가 다른 ID로 있으면 실패하고, 기존 행은 그대로이며 초기 행은 하나도 남지 않는다")
    void existingRegionCode() {
        region(7, "3311");

        assertSeedFails("uk_price_region_source_region_code");

        assertThat(regions()).containsExactly("7|3311|기존");
        assertThat(items()).isEmpty();
    }

    @Test
    @DisplayName("같은 품목 코드·단위가 다른 ID로 있으면 실패하고, 앞 문장의 지역 5행도 되돌린다")
    void existingItemCodes() {
        item(3, "200", "245", "00", "1kg");

        assertSeedFails("uk_price_item_codes_unit");

        assertThat(regions()).isEmpty();
        assertThat(items()).containsExactly("3|200|245|00|1kg|기존");
    }

    @Test
    @DisplayName("101을 다른 품목이 쓰고 있으면 실패하고 덮지 않는다")
    void takenItemId() {
        item(101, "900", "901", "01", "1개");

        assertSeedFails("PRIMARY");

        assertThat(regions()).isEmpty();
        assertThat(items()).containsExactly("101|900|901|01|1개|기존");
    }

    @Test
    @DisplayName("충돌 행을 정리하고 Flyway repair 뒤 다시 적용하면 성공한다")
    void repairThenMigrate() {
        region(7, "3311");
        assertSeedFails("uk_price_region_source_region_code");

        jdbc().update("DELETE FROM price_region WHERE id = 7");
        flyway().load().repair();
        flyway().load().migrate();

        assertThat(regions()).hasSize(5);
        assertThat(items()).hasSize(2);
    }

    @Test
    @DisplayName("ID 없이 넣은 지역·품목은 1000부터 받아 예약 ID(품목 103·104, 지역 106~)를 차지하지 않는다")
    void generatedIdsStartAboveReservedRange() {
        flyway().load().migrate();

        jdbc().update("INSERT INTO price_region (source_region_code, name, active, created_at, updated_at)"
                + " VALUES ('9001', '합성', FALSE, NOW(6), NOW(6))");
        jdbc().update("INSERT INTO price_item (category_code, product_code, variety_code, grade_code, unit,"
                + " product_name, variety_name, grade_name, active, created_at, updated_at)"
                + " VALUES ('900', '901', '01', '04', '1개', '합성', '합성', '합성', FALSE, NOW(6), NOW(6))");

        assertThat(jdbc().queryForObject("SELECT id FROM price_region WHERE source_region_code = '9001'", Long.class))
                .isEqualTo(1000);
        assertThat(jdbc().queryForObject("SELECT id FROM price_item WHERE category_code = '900'", Long.class))
                .isEqualTo(1000);
    }

    private void assertSeedFails(String constraint) {
        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(SEED_VERSION)
                .hasMessageContaining(constraint);
        assertThat(jdbc().queryForObject(
                                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = ? AND success = 1",
                                Long.class,
                                SEED_VERSION))
                .isZero();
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

    private void region(long id, String code) {
        jdbc().update(
                        "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                                + " VALUES (?, ?, '기존', FALSE, NOW(6), NOW(6))",
                        id,
                        code);
    }

    private void item(long id, String category, String product, String variety, String unit) {
        jdbc().update(
                        "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                                + " variety_name, grade_name, active, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, '04', ?, '기존', '기존', '기존', FALSE, NOW(6), NOW(6))",
                        id,
                        category,
                        product,
                        variety,
                        unit);
    }

    private List<String> regions() {
        return jdbc().queryForList(
                        "SELECT CONCAT_WS('|', id, source_region_code, name) FROM price_region ORDER BY id",
                        String.class);
    }

    private List<String> items() {
        return jdbc().queryForList(
                        "SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, unit, product_name)"
                                + " FROM price_item ORDER BY id",
                        String.class);
    }
}
