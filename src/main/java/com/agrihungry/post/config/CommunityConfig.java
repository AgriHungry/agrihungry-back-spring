package com.agrihungry.post.config;

import com.agrihungry.post.catalog.ConfigItemCatalog;
import com.agrihungry.post.catalog.ItemCatalog;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CommunityProperties.class)
public class CommunityConfig {

    /** W26 카탈로그가 들어오면 이 빈을 제거하거나 {@code @Primary} 빈으로 대체한다. */
    @Bean
    ItemCatalog itemCatalog(CommunityProperties properties) {
        return new ConfigItemCatalog(properties);
    }
}
