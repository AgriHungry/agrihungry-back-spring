package com.agrihungry.price.service;

import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;

/**
 * 지역 × 품목 제공 여부(I-1 지역별 카탈로그, I-3 {@code ITEM_NOT_AVAILABLE_IN_REGION}).
 *
 * <p>스키마에는 {@code price_region.active}·{@code price_item.active}만 있고 조합별 제공 여부를 담는 테이블이 없다. 이 판단을 한곳에 모았다. 구현은
 * {@value com.agrihungry.price.config.PriceReadApiGate#AVAILABILITY_SOURCE_PROPERTY}로 고른다: 버전 관리 목록({@link ServiceListRegionItemAvailability})
 * 또는 설정 주입 허용 목록({@link ConfiguredRegionItemAvailability}, 기본). 호출자는 지역·품목이 이미 존재하고 활성임을 확인한 뒤 부른다.
 */
public interface RegionItemAvailability {

    /** 지역에서 제공하는 활성 품목. itemId 오름차순. */
    List<ItemRow> itemsIn(RegionRow region);

    boolean isAvailable(RegionRow region, ItemRow item);
}
