package com.agrihungry.image.config;

import com.agrihungry.image.config.ImageProperties.R2;
import com.agrihungry.image.config.ImageProperties.StorageType;
import com.agrihungry.image.storage.LocalDirectoryPostImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.image.storage.R2PostImageStorage;
import com.agrihungry.image.storage.UnconfiguredPostImageStorage;
import java.util.Locale;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 비공개 게시글 이미지 저장소 선택({@code app.post-image.storage}). 기본 {@code none}. {@code local}은 local 프로필 전용이다. {@code r2}가 프로필
 * 버킷({@code app.image.r2})과 같은 엔드포인트·버킷이면 앱 전달({@code app.image-delivery.base-url}, 공개 접두어 없음)일 때만 허용한다(비공개 객체가 공개 URL로
 * 노출되지 않도록). 버킷의 공개 접근(r2.dev·custom domain)이 실제로 꺼져 있는지는 앱이 확인할 수 없다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PostImageProperties.class)
@EnableScheduling
public class PostImageConfig {

    @Bean
    PostImageStorage postImageStorage(
            PostImageProperties post,
            ImageProperties profile,
            ImageDeliveryProperties delivery,
            Environment environment) {
        return switch (post.storage()) {
            case NONE -> new UnconfiguredPostImageStorage();
            case LOCAL -> {
                if (!environment.acceptsProfiles(Profiles.of("local"))) {
                    throw new IllegalStateException("app.post-image.storage=local은 local 프로필에서만 사용할 수 있습니다.");
                }
                if (profile.storage() == StorageType.LOCAL
                        && post.localDirectory()
                                .toAbsolutePath()
                                .normalize()
                                .equals(profile.localDirectory()
                                        .toAbsolutePath()
                                        .normalize())) {
                    throw new IllegalStateException("게시글 이미지 디렉터리는 프로필 이미지 디렉터리와 달라야 합니다.");
                }
                yield new LocalDirectoryPostImageStorage(post.localDirectory());
            }
            case R2 -> {
                R2 privateBucket = post.requireR2();
                // 단일 버킷은 버킷이 비공개일 때만 안전하다. 앱 전달이 꺼져 있으면 프로필 버킷은 공개 접두어로 읽히는 구성이므로 거부한다.
                if (profile.storage() == StorageType.R2
                        && sameBucket(privateBucket, profile.requireR2())
                        && !delivery.enabled()) {
                    throw new IllegalStateException(
                            "프로필(app.image.r2)과 게시글(app.post-image.r2)이 같은 버킷이면 app.image-delivery.base-url(비공개 버킷 앱 전달)이 필요합니다.");
                }
                yield R2PostImageStorage.create(privateBucket);
            }
        };
    }

    static boolean sameBucket(R2 a, R2 b) {
        return a.bucket().equals(b.bucket())
                && a.endpointUri()
                        .getHost()
                        .toLowerCase(Locale.ROOT)
                        .equals(b.endpointUri().getHost().toLowerCase(Locale.ROOT));
    }
}
