package com.agrihungry.post.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.post.catalog.ItemCatalog.CatalogItem;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.service.ConfiguredRegionItemAvailability;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 가격 카탈로그 품목 어댑터의 집합 규칙과 조회 횟수(저장소 대역, 합성 값). */
class PriceItemCatalogTest {

    private final PriceCatalogJdbcRepository repository = mock(PriceCatalogJdbcRepository.class);
    private final PriceItemCatalog catalog = new PriceItemCatalog(
            repository,
            new ConfiguredRegionItemAvailability(repository, Map.of("9001", Set.of(1L), "9002", Set.of(2L))));

    @Test
    @DisplayName("활성 지역이 제공하는 품목만 돌려주고, 품목은 IN 한 번·지역은 한 번만 읽는다")
    void onlyItemsOfferedByAnActiveRegion() {
        when(repository.activeItemsByIds(Set.of(1L, 2L, 3L, 4L))).thenReturn(List.of(item(1), item(2), item(3)));
        // 9002는 활성 지역이 아니므로 activeRegions에 없다.
        when(repository.activeRegions()).thenReturn(List.of(new RegionRow(10, "9001", "합성지역", true)));

        Map<Long, CatalogItem> found = catalog.findAll(Arrays.asList(1L, 2L, 3L, 4L, null));

        assertThat(found).containsExactly(Map.entry(1L, new CatalogItem(1, "합성품목1")));
        verify(repository, times(1)).activeItemsByIds(any());
        verify(repository, times(1)).activeRegions();
        verify(repository, never()).activeItems();
        verify(repository, never()).findItem(1L);
    }

    @Test
    @DisplayName("find도 같은 규칙이며 활성 품목이 없으면 지역을 읽지 않는다")
    void findFollowsTheSameRule() {
        when(repository.activeItemsByIds(Set.of(1L))).thenReturn(List.of(item(1)));
        when(repository.activeRegions()).thenReturn(List.of(new RegionRow(10, "9001", "합성지역", true)));

        assertThat(catalog.find(1)).contains(new CatalogItem(1, "합성품목1"));
        assertThat(catalog.find(9)).isEmpty();
        verify(repository, times(1)).activeRegions();
    }

    private static ItemRow item(long id) {
        return new ItemRow(id, "합성품목" + id, "합성품종", "합성등급", "1개", true);
    }
}
