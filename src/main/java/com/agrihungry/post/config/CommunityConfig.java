package com.agrihungry.post.config;

import com.agrihungry.post.catalog.ConfigItemCatalog;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.catalog.PriceItemCatalog;
import com.agrihungry.price.mapper.PriceCatalogMapper;
import com.agrihungry.price.service.RegionItemAvailability;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CommunityProperties.class)
public class CommunityConfig {

    /**
     * {@code app.community.item-source}로 고른 품목 카탈로그 하나. {@code price-catalog}는 가격 조회 API의 조합 제공 규칙이 있어야 하며, 그 빈은 조회 API가 켜진
     * 경우({@code PriceReadApiGate})에만 있다. 없으면 빈 카탈로그로 조용히 뜨지 않고 기동에 실패한다. 프로필은 따지지 않는다: {@code prod}에서 조회 API를 켜는 조건은
     * {@code PriceReadApiGate}가 정한다. 기존 {@code post.item_id}가 있는 DB에서의 전환은 코드가 막지 못하므로 ID 대조가 먼저다({@code docs/price/price-read-api.md} 7장).
     */
    @Bean
    ItemCatalog itemCatalog(
            CommunityProperties properties,
            ObjectProvider<PriceCatalogMapper> priceCatalog,
            ObjectProvider<RegionItemAvailability> availability) {
        if (!properties.itemSource().equals(CommunityProperties.ITEM_SOURCE_PRICE_CATALOG)) {
            return new ConfigItemCatalog(properties);
        }
        RegionItemAvailability provided = availability.getIfAvailable();
        if (provided == null) {
            throw new IllegalStateException(
                    "app.community.item-source=price-catalog는 가격 조회 API가 켜져 있어야 합니다(app.price.read-api.enabled=true).");
        }
        return new PriceItemCatalog(priceCatalog.getObject(), provided);
    }
}
