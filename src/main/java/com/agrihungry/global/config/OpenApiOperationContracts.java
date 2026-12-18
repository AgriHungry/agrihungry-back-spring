package com.agrihungry.global.config;

import com.agrihungry.global.exception.ErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.http.HttpStatus;

/**
 * SCRUM-81: 생성 문서가 200만 내던 8개 연산(A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6)의 성공 상태·오류(ProblemDetail)·인증 요구를 실제 런타임 동작에 맞춘다.
 *
 * <p>이 클래스가 손으로 쓰는 것은 아래 8개 연산뿐이다. 나머지 연산은 마지막에 {@link OpenApiCommonContracts}(공통 규칙 + 선언형 표, SCRUM-81 2차)가 맞춘다. 상태·코드 이름은 {@link ErrorCode}에서 가져온다. 대상 연산이나
 * 참조할 스키마가 없으면 조용히 건너뛰지 않고 문서 생성을 실패시켜 경로 변경을 테스트에서 드러낸다.
 *
 * <p>런타임 동작은 바꾸지 않는다. 이 클래스는 문서만 고친다.
 */
public class OpenApiOperationContracts implements OpenApiCustomizer {

    public static final String PROBLEM_SCHEMA = "ProblemDetail";
    public static final String FIELD_ERROR_SCHEMA = "FieldErrorDetail";
    public static final String REFRESH_COOKIE = "refreshCookie";
    public static final String PROBLEM_JSON = "application/problem+json";

    private static final String SCHEMA_REF = "#/components/schemas/";
    private static final String ANY_MEDIA = "*/*";
    private static final String TOKEN_RESPONSE = "TokenResponse";
    private static final String POST_DETAIL = "PostDetail";

    private static final String LOGIN = "/api/v1/auth/login";
    private static final String REFRESH = "/api/v1/auth/refresh";
    private static final String LOGOUT = "/api/v1/auth/logout";
    private static final String POSTS = "/api/v1/posts";
    private static final String POST = "/api/v1/posts/{postId}";

    private static final String PRE_AUTH_ORDER_NOTE =
            "본문 JSON 파싱 실패·경로 변수 형식 오류·지원하지 않는 Content-Type은 인증 확인보다 먼저 400·415로 응답될 수 있다.";
    private static final String BAD_TOKEN_401 =
            "Authorization 헤더가 없거나 받아들일 수 없다(Bearer가 아닌 형식 포함). 인증 단계 거부는 WWW-Authenticate: Bearer를 함께 보낸다.";
    private static final String EXPIRED_401 = "만료된 access token(세션·회원·버전은 유효).";
    private static final String AUTH_STORE_503 = "인증 상태 저장소(Redis)를 확인할 수 없다.";

    private final String refreshCookieName;
    private final OpenApiCommonContracts common;

    public OpenApiOperationContracts(String refreshCookieName, OpenApiCommonContracts common) {
        this.refreshCookieName = refreshCookieName;
        this.common = common;
    }

    @Override
    public void customise(OpenAPI openApi) {
        Components components = openApi.getComponents();
        requireSchema(components, TOKEN_RESPONSE);
        requireSchema(components, POST_DETAIL);
        components.addSchemas(FIELD_ERROR_SCHEMA, fieldErrorSchema());
        components.addSchemas(PROBLEM_SCHEMA, problemSchema());
        components.addSecuritySchemes(
                REFRESH_COOKIE,
                new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.COOKIE)
                        .name(refreshCookieName)
                        .description(
                                "A-4·A-5가 발급하는 refresh token 쿠키(HttpOnly; SameSite=Lax; Path=/api/v1/auth). 브라우저 스크립트로 읽거나"
                                        + " 넣을 수 없으므로 Swagger UI에서 직접 입력해 보내는 것은 보장되지 않는다. 쿠키를 싣는 요청은 허용된 Origin과 정확히 일치해야 한다."));

        login(openApi);
        refresh(openApi);
        logout(openApi);
        list(openApi);
        detail(openApi);
        create(openApi);
        update(openApi);
        delete(openApi);

        // 나머지 연산은 공통 규칙 + 선언형 표로 맞춘다. 위 8개 연산은 표에 없어서 건드리지 않는다.
        common.apply(openApi);
    }

    // ---- A-4·A-5·A-6 ----

    private static void login(OpenAPI openApi) {
        Operation op = operation(openApi, LOGIN, PathItem.HttpMethod.POST);
        op.setDescription(
                "A-4 이메일 로그인. 공개 API이며 Authorization 헤더를 읽지 않는다. 성공하면 access token 본문과 refresh 쿠키(Set-Cookie)를 내리고"
                        + " Cache-Control: no-store다.");
        ApiResponses responses = responses(
                LOGIN,
                "200",
                existingSuccess(op, "200"),
                problem(ErrorCode.INVALID_INPUT, "요청 형식·검증 실패. 필드 검증 실패는 errors[]를 포함한다."),
                problem(ErrorCode.AUTH_INVALID_CREDENTIALS, "이메일·비밀번호 불일치, 없는·탈퇴·비밀번호 없는 계정을 구분하지 않는다."),
                problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type이 application/json이 아니다."),
                problem(ErrorCode.TOO_MANY_REQUESTS, "이메일·IP별 로그인 실패 한도 초과. Retry-After(초)를 함께 보낸다."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, "요청 제한·세션 저장소 또는 회원 조회를 사용할 수 없다."),
                internalError());
        responses
                .get("429")
                .addHeaderObject(
                        "Retry-After",
                        new Header().description("다시 시도할 수 있을 때까지의 초").schema(typed("integer")));
        op.setResponses(responses);
    }

    private static void refresh(OpenAPI openApi) {
        Operation op = operation(openApi, REFRESH, PathItem.HttpMethod.POST);
        op.setDescription(
                "A-5 토큰 재발급. refresh 쿠키만 자격 증명으로 쓰며 Authorization 헤더는 읽지 않는다. Origin이 허용 목록과 정확히 같아야 하고(없음·불일치 403),"
                        + " 본문은 빈 객체 {}만 허용한다. 성공하면 refresh 쿠키를 회전한다. 401(AUTH_UNAUTHORIZED·AUTH_REFRESH_REUSED)은 쿠키를 지우고, 503은 쿠키를"
                        + " 건드리지 않는다.");
        op.setSecurity(List.of(new SecurityRequirement().addList(REFRESH_COOKIE)));
        ApiResponse ok = new ApiResponse()
                .description("OK")
                .content(new Content().addMediaType(ANY_MEDIA, new MediaType().schema(ref(TOKEN_RESPONSE))));
        op.setResponses(responses(
                REFRESH,
                "200",
                ok,
                problem(ErrorCode.INVALID_INPUT, "본문이 빈 객체 {}가 아니다."),
                problem(ErrorCode.AUTH_UNAUTHORIZED, "쿠키 없음·형식 오류·없는 세션·틀린 secret, 비활성 회원·버전 불일치. 쿠키를 지운다."),
                problem(ErrorCode.AUTH_REFRESH_REUSED, "이미 회전된 refresh를 다시 썼다. 그 세션을 폐기하고 쿠키를 지운다."),
                problem(ErrorCode.AUTH_FORBIDDEN, "Origin 헤더가 없거나 허용 목록과 정확히 같지 않다(세션 처리 전 거부)."),
                problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type이 application/json이 아니다."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503),
                problem(ErrorCode.AUTH_REFRESH_OUTCOME_UNKNOWN, "재발급 명령 결과를 알 수 없다. 같은 쿠키로 자동 재시도하지 않는다."),
                internalError()));
    }

    private static void logout(OpenAPI openApi) {
        Operation op = operation(openApi, LOGOUT, PathItem.HttpMethod.POST);
        op.setDescription(
                "A-6 현재 기기 로그아웃. Bearer access token 또는 refresh 쿠키 중 사용할 수 있는 것으로 그 세션을 폐기한다. 자격 증명이 없거나 쓸 수 없어도(만료·불량)"
                        + " 401 없이 204이며 refresh 쿠키를 지운다. refresh 쿠키나 Origin 헤더가 있으면 Origin이 허용 목록과 정확히 같아야 한다. 본문은 빈 객체 {}만 허용한다.");
        // 헤더 이름이 Authorization인 파라미터 정의는 OpenAPI 명세상 무시되므로 보안 요구로 표현한다.
        if (op.getParameters() != null) {
            op.getParameters()
                    .removeIf(p -> "header".equals(p.getIn()) && "Authorization".equalsIgnoreCase(p.getName()));
            if (op.getParameters().isEmpty()) {
                op.setParameters(null);
            }
        }
        op.setSecurity(List.of(
                new SecurityRequirement(),
                new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH),
                new SecurityRequirement().addList(REFRESH_COOKIE)));
        op.setResponses(responses(
                LOGOUT,
                "204",
                noContent("세션을 폐기했거나 폐기할 자격 증명이 없다. 어느 경우든 refresh 쿠키를 지운다."),
                problem(ErrorCode.INVALID_INPUT, "본문이 빈 객체 {}가 아니거나, access와 refresh가 서로 다른 세션이다(아무것도 바꾸지 않는다)."),
                problem(ErrorCode.AUTH_FORBIDDEN, "refresh 쿠키나 Origin 헤더가 있는데 Origin이 허용 목록과 정확히 같지 않다."),
                problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type이 application/json이 아니다."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503 + " 쿠키를 지우지 않는다."),
                internalError()));
    }

    // ---- P-1·P-2·P-4·P-5·P-6 ----

    private static void list(OpenAPI openApi) {
        Operation op = operation(openApi, POSTS, PathItem.HttpMethod.GET);
        op.setDescription("P-1 게시글 목록. 공개 API이며 Authorization 헤더는 결과에 영향이 없다(잘못된 토큰도 200).");
        op.setResponses(responses(
                POSTS,
                "200",
                existingSuccess(op, "200"),
                problem(ErrorCode.INVALID_INPUT, "category·itemId·sort·page·size 값 오류. errors[]에 필드별 사유를 담는다."),
                internalError()));
    }

    private static void detail(OpenAPI openApi) {
        Operation op = operation(openApi, POST, PathItem.HttpMethod.GET);
        op.setDescription("P-2 게시글 상세. 선택 인증: Authorization 헤더가 없으면 비회원으로 응답한다. 헤더가 있는데 받아들일 수 없으면(불량·만료·Bearer가 아닌 형식)"
                + " 비회원으로 대체하지 않고 401·503으로 응답한다. 비회원 첫 조회는 조회 기록용 쿠키를 발급할 수 있다.");
        op.setSecurity(
                List.of(new SecurityRequirement(), new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH)));
        op.setResponses(responses(
                POST,
                "200",
                existingSuccess(op, "200"),
                problem(ErrorCode.INVALID_INPUT, "postId가 숫자가 아니다."),
                problem(
                        ErrorCode.AUTH_UNAUTHORIZED,
                        "보낸 Authorization 헤더를 받아들일 수 없다(불량 토큰·Bearer가 아닌 형식 포함). 헤더가 없으면 401이 아니라 비회원으로 응답한다."
                                + " 인증 단계 거부는 WWW-Authenticate: Bearer를 함께 보낸다."),
                problem(ErrorCode.AUTH_TOKEN_EXPIRED, EXPIRED_401),
                problem(ErrorCode.POST_NOT_FOUND, "없거나 삭제된 게시글."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503),
                internalError()));
    }

    private static void create(OpenAPI openApi) {
        Operation op = operation(openApi, POSTS, PathItem.HttpMethod.POST);
        op.setDescription("P-4 게시글 작성. Bearer 인증 필수. " + PRE_AUTH_ORDER_NOTE);
        op.setSecurity(List.of(new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH)));
        ApiResponse created = new ApiResponse()
                .description("Created")
                .addHeaderObject(
                        "Location",
                        new Header()
                                .description("생성된 게시글 경로(/api/v1/posts/{postId})")
                                .schema(typed("string")))
                .content(new Content().addMediaType(ANY_MEDIA, new MediaType().schema(ref(POST_DETAIL))));
        op.setResponses(responses(
                POSTS,
                "201",
                created,
                problem(ErrorCode.INVALID_INPUT, "본문 파싱·필드 검증 실패. 필드 검증 실패는 errors[]를 포함한다."),
                problem(
                        ErrorCode.AUTH_UNAUTHORIZED,
                        BAD_TOKEN_401 + " 요청 처리 중 회원이 탈퇴한 경우도 이 코드다(이때는 WWW-Authenticate 없음)."),
                problem(ErrorCode.AUTH_TOKEN_EXPIRED, EXPIRED_401),
                problem(ErrorCode.ITEM_NOT_FOUND, "itemId에 해당하는 품목이 없다."),
                problem(ErrorCode.IMAGE_NOT_FOUND, "첨부할 수 없는 이미지 ID."),
                problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type이 application/json이 아니다."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503),
                internalError()));
    }

    private static void update(OpenAPI openApi) {
        Operation op = operation(openApi, POST, PathItem.HttpMethod.PATCH);
        op.setDescription("P-5 게시글 수정. Bearer 인증 필수이며 작성자만 수정할 수 있다(관리자도 타인 글 불가). " + PRE_AUTH_ORDER_NOTE);
        op.setSecurity(List.of(new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH)));
        op.setResponses(responses(
                POST,
                "200",
                existingSuccess(op, "200"),
                problem(ErrorCode.INVALID_INPUT, "postId 형식, 본문 파싱·필드 검증 실패. 필드 검증 실패는 errors[]를 포함한다."),
                problem(
                        ErrorCode.AUTH_UNAUTHORIZED,
                        BAD_TOKEN_401 + " 요청 처리 중 회원이 탈퇴한 경우도 이 코드다(이때는 WWW-Authenticate 없음)."),
                problem(ErrorCode.AUTH_TOKEN_EXPIRED, EXPIRED_401),
                problem(ErrorCode.AUTH_FORBIDDEN, "작성자가 아니다."),
                problem(ErrorCode.POST_NOT_FOUND, "없거나 삭제된 게시글."),
                problem(ErrorCode.ITEM_NOT_FOUND, "itemId에 해당하는 품목이 없다."),
                problem(ErrorCode.IMAGE_NOT_FOUND, "다른 글의 이미지이거나 없는 이미지 ID."),
                problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type이 application/json이 아니다."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503),
                internalError()));
    }

    private static void delete(OpenAPI openApi) {
        Operation op = operation(openApi, POST, PathItem.HttpMethod.DELETE);
        op.setDescription("P-6 게시글 삭제. Bearer 인증 필수이며 작성자 또는 관리자만 삭제할 수 있다. postId 형식 오류는 인증 확인보다 먼저 400으로 응답될 수 있다.");
        op.setSecurity(List.of(new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH)));
        op.setResponses(responses(
                POST,
                "204",
                noContent("삭제했다."),
                problem(ErrorCode.INVALID_INPUT, "postId가 숫자가 아니다."),
                problem(
                        ErrorCode.AUTH_UNAUTHORIZED,
                        BAD_TOKEN_401 + " 요청 처리 중 회원이 탈퇴한 경우도 이 코드다(이때는 WWW-Authenticate 없음)."),
                problem(ErrorCode.AUTH_TOKEN_EXPIRED, EXPIRED_401),
                problem(ErrorCode.AUTH_FORBIDDEN, "작성자·관리자가 아니다."),
                problem(ErrorCode.POST_NOT_FOUND, "없거나 이미 삭제된 게시글."),
                problem(ErrorCode.AUTH_STATE_UNAVAILABLE, AUTH_STORE_503),
                internalError()));
    }

    // ---- 응답 조립 ----

    record Problem(ErrorCode code, String when) {}

    private static Problem problem(ErrorCode code, String when) {
        return new Problem(code, when);
    }

    private static Problem internalError() {
        return problem(ErrorCode.INTERNAL_ERROR, "처리하지 못한 서버 오류. 내부 정보는 노출하지 않는다.");
    }

    /** 성공 응답 하나와 오류 응답(상태별로 묶음, 상태 오름차순)으로 응답 목록을 새로 만든다. 기존 200은 성공이 200일 때만 그대로 쓴다. */
    static ApiResponses responses(String path, String successStatus, ApiResponse success, Problem... problems) {
        ApiResponses responses = new ApiResponses();
        responses.addApiResponse(successStatus, success);
        Map<Integer, List<ErrorCode>> byStatus = new TreeMap<>();
        Map<ErrorCode, String> reasons = new LinkedHashMap<>();
        for (Problem p : problems) {
            byStatus.computeIfAbsent(p.code().getStatus().value(), s -> new ArrayList<>())
                    .add(p.code());
            reasons.put(p.code(), p.when());
        }
        // 예시의 instance는 경로 변수를 1로 채운다(기존 8개 연산은 {postId}뿐이라 결과가 같다).
        String instance = path.replaceAll("\\{[^}]+}", "1");
        byStatus.forEach((status, codes) ->
                responses.addApiResponse(String.valueOf(status), problemResponse(status, codes, reasons, instance)));
        return responses;
    }

    static ApiResponse problemResponse(
            int status, List<ErrorCode> codes, Map<ErrorCode, String> reasons, String instance) {
        StringBuilder description = new StringBuilder(HttpStatus.valueOf(status).getReasonPhrase()).append(". code:");
        Schema<Object> codeSchema = typed("string");
        codeSchema.setEnum(
                new ArrayList<Object>(codes.stream().map(ErrorCode::name).toList()));
        Schema<Object> statusSchema = typed("integer");
        statusSchema.setEnum(new ArrayList<Object>(List.of(status)));
        Schema<Object> narrowed = typed("object");
        narrowed.addProperty("status", statusSchema);
        narrowed.addProperty("code", codeSchema);
        // 공통 ProblemDetail에 이 응답에서 가능한 status·code만 좁혀 붙인다.
        Schema<Object> schema = new Schema<>();
        schema.addAllOfItem(ref(PROBLEM_SCHEMA));
        schema.addAllOfItem(narrowed);

        MediaType media = new MediaType().schema(schema);
        for (ErrorCode c : codes) {
            description.append("\n- `").append(c.name()).append("`: ").append(reasons.get(c));
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("type", "about:blank");
            value.put("title", c.getStatus().getReasonPhrase());
            value.put("status", status);
            value.put("detail", c.getMessage());
            value.put("instance", instance);
            value.put("code", c.name());
            media.addExamples(c.name(), new Example().summary(reasons.get(c)).value(value));
        }
        return new ApiResponse()
                .description(description.toString())
                .content(new Content().addMediaType(PROBLEM_JSON, media));
    }

    private static ApiResponse noContent(String description) {
        return new ApiResponse().description("No Content. " + description);
    }

    // ---- 스키마 ----

    /** RFC 9457 ProblemDetail + {@code code}(+선택 {@code errors}). {@code ProblemDetails}가 만드는 응답 본문과 같은 모양이다. */
    private static Schema<Object> problemSchema() {
        Schema<Object> schema = typed("object");
        schema.setDescription("RFC 9457 ProblemDetail. Frontend는 code로 분기한다. 연산별로 가능한 status·code는 각 응답에 좁혀 적는다.");
        Schema<Object> type = typed("string");
        type.setFormat("uri");
        type.setDescription("항상 about:blank");
        schema.addProperty("type", type);
        schema.addProperty("title", typed("string").description("HTTP 상태 문구"));
        Schema<Object> status = typed("integer");
        status.setFormat("int32");
        schema.addProperty("status", status);
        schema.addProperty("detail", typed("string").description("사용자에게 보여 줄 수 있는 설명"));
        Schema<Object> instance = typed("string");
        instance.setFormat("uri-reference");
        instance.setDescription("요청 경로");
        schema.addProperty("instance", instance);
        Schema<Object> code = typed("string");
        code.setDescription("오류 코드(ErrorCode)");
        code.setEnum(new ArrayList<Object>(
                Arrays.stream(ErrorCode.values()).map(ErrorCode::name).toList()));
        schema.addProperty("code", code);
        Schema<Object> errors = typed("array");
        errors.setItems(ref(FIELD_ERROR_SCHEMA));
        errors.setDescription("필드 검증 실패(400 INVALID_INPUT)일 때만 포함한다.");
        schema.addProperty("errors", errors);
        schema.setRequired(new ArrayList<>(List.of("type", "title", "status", "detail", "code")));
        return schema;
    }

    private static Schema<Object> fieldErrorSchema() {
        Schema<Object> schema = typed("object");
        schema.addProperty("field", typed("string"));
        schema.addProperty("message", typed("string"));
        return schema;
    }

    /** OpenAPI 3.0({@code type})과 3.1({@code types}) 직렬화 모두에서 type이 나오도록 둘 다 채운다. */
    static Schema<Object> typed(String type) {
        Schema<Object> schema = new Schema<>();
        schema.setType(type);
        schema.setTypes(new LinkedHashSet<>(List.of(type)));
        return schema;
    }

    private static Schema<Object> ref(String name) {
        Schema<Object> schema = new Schema<>();
        schema.set$ref(SCHEMA_REF + name);
        return schema;
    }

    // ---- 조회 ----

    static Operation operation(OpenAPI openApi, String path, PathItem.HttpMethod method) {
        PathItem item = openApi.getPaths() == null ? null : openApi.getPaths().get(path);
        Operation op = item == null ? null : item.readOperationsMap().get(method);
        if (op == null) {
            throw new IllegalStateException("OpenAPI 계약 대상 연산이 없다: " + method + " " + path);
        }
        return op;
    }

    static ApiResponse existingSuccess(Operation op, String status) {
        ApiResponse success =
                op.getResponses() == null ? null : op.getResponses().get(status);
        if (success == null) {
            throw new IllegalStateException("OpenAPI 계약 대상 연산의 성공 응답이 없다: " + op.getOperationId());
        }
        return success;
    }

    private static void requireSchema(Components components, String name) {
        if (components == null
                || components.getSchemas() == null
                || !components.getSchemas().containsKey(name)) {
            throw new IllegalStateException("OpenAPI 계약이 참조하는 스키마가 없다: " + name);
        }
    }
}
