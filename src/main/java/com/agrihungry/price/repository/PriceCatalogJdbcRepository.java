package com.agrihungry.price.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 가격 카탈로그({@code price_region}, {@code price_item}) 읽기. 스키마는 {@code V202612011700__create_price.sql}(SCRUM-65). BE는 읽기만 한다.
 *
 * <p>1단계 카탈로그 행은 {@code V202612051000__seed_service_price_catalog.sql}이 넣는다(docs/db/price.md §3.3). 이 저장소는 저장된 행과 {@code active} 플래그만
 * 그대로 읽는다.
 */
@Repository
@RequiredArgsConstructor
public class PriceCatalogJdbcRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public record RegionRow(long id, String regionCode, String name, boolean active) {}

    public record ItemRow(
            long id, String productName, String varietyName, String gradeName, String unit, boolean active) {}

    /** 서비스 제공 목록 대조용: itemId의 원천 식별 다섯 값. */
    public record ItemSourceRow(
            long id, String categoryCode, String productCode, String varietyCode, String gradeCode, String unit) {}

    /** 지원(active) 지역. 순서는 명세에 없어 지역코드 오름차순으로 고정한다(BE 제안). */
    public List<RegionRow> activeRegions() {
        return jdbc.query(
                "SELECT id, source_region_code, name, active FROM price_region WHERE active = TRUE"
                        + " ORDER BY source_region_code, id",
                PriceCatalogJdbcRepository::region);
    }

    /** 지역코드 정확 일치(컬럼 콜레이션 as_cs: 대소문자·끝 공백이 다르면 다른 값). 비활성도 반환하며 판정은 호출자 몫. */
    public Optional<RegionRow> findRegionByCode(String regionCode) {
        return jdbc
                .query(
                        "SELECT id, source_region_code, name, active FROM price_region WHERE source_region_code = :code",
                        new MapSqlParameterSource("code", regionCode),
                        PriceCatalogJdbcRepository::region)
                .stream()
                .findFirst();
    }

    public Optional<ItemRow> findItem(long itemId) {
        return jdbc
                .query(
                        "SELECT id, product_name, variety_name, grade_name, unit, active FROM price_item WHERE id = :id",
                        new MapSqlParameterSource("id", itemId),
                        PriceCatalogJdbcRepository::item)
                .stream()
                .findFirst();
    }

    public Optional<ItemSourceRow> findItemSource(long itemId) {
        return jdbc
                .query(
                        "SELECT id, category_code, product_code, variety_code, grade_code, unit FROM price_item"
                                + " WHERE id = :id",
                        new MapSqlParameterSource("id", itemId),
                        (rs, rowNum) -> new ItemSourceRow(
                                rs.getLong("id"),
                                rs.getString("category_code"),
                                rs.getString("product_code"),
                                rs.getString("variety_code"),
                                rs.getString("grade_code"),
                                rs.getString("unit")))
                .stream()
                .findFirst();
    }

    /** 주어진 ID 중 활성 품목만. IN 한 번이며 ID가 없으면 쿼리하지 않는다. */
    public List<ItemRow> activeItemsByIds(Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT id, product_name, variety_name, grade_name, unit, active FROM price_item"
                        + " WHERE id IN (:ids) AND active = TRUE ORDER BY id",
                new MapSqlParameterSource("ids", itemIds),
                PriceCatalogJdbcRepository::item);
    }

    /** 활성 품목 전체. itemId 오름차순. */
    public List<ItemRow> activeItems() {
        return jdbc.query(
                "SELECT id, product_name, variety_name, grade_name, unit, active FROM price_item WHERE active = TRUE"
                        + " ORDER BY id",
                PriceCatalogJdbcRepository::item);
    }

    private static RegionRow region(ResultSet rs, int rowNum) throws SQLException {
        return new RegionRow(
                rs.getLong("id"), rs.getString("source_region_code"), rs.getString("name"), rs.getBoolean("active"));
    }

    private static ItemRow item(ResultSet rs, int rowNum) throws SQLException {
        return new ItemRow(
                rs.getLong("id"),
                rs.getString("product_name"),
                rs.getString("variety_name"),
                rs.getString("grade_name"),
                rs.getString("unit"),
                rs.getBoolean("active"));
    }
}
