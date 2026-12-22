package com.agrihungry.global.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.controller.OAuthCookieFactory;
import com.agrihungry.auth.controller.RefreshCookieFactory;
import com.agrihungry.global.config.OpenApiCommonContracts;
import com.agrihungry.global.exception.ErrorCode;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import io.swagger.v3.oas.annotations.Hidden;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-81: 생성된 OpenAPI 문서 계약 회귀 테스트. 손으로 맞춘 8개 연산(A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6)은 연산별로 정확히, 나머지 연산은
 * {@link OpenApiCommonContracts}의 표와 공통 규칙대로 붙었는지(핸들러 전수·{@code @PreAuthorize} 대조 포함) 확인한다.
 *
 * <p>문서 단정(성공 상태·보안 요구·ProblemDetail 스키마·연산별 오류 코드)과, 실제 HTTP 오류 응답이 문서에 적힌 status·code·media type 안에 있는지의 교차 확인을 함께 한다.
 * 상태가 필요한 403·503 경로는 AuthIntegrationTest·PostApiIntegrationTest가 이미 검증하므로 여기서는 DB 삽입 없이 재현되는 경로만 쓴다.
 *
 * <p>문서 원문은 로컬 확인용으로 target/scrum81-openapi-generated.json에 덮어쓴다(출력하지 않으며 커밋 대상이 아니다).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiErrorContractIntegrationTest {

    private static final Path ARTIFACT = Path.of("target", "scrum81-openapi-generated.json");
    private static final String SCHEMAS = "#/components/schemas/";
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String ORIGIN = "http://localhost:5173";

    private record Op(String method, String path) {
        String json() {
            return "$.paths['" + path + "']." + method;
        }

        @Override
        public String toString() {
            return method.toUpperCase() + " " + path;
        }
    }

    private static final Op LOGIN = new Op("post", "/api/v1/auth/login");
    private static final Op REFRESH = new Op("post", "/api/v1/auth/refresh");
    private static final Op LOGOUT = new Op("post", "/api/v1/auth/logout");
    private static final Op LIST = new Op("get", "/api/v1/posts");
    private static final Op CREATE = new Op("post", "/api/v1/posts");
    private static final Op DETAIL = new Op("get", "/api/v1/posts/{postId}");
    private static final Op UPDATE = new Op("patch", "/api/v1/posts/{postId}");
    private static final Op DELETE = new Op("delete", "/api/v1/posts/{postId}");

    /** 연산별로 문서에 있어야 하는 오류 상태와 그 상태의 code 전체(이보다 많거나 적으면 실패). 런타임 근거는 docs/verification/SCRUM-81-openapi-contract-2026-12-08.md. */
    private static final Map<Op, Map<Integer, Set<String>>> ERRORS = Map.of(
            LOGIN,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_INVALID_CREDENTIALS"),
                    415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                    429, Set.of("TOO_MANY_REQUESTS"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")),
            REFRESH,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_UNAUTHORIZED", "AUTH_REFRESH_REUSED"),
                    403, Set.of("AUTH_FORBIDDEN"),
                    415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE", "AUTH_REFRESH_OUTCOME_UNKNOWN")),
            LOGOUT,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    403, Set.of("AUTH_FORBIDDEN"),
                    415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")),
            LIST,
            Map.of(400, Set.of("INVALID_INPUT"), 500, Set.of("INTERNAL_ERROR")),
            DETAIL,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                    404, Set.of("POST_NOT_FOUND"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")),
            CREATE,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                    404, Set.of("ITEM_NOT_FOUND", "IMAGE_NOT_FOUND"),
                    415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")),
            UPDATE,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                    403, Set.of("AUTH_FORBIDDEN"),
                    404, Set.of("POST_NOT_FOUND", "ITEM_NOT_FOUND", "IMAGE_NOT_FOUND"),
                    415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")),
            DELETE,
            Map.of(
                    400, Set.of("INVALID_INPUT"),
                    401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                    403, Set.of("AUTH_FORBIDDEN"),
                    404, Set.of("POST_NOT_FOUND"),
                    500, Set.of("INTERNAL_ERROR"),
                    503, Set.of("AUTH_STATE_UNAVAILABLE")));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RefreshCookieFactory refreshCookies;

    @Autowired
    private OAuthCookieFactory oauthCookies;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    // =====================================================================================
    // 문서 계약
    // =====================================================================================

    @Test
    @DisplayName("성공 상태: 작성은 201 PostDetail+Location, 로그아웃·삭제는 본문 없는 204이며 잘못된 200이 없고, 로그인·재발급은 200 TokenResponse다")
    void successStatuses() throws Exception {
        DocumentContext doc = apiDocs();

        assertSuccess(doc, LOGIN, "200", "TokenResponse");
        assertSuccess(doc, REFRESH, "200", "TokenResponse");
        assertSuccess(doc, LIST, "200", "PageResponsePostSummary");
        assertSuccess(doc, DETAIL, "200", "PostDetail");
        assertSuccess(doc, UPDATE, "200", "PostDetail");
        assertSuccess(doc, CREATE, "201", "PostDetail");
        assertThat(responses(doc, CREATE)).doesNotContainKey("200");
        assertThat(doc.read(CREATE.json() + ".responses['201'].headers", Map.class))
                .containsKey("Location");

        for (Op op : List.of(LOGOUT, DELETE)) {
            Map<String, Object> responses = responses(doc, op);
            assertThat(responses).as(op.toString()).doesNotContainKey("200").containsKey("204");
            assertThat(map(responses.get("204"))).as(op + " 204").doesNotContainKey("content");
        }

        // 8개 연산 안의 모든 $ref는 실제 components.schemas 항목을 가리킨다.
        Map<String, Object> schemas = doc.read("$.components.schemas", Map.class);
        for (Op op : ERRORS.keySet()) {
            for (String ref : refs(doc.read(op.json(), Map.class))) {
                assertThat(ref).as(op + " $ref").startsWith(SCHEMAS);
                assertThat(schemas).as(op + " $ref").containsKey(ref.substring(SCHEMAS.length()));
            }
        }
    }

    @Test
    @DisplayName(
            "오류 계약: 공통 ProblemDetail(+code, 선택 errors[])을 application/problem+json으로 쓰고, 연산별 status마다 가능한 code만 enum·예시로 좁힌다")
    void problemResponses() throws Exception {
        DocumentContext doc = apiDocs();

        Map<String, Object> problem = doc.read("$.components.schemas.ProblemDetail", Map.class);
        assertThat(list(problem.get("required"))).contains("type", "title", "status", "detail", "code");
        Map<String, Object> properties = map(problem.get("properties"));
        assertThat(properties).containsKeys("type", "title", "status", "detail", "instance", "code", "errors");
        assertThat(list(map(properties.get("code")).get("enum")))
                .containsExactlyInAnyOrderElementsOf(
                        Arrays.stream(ErrorCode.values()).map(Enum::name).toList());
        assertThat(map(map(properties.get("errors")).get("items")).get("$ref")).isEqualTo(SCHEMAS + "FieldErrorDetail");
        assertThat(doc.read("$.components.schemas.FieldErrorDetail.properties", Map.class))
                .containsKeys("field", "message");
        assertThat(list(problem.get("required"))).doesNotContain("errors");

        ERRORS.forEach((op, expected) -> {
            Map<String, Object> responses = responses(doc, op);
            List<String> errorStatuses = responses.keySet().stream()
                    .filter(s -> s.startsWith("4") || s.startsWith("5"))
                    .toList();
            assertThat(errorStatuses)
                    .as(op + " 오류 상태")
                    .containsExactlyInAnyOrderElementsOf(
                            expected.keySet().stream().map(String::valueOf).toList());
            expected.forEach((status, codes) -> {
                assertThat(documentedCodes(doc, op, status))
                        .as(op + " " + status)
                        .isEqualTo(codes);
                Map<String, Object> media = problemMedia(doc, op, status);
                assertThat(map(list(map(media.get("schema")).get("allOf")).get(0))
                                .get("$ref"))
                        .isEqualTo(SCHEMAS + "ProblemDetail");
                // 예시도 같은 code를 담고, 예시의 status·code는 ErrorCode와 일치한다.
                Map<String, Object> examples = map(media.get("examples"));
                assertThat(examples.keySet())
                        .as(op + " " + status + " examples")
                        .isEqualTo(codes);
                examples.forEach((code, example) -> {
                    Map<String, Object> value = map(map(example).get("value"));
                    assertThat(value.get("code")).isEqualTo(code);
                    assertThat(value.get("status"))
                            .isEqualTo(ErrorCode.valueOf(code).getStatus().value())
                            .isEqualTo(status);
                });
            });
        });

        // 로그아웃은 자격 증명이 없거나 쓸 수 없어도 401을 내지 않는다.
        assertThat(responses(doc, LOGOUT)).doesNotContainKey("401");
        assertThat(doc.read(LOGIN.json() + ".responses['429'].headers", Map.class))
                .containsKey("Retry-After");
    }

    @Test
    @DisplayName("보안 요구: 목록·로그인은 공개, 상세는 선택 Bearer, 쓰기는 Bearer 필수, 재발급은 쿠키, 로그아웃은 Bearer·쿠키·익명이며 전역 요구는 없다")
    void securityRequirements() throws Exception {
        DocumentContext doc = apiDocs();

        assertThat(doc.read("$", Map.class)).doesNotContainKey("security");
        Map<String, Object> cookieScheme = doc.read("$.components.securitySchemes.refreshCookie", Map.class);
        assertThat(cookieScheme)
                .containsEntry("type", "apiKey")
                .containsEntry("in", "cookie")
                .containsEntry("name", refreshCookies.name());

        assertThat(operation(doc, LIST)).doesNotContainKey("security");
        assertThat(operation(doc, LOGIN)).doesNotContainKey("security");
        assertThat(security(doc, DETAIL)).containsExactly(Map.of(), Map.of("bearerAuth", List.of()));
        // 선택 인증 경계: 상세의 401은 보낸 헤더가 거부된 경우뿐이고, 보호 쓰기의 401은 헤더 없음도 포함한다.
        assertThat(doc.read(DETAIL.json() + ".responses['401'].description", String.class))
                .contains("보낸 Authorization 헤더")
                .doesNotContain("헤더가 없거나");
        assertThat(doc.read(CREATE.json() + ".responses['401'].description", String.class))
                .contains("헤더가 없거나");
        for (Op op : List.of(CREATE, UPDATE, DELETE)) {
            assertThat(security(doc, op)).as(op.toString()).containsExactly(Map.of("bearerAuth", List.of()));
        }
        assertThat(security(doc, REFRESH)).containsExactly(Map.of("refreshCookie", List.of()));
        assertThat(security(doc, LOGOUT))
                .containsExactly(Map.of(), Map.of("bearerAuth", List.of()), Map.of("refreshCookie", List.of()));
        // Authorization 헤더 파라미터는 OpenAPI가 무시하므로 보안 요구로만 표현한다.
        assertThat(operation(doc, LOGOUT)).doesNotContainKey("parameters");
    }

    @Test
    @DisplayName("범위 경계: 공개 연산에는 보안 요구가 없고 선택 인증만 익명을 포함하며, 공통 405·406은 연산마다 붙이지 않고 재사용 응답으로만 둔다")
    void scopeBoundaryAndCommonResponses() throws Exception {
        DocumentContext doc = apiDocs();

        // 공개 연산(가용성 조회·이메일 가입)은 보안 요구를 붙이지 않는다. 선택 인증(댓글 목록)만 익명 {}을 포함한다.
        for (Op op : List.of(new Op("get", "/api/v1/members/email-availability"), new Op("post", "/api/v1/members"))) {
            assertThat(operation(doc, op)).as(op.toString()).doesNotContainKey("security");
        }
        assertThat(security(doc, new Op("get", "/api/v1/posts/{postId}/comments")))
                .containsExactly(Map.of(), Map.of("bearerAuth", List.of()));

        // 405·406은 모든 연산 공통이라 연산 응답에 넣지 않는다.
        Map<String, Object> paths = doc.read("$.paths", Map.class);
        paths.forEach((path, item) -> map(item).forEach((method, op) -> {
            if (op instanceof Map<?, ?> o && o.get("responses") instanceof Map<?, ?> responses) {
                assertThat(responses.keySet().stream().map(String::valueOf).toList())
                        .as(method + " " + path)
                        .doesNotContain("405", "406");
            }
        }));
        assertThat(commonCodes(doc, "MethodNotAllowed", 405)).containsExactly("METHOD_NOT_ALLOWED");
        assertThat(commonCodes(doc, "NotAcceptable", 406)).containsExactly("NOT_ACCEPTABLE");
        assertThat(doc.read("$.info.description", String.class))
                .contains(
                        "405 METHOD_NOT_ALLOWED",
                        "406 NOT_ACCEPTABLE",
                        "PRICE_API_UNAVAILABLE",
                        "SUBSCRIPTION_UNAVAILABLE");
    }

    // =====================================================================================
    // 나머지 연산: 공통 규칙 + 선언형 표 (OpenApiCommonContracts)
    // =====================================================================================

    @Test
    @DisplayName("누락 방지: 문서에 나오는 모든 /api/** 핸들러(@Hidden 제외)는 기존 8개 또는 공통 표에 있고, 표의 필수 연산은 실제 핸들러다")
    void everyHandlerHasContract() throws Exception {
        DocumentContext doc = apiDocs();
        Map<String, Object> paths = doc.read("$.paths", Map.class);

        Set<String> contracted = new HashSet<>();
        ERRORS.keySet().forEach(op -> contracted.add(key(op.method(), op.path())));
        OpenApiCommonContracts.contracts()
                .forEach(c -> contracted.add(key(c.method().name(), c.path())));
        assertThat(contracted)
                .as("기존 8개와 표는 겹치지 않는다")
                .hasSize(ERRORS.size() + OpenApiCommonContracts.contracts().size());

        List<Handler> handlers = apiHandlers();
        assertThat(handlers).isNotEmpty();
        Set<String> handlerKeys = new HashSet<>();
        for (Handler h : handlers) {
            handlerKeys.add(key(h.method(), h.path()));
            assertThat(contracted).as("문서 계약 없는 핸들러 " + h).contains(key(h.method(), h.path()));
            assertThat(paths).as("문서에 없는 핸들러 경로 " + h).containsKey(h.path());
            assertThat(map(paths.get(h.path()))).as("문서에 없는 핸들러 " + h).containsKey(h.method());
        }
        for (OpenApiCommonContracts.Contract c : OpenApiCommonContracts.contracts()) {
            if (!c.optionalPath()) {
                assertThat(handlerKeys)
                        .as("표의 연산 " + c.id())
                        .contains(key(c.method().name(), c.path()));
            }
        }
        // 테스트 전용 컨트롤러 제외 규칙이 운영 핸들러를 빼지 않았는지: 표 83 중 설정으로 꺼진 가격 5·구독 9를 뺀 69 + 기존 8 = 77 이상.
        long requiredInTable = OpenApiCommonContracts.contracts().stream()
                .filter(c -> !c.optionalPath())
                .count();
        assertThat(requiredInTable).isEqualTo(69);
        assertThat(handlerKeys).as("운영 핸들러 수").hasSizeGreaterThanOrEqualTo((int) requiredInTable + ERRORS.size());
        assertThat(handlerKeys)
                .as("기존 8개 연산은 운영 핸들러다")
                .containsAll(ERRORS.keySet().stream()
                        .map(op -> key(op.method(), op.path()))
                        .toList());
    }

    @Test
    @DisplayName("보안 요구는 소스의 @PreAuthorize와 같다: 있으면 Bearer 필수(익명 없음, hasRole이면 403 포함), 없으면 Bearer를 필수로 요구하지 않는다")
    void securityMatchesPreAuthorize() throws Exception {
        DocumentContext doc = apiDocs();

        List<Handler> handlers = apiHandlers();
        // 테스트 전용 컨트롤러 제외 뒤에도 운영 핸들러(필수 표 69 + 기존 8)가 모두 대상이다.
        assertThat(handlers.stream()
                        .map(h -> key(h.method(), h.path()))
                        .distinct()
                        .count())
                .as("운영 핸들러 수")
                .isGreaterThanOrEqualTo(69 + ERRORS.size());
        for (Handler h : handlers) {
            Op op = new Op(h.method(), h.path());
            Map<String, Object> operation = operation(doc, op);
            PreAuthorize rule = preAuthorize(h.handler());
            if (rule != null) {
                List<Object> security = list(operation.get("security"));
                assertThat(security).as(op + " 보안 요구").isNotEmpty();
                security.forEach(requirement ->
                        assertThat(map(requirement)).as(op + " 각 요구에 Bearer").containsKey("bearerAuth"));
                if (rule.value().contains("hasRole")) {
                    assertThat(documentedCodes(doc, op, 403))
                            .as(op + " 관리자 403")
                            .contains("AUTH_FORBIDDEN");
                }
                assertThat(documentedCodes(doc, op, 401))
                        .as(op + " 401")
                        .contains("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED");
            } else if (operation.get("security") instanceof List<?> security) {
                boolean anonymousAllowed = security.stream().anyMatch(r -> map(r).isEmpty());
                boolean bearerRequired = security.stream().allMatch(r -> map(r).containsKey("bearerAuth"));
                assertThat(anonymousAllowed || !bearerRequired)
                        .as(op + " @PreAuthorize가 없는데 Bearer 필수로 적혀 있다")
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName(
            "표의 모든 연산: 성공 상태·Location·본문 유무, 보안 요구, 오류는 problem+json allOf[ProblemDetail]이고 code는 ErrorCode 상태와 같으며 500을 포함한다")
    void tableOperationsStructure() throws Exception {
        DocumentContext doc = apiDocs();
        Map<String, Object> paths = doc.read("$.paths", Map.class);
        Map<String, Object> schemas = doc.read("$.components.schemas", Map.class);

        int checked = 0;
        for (OpenApiCommonContracts.Contract c : OpenApiCommonContracts.contracts()) {
            Op op = new Op(c.method().name().toLowerCase(Locale.ROOT), c.path());
            if (!(paths.get(c.path()) instanceof Map<?, ?> item) || !item.containsKey(op.method())) {
                assertThat(c.optionalPath()).as(c.id() + " 문서에 없음").isTrue();
                continue;
            }
            checked++;
            Map<String, Object> responses = responses(doc, op);
            String success = String.valueOf(c.success());
            List<String> expectedSuccess =
                    c.alsoSuccess() == 0 ? List.of(success) : List.of(success, String.valueOf(c.alsoSuccess()));
            assertThat(responses.keySet().stream().filter(s -> s.startsWith("2") || s.startsWith("3")))
                    .as(c.id() + " 성공 상태")
                    .containsExactlyElementsOf(expectedSuccess);
            Map<String, Object> ok = map(responses.get(success));
            if (c.location()) {
                assertThat(map(ok.get("headers"))).as(c.id() + " Location").containsKey("Location");
            } else if (ok.get("headers") instanceof Map<?, ?> headers) {
                assertThat(headers.containsKey("Location"))
                        .as(c.id() + " Location 없음")
                        .isFalse();
            }
            if (c.success() == 204 || c.success() == 302) {
                assertThat(ok).as(c.id() + " 본문 없음").doesNotContainKey("content");
            }
            if (c.success() == 201 || c.success() == 202) {
                assertThat(map(ok.get("content"))).as(c.id() + " 본문").isNotEmpty();
            }

            for (String status : responses.keySet()) {
                if (!(status.startsWith("4") || status.startsWith("5"))) {
                    continue;
                }
                int code = Integer.parseInt(status);
                Map<String, Object> media = problemMedia(doc, op, code);
                assertThat(map(list(map(media.get("schema")).get("allOf")).get(0))
                                .get("$ref"))
                        .isEqualTo(SCHEMAS + "ProblemDetail");
                Set<String> codes = documentedCodes(doc, op, code);
                codes.forEach(
                        name -> assertThat(ErrorCode.valueOf(name).getStatus().value())
                                .as(c.id() + " " + name)
                                .isEqualTo(code));
                assertThat(map(media.get("examples")).keySet())
                        .as(c.id() + " " + status + " 예시")
                        .isEqualTo(codes);
            }
            assertThat(documentedCodes(doc, op, 500)).containsExactly("INTERNAL_ERROR");
            if (c.retryAfter()) {
                assertThat(doc.read(op.json() + ".responses['429'].headers", Map.class))
                        .as(c.id() + " Retry-After")
                        .containsKey("Retry-After");
            }

            Map<String, Object> operation = operation(doc, op);
            switch (c.auth()) {
                case PUBLIC -> {
                    if (c.cookie() == null) {
                        assertThat(operation).as(c.id()).doesNotContainKey("security");
                    } else {
                        assertThat(security(doc, op)).as(c.id()).containsExactly(Map.of(c.cookie(), List.of()));
                    }
                }
                case OPTIONAL ->
                    assertThat(security(doc, op)).as(c.id()).containsExactly(Map.of(), Map.of("bearerAuth", List.of()));
                case BEARER, ADMIN -> {
                    Map<String, Object> expected = new HashMap<>();
                    expected.put("bearerAuth", List.of());
                    if (c.cookie() != null) {
                        expected.put(c.cookie(), List.of());
                    }
                    assertThat(security(doc, op)).as(c.id()).containsExactly(expected);
                }
            }
            for (String ref : refs(operation)) {
                assertThat(ref).as(c.id() + " $ref").startsWith(SCHEMAS);
                assertThat(schemas).as(c.id() + " $ref").containsKey(ref.substring(SCHEMAS.length()));
            }
        }
        // 테스트 프로필에서는 가격 조회 API(I-0~I-4)와 유료 구독 API(S-1~S-9)가 꺼져 있어 문서에 없다.
        assertThat(checked).isEqualTo((int) OpenApiCommonContracts.contracts().stream()
                .filter(c -> !c.optionalPath())
                .count());

        Map<String, Object> cookie = doc.read("$.components.securitySchemes.signupProofCookie", Map.class);
        assertThat(cookie)
                .containsEntry("type", "apiKey")
                .containsEntry("in", "cookie")
                .containsEntry("name", oauthCookies.signupProofName());
        assertThat(doc.read("$.components.securitySchemes.reauthPendingCookie.name", String.class))
                .isEqualTo(oauthCookies.reauthPendingName());
    }

    @Test
    @DisplayName(
            "대표 연산의 오류 상태·code 집합은 소스 근거와 정확히 같다(Bearer JSON·선택 인증·관리자 multipart·쿠키+Origin·302·입력 없는 Bearer·공개 요청 제한)")
    void representativeErrorSets() throws Exception {
        DocumentContext doc = apiDocs();

        Map<Op, Map<Integer, Set<String>>> expected = Map.of(
                new Op("post", "/api/v1/watch-groups"),
                Map.of(
                        400, Set.of("INVALID_INPUT"),
                        401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                        404, Set.of("REGION_NOT_FOUND", "ITEM_NOT_FOUND", "ITEM_NOT_AVAILABLE_IN_REGION"),
                        409,
                                Set.of(
                                        "WATCH_GROUP_NAME_DUPLICATED",
                                        "WATCH_GROUP_LIMIT_EXCEEDED",
                                        "WATCH_ITEM_DUPLICATED"),
                        415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("AUTH_STATE_UNAVAILABLE", "PRICE_API_UNAVAILABLE")),
                new Op("get", "/api/v1/posts/{postId}/comments"),
                Map.of(
                        400, Set.of("INVALID_INPUT"),
                        401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                        404, Set.of("POST_NOT_FOUND"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("AUTH_STATE_UNAVAILABLE")),
                new Op("post", "/api/v1/challenges"),
                Map.of(
                        400, Set.of("INVALID_INPUT", "INVALID_IMAGE"),
                        401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                        403, Set.of("AUTH_FORBIDDEN"),
                        413, Set.of("IMAGE_TOO_LARGE"),
                        415, Set.of("UNSUPPORTED_MEDIA_TYPE"),
                        429, Set.of("TOO_MANY_REQUESTS"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("AUTH_STATE_UNAVAILABLE", "IMAGE_STORAGE_UNAVAILABLE")),
                new Op("post", "/api/v1/auth/oauth2/signup"),
                Map.of(
                        400,
                        Set.of(
                                "INVALID_INPUT",
                                "SIGNUP_TOKEN_INVALID",
                                "EMAIL_VERIFICATION_REQUIRED",
                                "TERMS_REQUIRED",
                                "TERMS_VERSION_MISMATCH"),
                        403,
                        Set.of("AUTH_FORBIDDEN"),
                        409,
                        Set.of("SOCIAL_EMAIL_CONFLICT", "NICKNAME_DUPLICATED"),
                        415,
                        Set.of("UNSUPPORTED_MEDIA_TYPE"),
                        500,
                        Set.of("INTERNAL_ERROR"),
                        503,
                        Set.of("OAUTH_UNAVAILABLE", "AUTH_STATE_UNAVAILABLE")),
                new Op("get", "/api/v1/auth/oauth2/{provider}"),
                Map.of(
                        400, Set.of("UNSUPPORTED_PROVIDER"),
                        429, Set.of("TOO_MANY_REQUESTS"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("OAUTH_UNAVAILABLE", "AUTH_STATE_UNAVAILABLE")),
                new Op("post", "/api/v1/notifications/read-all"),
                Map.of(
                        401, Set.of("AUTH_UNAUTHORIZED", "AUTH_TOKEN_EXPIRED"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("AUTH_STATE_UNAVAILABLE")),
                new Op("get", "/api/v1/members/email-availability"),
                Map.of(
                        400, Set.of("INVALID_INPUT"),
                        429, Set.of("TOO_MANY_REQUESTS"),
                        500, Set.of("INTERNAL_ERROR"),
                        503, Set.of("AUTH_STATE_UNAVAILABLE")));

        expected.forEach((op, statuses) -> {
            assertThat(responses(doc, op).keySet().stream().filter(s -> s.startsWith("4") || s.startsWith("5")))
                    .as(op + " 오류 상태")
                    .containsExactlyInAnyOrderElementsOf(
                            statuses.keySet().stream().map(String::valueOf).toList());
            statuses.forEach((status, codes) -> assertThat(documentedCodes(doc, op, status))
                    .as(op + " " + status)
                    .isEqualTo(codes));
        });
        // 사진 처리 동시성 429는 Retry-After가 없고, 요청 제한 429는 있다.
        assertThat(map(map(responses(doc, new Op("post", "/api/v1/challenges")).get("429"))))
                .doesNotContainKey("headers");
        assertThat(security(doc, new Op("post", "/api/v1/auth/oauth2/signup")))
                .containsExactly(Map.of("signupProofCookie", List.of()));
        assertThat(security(doc, new Op("post", "/api/v1/members/me/withdrawal-verifications")))
                .containsExactly(Map.of("bearerAuth", List.of(), "reauthPendingCookie", List.of()));
    }

    // =====================================================================================
    // 실제 응답이 문서 안에 있는지 교차 확인 (DB 삽입 없음)
    // =====================================================================================

    @Test
    @DisplayName("실제 오류 응답(로그인 401·재발급 401·작성 401·목록 400·상세 Basic 401·헤더 없는 상세 404)은 문서에 적힌 status·code·media type이다")
    void runtimeErrorsMatchDocument() throws Exception {
        DocumentContext doc = apiDocs();

        // 다른 테스트의 요청 제한 창과 겹치지 않도록 고유 이메일·문서용 IP(TEST-NET-2)를 쓴다. 실패 1회만 남고 창이 지나면 사라진다.
        String email = "openapi-" + UUID.randomUUID() + "@example.com";
        assertDocumentedProblem(
                doc,
                LOGIN,
                mockMvc.perform(post(LOGIN.path())
                                .with(request -> {
                                    request.setRemoteAddr("198.51.100.81");
                                    return request;
                                })
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"" + email + "\",\"password\":\"not-the-password-1\"}"))
                        .andReturn()
                        .getResponse(),
                401,
                "AUTH_INVALID_CREDENTIALS");

        assertDocumentedProblem(
                doc,
                REFRESH,
                mockMvc.perform(post(REFRESH.path())
                                .header(HttpHeaders.ORIGIN, ORIGIN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .andReturn()
                        .getResponse(),
                401,
                "AUTH_UNAUTHORIZED");

        assertDocumentedProblem(
                doc,
                CREATE,
                mockMvc.perform(post(CREATE.path())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .andReturn()
                        .getResponse(),
                401,
                "AUTH_UNAUTHORIZED");

        MockHttpServletResponse listError =
                mockMvc.perform(get(LIST.path()).param("page", "0")).andReturn().getResponse();
        assertDocumentedProblem(doc, LIST, listError, 400, "INVALID_INPUT");
        assertThat(JsonPath.<List<Object>>read(listError.getContentAsString(StandardCharsets.UTF_8), "$.errors"))
                .as("문서의 선택 errors[]")
                .isNotEmpty();

        assertDocumentedProblem(
                doc,
                DETAIL,
                mockMvc.perform(get("/api/v1/posts/1").header(HttpHeaders.AUTHORIZATION, "Basic not-a-credential"))
                        .andReturn()
                        .getResponse(),
                401,
                "AUTH_UNAUTHORIZED");

        // 대조: 헤더 없는 상세는 401이 아니라 비회원으로 처리되어 없는 글의 404까지 간다(조회 기록은 없는 글이면 행을 만들지 않는다).
        assertDocumentedProblem(
                doc,
                DETAIL,
                mockMvc.perform(get("/api/v1/posts/" + Long.MAX_VALUE))
                        .andReturn()
                        .getResponse(),
                404,
                "POST_NOT_FOUND");
    }

    @Test
    @DisplayName("자격 증명 없는 로그아웃은 실제로 본문 없는 204이고 문서의 204와 같다")
    void runtimeLogoutMatchesDocument() throws Exception {
        DocumentContext doc = apiDocs();

        MockHttpServletResponse response = mockMvc.perform(post(LOGOUT.path())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(204);
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(responses(doc, LOGOUT)).containsKey("204");
        assertThat(map(responses(doc, LOGOUT).get("204"))).doesNotContainKey("content");
    }

    @Test
    @DisplayName("표 연산의 실제 오류(Bearer 없는 401·Origin 403·제공자 400)와 공통 405·406이 문서에 적힌 status·code다")
    void runtimeCommonErrorsMatchDocument() throws Exception {
        DocumentContext doc = apiDocs();

        assertDocumentedProblem(
                doc,
                new Op("get", "/api/v1/notifications"),
                mockMvc.perform(get("/api/v1/notifications")).andReturn().getResponse(),
                401,
                "AUTH_UNAUTHORIZED");
        assertDocumentedProblem(
                doc,
                new Op("get", "/api/v1/ai/usage"),
                mockMvc.perform(get("/api/v1/ai/usage")).andReturn().getResponse(),
                401,
                "AUTH_UNAUTHORIZED");
        // 클래스 수준 @PreAuthorize: 유효한 JSON 본문이면 본문 해석보다 인증 거부가 먼저 응답된다.
        assertDocumentedProblem(
                doc,
                new Op("post", "/api/v1/watch-groups"),
                mockMvc.perform(post("/api/v1/watch-groups")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"openapi\"}"))
                        .andReturn()
                        .getResponse(),
                401,
                "AUTH_UNAUTHORIZED");
        assertDocumentedProblem(
                doc,
                new Op("post", "/api/v1/posts/{postId}/likes"),
                mockMvc.perform(post("/api/v1/posts/1/likes")).andReturn().getResponse(),
                401,
                "AUTH_UNAUTHORIZED");
        // 쿠키·Origin 필터: 허용되지 않은 Origin은 가입 처리 전에 403이다.
        assertDocumentedProblem(
                doc,
                new Op("post", "/api/v1/auth/oauth2/signup"),
                mockMvc.perform(post("/api/v1/auth/oauth2/signup")
                                .header(HttpHeaders.ORIGIN, "https://not-allowed.example")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                        .andReturn()
                        .getResponse(),
                403,
                "AUTH_FORBIDDEN");
        // 지원하지 않는 제공자는 302가 아니라 ProblemDetail 400이다(요청 제한·저장소 확인 전).
        assertDocumentedProblem(
                doc,
                new Op("get", "/api/v1/auth/oauth2/{provider}"),
                mockMvc.perform(get("/api/v1/auth/oauth2/not-a-provider"))
                        .andReturn()
                        .getResponse(),
                400,
                "UNSUPPORTED_PROVIDER");

        // 공통 405: 경로는 있지만 메서드가 없다.
        MockHttpServletResponse notAllowed =
                mockMvc.perform(put("/api/v1/posts")).andReturn().getResponse();
        assertThat(notAllowed.getStatus()).isEqualTo(405);
        assertThat(MediaType.parseMediaType(notAllowed.getContentType())
                        .isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .as("405 Content-Type " + notAllowed.getContentType())
                .isTrue();
        assertThat(JsonPath.<String>read(notAllowed.getContentAsString(StandardCharsets.UTF_8), "$.code"))
                .isIn(commonCodes(doc, "MethodNotAllowed", 405));

        // 공통 406: SSE 경로에 JSON만 받는다고 보내면 핸들러 선택 단계에서 거부된다(인증 확인 전).
        // 본문 모양은 Accept 조합에 따라 다를 수 있어 문서도 보수적으로 적었다. 본문이 있으면 code는 NOT_ACCEPTABLE이어야 한다.
        MockHttpServletResponse notAcceptable = mockMvc.perform(
                        get("/api/v1/notifications/stream").accept(MediaType.APPLICATION_JSON))
                .andReturn()
                .getResponse();
        assertThat(notAcceptable.getStatus()).isEqualTo(406);
        String body = notAcceptable.getContentAsString(StandardCharsets.UTF_8);
        if (!body.isBlank()) {
            assertThat(JsonPath.<String>read(body, "$.code")).isIn(commonCodes(doc, "NotAcceptable", 406));
        }
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    /** /v3/api-docs를 받아 200을 확인하고 로컬 확인용 파일로 덮어쓴 뒤 파싱한다. */
    private DocumentContext apiDocs() throws Exception {
        MockHttpServletResponse response =
                mockMvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        Files.createDirectories(ARTIFACT.getParent());
        Files.writeString(ARTIFACT, body, StandardCharsets.UTF_8);
        assertThat(response.getStatus()).isEqualTo(200);
        DocumentContext doc = JsonPath.parse(body);
        assertThat(doc.read("$.info.title", String.class)).isEqualTo("AgriHungry API");
        assertThat(doc.read("$.components.securitySchemes.bearerAuth.scheme", String.class))
                .isEqualTo("bearer");
        return doc;
    }

    /** 실제 응답의 status·code·Content-Type이 그 연산 문서의 오류 응답(status별 code enum과 예시)에 들어 있는지 확인한다. */
    private static void assertDocumentedProblem(
            DocumentContext doc, Op op, MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(op + " 실제 status").isEqualTo(status);
        assertThat(MediaType.parseMediaType(response.getContentType())
                        .isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .as(op + " 실제 Content-Type " + response.getContentType())
                .isTrue();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(status);
        String actualCode = JsonPath.read(body, "$.code");
        assertThat(actualCode).as(op + " 실제 code").isEqualTo(code);

        assertThat(documentedCodes(doc, op, status)).as(op + " 문서 " + status).contains(actualCode);
        assertThat(map(problemMedia(doc, op, status).get("examples"))).containsKey(actualCode);
    }

    private static Set<String> documentedCodes(DocumentContext doc, Op op, int status) {
        Map<String, Object> media = problemMedia(doc, op, status);
        Map<String, Object> narrowed =
                map(list(map(media.get("schema")).get("allOf")).get(1));
        Map<String, Object> props = map(narrowed.get("properties"));
        assertThat(list(map(props.get("status")).get("enum"))).containsExactly(status);
        List<Object> codes = list(map(props.get("code")).get("enum"));
        return Set.copyOf(codes.stream().map(String::valueOf).toList());
    }

    private static Map<String, Object> problemMedia(DocumentContext doc, Op op, int status) {
        Map<String, Object> response = map(responses(doc, op).get(String.valueOf(status)));
        assertThat(response).as(op + " " + status).isNotNull();
        Map<String, Object> content = map(response.get("content"));
        assertThat(content.keySet()).as(op + " " + status + " media").containsExactly(PROBLEM_JSON);
        return map(content.get(PROBLEM_JSON));
    }

    private static void assertSuccess(DocumentContext doc, Op op, String status, String schema) {
        Map<String, Object> responses = responses(doc, op);
        List<String> successes =
                responses.keySet().stream().filter(s -> s.startsWith("2")).toList();
        assertThat(successes).as(op + " 성공 상태").containsExactly(status);
        Map<String, Object> content = map(map(responses.get(status)).get("content"));
        assertThat(content).as(op + " 성공 본문").isNotEmpty();
        content.values()
                .forEach(media -> assertThat(map(map(media).get("schema")).get("$ref"))
                        .as(op + " 성공 스키마")
                        .isEqualTo(SCHEMAS + schema));
    }

    /** 문서에 나오는 핸들러(실제 등록된 MVC 매핑 중 /api/** 이고 @Hidden이 아닌 것). */
    private record Handler(String method, String path, HandlerMethod handler) {
        @Override
        public String toString() {
            return method.toUpperCase(Locale.ROOT) + " " + path + " (" + handler.getShortLogMessage() + ")";
        }
    }

    private List<Handler> apiHandlers() {
        List<Handler> handlers = new ArrayList<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            if (AnnotatedElementUtils.hasAnnotation(handler.getBeanType(), Hidden.class)
                    || AnnotatedElementUtils.hasAnnotation(handler.getMethod(), Hidden.class)
                    || isTestOnly(handler.getBeanType())) {
                return;
            }
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            for (String path : info.getPatternValues()) {
                if (!path.startsWith("/api/")) {
                    continue;
                }
                assertThat(methods)
                        .as("메서드가 지정되지 않은 /api 매핑 " + handler.getShortLogMessage())
                        .isNotEmpty();
                for (RequestMethod method : methods) {
                    handlers.add(new Handler(method.name().toLowerCase(Locale.ROOT), path, handler));
                }
            }
        });
        return handlers;
    }

    /** 테스트 컨텍스트에만 있는 테스트 전용 컨트롤러(src/test 산출물 test-classes에서 로드됨)는 운영 문서 대상이 아니다. 경로 접두어가 아니라 클래스 출처로 거른다. */
    private static boolean isTestOnly(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        return source != null
                && source.getLocation() != null
                && source.getLocation().toString().replace('\\', '/').contains("/test-classes/");
    }

    private static PreAuthorize preAuthorize(HandlerMethod handler) {
        PreAuthorize onMethod = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
        return onMethod != null
                ? onMethod
                : AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
    }

    private static String key(String method, String path) {
        return method.toLowerCase(Locale.ROOT) + " " + path;
    }

    /** components.responses의 공통 오류 응답에 적힌 code. */
    private static Set<String> commonCodes(DocumentContext doc, String name, int status) {
        Map<String, Object> content = doc.read("$.components.responses." + name + ".content", Map.class);
        assertThat(content.keySet()).as(name + " media").containsExactly(PROBLEM_JSON);
        Map<String, Object> narrowed =
                map(list(map(map(content.get(PROBLEM_JSON)).get("schema")).get("allOf"))
                        .get(1));
        Map<String, Object> props = map(narrowed.get("properties"));
        assertThat(list(map(props.get("status")).get("enum"))).containsExactly(status);
        return Set.copyOf(list(map(props.get("code")).get("enum")).stream()
                .map(String::valueOf)
                .toList());
    }

    private static Map<String, Object> operation(DocumentContext doc, Op op) {
        return doc.read(op.json(), Map.class);
    }

    private static Map<String, Object> responses(DocumentContext doc, Op op) {
        return map(operation(doc, op).get("responses"));
    }

    private static List<Object> security(DocumentContext doc, Op op) {
        return list(operation(doc, op).get("security"));
    }

    private static List<String> refs(Object node) {
        List<String> found = new ArrayList<>();
        if (node instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if ("$ref".equals(k)) {
                    found.add(String.valueOf(v));
                } else {
                    found.addAll(refs(v));
                }
            });
        } else if (node instanceof List<?> l) {
            l.forEach(v -> found.addAll(refs(v)));
        }
        return found;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object node) {
        return (Map<String, Object>) node;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object node) {
        return (List<Object>) node;
    }
}
