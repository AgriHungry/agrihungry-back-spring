package com.agrihungry.price;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemSourceRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import com.agrihungry.price.service.ServiceItemList;
import java.util.List;
import java.util.Optional;

/**
 * 1단계 서비스 카탈로그의 <b>기대값</b>. 마이그레이션·제공 목록 파일에서 읽지 않고 ML 인계 문서(scrum69-actual-catalog-handoff.md 2장)의 값을 따로 적어
 * 두 산출물을 대조한다. 가격 값은 없다.
 */
public final class ServiceCatalogFixture {

    public record Region(long id, String code, String name) {}

    public record Item(
            long id,
            String categoryCode,
            String productCode,
            String varietyCode,
            String gradeCode,
            String unit,
            String productName,
            String varietyName,
            String gradeName) {

        public ItemSourceRow source() {
            return new ItemSourceRow(id, categoryCode, productCode, varietyCode, gradeCode, unit);
        }
    }

    public static final List<Region> REGIONS = List.of(
            new Region(101, "3211", "춘천"),
            new Region(102, "3214", "강릉"),
            new Region(103, "3311", "청주"),
            new Region(104, "3511", "전주"),
            new Region(105, "3711", "포항"));

    public static final Item ONION = new Item(101, "200", "245", "00", "04", "1kg", "양파", "양파", "상품");

    public static final Item APPLE = new Item(102, "400", "411", "05", "04", "10개", "사과", "후지", "상품");

    public static final List<Item> ITEMS = List.of(ONION, APPLE);

    private ServiceCatalogFixture() {}

    /** 저장소 목록에서 승인 상태만 {@code approved}로 바꾼 <b>테스트용</b> 목록. {@code prod} 기동 테스트에 빈으로 넣는다. 실제 승인이 아니다. */
    public static ServiceItemList approvedList() {
        return withStatus(ServiceItemList.ApprovalStatus.APPROVED);
    }

    public static ServiceItemList withStatus(ServiceItemList.ApprovalStatus status) {
        ServiceItemList list = ServiceItemList.bundled();
        return new ServiceItemList(
                list.listVersion(), list.effectiveDate(), status, list.evidence(), list.items(), list.combinations());
    }

    /** 초기 행과 같은 값을 돌려주는 저장소 대역(DB 없는 테스트용). */
    public static PriceCatalogJdbcRepository repositoryDouble() {
        PriceCatalogJdbcRepository catalog = mock(PriceCatalogJdbcRepository.class);
        ITEMS.forEach(item -> when(catalog.findItemSource(item.id())).thenReturn(Optional.of(item.source())));
        REGIONS.forEach(region -> when(catalog.findRegionByCode(region.code()))
                .thenReturn(Optional.of(new RegionRow(region.id(), region.code(), region.name(), true))));
        return catalog;
    }
}
