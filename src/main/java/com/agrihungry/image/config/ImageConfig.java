package com.agrihungry.image.config;

import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.LocalDirectoryImageStorage;
import com.agrihungry.image.storage.R2ImageStorage;
import com.agrihungry.image.storage.UnconfiguredImageStorage;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 저장소 어댑터 선택({@code app.image.storage}).
 *
 * <ul>
 *   <li>{@code none}(기본): 아무 데도 쓰지 않는다.
 *   <li>{@code local}: {@code local} 프로필이 활성일 때만 허용한다. 다른 프로필(운영·테스트)에서 선택하면 기동을 거부한다.
 *   <li>{@code r2}: 명시적으로 선택했을 때만 만든다. 생성 시 네트워크 호출은 없고, 컨텍스트 종료 시 {@link AutoCloseable#close()}로 클라이언트를 닫는다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ImageProperties.class, ImageDeliveryProperties.class})
public class ImageConfig {

    @Bean
    ImageStorage imageStorage(ImageProperties properties, Environment environment) {
        return switch (properties.storage()) {
            case LOCAL -> {
                if (!environment.acceptsProfiles(Profiles.of("local"))) {
                    throw new IllegalStateException("app.image.storage=local은 local 프로필에서만 사용할 수 있습니다.");
                }
                yield new LocalDirectoryImageStorage(properties.localDirectory());
            }
            case R2 -> R2ImageStorage.create(properties.requireR2());
            case NONE -> new UnconfiguredImageStorage();
        };
    }
}
