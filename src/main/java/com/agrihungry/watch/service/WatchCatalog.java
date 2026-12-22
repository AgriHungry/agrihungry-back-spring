package com.agrihungry.watch.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.service.RegionItemAvailability;
import com.agrihungry.watch.mapper.WatchGroupMapper.WatchItemRow;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 관찰 항목의 지역·품목 확인. 가격 조회 API(I-1·I-3)와 같은 규칙을 쓴다: 활성 지역 → 활성 품목 → {@link RegionItemAvailability}의 제공 조합 순으로 검사하고 오류 코드도
 * 같다({@code REGION_NOT_FOUND}·{@code ITEM_NOT_FOUND}·{@code ITEM_NOT_AVAILABLE_IN_REGION}).
 *
 * <p>제공 조합 규칙 빈은 가격 조회 API가 켜졌을 때만 있다({@link PriceReadApiGate}). 그래서 {@code PriceQueryService}에 의존하지 않고 빈을 선택적으로 받는다. 꺼져 있으면
 * 항목 추가는 503 {@code PRICE_API_UNAVAILABLE}이고, 이미 저장된 항목의 {@code offered}는 판단할 수 없어 {@code null}이다(계약 v1.1).
 */
@Component
public class WatchCatalog {

    private final PriceReadApiGate gate;
    private final PriceCatalogMapper catalog;
    private final ObjectProvider<RegionItemAvailability> availability;

    public WatchCatalog(
            PriceReadApiGate gate, PriceCatalogMapper catalog, ObjectProvider<RegionItemAvailability> availability) {
        this.gate = gate;
        this.catalog = catalog;
        this.availability = availability;
    }

    /** 검사를 통과한 시세 계열. */
    public record Resolved(long regionId, long itemId) {}

    /** 가격 조회 기능이 켜져 있고 제공 조합 규칙이 있는지. 꺼져 있으면 시세는 {@code UNAVAILABLE}이다. */
    public boolean priceEnabled() {
        return gate.enabled() && availability.getIfAvailable() != null;
    }

    /** 항목 추가 전 검사. 꺼져 있으면 503 {@code PRICE_API_UNAVAILABLE}. */
    public void requirePriceEnabled() {
        if (!priceEnabled()) {
            throw new BusinessException(ErrorCode.PRICE_API_UNAVAILABLE);
        }
    }

    /** 지역 → 품목 → 조합 순(I-3과 같다). 지역·품목이 모두 없으면 {@code REGION_NOT_FOUND}. */
    public Resolved resolve(String regionCode, long itemId) {
        RegionItemAvailability rules = availability.getIfAvailable();
        if (!gate.enabled() || rules == null) {
            throw new BusinessException(ErrorCode.PRICE_API_UNAVAILABLE);
        }
        RegionRow region = catalog.findRegionByCode(regionCode)
                .filter(RegionRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.REGION_NOT_FOUND));
        ItemRow item = catalog.findItem(itemId)
                .filter(ItemRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.ITEM_NOT_FOUND));
        if (!rules.isAvailable(region, item)) {
            throw new BusinessException(ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION);
        }
        return new Resolved(region.id(), item.id());
    }

    /** 저장된 항목이 지금도 그 지역의 제공 조합인지. 행에 함께 읽은 카탈로그 열로 판단하며 따로 조회하지 않는다. 가격 기능이 꺼져 있으면 판단할 수 없어 {@code null}(계약 v1.1). */
    public Boolean offered(WatchItemRow row) {
        RegionItemAvailability rules = availability.getIfAvailable();
        if (!gate.enabled() || rules == null) {
            return null;
        }
        return rules.isAvailable(
                new RegionRow(row.regionId(), row.regionCode(), row.regionName(), row.regionActive()),
                new ItemRow(
                        row.itemId(),
                        row.productName(),
                        row.varietyName(),
                        row.gradeName(),
                        row.unit(),
                        row.itemActive()));
    }
}
