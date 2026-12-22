package com.agrihungry.price.service;

import static com.agrihungry.price.ServiceCatalogFixture.APPLE;
import static com.agrihungry.price.ServiceCatalogFixture.ONION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.ItemSourceRow;
import com.agrihungry.price.mapper.PriceCatalogMapper.RegionRow;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** 서비스 목록의 DB 대조와 {@code docs/price/price-read-api.md} 6장의 제공 동작(DB 없음, 저장소는 대역). */
class ServiceListRegionItemAvailabilityTest {

    private static final RegionRow CHUNCHEON = new RegionRow(101, "3211", "춘천", true);
    private static final RegionRow OTHER = new RegionRow(9, "9001", "목록밖", true);
    private static final ItemRow ONION_ROW = new ItemRow(101, "양파", "양파", "상품", "1kg", true);
    private static final ItemRow APPLE_ROW = new ItemRow(102, "사과", "후지", "상품", "10개", true);
    private static final ItemRow OUTSIDE = new ItemRow(7, "목록밖", "-", "-", "1개", true);

    private PriceCatalogMapper catalog;

    @BeforeEach
    void setUp() {
        catalog = ServiceCatalogFixture.repositoryDouble();
        when(catalog.activeItemsByIds(anyCollection())).thenAnswer(call -> {
            Collection<Long> ids = call.getArgument(0);
            return Stream.of(OUTSIDE, ONION_ROW, APPLE_ROW)
                    .filter(i -> ids.contains(i.id()))
                    .toList();
        });
    }

    private ServiceListRegionItemAvailability bundled() {
        return new ServiceListRegionItemAvailability(catalog, ServiceItemList.bundled());
    }

    @Test
    @DisplayName("지정 지역은 목록에 있고 활성인 품목만, 목록 밖 지역·품목과 비활성은 제공하지 않는다")
    void offersOnlyListedActive() {
        ServiceListRegionItemAvailability availability = bundled();

        assertThat(availability.itemsIn(CHUNCHEON)).containsExactly(ONION_ROW, APPLE_ROW);
        assertThat(availability.isAvailable(CHUNCHEON, ONION_ROW)).isTrue();
        assertThat(availability.isAvailable(CHUNCHEON, OUTSIDE)).isFalse();
        assertThat(availability.itemsIn(OTHER)).isEmpty();
        assertThat(availability.isAvailable(OTHER, ONION_ROW)).isFalse();

        RegionRow inactiveRegion = new RegionRow(101, "3211", "춘천", false);
        assertThat(availability.itemsIn(inactiveRegion)).isEmpty();
        assertThat(availability.isAvailable(inactiveRegion, ONION_ROW)).isFalse();
        assertThat(availability.isAvailable(CHUNCHEON, new ItemRow(101, "양파", "양파", "상품", "1kg", false)))
                .isFalse();
    }

    @Test
    @DisplayName("저장소 목록: 성남·춘천은 11품목, 나머지 12지역은 12품목이고 성남 바나나·춘천 시금치는 제공하지 않는다")
    void itemCountsPerRegion() {
        List<ItemRow> rows = ServiceCatalogFixture.ITEMS.stream()
                .map(i -> new ItemRow(i.id(), i.productName(), i.varietyName(), i.gradeName(), i.unit(), true))
                .toList();
        when(catalog.activeItemsByIds(anyCollection())).thenAnswer(call -> {
            Collection<Long> ids = call.getArgument(0);
            return rows.stream().filter(i -> ids.contains(i.id())).toList();
        });
        ServiceListRegionItemAvailability availability = bundled();

        for (ServiceCatalogFixture.Region region : ServiceCatalogFixture.REGIONS) {
            RegionRow row = new RegionRow(region.id(), region.code(), region.name(), true);
            int expected = region.code().equals("3112") || region.code().equals("3211") ? 11 : 12;
            assertThat(availability.itemsIn(row)).as(region.name()).hasSize(expected);
            for (ItemRow item : rows) {
                boolean excluded = (region.code().equals("3112") && item.id() == 105)
                        || (region.code().equals("3211") && item.id() == 111);
                assertThat(availability.isAvailable(row, item))
                        .as(region.name() + " " + item.productName())
                        .isEqualTo(!excluded);
            }
        }
    }

    @Test
    @DisplayName("active=false 조합은 제공하지 않고 같은 품목의 다른 지역 조합은 그대로다")
    void inactiveCombination() {
        ServiceItemList list = withCombinations(List.of(
                new ServiceItemList.Combination("3211", 101, true),
                new ServiceItemList.Combination("3211", 102, false),
                new ServiceItemList.Combination("3214", 102, true)));
        ServiceListRegionItemAvailability availability = new ServiceListRegionItemAvailability(catalog, list);

        assertThat(availability.itemsIn(CHUNCHEON)).containsExactly(ONION_ROW);
        assertThat(availability.isAvailable(CHUNCHEON, APPLE_ROW)).isFalse();
        assertThat(availability.isAvailable(new RegionRow(102, "3214", "강릉", true), APPLE_ROW))
                .isTrue();
    }

    static Stream<ItemSourceRow> differentSources() {
        return Stream.of(
                new ItemSourceRow(101, "201", "245", "00", "04", "1kg"),
                new ItemSourceRow(101, "200", "246", "00", "04", "1kg"),
                new ItemSourceRow(101, "200", "245", "0", "04", "1kg"),
                new ItemSourceRow(101, "200", "245", "00", "05", "1kg"),
                new ItemSourceRow(101, "200", "245", "00", "04", "1KG"),
                new ItemSourceRow(101, "200", "245", "00", "04", "1kg "));
    }

    @ParameterizedTest
    @MethodSource("differentSources")
    @DisplayName("원천 다섯 값 중 하나라도(앞자리 0·대소문자·공백 포함) 다르면 기동 실패")
    void sourceMismatch(ItemSourceRow actual) {
        when(catalog.findItemSource(101)).thenReturn(Optional.of(actual));

        assertThatThrownBy(this::bundled)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("일치하지 않습니다")
                .hasMessageContaining("service-actual-v3");
    }

    @Test
    @DisplayName("목록의 itemId가 DB에 없으면 기동 실패")
    void missingItem() {
        when(catalog.findItemSource(APPLE.id())).thenReturn(Optional.empty());

        assertThatThrownBy(this::bundled).hasMessageContaining("DB=행 없음");
    }

    @Test
    @DisplayName("DB에 없는 지역코드가 목록에 있으면 기동 실패(active=false 조합이어도)")
    void unknownRegion() {
        List<ServiceItemList.Combination> combinations =
                new ArrayList<>(ServiceItemList.bundled().combinations());
        combinations.add(new ServiceItemList.Combination("9999", ONION.id(), false));

        assertThatThrownBy(() -> new ServiceListRegionItemAvailability(catalog, withCombinations(combinations)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'9999'");
    }

    private static ServiceItemList withCombinations(List<ServiceItemList.Combination> combinations) {
        ServiceItemList list = ServiceItemList.bundled();
        return new ServiceItemList(
                list.listVersion(),
                list.effectiveDate(),
                list.approvalStatus(),
                list.evidence(),
                list.items(),
                combinations);
    }
}
