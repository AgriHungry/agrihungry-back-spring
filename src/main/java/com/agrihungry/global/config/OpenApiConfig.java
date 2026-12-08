package com.agrihungry.global.config;

import com.agrihungry.auth.controller.RefreshCookieFactory;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * springdoc OpenAPI 기본 설정. 구현 후에는 Swagger가 API 명세의 원본이다. (16 서비스·설계 정책, 41-5)
 *
 * <p>Bearer 인증 스킴({@value #BEARER_AUTH})은 미리 등록한다. 전역 보안 요구는 두지 않는다. 연산별 성공 상태·오류(ProblemDetail)·인증 요구는
 * {@link OpenApiOperationContracts}가 감사한 연산(SCRUM-81: A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6)에만 붙인다. 그 밖의 연산은 아직 springdoc 기본
 * 추론(200만, 보안 요구 없음) 그대로이며 별도 후속 작업으로 감사한다.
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

    /** refresh 쿠키 스킴 이름은 배포 설정값을 하드코딩하지 않고 실제 쿠키 팩토리에서 가져온다. */
    @Bean
    public OpenApiOperationContracts openApiOperationContracts(RefreshCookieFactory refreshCookies) {
        return new OpenApiOperationContracts(refreshCookies.name());
    }
}
