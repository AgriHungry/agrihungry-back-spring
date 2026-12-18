package com.agrihungry.global.config;

import com.agrihungry.auth.controller.OAuthCookieFactory;
import com.agrihungry.auth.controller.RefreshCookieFactory;
import com.agrihungry.global.exception.ErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * springdoc OpenAPI 기본 설정. 구현 후에는 Swagger가 API 명세의 원본이다. (16 서비스·설계 정책, 41-5)
 *
 * <p>Bearer 인증 스킴({@value #BEARER_AUTH})은 미리 등록한다. 전역 보안 요구는 두지 않는다. 연산별 성공 상태·오류(ProblemDetail)·인증 요구는
 * {@link OpenApiOperationContracts}(손으로 맞춘 8개 연산: A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6)와 {@link OpenApiCommonContracts}(나머지 연산, 공통
 * 규칙 + 선언형 표)가 붙인다(SCRUM-81). 모든 경로에 공통인 405·406은 연산마다 적지 않고 재사용 응답 컴포넌트와 문서 설명으로만 둔다.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";
    public static final String METHOD_NOT_ALLOWED_RESPONSE = "MethodNotAllowed";
    public static final String NOT_ACCEPTABLE_RESPONSE = "NotAcceptable";

    @Bean
    public OpenAPI agrihungryOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("AgriHungry API")
                        .version("v1")
                        .description("농산물 가격 조회·예측과 커뮤니티 API. 오류는 RFC 9457 ProblemDetail + code 형식이다.\n\n"
                                + "모든 연산 공통 오류(연산마다 적지 않는다): 405 METHOD_NOT_ALLOWED(components.responses."
                                + METHOD_NOT_ALLOWED_RESPONSE + "), 406 NOT_ACCEPTABLE(components.responses."
                                + NOT_ACCEPTABLE_RESPONSE + "), 없는 경로 404 RESOURCE_NOT_FOUND, 500 INTERNAL_ERROR.\n\n"
                                + "가격 조회 API(I-0~I-4)는 기본으로 꺼져 있다. 꺼져 있으면 그 경로들이 503 PRICE_API_UNAVAILABLE로만 응답하며"
                                + " 이 문서에 나오지 않는다.\n\n"
                                + "유료 구독 API(S-1~S-9, /api/v1/subscription)도 기본으로 꺼져 있다. 꺼져 있으면 그 경로들이 인증·본문과 무관하게"
                                + " 503 SUBSCRIPTION_UNAVAILABLE로만 응답하며 이 문서에 나오지 않는다."))
                .components(commonResponses(new Components()
                        .addSecuritySchemes(
                                BEARER_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT"))));
    }

    /** 쿠키 스킴 이름은 배포 설정값을 하드코딩하지 않고 실제 쿠키 팩토리에서 가져온다. */
    @Bean
    public OpenApiOperationContracts openApiOperationContracts(
            RefreshCookieFactory refreshCookies, OAuthCookieFactory oauthCookies) {
        return new OpenApiOperationContracts(
                refreshCookies.name(),
                new OpenApiCommonContracts(oauthCookies.signupProofName(), oauthCookies.reauthPendingName()));
    }

    /** 모든 경로에 공통인 Spring MVC 오류. 연산마다 붙이지 않고 재사용 응답으로만 둔다. */
    private static Components commonResponses(Components components) {
        return components
                .addResponses(
                        METHOD_NOT_ALLOWED_RESPONSE,
                        OpenApiOperationContracts.problemResponse(
                                405,
                                List.of(ErrorCode.METHOD_NOT_ALLOWED),
                                Map.of(ErrorCode.METHOD_NOT_ALLOWED, "경로는 있지만 그 HTTP 메서드를 지원하지 않는다. 모든 연산에 공통이다."),
                                "/api/v1/posts"))
                .addResponses(
                        NOT_ACCEPTABLE_RESPONSE,
                        OpenApiOperationContracts.problemResponse(
                                406,
                                List.of(ErrorCode.NOT_ACCEPTABLE),
                                Map.of(
                                        ErrorCode.NOT_ACCEPTABLE,
                                        "Accept가 그 연산의 응답 형식을 받지 않는다. 모든 연산에 공통이다. Accept 조합에 따라 본문 형식이 달라질 수 있다."),
                                "/api/v1/notifications/stream"));
    }
}
