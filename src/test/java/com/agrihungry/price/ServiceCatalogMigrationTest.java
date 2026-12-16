package com.agrihungry.price;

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

    private static final String ADDED_VERSION = "202612071000";

    private static final String ADDED_ITEMS_VERSION = "202612111000";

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

        assertThat(regions()).hasSize(14);
        assertThat(items()).hasSize(12);
    }

    @Test
    @DisplayName("9곳 추가 마이그레이션(V202612071000): 14행·ID 101~114·코드·이름이 정해진 값이고 기존 5행은 그대로이며 AUTO_INCREMENT는 1000")
    void addedRegions() {
        flyway().target(SEED_VERSION).load().migrate();
        List<String> original =
                jdbcRows("SELECT CONCAT_WS('|', id, source_region_code, name, active, created_at, updated_at)"
                        + " FROM price_region ORDER BY id");
        assertThat(original).hasSize(5);

        flyway().target(ADDED_VERSION).load().migrate();

        assertThat(regions())
                .containsExactly(
                        "101|3211|춘천",
                        "102|3214|강릉",
                        "103|3311|청주",
                        "104|3511|전주",
                        "105|3711|포항",
                        "106|3111|수원",
                        "107|3112|성남",
                        "108|3138|고양",
                        "109|3145|용인",
                        "110|3411|천안",
                        "111|3613|순천",
                        "112|3714|안동",
                        "113|3814|창원",
                        "114|3911|제주");
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM price_region WHERE active = FALSE", Long.class))
                .isZero();
        assertThat(jdbcRows("SELECT CONCAT_WS('|', id, source_region_code, name, active, created_at, updated_at)"
                        + " FROM price_region WHERE id <= 105 ORDER BY id"))
                .as("기존 5행은 값·시각까지 그대로")
                .isEqualTo(original);
        assertThat(items()).hasSize(2);
        assertThat(jdbc().queryForObject(
                                "SELECT description FROM flyway_schema_history WHERE version = ? AND success = 1",
                                String.class,
                                ADDED_VERSION))
                .isEqualTo("add service price regions");
        assertThat(jdbc().queryForObject(
                                "SELECT AUTO_INCREMENT FROM information_schema.TABLES"
                                        + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'price_region'",
                                Long.class))
                .as("명시 ID 삽입은 예약 범위 보호 값 1000을 바꾸지 않는다")
                .isEqualTo(1000);
    }

    @Test
    @DisplayName("새 9곳 중 하나의 지역코드가 다른 ID로 이미 있으면 실패하고, 기존 행은 그대로이며 9곳 중 아무것도 남지 않는다")
    void addedRegionCodeConflict() {
        flyway().target(SEED_VERSION).load().migrate();
        jdbc().update("INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                + " VALUES (500, '3411', '기존천안', FALSE, NOW(6), NOW(6))");

        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(ADDED_VERSION)
                .hasMessageContaining("uk_price_region_source_region_code");

        assertThat(regions()).hasSize(6).contains("500|3411|기존천안").doesNotContain("106|3111|수원");
        assertThat(jdbc().queryForObject(
                                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = ? AND success = 1",
                                Long.class,
                                ADDED_VERSION))
                .isZero();
    }

    @Test
    @DisplayName("106~114 중 하나의 ID를 다른 지역이 쓰고 있으면 실패하고 덮지 않는다")
    void addedRegionIdConflict() {
        flyway().target(SEED_VERSION).load().migrate();
        jdbc().update("INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                + " VALUES (110, '9001', '기존', FALSE, NOW(6), NOW(6))");

        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(ADDED_VERSION)
                .hasMessageContaining("PRIMARY");

        assertThat(regions()).hasSize(6).contains("110|9001|기존").doesNotContain("106|3111|수원");
    }

    @Test
    @DisplayName("품목 추가 마이그레이션(V202612111000): 105~114의 ID·원천 값·단위·이름, 기존 101·102는 그대로이고 AUTO_INCREMENT는 1000")
    void addedItems() {
        flyway().target(ADDED_VERSION).load().migrate();
        String all = "SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, grade_code, unit,"
                + " product_name, variety_name, grade_name, active, created_at, updated_at) FROM price_item";
        List<String> original = jdbcRows(all + " ORDER BY id");
        assertThat(original).hasSize(2);

        flyway().load().migrate();

        assertThat(jdbcRows("SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, grade_code, unit,"
                        + " product_name, variety_name, grade_name, active) FROM price_item ORDER BY id"))
                .containsExactlyElementsOf(ServiceCatalogFixture.ITEMS.stream()
                        .map(i -> String.join(
                                "|",
                                Long.toString(i.id()),
                                i.categoryCode(),
                                i.productCode(),
                                i.varietyCode(),
                                i.gradeCode(),
                                i.unit(),
                                i.productName(),
                                i.varietyName(),
                                i.gradeName(),
                                "1"))
                        .toList());
        assertThat(jdbcRows(all + " WHERE id <= 102 ORDER BY id")).isEqualTo(original);
        assertThat(jdbc().queryForObject(
                                "SELECT AUTO_INCREMENT FROM information_schema.TABLES"
                                        + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'price_item'",
                                Long.class))
                .isEqualTo(1000);
    }

    @Test
    @DisplayName("새 품목의 ID를 다른 품목이 쓰고 있으면 실패하고 덮지 않으며 10행 중 아무것도 남지 않는다")
    void addedItemIdConflict() {
        flyway().target(ADDED_VERSION).load().migrate();
        item(114, "900", "901", "01", "1개");

        assertAddedItemsFail("PRIMARY");

        assertThat(items()).hasSize(3).contains("114|900|901|01|1개|기존");
    }

    @Test
    @DisplayName("새 품목의 코드·단위가 다른 ID로 이미 있으면 실패하고 10행 중 아무것도 남지 않는다")
    void addedItemCodeConflict() {
        flyway().target(ADDED_VERSION).load().migrate();
        item(500, "300", "316", "00", "150g");

        assertAddedItemsFail("uk_price_item_codes_unit");

        assertThat(items()).hasSize(3).contains("500|300|316|00|150g|기존");
    }

    private void assertAddedItemsFail(String constraint) {
        assertThatThrownBy(() -> flyway().load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining(ADDED_ITEMS_VERSION)
                .hasMessageContaining(constraint);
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

    private List<String> jdbcRows(String sql) {
        return jdbc().queryForList(sql, String.class);
    }

    private List<String> items() {
        return jdbc().queryForList(
                        "SELECT CONCAT_WS('|', id, category_code, product_code, variety_code, unit, product_name)"
                                + " FROM price_item ORDER BY id",
                        String.class);
    }
}
