package com.agrihungry.price.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 개발·테스트 전용 허용 목록의 규칙. 지역 코드·itemId는 모두 합성 값이며 팀이 승인한 운영 조합이 아니다(운영 목록은 아직 없다). */
class ConfiguredRegionItemAvailabilityTest {

    private static final RegionRow A = new RegionRow(1, "A1", "합성지역A", true);
    private static final RegionRow B = new RegionRow(2, "B1", "합성지역B", true);
    private static final RegionRow C = new RegionRow(3, "C1", "합성지역C(미설정)", true);
    private static final RegionRow OFF = new RegionRow(4, "D1", "합성지역D(비활성)", false);
    private static final ItemRow X = new ItemRow(10, "품목X", "v", "g", "u", true);
    private static final ItemRow Y = new ItemRow(20, "품목Y", "v", "g", "u", true);
    private static final ItemRow Z = new ItemRow(30, "품목Z", "v", "g", "u", true);
    private static final ItemRow OFF_ITEM = new ItemRow(40, "품목W(비활성)", "v", "g", "u", false);

    private PriceCatalogJdbcRepository catalog;

    @BeforeEach
    void setUp() {
        catalog = mock(PriceCatalogJdbcRepository.class);
        when(catalog.activeItems()).thenReturn(List.of(X, Y, Z)); // itemId 오름차순, 비활성 제외
    }

    private ConfiguredRegionItemAvailability with(Map<String, Set<Long>> allowed) {
        return new ConfiguredRegionItemAvailability(catalog, allowed);
    }

    @Test
    @DisplayName("기본(빈 목록): 활성 지역 × 활성 품목도 암묵 승인하지 않는다")
    void emptyDefault_providesNothing() {
        ConfiguredRegionItemAvailability availability = with(Map.of());
        assertThat(availability.itemsIn(A)).isEmpty();
        assertThat(availability.isAvailable(A, X)).isFalse();
    }

    @Test
    @DisplayName("지정 지역은 허용된 활성 품목만, 지역마다 다르고, itemId 오름차순")
    void perRegion_differentAndSorted() {
        ConfiguredRegionItemAvailability availability = with(Map.of("A1", Set.of(20L, 10L), "B1", Set.of(30L)));
        assertThat(availability.itemsIn(A)).containsExactly(X, Y);
        assertThat(availability.itemsIn(B)).containsExactly(Z);
        assertThat(availability.isAvailable(A, Y)).isTrue();
        assertThat(availability.isAvailable(A, Z)).isFalse(); // Z는 B에서만 제공 → 미지원 조합
        assertThat(availability.isAvailable(B, X)).isFalse();
    }

    @Test
    @DisplayName("미설정 지역·비활성 지역·비활성 품목·카탈로그에 없는 itemId는 제공하지 않는다")
    void unconfigured_inactive_unknown() {
        ConfiguredRegionItemAvailability availability = with(Map.of("A1", Set.of(10L, 40L, 999L), "D1", Set.of(10L)));
        assertThat(availability.itemsIn(C)).isEmpty();
        assertThat(availability.isAvailable(C, X)).isFalse();
        assertThat(availability.itemsIn(OFF)).isEmpty();
        assertThat(availability.isAvailable(OFF, X)).isFalse();
        assertThat(availability.itemsIn(A)).containsExactly(X); // 40(비활성)·999(없음)는 조용히 무시
        assertThat(availability.isAvailable(A, OFF_ITEM)).isFalse();
    }

    @Test
    @DisplayName("설정 키 app.price.read-api.availability.regions.<코드>에서 바인딩하고, 목록의 중복 itemId는 한 번만 나온다")
    void bindsFromEnvironment_dedupes() {
        MockEnvironment env = new MockEnvironment()
                .withProperty(ConfiguredRegionItemAvailability.REGIONS_PROPERTY + ".A1", "20,10,20");
        ConfiguredRegionItemAvailability availability = new ConfiguredRegionItemAvailability(catalog, env);
        assertThat(availability.itemsIn(A)).containsExactly(X, Y);
        assertThat(availability.itemsIn(B)).isEmpty();
    }

    @Test
    @DisplayName("설정이 없으면 빈 목록으로 바인딩된다")
    void noProperty_isEmpty() {
        assertThat(new ConfiguredRegionItemAvailability(catalog, new MockEnvironment()).itemsIn(A))
                .isEmpty();
    }
}
