package com.agrihungry.price.service;

import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;

/**
 * 지역 × 품목 제공 여부(I-1 지역별 카탈로그, I-3 {@code ITEM_NOT_AVAILABLE_IN_REGION}).
 *
 * <p><b>미결(SCRUM-40/65, ML 대조 문서 R8):</b> 스키마에는 {@code price_region.active}·{@code price_item.active}만 있고 조합별 제공 여부를 담을
 * 곳이 없다. 이 판단을 한곳에 모아, 결정이 나면 이 인터페이스의 구현만 바꾸도록 했다. 호출자는 지역·품목이 이미 존재하고 활성임을 확인한 뒤 부른다.
 */
public interface RegionItemAvailability {

    /** 지역에서 제공하는 활성 품목. itemId 오름차순. */
    List<ItemRow> itemsIn(RegionRow region);

    boolean isAvailable(RegionRow region, ItemRow item);
}
