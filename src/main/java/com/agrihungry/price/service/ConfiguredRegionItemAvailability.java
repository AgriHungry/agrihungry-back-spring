package com.agrihungry.price.service;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.ItemRow;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository.RegionRow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * <b>개발·테스트 검증용</b> 지역 × 품목 허용 목록. 설정으로 주입된 조합만 "제공"으로 본다. 운영 목록이 아니다. 서비스 목록은 {@link ServiceListRegionItemAvailability}이며
 * {@value PriceReadApiGate#AVAILABILITY_SOURCE_PROPERTY}가 없거나 {@code config}일 때 이 구현을 쓴다.
 *
 * <p>설정 키: {@value #REGIONS_PROPERTY}{@code .<regionCode>=<itemId>,<itemId>...}. 값은 {@code price_item.id}(공통 숫자 itemId 방향, Notion 승인).
 *
 * <ul>
 *   <li><b>기본은 빈 목록 = 아무 조합도 제공하지 않는다.</b> 활성 지역 × 활성 품목을 암묵적으로 승인하지 않는다. 저장소의 어떤 설정 파일도 목록을 넣지 않는다(예시는 합성 테스트에서만).
 *   <li>지정 지역은 목록에 있고 <b>활성</b>인 품목만 제공한다. 목록에 없는 지역·품목, 비활성 지역·품목, 카탈로그에 없는 itemId는 제공하지 않는다(조용히 무시).
 *   <li>같은 itemId가 목록에 중복되어도 한 번만 나온다. 결과는 itemId 오름차순.
 *   <li>{@link PriceReadApiGate}가 켜지고 출처가 {@code config}일 때만 빈으로 등록된다. {@code prod}에서는 게이트가 이 출처를 거부한다.
 * </ul>
 */
@Component
@ConditionalOnProperty(name = PriceReadApiGate.ENABLED_PROPERTY, havingValue = "true")
@ConditionalOnProperty(
        name = PriceReadApiGate.AVAILABILITY_SOURCE_PROPERTY,
        havingValue = PriceReadApiGate.SOURCE_CONFIG,
        matchIfMissing = true)
public class ConfiguredRegionItemAvailability implements RegionItemAvailability {

    public static final String REGIONS_PROPERTY = PriceReadApiGate.CONFIGURED_REGIONS_PROPERTY;

    private final PriceCatalogJdbcRepository catalog;
    private final Map<String, Set<Long>> allowed;

    @Autowired
    public ConfiguredRegionItemAvailability(PriceCatalogJdbcRepository catalog, Environment environment) {
        this(catalog, bind(environment));
    }

    /** 합성 테스트용: 설정 바인딩 없이 허용 목록을 직접 준다. */
    public ConfiguredRegionItemAvailability(PriceCatalogJdbcRepository catalog, Map<String, Set<Long>> allowed) {
        this.catalog = catalog;
        this.allowed = Map.copyOf(allowed);
    }

    private static Map<String, Set<Long>> bind(Environment environment) {
        Map<String, List<Long>> raw = Binder.get(environment)
                .bind(
                        REGIONS_PROPERTY,
                        Bindable.<Map<String, List<Long>>>of(ResolvableType.forClassWithGenerics(
                                Map.class,
                                ResolvableType.forClass(String.class),
                                ResolvableType.forClassWithGenerics(List.class, Long.class))))
                .orElse(Map.of());
        return raw.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> Set.copyOf(e.getValue())));
    }

    @Override
    public List<ItemRow> itemsIn(RegionRow region) {
        Set<Long> ids = allowed.getOrDefault(region.regionCode(), Set.of());
        if (!region.active() || ids.isEmpty()) {
            return List.of();
        }
        return catalog.activeItems().stream().filter(i -> ids.contains(i.id())).toList();
    }

    @Override
    public boolean isAvailable(RegionRow region, ItemRow item) {
        return region.active()
                && item.active()
                && allowed.getOrDefault(region.regionCode(), Set.of()).contains(item.id());
    }
}
