package com.agrihungry.global.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.controller.RefreshCookieFactory;
import com.agrihungry.global.exception.ErrorCode;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-81: 생성된 OpenAPI 문서의 8개 연산(A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6) 계약 회귀 테스트.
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
    @DisplayName("범위: 감사하지 않은 다른 연산에는 오류·보안 요구를 일괄로 붙이지 않는다")
    void unrelatedOperationsUntouched() throws Exception {
        DocumentContext doc = apiDocs();

        for (Op op : List.of(
                new Op("get", "/api/v1/members/email-availability"),
                new Op("post", "/api/v1/members"),
                new Op("get", "/api/v1/posts/{postId}/comments"))) {
            assertThat(responses(doc, op).keySet()).as(op.toString()).containsExactly("200");
            assertThat(operation(doc, op)).as(op.toString()).doesNotContainKey("security");
        }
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
