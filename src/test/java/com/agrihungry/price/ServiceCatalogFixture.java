package com.agrihungry.price;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemSourceRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import com.agrihungry.price.service.ServiceItemList;
import java.util.List;
import java.util.Optional;

/**
 * 서비스 카탈로그의 <b>기대값</b>. 마이그레이션·제공 목록 파일에서 읽지 않고 ML 문서(scrum69-actual-catalog-handoff.md 2장,
 * scrum121-item-expansion.md 5·9장)의 값을 따로 적어 두 산출물을 대조한다. 105~114의 화면 이름은 SCRUM-124에서 BE가 정한 값이다. 가격 값은 없다.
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
            new Region(105, "3711", "포항"),
            // V202612071000이 더한 9곳(SCRUM-41). I-0은 이 ID 순서(기존 5곳 먼저)로 내려준다.
            new Region(106, "3111", "수원"),
            new Region(107, "3112", "성남"),
            new Region(108, "3138", "고양"),
            new Region(109, "3145", "용인"),
            new Region(110, "3411", "천안"),
            new Region(111, "3613", "순천"),
            new Region(112, "3714", "안동"),
            new Region(113, "3814", "창원"),
            new Region(114, "3911", "제주"));

    /** 기존 5곳(V202612051000). 이 지역의 행·응답은 9곳 추가 뒤에도 그대로여야 한다. */
    public static final List<Region> ORIGINAL_REGIONS = REGIONS.subList(0, 5);

    /** 9곳 추가(V202612071000). */
    public static final List<Region> ADDED_REGIONS = REGIONS.subList(5, 14);

    /** I-0이 내려주는 지역코드 순서(지역 ID 오름차순, P8). */
    public static final List<String> REGION_CODES_IN_API_ORDER =
            REGIONS.stream().map(Region::code).toList();

    public static final Item ONION = new Item(101, "200", "245", "00", "04", "1kg", "양파", "양파", "상품");

    public static final Item APPLE = new Item(102, "400", "411", "05", "04", "10개", "사과", "후지", "상품");

    public static final Item BANANA = new Item(105, "400", "418", "02", "04", "100g", "바나나", "바나나", "상품");

    public static final Item GARLIC = new Item(106, "200", "258", "01", "04", "1kg", "깐마늘", "깐마늘", "상품");

    public static final Item CARROT = new Item(107, "200", "232", "01", "04", "1kg", "당근", "당근", "상품");

    public static final Item TOMATO = new Item(108, "200", "225", "00", "04", "1kg", "토마토", "토마토", "상품");

    public static final Item SWEET_POTATO = new Item(109, "100", "151", "00", "04", "1kg", "고구마", "밤고구마", "상품");

    public static final Item GREEN_ONION = new Item(110, "200", "246", "00", "04", "1kg", "대파", "대파", "상품");

    public static final Item SPINACH = new Item(111, "200", "213", "00", "04", "100g", "시금치", "시금치", "상품");

    public static final Item CHEONGYANG = new Item(112, "200", "242", "03", "04", "100g", "청양고추", "청양고추", "상품");

    public static final Item LETTUCE = new Item(113, "200", "214", "01", "04", "100g", "상추", "적상추", "상품");

    public static final Item ENOKI = new Item(114, "300", "316", "00", "04", "150g", "팽이버섯", "팽이버섯", "상품");

    /** itemId 오름차순. 103·104는 예약이라 없다. */
    public static final List<Item> ITEMS = List.of(
            ONION,
            APPLE,
            BANANA,
            GARLIC,
            CARROT,
            TOMATO,
            SWEET_POTATO,
            GREEN_ONION,
            SPINACH,
            CHEONGYANG,
            LETTUCE,
            ENOKI);

    /** 그 지역에서 제공하는 품목(itemId 오름차순). 성남은 바나나, 춘천은 시금치를 뺀다. */
    public static List<Item> offeredIn(String regionCode) {
        return ITEMS.stream()
                .filter(item -> !(regionCode.equals("3112") && item == BANANA))
                .filter(item -> !(regionCode.equals("3211") && item == SPINACH))
                .toList();
    }

    /** JSON 경로 대조용 itemId(int). */
    public static Object[] offeredIds(String regionCode) {
        return offeredIn(regionCode).stream().map(item -> (int) item.id()).toArray();
    }

    private ServiceCatalogFixture() {}

    /** 저장소 목록에서 승인 상태만 바꾼 <b>테스트용</b> 목록. {@code prod}의 거부 시험 등에 빈으로 넣는다. */
    public static ServiceItemList withStatus(ServiceItemList.ApprovalStatus status) {
        ServiceItemList list = ServiceItemList.bundled();
        return new ServiceItemList(
                list.listVersion(), list.effectiveDate(), status, list.evidence(), list.items(), list.combinations());
    }

    /** 초기 행과 같은 값을 돌려주는 저장소 대역(DB 없는 테스트용). */
    public static PriceCatalogMapper repositoryDouble() {
        PriceCatalogMapper catalog = mock(PriceCatalogMapper.class);
        ITEMS.forEach(item -> when(catalog.findItemSource(item.id())).thenReturn(Optional.of(item.source())));
        REGIONS.forEach(region -> when(catalog.findRegionByCode(region.code()))
                .thenReturn(Optional.of(new RegionRow(region.id(), region.code(), region.name(), true))));
        return catalog;
    }
}
