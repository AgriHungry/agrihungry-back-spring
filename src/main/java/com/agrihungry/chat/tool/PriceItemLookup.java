package com.agrihungry.chat.tool;

import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.service.PriceQueryService;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 가격 도구 밖의 기능(AI-2)이 도구와 <b>같은 이름 해석</b>({@link PriceCatalog})으로 지원 품목을 판정한다. */
@Component
@RequiredArgsConstructor
public class PriceItemLookup {

    private final PriceCatalog catalog;
    private final ObjectProvider<PriceQueryService> prices;

    /** 가격 조회 API가 켜져 있는가. 꺼져 있으면 지원 품목을 알 수 없다. */
    public boolean available() {
        return prices.getIfAvailable() != null;
    }

    /** 이름이 지원 품목 하나에 맞으면 그 품목. 없거나 여럿이거나 가격 조회가 꺼져 있으면 비어 있다. 글자가 없는 입력은 itemId로 보지 않는다. */
    public Optional<Item> findByName(String name) {
        if (!available() || name.chars().noneMatch(Character::isLetter)) {
            return Optional.empty();
        }
        return catalog.findItem(Map.of("item", name));
    }
}
