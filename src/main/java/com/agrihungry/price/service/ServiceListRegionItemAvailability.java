package com.agrihungry.price.service;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemSourceRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * BE가 버전 관리하는 서비스 제공 목록({@link ServiceItemList})으로 지역 × 품목 제공 여부를 정한다
 * ({@value PriceReadApiGate#AVAILABILITY_SOURCE_PROPERTY}{@code =service-list}).
 *
 * <p>{@code prod} 프로필에서는 목록의 {@code approval_status}가 {@code approved}여야 하며 아니면 기동에 실패한다. {@code local}·{@code test}는 {@code pending}도
 * 읽는다.
 *
 * <p>기동할 때 목록의 itemId·원천 다섯 값·지역코드를 DB 카탈로그와 대조하고 하나라도 다르면 기동에 실패한다. 대조는 기동 때 한 번이며 그 뒤의 DB 변경은 다시
 * 대조하지 않는다({@code active} 플래그는 요청마다 읽는다). 목록에 있어도 비활성 지역·품목과 {@code active=false} 조합은 제공하지 않는다.
 */
@Component
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@ConditionalOnProperty(
        name = PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY,
        havingValue = PriceReadApiGate.SOURCE_SERVICE_LIST)
public class ServiceListRegionItemAvailability implements RegionItemAvailability {

    private static final Logger log = LoggerFactory.getLogger(ServiceListRegionItemAvailability.class);

    private final PriceCatalogJdbcRepository catalog;
    private final Map<String, Set<Long>> offered;

    /**
     * {@code gate}를 받으므로 켜는 조건 검사가 목록 대조보다 먼저 끝난다. 앱은 {@link ServiceItemList} 빈을 등록하지 않으므로 저장소의 목록을 읽는다. 빈은 테스트가 목록을
     * 바꿔 넣는 자리다.
     */
    @Autowired
    public ServiceListRegionItemAvailability(
            PriceCatalogJdbcRepository catalog, PriceReadApiGate gate, ObjectProvider<ServiceItemList> replacement) {
        this(catalog, requireApprovedInProduction(gate, replacement.getIfAvailable(ServiceItemList::bundled)));
    }

    public ServiceListRegionItemAvailability(PriceCatalogJdbcRepository catalog, ServiceItemList list) {
        verify(catalog, list);
        this.catalog = catalog;
        this.offered = list.combinations().stream()
                .filter(ServiceItemList.Combination::active)
                .collect(Collectors.groupingBy(
                        ServiceItemList.Combination::regionCode,
                        Collectors.mapping(ServiceItemList.Combination::itemId, Collectors.toSet())));
        log.info(
                "가격 제공 목록 {} (적용일 {}, {}) 조합 {}건을 DB 카탈로그와 대조했습니다.",
                list.listVersion(),
                list.effectiveDate(),
                list.approvalStatus().value(),
                list.combinations().size());
    }

    private static ServiceItemList requireApprovedInProduction(PriceReadApiGate gate, ServiceItemList list) {
        if (gate.production() && list.approvalStatus() != ServiceItemList.ApprovalStatus.APPROVED) {
            throw new IllegalStateException("prod에서는 승인된(approval_status=approved) 제공 목록만 켤 수 있습니다: 목록 "
                    + list.listVersion() + ", 상태 " + list.approvalStatus().value() + ".");
        }
        return list;
    }

    private static void verify(PriceCatalogJdbcRepository catalog, ServiceItemList list) {
        for (ServiceItemList.Item item : list.items()) {
            ItemSourceRow expected = new ItemSourceRow(
                    item.itemId(),
                    item.categoryCode(),
                    item.productCode(),
                    item.varietyCode(),
                    item.gradeCode(),
                    item.unit());
            ItemSourceRow actual = catalog.findItemSource(item.itemId()).orElse(null);
            if (!expected.equals(actual)) {
                throw mismatch(list, "품목이 다릅니다. 목록=" + expected + ", DB=" + (actual == null ? "행 없음" : actual));
            }
        }
        list.combinations().stream()
                .map(ServiceItemList.Combination::regionCode)
                .distinct()
                .forEach(code -> {
                    if (catalog.findRegionByCode(code)
                            .filter(region -> region.regionCode().equals(code))
                            .isEmpty()) {
                        throw mismatch(list, "DB 카탈로그에 없는 지역코드입니다: '" + code + "'");
                    }
                });
    }

    private static IllegalStateException mismatch(ServiceItemList list, String detail) {
        return new IllegalStateException("제공 목록 " + list.listVersion() + "과 DB 가격 카탈로그가 일치하지 않습니다. " + detail);
    }

    @Override
    public List<ItemRow> itemsIn(RegionRow region) {
        if (!region.active()) {
            return List.of();
        }
        return catalog.activeItemsByIds(offered.getOrDefault(region.regionCode(), Set.of()));
    }

    @Override
    public boolean isAvailable(RegionRow region, ItemRow item) {
        return region.active()
                && item.active()
                && offered.getOrDefault(region.regionCode(), Set.of()).contains(item.id());
    }
}
