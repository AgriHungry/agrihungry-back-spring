package com.agrihungry.global.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * springdoc OpenAPI 기본 설정. 구현 후에는 Swagger가 API 명세의 원본이다. (16 서비스·설계 정책, 41-5)
 *
 * <p>Bearer 인증 스킴은 미리 등록하고, 인증이 필요한 엔드포인트에 {@code @SecurityRequirement(name = "bearerAuth")}를 붙인다.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    public OpenAPI agrihungryOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("AgriHungry API")
                        .version("v1")
                        .description("농산물 가격 조회·예측과 커뮤니티 API. 오류는 RFC 9457 ProblemDetail + code 형식이다."))
                .components(new Components()
                        .addSecuritySchemes(
                                BEARER_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")));
    }
}
