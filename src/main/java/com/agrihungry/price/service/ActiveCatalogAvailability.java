package com.agrihungry.price.service;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * <b>임시 규칙(BE 제안, 팀 결정 아님):</b> 활성 지역에서는 모든 활성 품목을 제공한다고 본다.
 *
 * <p>근거는 지금 있는 것뿐이다. 스키마에 조합 테이블이 없고, ML 수집 계획({@code build_plan})도 카탈로그 품목 × 지역의 데카르트 곱을 요청한다. 이것은 "모든
 * 조합을 지원한다"는 결정이 아니며, 실제 지원 범위(W30)와 조합 표현(R8)이 정해지면 교체해야 한다. 이 규칙에서는 {@code ITEM_NOT_AVAILABLE_IN_REGION}이
 * 나오지 않는다(비활성 품목은 {@code ITEM_NOT_FOUND}).
 *
 * <p>이 가정이 공개 API로 새지 않도록 {@link PriceReadApiGate}가 켜졌을 때(개발·테스트 전용)만 빈으로 등록된다. 운영에서 켜려면 이 클래스를 팀이 정한 조합
 * 표현으로 <b>교체</b>해야 한다 — 스위치를 켜는 것으로 해결되지 않는다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
public class ActiveCatalogAvailability implements RegionItemAvailability {

    private final PriceCatalogJdbcRepository catalog;

    @Override
    public List<ItemRow> itemsIn(RegionRow region) {
        return region.active() ? catalog.activeItems() : List.of();
    }

    @Override
    public boolean isAvailable(RegionRow region, ItemRow item) {
        return region.active() && item.active();
    }
}
