package com.agrihungry.post.config;

import com.agrihungry.post.catalog.ConfigItemCatalog;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.catalog.PriceItemCatalog;
import com.agrihungry.price.repository.PriceCatalogJdbcRepository;
import com.agrihungry.price.service.RegionItemAvailability;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CommunityProperties.class)
public class CommunityConfig {

    /**
     * {@code app.community.item-source}로 고른 품목 카탈로그 하나. {@code price-catalog}는 가격 조회 API의 조합 제공 규칙이 있어야 하며, 그 빈은 조회 API가 켜진
     * 경우({@code PriceReadApiGate})에만 있다. 없으면 빈 카탈로그로 조용히 뜨지 않고 기동에 실패한다. 조회 API는 조건을 갖추면 {@code prod}에서도 켤 수 있지만
     * 게시글 품목 전환은 기존 {@code post.item_id} 대조가 남아 있어 {@code prod}에서 계속 거부한다.
     */
    @Bean
    ItemCatalog itemCatalog(
            CommunityProperties properties,
            ObjectProvider<PriceCatalogJdbcRepository> priceCatalog,
            ObjectProvider<RegionItemAvailability> availability,
            Environment environment) {
        if (!properties.itemSource().equals(CommunityProperties.ITEM_SOURCE_PRICE_CATALOG)) {
            return new ConfigItemCatalog(properties);
        }
        if (environment.matchesProfiles("prod")) {
            throw new IllegalStateException(
                    "app.community.item-source=price-catalog는 prod에서 켤 수 없습니다(local·test 프로필 전용, 기존 게시글 품목 ID 대조 전).");
        }
        RegionItemAvailability provided = availability.getIfAvailable();
        if (provided == null) {
            throw new IllegalStateException(
                    "app.community.item-source=price-catalog는 local·test 프로필 전용이며 가격 조회 API가 켜져 있어야 합니다(app.price.read-api.enabled=true).");
        }
        return new PriceItemCatalog(priceCatalog.getObject(), provided);
    }
}
