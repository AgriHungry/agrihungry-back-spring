package com.agrihungry.price.mapper;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 가격 카탈로그({@code price_region}, {@code price_item}) 읽기. 스키마는 {@code V202612011700__create_price.sql}(SCRUM-65). BE는 읽기만 한다. SQL은
 * {@code mapper/price/PriceCatalogMapper.xml}.
 *
 * <p>1단계 카탈로그 행은 {@code V202612051000__seed_service_price_catalog.sql}이 넣는다(docs/db/price.md §3.3). 이 매퍼는 저장된 행과 {@code active} 플래그만
 * 그대로 읽는다.
 */
@Mapper
public interface PriceCatalogMapper {

    record RegionRow(long id, String regionCode, String name, boolean active) {}

    record ItemRow(long id, String productName, String varietyName, String gradeName, String unit, boolean active) {}

    /** 서비스 제공 목록 대조용: itemId의 원천 식별 다섯 값. */
    record ItemSourceRow(
            long id, String categoryCode, String productCode, String varietyCode, String gradeCode, String unit) {}

    /** 지원(active) 지역. 순서는 지역 ID 오름차순이다(P8): 기존 5곳(101~105)이 앞에, 새 지역은 추가된 순서로 뒤에 붙는다. */
    List<RegionRow> activeRegions();

    /** 지역코드 정확 일치(컬럼 콜레이션 as_cs: 대소문자·끝 공백이 다르면 다른 값). 비활성도 반환하며 판정은 호출자 몫. */
    Optional<RegionRow> findRegionByCode(@Param("regionCode") String regionCode);

    Optional<ItemRow> findItem(@Param("itemId") long itemId);

    Optional<ItemSourceRow> findItemSource(@Param("itemId") long itemId);

    /** 주어진 ID 중 활성 품목만. IN 한 번이며 ID가 없으면 쿼리하지 않는다. */
    default List<ItemRow> activeItemsByIds(Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return List.of();
        }
        return selectActiveItemsByIds(itemIds);
    }

    /** {@link #activeItemsByIds} 전용. {@code itemIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<ItemRow> selectActiveItemsByIds(@Param("itemIds") Collection<Long> itemIds);

    /** 활성 품목 전체. itemId 오름차순. */
    List<ItemRow> activeItems();
}
