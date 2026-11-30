package com.agrihungry.post.catalog;

import com.agrihungry.post.config.CommunityProperties;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** {@code app.community.items} 설정에서 읽는 품목 어댑터. 코드에는 품목을 두지 않는다. */
public class ConfigItemCatalog implements ItemCatalog {

    private final Map<Long, CatalogItem> items = new HashMap<>();

    public ConfigItemCatalog(CommunityProperties properties) {
        properties
                .items()
                .forEach(item -> items.put(
                        item.id(), new CatalogItem(item.id(), item.name().strip())));
    }

    @Override
    public Optional<CatalogItem> find(long itemId) {
        return Optional.ofNullable(items.get(itemId));
    }

    @Override
    public Map<Long, CatalogItem> findAll(Collection<Long> itemIds) {
        Map<Long, CatalogItem> found = new HashMap<>();
        for (Long id : itemIds) {
            CatalogItem item = id == null ? null : items.get(id);
            if (item != null) {
                found.put(id, item);
            }
        }
        return found;
    }
}
