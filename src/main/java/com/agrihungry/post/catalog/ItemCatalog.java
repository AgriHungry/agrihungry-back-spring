package com.agrihungry.post.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * 게시글이 참조하는 품목 카탈로그의 최소 계약(W26/W33 확정 전). 구현은 설정 기반 {@link ConfigItemCatalog}(기본)와 가격 카탈로그 {@link PriceItemCatalog}이며
 * {@code app.community.item-source}로 하나를 고른다.
 */
public interface ItemCatalog {

    Optional<CatalogItem> find(long itemId);

    /** 알려진 품목만 담은 맵. 목록 조회에서 한 번에 이름을 붙일 때 쓴다. */
    Map<Long, CatalogItem> findAll(Collection<Long> itemIds);

    record CatalogItem(long itemId, String name) {}
}
