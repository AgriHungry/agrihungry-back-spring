package com.agrihungry.image.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 비공개 버킷의 공개 이미지를 앱 경로로 전달하는 설정(SCRUM-32). 기본은 꺼짐이며 그때는 기존 공개 접두어({@code app.community.image-base-url}) 동작 그대로다.
 *
 * @param baseUrl API 서버의 공개 origin(예: {@code https://api.example.com}). 지정하면 앱 전달이 켜진다. 프로필 이미지 URL은
 *     {@code /api/v1/profile-images/{memberId}/{file}}, 레거시 게시글 이미지 URL은 {@code /api/v1/post-images/{id}/content}가 된다. 공개 접두어와 동시에 줄 수
 *     없다. 요청의 Host 헤더로 URL을 만들지 않는다
 */
@ConfigurationProperties(prefix = "app.image-delivery")
public record ImageDeliveryProperties(String baseUrl) {

    public ImageDeliveryProperties {
        baseUrl = ApiOrigin.normalize(baseUrl, "app.image-delivery.base-url");
    }

    public boolean enabled() {
        return baseUrl != null;
    }
}
