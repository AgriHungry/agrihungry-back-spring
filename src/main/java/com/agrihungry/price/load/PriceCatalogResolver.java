package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import com.agrihungry.price.load.mapper.PriceWriteMapper.CatalogRow;
import java.util.HashMap;
import java.util.Map;

/**
 * 원천 코드 → {@code price_region.id}·{@code price_item.id}. 한 번의 적재 안에서만 쓴다. 카탈로그에 없으면 멈추고 행을 만들지 않는다(W1). 비활성 행에 써도 되는지는
 * 미결(price.md §8 #17)이라 거부한다.
 */
final class PriceCatalogResolver {

    record Ids(long regionId, long itemId) {}

    private final PriceWriteMapper repository;
    private final Map<SeriesId, Ids> cache = new HashMap<>();

    PriceCatalogResolver(PriceWriteMapper repository) {
        this.repository = repository;
    }

    Ids resolve(SeriesId series) {
        Ids cached = cache.get(series);
        if (cached != null) {
            return cached;
        }
        String at = series.location();
        CatalogRow region = repository
                .findRegion(series.region())
                .orElseThrow(() -> new PriceLoadException("REGION_NOT_IN_CATALOG", at));
        require(region.active(), "REGION_INACTIVE", at);
        // 단위가 다르면 다른 item이므로 단위 불일치도 여기서 "카탈로그에 없음"이 된다.
        CatalogRow item = repository
                .findItem(series)
                .orElseThrow(() -> new PriceLoadException("ITEM_OR_UNIT_NOT_IN_CATALOG", at));
        require(item.active(), "ITEM_INACTIVE", at);
        Ids ids = new Ids(region.id(), item.id());
        cache.put(series, ids);
        return ids;
    }
}
