package com.agrihungry.post.catalog;

import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.service.RegionItemAvailability;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 가격 카탈로그({@code price_item})를 읽는 품목 어댑터({@code app.community.item-source=price-catalog}).
 *
 * <p><b>잠정.</b> 게시글에 달 수 있는 품목은 I-1(지역 미지정)이 노출하는 집합과 같게 둔다: 활성 품목이며 활성 지역 하나 이상이 제공하는 것
 * ({@link RegionItemAvailability}). 최종 공통 품목 ID·제공 목록은 SCRUM-44/69에서 정해지지 않았다. 이름은 {@code price_item.product_name}(I-1
 * {@code name})이라 품종·등급·단위만 다른 품목은 같은 이름이 된다. 캐시는 없다.
 */
public class PriceItemCatalog implements ItemCatalog {

    private final PriceCatalogJdbcRepository catalog;
    private final RegionItemAvailability availability;

    public PriceItemCatalog(PriceCatalogJdbcRepository catalog, RegionItemAvailability availability) {
        this.catalog = catalog;
        this.availability = availability;
    }

    @Override
    public Optional<CatalogItem> find(long itemId) {
        return Optional.ofNullable(findAll(List.of(itemId)).get(itemId));
    }

    /** ID 수와 무관하게 품목 IN 조회 한 번과 활성 지역 조회 한 번이다. 활성 품목이 하나도 없으면 지역은 읽지 않는다. */
    @Override
    public Map<Long, CatalogItem> findAll(Collection<Long> itemIds) {
        List<ItemRow> items = catalog.activeItemsByIds(
                itemIds.stream().filter(Objects::nonNull).collect(Collectors.toSet()));
        if (items.isEmpty()) {
            return Map.of();
        }
        List<RegionRow> regions = catalog.activeRegions();
        return items.stream()
                .filter(item -> regions.stream().anyMatch(region -> availability.isAvailable(region, item)))
                .map(item -> new CatalogItem(item.id(), item.productName()))
                .collect(Collectors.toMap(CatalogItem::itemId, Function.identity()));
    }
}
