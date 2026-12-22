package com.agrihungry.global.config;

import static com.agrihungry.global.exception.ErrorCode.*;

import com.agrihungry.global.config.OpenApiOperationContracts.Problem;
import com.agrihungry.global.exception.ErrorCode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.PathItem.HttpMethod;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * SCRUM-81(2차): {@link OpenApiOperationContracts}가 손으로 맞춘 8개 연산을 뺀 나머지 연산의 성공 상태·보안 요구·오류(ProblemDetail)를 선언형 표와 공통 규칙으로 붙인다.
 *
 * <p>규칙: 인증 종류(공개·선택·Bearer·관리자)와 입력 종류(경로·쿼리 파라미터, JSON 본문, multipart)에서 공통 오류를 만들고, 표에는 그 연산에만 있는 도메인 code만 적는다.
 * 상태는 {@link ErrorCode}에서 가져온다. 표의 연산이 문서에 없으면 문서 생성을 실패시킨다. 예외는 설정으로 켜지는 가격 조회 API(I-0~I-4)와 유료 구독
 * API(S-1~S-9)뿐이며 없으면 건너뛴다.
 *
 * <p>모든 경로에 공통인 405·406은 연산마다 붙이지 않는다({@link OpenApiConfig}의 공통 응답 컴포넌트와 문서 설명). 런타임 동작은 바꾸지 않는다. 이 클래스는 문서만 고친다.
 */
public class OpenApiCommonContracts {

    public static final String SIGNUP_PROOF_COOKIE = "signupProofCookie";
    public static final String REAUTH_PENDING_COOKIE = "reauthPendingCookie";

    /** 인증 종류. ADMIN은 Bearer 필수 + 관리자 역할(아니면 403). */
    public enum Auth {
        PUBLIC,
        OPTIONAL,
        BEARER,
        ADMIN
    }

    /** 요청 본문 종류. JSON·MULTIPART는 415가 생기고, MULTIPART는 이미지 오류(400·413)가 생긴다. */
    public enum Body {
        NONE,
        JSON,
        MULTIPART
    }

    /**
     * 연산 하나의 문서 계약.
     *
     * @param alsoSuccess 결과에 따라 함께 나올 수 있는 두 번째 성공 상태(없으면 0). 본문은 첫 성공과 같다
     * @param location 성공 응답(201·302)에 {@code Location} 헤더가 있다
     * @param params 경로 변수·쿼리 파라미터의 형식·검증 실패가 400 {@code INVALID_INPUT}이 될 수 있다
     * @param origin Origin 정확 일치 검사(실패 403 {@code AUTH_FORBIDDEN})
     * @param cookie 자격 증명 쿠키의 보안 스킴 이름(없으면 {@code null})
     * @param retryAfter 429에 {@code Retry-After}를 함께 보낸다
     * @param optionalPath 설정에 따라 등록되지 않을 수 있다(없으면 건너뛴다)
     * @param codes 이 연산에만 있는 도메인 code와 발생 조건
     */
    public record Contract(
            String id,
            HttpMethod method,
            String path,
            String summary,
            int success,
            int alsoSuccess,
            boolean location,
            Auth auth,
            Body body,
            boolean params,
            boolean origin,
            String cookie,
            boolean retryAfter,
            boolean optionalPath,
            Map<ErrorCode, String> codes) {}

    private static final String PRE_AUTH_ORDER_NOTE =
            "본문 파싱 실패·경로 변수 형식 오류·지원하지 않는 Content-Type은 인증 확인보다 먼저 400·415로 응답될 수 있다.";
    private static final String MULTIPART_ORDER_NOTE = " multipart 크기 초과(413)도 인증 확인보다 먼저 응답될 수 있다.";
    private static final String BEARER_401 =
            "Authorization 헤더가 없거나 받아들일 수 없다(Bearer가 아닌 형식 포함). 인증 단계 거부는 WWW-Authenticate: Bearer를"
                    + " 함께 보낸다. 요청 처리 중 회원이 탈퇴한 경우도 이 코드다(이때는 WWW-Authenticate 없음).";
    private static final String OPTIONAL_401 =
            "보낸 Authorization 헤더를 받아들일 수 없다(불량 토큰·Bearer가 아닌 형식 포함). 헤더가 없으면 401이 아니라 비회원으로"
                    + " 응답한다. 인증 단계 거부는 WWW-Authenticate: Bearer를 함께 보낸다.";
    private static final String EXPIRED_401 = "만료된 access token(세션·회원·버전은 유효).";
    private static final String AUTH_STORE_503 = "인증 상태 저장소(Redis)를 확인할 수 없다.";
    private static final String ORIGIN_403 = "Origin 헤더가 없거나 허용 목록과 정확히 같지 않다(요청 처리 전 거부).";
    private static final String STORAGE_503 = "이미지 저장소를 사용할 수 없다.";
    private static final String RATE_429 = "요청 한도 초과. Retry-After(초)를 함께 보낸다.";
    private static final String PHOTO_429 = "사진 처리 동시 한도 초과(잠시 후 다시 시도). Retry-After는 보내지 않는다.";

    private static final List<Contract> CONTRACTS = Stream.of(
                    // ---- 소셜 로그인·가입 (A-7·A-8·A-9·A-13·A-14) ----
                    op(
                                    "A-7",
                                    HttpMethod.GET,
                                    "/api/v1/auth/oauth2/{provider}",
                                    "소셜 로그인 시작. 제공자 인가 주소로 302 이동하고 state 쿠키를 심는다.")
                            .found()
                            .retryAfter()
                            .code(UNSUPPORTED_PROVIDER, "지원하지 않는 제공자 경로.")
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(OAUTH_UNAVAILABLE, "그 제공자의 로그인이 꺼져 있다.")
                            .code(AUTH_STATE_UNAVAILABLE, "요청 제한·state 저장소를 사용할 수 없다."),
                    op(
                                    "A-8",
                                    HttpMethod.GET,
                                    "/api/v1/auth/oauth2/{provider}/callback",
                                    "소셜 로그인 콜백. 설정한 FE 주소로 302 이동하며 결과는 쿼리 status로만 알린다."
                                            + " 제공자 오류·state 불일치·저장소 장애 등 대부분의 실패도 302(status=FAILED)다.")
                            .found()
                            .code(UNSUPPORTED_PROVIDER, "지원하지 않는 제공자 경로.")
                            .code(OAUTH_UNAVAILABLE, "그 제공자의 로그인이 꺼져 있다."),
                    op(
                                    "A-9",
                                    HttpMethod.POST,
                                    "/api/v1/auth/oauth2/signup",
                                    "소셜 최초 가입. 성공하면 가입 증명 쿠키를 지운다. 토큰·세션은 주지 않는다.")
                            .created()
                            .json()
                            .origin()
                            .cookie(SIGNUP_PROOF_COOKIE)
                            .code(SIGNUP_TOKEN_INVALID, "가입 증명 쿠키가 없거나 여럿이거나 만료·사용됨.")
                            .code(EMAIL_VERIFICATION_REQUIRED, "이메일 확인이 필요한 가입인데 A-14를 마치지 않았다.")
                            .code(TERMS_REQUIRED, "필수 약관에 동의하지 않았다.")
                            .code(TERMS_VERSION_MISMATCH, "가입 문서 버전이 없거나 승인 버전과 다르다.")
                            .code(SOCIAL_EMAIL_CONFLICT, "같은 이메일의 활성 계정이 있다.")
                            .code(NICKNAME_DUPLICATED, "이미 사용 중인 닉네임.")
                            .code(OAUTH_UNAVAILABLE, "증명의 제공자 로그인이 꺼져 있다.")
                            .code(AUTH_STATE_UNAVAILABLE, "가입 증명 저장소를 사용할 수 없다."),
                    op(
                                    "A-13",
                                    HttpMethod.POST,
                                    "/api/v1/auth/oauth2/signup-email/codes",
                                    "소셜 가입 이메일 확인 코드 발송. 메일은 응답 뒤에 나간다.")
                            .accepted()
                            .json()
                            .origin()
                            .cookie(SIGNUP_PROOF_COOKIE)
                            .retryAfter()
                            .code(SIGNUP_TOKEN_INVALID, "가입 증명이 없거나 확인 대기 증명이 아니거나 이미 확인됐다.")
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(SIGNUP_EMAIL_UNAVAILABLE, "이메일 확인 가입이 꺼져 있거나 발송 수단이 없다.")
                            .code(OAUTH_UNAVAILABLE, "증명의 제공자 로그인이 꺼져 있다.")
                            .code(AUTH_STATE_UNAVAILABLE, "저장소를 사용할 수 없다."),
                    op(
                                    "A-14",
                                    HttpMethod.POST,
                                    "/api/v1/auth/oauth2/signup-email/verifications",
                                    "소셜 가입 이메일 확인 코드 검증. 새 증명·쿠키를 주지 않는다.")
                            .noContent()
                            .json()
                            .origin()
                            .cookie(SIGNUP_PROOF_COOKIE)
                            .retryAfter()
                            .code(SIGNUP_TOKEN_INVALID, "가입 증명이 없거나 확인 대기 증명이 아니다.")
                            .code(EMAIL_CODE_INVALID, "틀림·무효·발급 없음·이미 확인됨.")
                            .code(EMAIL_CODE_EXPIRED, "유효 시간이 지난 코드.")
                            .code(TOO_MANY_REQUESTS, "이 발급의 실패 한도 소진. Retry-After(초)를 함께 보낸다.")
                            .code(SIGNUP_EMAIL_UNAVAILABLE, "이메일 확인 가입이 꺼져 있거나 발송 수단이 없다.")
                            .code(OAUTH_UNAVAILABLE, "증명의 제공자 로그인이 꺼져 있다.")
                            .code(AUTH_STATE_UNAVAILABLE, "저장소를 사용할 수 없다."),

                    // ---- 비밀번호 재설정 (A-10~A-12) ----
                    op(
                                    "A-10",
                                    HttpMethod.POST,
                                    "/api/v1/auth/password-reset/codes",
                                    "비밀번호 재설정 코드 발송. 대상 여부와 무관하게 같은 202다.")
                            .accepted()
                            .json()
                            .retryAfter()
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(PASSWORD_RESET_UNAVAILABLE, "메일 발송 수단이 구성되지 않았다.")
                            .code(AUTH_STATE_UNAVAILABLE, "요청 제한·재설정 저장소를 사용할 수 없다."),
                    op(
                                    "A-11",
                                    HttpMethod.POST,
                                    "/api/v1/auth/password-reset/verifications",
                                    "비밀번호 재설정 코드 확인. 재설정 토큰을 준다.")
                            .json()
                            .code(RESET_CODE_INVALID, "틀림·시도 소진·무효·요청 없음.")
                            .code(RESET_CODE_EXPIRED, "유효 시간이 지난 코드.")
                            .code(AUTH_STATE_UNAVAILABLE, "재설정 저장소를 사용할 수 없다."),
                    op("A-12", HttpMethod.PATCH, "/api/v1/auth/password-reset", "비밀번호 재설정. 이후 새 비밀번호로 로그인한다.")
                            .noContent()
                            .json()
                            .code(RESET_TOKEN_INVALID, "없음·만료·사용됨·무효가 된 재설정 토큰.")
                            .code(AUTH_STATE_UNAVAILABLE, "저장소·DB를 사용할 수 없다(변경되지 않음).")
                            .code(PASSWORD_RESET_OUTCOME_UNKNOWN, "커밋 결과를 알 수 없다. 새 비밀번호로 로그인해 확인한다."),

                    // ---- 비밀번호 변경·탈퇴·탈퇴 재인증 (M-5·M-6·M-15~M-18) ----
                    op(
                                    "M-5",
                                    HttpMethod.PATCH,
                                    "/api/v1/members/me/password",
                                    "비밀번호 변경. 200 본문은 TokenResponse 또는 재로그인 필요 응답이다.")
                            .bearer()
                            .json()
                            .retryAfter()
                            .code(INVALID_CURRENT_PASSWORD, "현재 비밀번호 불일치.")
                            .code(PASSWORD_NOT_SET, "비밀번호가 없는 계정(소셜 전용).")
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(PASSWORD_CHANGE_OUTCOME_UNKNOWN, "커밋 결과를 알 수 없다. 자동으로 다시 보내지 않는다."),
                    op(
                                    "M-6",
                                    HttpMethod.POST,
                                    "/api/v1/members/me/withdrawal",
                                    "회원 탈퇴(password 또는 reauthToken). 성공하면 refresh 쿠키를 지운다.")
                            .noContent()
                            .bearer()
                            .json()
                            .retryAfter()
                            .code(INVALID_CURRENT_PASSWORD, "비밀번호 불일치.")
                            .code(REAUTH_REQUIRED, "비밀번호 없는 계정이 password를 보냈다(소셜 재인증 필요).")
                            .code(REAUTH_TOKEN_INVALID, "없음·만료·사용됨이거나 다른 회원·세션·버전의 재인증 증명. 소셜 재인증이 꺼져 있으면 모든 값.")
                            .code(TOO_MANY_REQUESTS, "비밀번호 대조 한도 초과(M-5와 같은 카운터). Retry-After(초)를 함께 보낸다."),
                    op(
                                    "M-15",
                                    HttpMethod.POST,
                                    "/api/v1/auth/oauth2/{provider}/reauth",
                                    "소셜 탈퇴 재인증 시작. 인가 주소와 시작 쿠키를 준다.")
                            .bearer()
                            .origin()
                            .retryAfter()
                            .code(UNSUPPORTED_PROVIDER, "지원하지 않는 제공자 경로.")
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(REAUTH_UNAVAILABLE, "소셜 재인증이 꺼져 있거나 그 제공자 연결이 없다."),
                    op(
                                    "M-16",
                                    HttpMethod.GET,
                                    "/api/v1/auth/oauth2/{provider}/reauth/callback",
                                    "소셜 탈퇴 재인증 콜백. 설정한 FE 주소로 302 이동하며 결과는 쿼리 status로만"
                                            + " 알린다. 제공자 꺼짐·state 불일치·저장소 장애 등 대부분의 실패도 302(status=FAILED)다.")
                            .found()
                            .code(UNSUPPORTED_PROVIDER, "지원하지 않는 제공자 경로.")
                            .code(REAUTH_UNAVAILABLE, "소셜 재인증이 꺼져 있다(돌아갈 FE 주소가 없다)."),
                    op(
                                    "M-17",
                                    HttpMethod.POST,
                                    "/api/v1/members/me/withdrawal-verifications",
                                    "탈퇴 재인증 확인. 본문은 {} 또는 {\"code\":\"000000\"}만 허용한다.")
                            .bearer()
                            .json()
                            .origin()
                            .cookie(REAUTH_PENDING_COOKIE)
                            .retryAfter()
                            .code(REAUTH_REQUIRED, "확인 기록이 없거나 만료·사용됨·꺼짐.")
                            .code(REAUTH_TOKEN_INVALID, "다른 회원·세션·버전의 기록.")
                            .code(EMAIL_CODE_INVALID, "코드가 틀림·무효이거나, 필요한데 없거나 필요 없는데 있다.")
                            .code(EMAIL_CODE_EXPIRED, "유효 시간이 지난 코드.")
                            .code(TOO_MANY_REQUESTS, "이 발급의 실패 한도 소진. Retry-After(초)를 함께 보낸다."),
                    op(
                                    "M-18",
                                    HttpMethod.POST,
                                    "/api/v1/members/me/withdrawal-verifications/email-codes",
                                    "탈퇴 재인증 메일 코드 발송. 본문은 {}만 허용한다.")
                            .accepted()
                            .bearer()
                            .json()
                            .origin()
                            .cookie(REAUTH_PENDING_COOKIE)
                            .retryAfter()
                            .code(REAUTH_REQUIRED, "확인 기록이 없거나 만료·다른 세션이거나 메일 확인이 필요 없다.")
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(
                                    REAUTH_UNAVAILABLE,
                                    "꺼짐·발송 수단 없음·보낼 수 있는 회원 이메일 없음(확인된 이메일도, 가입 때 제공자가 검증한 같은 주소도 없다)."),

                    // ---- 회원 (A-1~A-3, 검색, M-1~M-4·M-7~M-13) ----
                    op("A-1", HttpMethod.GET, "/api/v1/members/email-availability", "이메일 사용 가능 여부. IP당 요청 제한이 있다.")
                            .params()
                            .retryAfter()
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(AUTH_STATE_UNAVAILABLE, "요청 제한 저장소를 사용할 수 없다(제한 없이 통과시키지 않는다)."),
                    op("A-2", HttpMethod.GET, "/api/v1/members/nickname-availability", "닉네임 사용 가능 여부. IP당 요청 제한이 있다.")
                            .params()
                            .retryAfter()
                            .code(TOO_MANY_REQUESTS, RATE_429)
                            .code(AUTH_STATE_UNAVAILABLE, "요청 제한 저장소를 사용할 수 없다(제한 없이 통과시키지 않는다)."),
                    op("A-3", HttpMethod.POST, "/api/v1/members", "이메일 가입.")
                            .created()
                            .json()
                            .code(TERMS_REQUIRED, "필수 약관에 동의하지 않았다.")
                            .code(TERMS_VERSION_MISMATCH, "가입 문서 버전이 없거나 승인 버전과 다르다.")
                            .code(EMAIL_DUPLICATED, "이미 사용 중인 이메일.")
                            .code(NICKNAME_DUPLICATED, "이미 사용 중인 닉네임."),
                    op("M-search", HttpMethod.GET, "/api/v1/members", "닉네임 앞부분으로 활성 회원 검색.")
                            .bearer()
                            .params(),
                    op("M-1", HttpMethod.GET, "/api/v1/members/me", "내 프로필.").bearer(),
                    op("M-2", HttpMethod.PATCH, "/api/v1/members/me", "내 프로필 수정. 생략한 값은 유지한다.")
                            .bearer()
                            .json()
                            .code(NICKNAME_DUPLICATED, "이미 사용 중인 닉네임."),
                    op("M-3", HttpMethod.PUT, "/api/v1/members/me/profile-image", "프로필 이미지 교체(multipart file 한 장).")
                            .bearer()
                            .multipart()
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("M-4", HttpMethod.DELETE, "/api/v1/members/me/profile-image", "프로필 이미지 삭제. 이미지가 없어도 204다.")
                            .noContent()
                            .bearer(),
                    op("M-9", HttpMethod.GET, "/api/v1/members/me/liked-posts", "내가 좋아요한 게시글.")
                            .bearer()
                            .params(),
                    op("M-7", HttpMethod.GET, "/api/v1/members/{memberId}", "공개 프로필.")
                            .optionalAuth()
                            .params()
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원."),
                    op(
                                    "M-8",
                                    HttpMethod.GET,
                                    "/api/v1/members/{memberId}/posts",
                                    "회원이 쓴 게시글. Authorization 헤더는 결과에 영향이 없다.")
                            .params()
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원."),
                    op("M-10", HttpMethod.GET, "/api/v1/members/{memberId}/followings", "팔로잉 목록(커서).")
                            .optionalAuth()
                            .params()
                            .code(INVALID_CURSOR, "커서 값이 올바르지 않다.")
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원."),
                    op("M-11", HttpMethod.GET, "/api/v1/members/{memberId}/followers", "팔로워 목록(커서).")
                            .optionalAuth()
                            .params()
                            .code(INVALID_CURSOR, "커서 값이 올바르지 않다.")
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원."),
                    op("M-12", HttpMethod.POST, "/api/v1/members/{memberId}/followers", "팔로우. 본문 없음.")
                            .created()
                            .bearer()
                            .params()
                            .code(CANNOT_FOLLOW_SELF, "자기 자신은 팔로우할 수 없다.")
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원.")
                            .code(ALREADY_FOLLOWING, "이미 팔로우했다."),
                    op("M-13", HttpMethod.DELETE, "/api/v1/members/{memberId}/followers", "팔로우 해제.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(MEMBER_NOT_FOUND, "없거나 활성이 아닌 회원.")
                            .code(NOT_FOLLOWING, "팔로우하지 않은 회원."),
                    op(
                                    "IMG-P",
                                    HttpMethod.GET,
                                    "/api/v1/profile-images/{memberId}/{fileName}",
                                    "활성 회원의 현재 프로필 이미지 바이트(ETag 재검증, 304 가능).")
                            .params()
                            .code(IMAGE_NOT_FOUND, "현재 프로필 이미지가 아니거나 없다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),

                    // ---- 게시글 이미지·좋아요 (P-3·P-9·P-7·P-8) ----
                    op(
                                    "P-3",
                                    HttpMethod.POST,
                                    "/api/v1/post-images",
                                    "게시글 이미지 업로드(multipart file). Location은 미리보기 경로다.")
                            .created()
                            .bearer()
                            .multipart()
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("P-9", HttpMethod.DELETE, "/api/v1/post-images/{imageId}", "첨부 전 업로드 취소(업로더 본인).")
                            .noContent()
                            .bearer()
                            .params()
                            .code(IMAGE_NOT_FOUND, "없거나 내 업로드가 아니다.")
                            .code(IMAGE_ALREADY_ATTACHED, "이미 게시글에 첨부됐다(게시글 수정으로 해제).")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("P-img-pre", HttpMethod.GET, "/api/v1/post-images/{imageId}/preview", "업로더 본인의 만료 전 임시 업로드 바이트.")
                            .bearer()
                            .params()
                            .code(IMAGE_NOT_FOUND, "없거나 만료됐거나 내 업로드가 아니다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op(
                                    "P-img-con",
                                    HttpMethod.GET,
                                    "/api/v1/post-images/{imageId}/content",
                                    "살아 있는 게시글에 첨부된 이미지 바이트(ETag 재검증, 304 가능).")
                            .params()
                            .code(IMAGE_NOT_FOUND, "없거나 살아 있는 게시글에 첨부되지 않았다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("P-7", HttpMethod.POST, "/api/v1/posts/{postId}/likes", "좋아요. 본문 없음.")
                            .created()
                            .bearer()
                            .params()
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글.")
                            .code(ALREADY_LIKED, "이미 좋아요했다."),
                    op("P-8", HttpMethod.DELETE, "/api/v1/posts/{postId}/likes", "좋아요 취소.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글.")
                            .code(LIKE_NOT_FOUND, "좋아요하지 않았다."),

                    // ---- 댓글 (R-1~R-4) ----
                    op("R-1", HttpMethod.GET, "/api/v1/posts/{postId}/comments", "댓글 목록.")
                            .optionalAuth()
                            .params()
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글."),
                    op("R-2", HttpMethod.POST, "/api/v1/posts/{postId}/comments", "댓글 작성.")
                            .created()
                            .bearer()
                            .json()
                            .params()
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글.")
                            .code(MEMBER_NOT_FOUND, "멘션한 회원이 없다."),
                    op(
                                    "R-4",
                                    HttpMethod.PATCH,
                                    "/api/v1/posts/{postId}/comments/{commentId}",
                                    "댓글 수정(작성자 본인만, 관리자도 불가).")
                            .bearer()
                            .json()
                            .params()
                            .code(AUTH_FORBIDDEN, "작성자가 아니다.")
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글.")
                            .code(COMMENT_NOT_FOUND, "없거나 삭제된 댓글.")
                            .code(MEMBER_NOT_FOUND, "멘션한 회원이 없다."),
                    op("R-3", HttpMethod.DELETE, "/api/v1/posts/{postId}/comments/{commentId}", "댓글 삭제(작성자 또는 관리자).")
                            .noContent()
                            .bearer()
                            .params()
                            .code(AUTH_FORBIDDEN, "작성자·관리자가 아니다.")
                            .code(POST_NOT_FOUND, "없거나 삭제된 게시글.")
                            .code(COMMENT_NOT_FOUND, "없거나 삭제된 댓글."),

                    // ---- 알림 (N-1~N-5) ----
                    op("N-1", HttpMethod.GET, "/api/v1/notifications", "내 알림 목록(커서).")
                            .bearer()
                            .params()
                            .code(INVALID_CURSOR, "커서 값이 올바르지 않다."),
                    op("N-2", HttpMethod.GET, "/api/v1/notifications/unread-count", "읽지 않은 알림 수.")
                            .bearer(),
                    op(
                                    "N-3",
                                    HttpMethod.PATCH,
                                    "/api/v1/notifications/{notificationId}",
                                    "알림 읽음 처리. 본문은 {\"read\": true}만 허용한다.")
                            .bearer()
                            .json()
                            .params()
                            .code(NOTIFICATION_NOT_FOUND, "없거나 내 알림이 아니다(구분하지 않는다)."),
                    op("N-4", HttpMethod.POST, "/api/v1/notifications/read-all", "알림 모두 읽음.")
                            .noContent()
                            .bearer(),
                    op(
                                    "N-5",
                                    HttpMethod.GET,
                                    "/api/v1/notifications/stream",
                                    "알림 변경 신호 스트림(text/event-stream). Accept가 이 형식을 받지 않으면 406이다.")
                            .bearer()
                            .retryAfter()
                            .code(TOO_MANY_REQUESTS, "전체 또는 회원당 연결 상한 초과. Retry-After(초)를 함께 보낸다."),

                    // ---- 챌린지 (CH-1~CH-11, 인증 사진) ----
                    op("CH-1", HttpMethod.POST, "/api/v1/challenges", "챌린지 등록(관리자, multipart).")
                            .created()
                            .admin()
                            .multipart()
                            .code(INVALID_INPUT, "필드 형식·검증 실패. errors[]를 포함할 수 있다.")
                            .code(TOO_MANY_REQUESTS, PHOTO_429)
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("CH-2", HttpMethod.GET, "/api/v1/challenges", "챌린지 목록.")
                            .optionalAuth()
                            .params(),
                    op("CH-3", HttpMethod.GET, "/api/v1/challenges/{challengeId}", "챌린지 상세.")
                            .optionalAuth()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지."),
                    op("CH-4", HttpMethod.DELETE, "/api/v1/challenges/{challengeId}", "챌린지 삭제(관리자, soft delete).")
                            .noContent()
                            .admin()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지."),
                    op(
                                    "CH-5",
                                    HttpMethod.PUT,
                                    "/api/v1/challenges/{challengeId}/participation",
                                    "챌린지 참여. 이미 참여 중이어도 200이다. 본문 없음.")
                            .bearer()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_ENDED, "이미 종료된 챌린지."),
                    op("CH-6", HttpMethod.DELETE, "/api/v1/challenges/{challengeId}/participation", "챌린지 참여 그만두기.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_NOT_JOINED, "참여 중이 아니다.")
                            .code(CHALLENGE_ENDED, "이미 종료된 챌린지."),
                    op("CH-7", HttpMethod.GET, "/api/v1/members/me/challenges", "내가 참여한 적 있는 챌린지.")
                            .bearer()
                            .params(),
                    op("CH-8", HttpMethod.GET, "/api/v1/challenges/{challengeId}/checkins", "내 인증 목록.")
                            .bearer()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_NOT_JOINED, "참여 중이 아니다."),
                    op(
                                    "CH-9",
                                    HttpMethod.POST,
                                    "/api/v1/challenges/{challengeId}/checkins",
                                    "오늘(KST) 인증(multipart memo?, image?).")
                            .created()
                            .bearer()
                            .multipart()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_NOT_JOINED, "참여 중이 아니다.")
                            .code(CHALLENGE_NOT_ONGOING, "진행 중인 챌린지가 아니다.")
                            .code(ALREADY_CHECKED_IN, "오늘 이미 인증했다.")
                            .code(TOO_MANY_REQUESTS, PHOTO_429)
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op(
                                    "CH-10",
                                    HttpMethod.PATCH,
                                    "/api/v1/challenges/{challengeId}/checkins/{checkinId}",
                                    "인증 수정(multipart memo?, image?, removeImage?).")
                            .bearer()
                            .multipart()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_NOT_JOINED, "참여 중이 아니다.")
                            .code(CHECKIN_NOT_FOUND, "내 인증이 아니거나 없다.")
                            .code(CHALLENGE_NOT_ONGOING, "진행 중인 챌린지가 아니다.")
                            .code(TOO_MANY_REQUESTS, PHOTO_429)
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op("CH-11", HttpMethod.DELETE, "/api/v1/challenges/{challengeId}/checkins/{checkinId}", "인증 삭제.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHALLENGE_NOT_JOINED, "참여 중이 아니다.")
                            .code(CHECKIN_NOT_FOUND, "내 인증이 아니거나 없다.")
                            .code(CHALLENGE_NOT_ONGOING, "진행 중인 챌린지가 아니다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op(
                                    "CH-img",
                                    HttpMethod.GET,
                                    "/api/v1/challenges/{challengeId}/checkins/{checkinId}/image",
                                    "본인 인증 사진 바이트(image/jpeg).")
                            .bearer()
                            .params()
                            .code(CHALLENGE_NOT_FOUND, "없거나 삭제된 챌린지.")
                            .code(CHECKIN_NOT_FOUND, "내 인증이 아니거나 없다.")
                            .code(IMAGE_NOT_FOUND, "인증에 사진이 없거나 저장소에 없다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),
                    op(
                                    "CH-pub",
                                    HttpMethod.GET,
                                    "/api/v1/challenge-images/{challengeId}/{fileName}",
                                    "챌린지 대표 이미지 바이트(ETag 재검증, 304 가능).")
                            .params()
                            .code(IMAGE_NOT_FOUND, "현재 대표 이미지가 아니거나 없다.")
                            .code(IMAGE_STORAGE_UNAVAILABLE, STORAGE_503),

                    // ---- AI (AI-1~AI-3) ----
                    op("AI-1", HttpMethod.POST, "/api/v1/ai/chat", "AI 시세 질문. 대화는 서버에 두지 않는다.")
                            .bearer()
                            .json()
                            .code(AI_QUOTA_EXCEEDED, "오늘 사용할 수 있는 횟수를 모두 썼다.")
                            .code(AI_UNAVAILABLE, "꺼짐·제공처 오류·한도 저장소 장애.")
                            .code(AI_TIMEOUT, "제공처가 제한 시간 안에 응답하지 않았다."),
                    op("AI-3", HttpMethod.GET, "/api/v1/ai/usage", "AI 남은 횟수.")
                            .bearer()
                            .code(AI_UNAVAILABLE, "한도 저장소를 사용할 수 없다."),
                    op(
                                    "AI-2",
                                    HttpMethod.POST,
                                    "/api/v1/ai/crop-coaching",
                                    "사진 출하 준비 코칭(multipart: image 또는 confirmToken+crop).")
                            .bearer()
                            .multipart()
                            .code(INVALID_INPUT, "단계에 맞지 않는 필드 조합·값.")
                            .code(AI_CONFIRM_TOKEN_INVALID, "없음·만료·사용됨이거나 다른 회원의 확인 토큰.")
                            .code(AI_QUOTA_EXCEEDED, "오늘 사용할 수 있는 횟수를 모두 썼다.")
                            .code(AI_UNAVAILABLE, "꺼짐·제공처 오류·한도 저장소 장애.")
                            .code(AI_TIMEOUT, "제공처가 제한 시간 안에 응답하지 않았다."),

                    // ---- 출하 지켜보기 (WG-1~WG-8) ----
                    op("WG-1", HttpMethod.GET, "/api/v1/watch-groups", "내 관찰 그룹 목록.")
                            .bearer(),
                    op("WG-2", HttpMethod.POST, "/api/v1/watch-groups", "관찰 그룹 만들기(항목을 함께 넣을 수 있다).")
                            .created()
                            .bearer()
                            .json()
                            .code(REGION_NOT_FOUND, "항목의 지역이 없다.")
                            .code(ITEM_NOT_FOUND, "항목의 품목이 없다.")
                            .code(ITEM_NOT_AVAILABLE_IN_REGION, "그 지역에서 제공하지 않는 품목.")
                            .code(WATCH_GROUP_NAME_DUPLICATED, "같은 이름의 그룹이 있다.")
                            .code(WATCH_GROUP_LIMIT_EXCEEDED, "회원당 그룹 20개 초과.")
                            .code(WATCH_ITEM_DUPLICATED, "같은 지역·품목·출하 예정일 항목이 중복됐다.")
                            .code(PRICE_API_UNAVAILABLE, "항목을 넣었는데 가격 조회 기능이 꺼져 있다."),
                    op("WG-3", HttpMethod.GET, "/api/v1/watch-groups/{groupId}", "관찰 그룹 상세.")
                            .bearer()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹."),
                    op("WG-4", HttpMethod.PATCH, "/api/v1/watch-groups/{groupId}", "관찰 그룹 이름 바꾸기.")
                            .bearer()
                            .json()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹.")
                            .code(WATCH_GROUP_NAME_DUPLICATED, "같은 이름의 그룹이 있다."),
                    op("WG-5", HttpMethod.DELETE, "/api/v1/watch-groups/{groupId}", "관찰 그룹 삭제.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹."),
                    op("WG-6", HttpMethod.POST, "/api/v1/watch-groups/{groupId}/items", "관찰 항목 추가.")
                            .created()
                            .bearer()
                            .json()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹.")
                            .code(REGION_NOT_FOUND, "지역이 없다.")
                            .code(ITEM_NOT_FOUND, "품목이 없다.")
                            .code(ITEM_NOT_AVAILABLE_IN_REGION, "그 지역에서 제공하지 않는 품목.")
                            .code(WATCH_ITEM_LIMIT_EXCEEDED, "그룹당 항목 30개 초과.")
                            .code(WATCH_ITEM_DUPLICATED, "같은 지역·품목·출하 예정일 항목이 있다.")
                            .code(PRICE_API_UNAVAILABLE, "가격 조회 기능이 꺼져 있다."),
                    op("WG-7", HttpMethod.PATCH, "/api/v1/watch-groups/{groupId}/items/{watchItemId}", "관찰 항목 수정.")
                            .bearer()
                            .json()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹.")
                            .code(WATCH_ITEM_NOT_FOUND, "없거나 다른 회원·다른 그룹의 항목.")
                            .code(WATCH_ITEM_DUPLICATED, "같은 지역·품목·출하 예정일 항목이 있다."),
                    op("WG-8", HttpMethod.DELETE, "/api/v1/watch-groups/{groupId}/items/{watchItemId}", "관찰 항목 삭제.")
                            .noContent()
                            .bearer()
                            .params()
                            .code(WATCH_GROUP_NOT_FOUND, "없거나 다른 회원의 그룹.")
                            .code(WATCH_ITEM_NOT_FOUND, "없거나 다른 회원·다른 그룹의 항목."),

                    // ---- 가격 조회 I-0~I-4: 설정으로 켜질 때만 문서에 있다 ----
                    op("I-0", HttpMethod.GET, "/api/v1/price-regions", "가격 지원 지역 목록." + PriceNote.TEXT)
                            .optionalPath(),
                    op("I-1", HttpMethod.GET, "/api/v1/items", "품목 목록(region 지정 시 지역별)." + PriceNote.TEXT)
                            .optionalPath()
                            .params()
                            .code(REGION_NOT_FOUND, "지역이 없다."),
                    op("I-2", HttpMethod.GET, "/api/v1/prices/latest", "지역의 최신 가격." + PriceNote.TEXT)
                            .optionalPath()
                            .params()
                            .code(REGION_NOT_FOUND, "지역이 없다."),
                    op("I-3", HttpMethod.GET, "/api/v1/prices", "가격 시계열." + PriceNote.TEXT)
                            .optionalPath()
                            .params()
                            .code(REGION_NOT_FOUND, "지역이 없다.")
                            .code(ITEM_NOT_FOUND, "품목이 없다.")
                            .code(ITEM_NOT_AVAILABLE_IN_REGION, "그 지역에서 제공하지 않는 품목."),
                    op(
                                    "I-4",
                                    HttpMethod.GET,
                                    "/api/v1/price-predictions",
                                    "예측 시계열. 노출할 간격 라벨 설정이 있어야 등록된다." + PriceNote.TEXT)
                            .optionalPath()
                            .params()
                            .code(REGION_NOT_FOUND, "지역이 없다.")
                            .code(ITEM_NOT_FOUND, "품목이 없다.")
                            .code(ITEM_NOT_AVAILABLE_IN_REGION, "그 지역에서 제공하지 않는 품목."),

                    // ---- 유료 구독 S-1~S-9(SCRUM-129): 설정으로 켜질 때만 문서에 있다 ----
                    op("S-1", HttpMethod.GET, "/api/v1/subscription/plan", "요금제 안내." + SubscriptionNote.TEXT)
                            .optionalPath(),
                    op("S-2", HttpMethod.GET, "/api/v1/subscription", "내 구독." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer(),
                    op("S-3", HttpMethod.GET, "/api/v1/subscription/payments", "결제 내역(최신순)." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer(),
                    op(
                                    "S-4",
                                    HttpMethod.POST,
                                    "/api/v1/subscription/billing-auth",
                                    "카드 등록에 쓸 customerKey. 회원마다 하나이며 다시 불러도 같다. 본문 없음." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer(),
                    op(
                                    "S-5",
                                    HttpMethod.POST,
                                    "/api/v1/subscription",
                                    "구독 시작(동의 → 카드 등록 → 첫 결제). 201은 시작됨(status=ACTIVE), 202는 첫 결제 결과를 확인 중"
                                            + "(status=PENDING)이며 둘 다 Location 헤더가 없다."
                                            + SubscriptionNote.TEXT)
                            .optionalPath()
                            .createdWithoutLocation()
                            .alsoSuccess(202)
                            .bearer()
                            .json()
                            .retryAfter()
                            .code(SUBSCRIPTION_TERMS_VERSION_MISMATCH, "termsVersion이 현재 요금제 약관 버전과 다르다.")
                            .code(SUBSCRIPTION_PAYMENT_DECLINED, "카드 등록 또는 첫 결제가 거절됐다(청구되지 않음).")
                            .code(SUBSCRIPTION_ALREADY_EXISTS, "살아 있는 구독이 이미 있다.")
                            .code(TOO_MANY_REQUESTS, "시작·카드 변경을 합쳐 회원별 10분 10번 초과. Retry-After(초)를 함께 보낸다.")
                            .code(AUTH_STATE_UNAVAILABLE, "인증 상태·요청 제한 저장소(Redis)를 사용할 수 없다.")
                            .code(SUBSCRIPTION_PAYMENT_UNAVAILABLE, "카드 등록 결과를 받지 못했거나 결제사 설정 문제(청구되지 않음)."),
                    op(
                                    "S-6",
                                    HttpMethod.POST,
                                    "/api/v1/subscription/cancel",
                                    "해지(ACTIVE는 기간 끝 해지 예약, PAST_DUE는 바로 종료). 본문 없음." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer()
                            .code(SUBSCRIPTION_NOT_FOUND, "살아 있는 구독이 없다.")
                            .code(SUBSCRIPTION_STATE_CONFLICT, "지금 상태에서 해지할 수 없다."),
                    op(
                                    "S-7",
                                    HttpMethod.POST,
                                    "/api/v1/subscription/resume",
                                    "해지 예약 취소. 예약이 없어도 200이다. 본문 없음." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer()
                            .code(SUBSCRIPTION_NOT_FOUND, "살아 있는 구독이 없다.")
                            .code(SUBSCRIPTION_STATE_CONFLICT, "ACTIVE가 아니거나 이용 기간이 이미 끝났다."),
                    op(
                                    "S-8",
                                    HttpMethod.POST,
                                    "/api/v1/subscription/refund",
                                    "환불. 200은 환불 완료(status=EXPIRED), 202는 환불 결과를 확인 중(status=REFUNDING). 본문 없음."
                                            + SubscriptionNote.TEXT)
                            .optionalPath()
                            .alsoSuccess(202)
                            .bearer()
                            .code(SUBSCRIPTION_NOT_FOUND, "살아 있는 구독 또는 환불할 승인 결제가 없다.")
                            .code(SUBSCRIPTION_STATE_CONFLICT, "ACTIVE가 아니다.")
                            .code(SUBSCRIPTION_REFUND_PAID_USAGE, "유료분을 사용했거나 사용 중이다.")
                            .code(SUBSCRIPTION_REFUND_PERIOD_EXPIRED, "환불 기간이 지났다.")
                            .code(SUBSCRIPTION_REFUND_DECLINED, "결제사가 환불을 거절했다.")
                            .code(SUBSCRIPTION_PAYMENT_UNAVAILABLE, "결제사 설정 문제로 환불하지 못했다."),
                    op(
                                    "S-9",
                                    HttpMethod.PUT,
                                    "/api/v1/subscription/payment-method",
                                    "결제 카드 변경. 결제하지 않으며 실패하면 기존 카드가 남는다." + SubscriptionNote.TEXT)
                            .optionalPath()
                            .bearer()
                            .json()
                            .retryAfter()
                            .code(SUBSCRIPTION_PAYMENT_DECLINED, "새 카드 등록이 거절됐다.")
                            .code(SUBSCRIPTION_NOT_FOUND, "살아 있는 구독이 없다.")
                            .code(SUBSCRIPTION_STATE_CONFLICT, "ACTIVE·PAST_DUE가 아니거나 처리 중 구독이 끝났다.")
                            .code(TOO_MANY_REQUESTS, "시작·카드 변경을 합쳐 회원별 10분 10번 초과. Retry-After(초)를 함께 보낸다.")
                            .code(AUTH_STATE_UNAVAILABLE, "인증 상태·요청 제한 저장소(Redis)를 사용할 수 없다.")
                            .code(SUBSCRIPTION_PAYMENT_UNAVAILABLE, "카드 등록 결과를 받지 못했거나 결제사 설정 문제."))
            .map(Builder::build)
            .toList();

    private static final class PriceNote {
        static final String TEXT =
                " 가격 조회 API는 기본으로 꺼져 있다. 꺼져 있으면 같은 경로가 503 PRICE_API_UNAVAILABLE로만 응답하며 이 연산은 문서에 나오지 않는다.";
    }

    private static final class SubscriptionNote {
        static final String TEXT = " 유료 구독은 기본으로 꺼져 있다. 꺼져 있으면 구독 경로가 인증·본문과 무관하게 503 SUBSCRIPTION_UNAVAILABLE로만"
                + " 응답하며 이 연산은 문서에 나오지 않는다.";
    }

    private final String signupProofCookieName;
    private final String reauthPendingCookieName;

    public OpenApiCommonContracts(String signupProofCookieName, String reauthPendingCookieName) {
        this.signupProofCookieName = signupProofCookieName;
        this.reauthPendingCookieName = reauthPendingCookieName;
    }

    /** 표 전체(기존 8개 연산은 들어 있지 않다). 테스트가 핸들러 전수 대조에 쓴다. */
    public static List<Contract> contracts() {
        return CONTRACTS;
    }

    /** 표 전체를 적용한다. {@link OpenApiOperationContracts#customise}가 8개 연산을 다 고친 뒤 마지막에 부른다. */
    public void apply(OpenAPI openApi) {
        apply(openApi, CONTRACTS);
    }

    void apply(OpenAPI openApi, List<Contract> contracts) {
        openApi.getComponents()
                .addSecuritySchemes(
                        SIGNUP_PROOF_COOKIE,
                        cookieScheme(
                                signupProofCookieName,
                                "A-8이 심는 소셜 가입 증명 쿠키(HttpOnly). A-9·A-13·A-14가 읽는다. Swagger UI에서 직접 보내는 것은 보장되지 않는다."
                                        + " 쿠키를 싣는 요청은 허용된 Origin과 정확히 일치해야 한다."))
                .addSecuritySchemes(
                        REAUTH_PENDING_COOKIE,
                        cookieScheme(
                                reauthPendingCookieName,
                                "M-16이 심는 탈퇴 재인증 확인 쿠키(HttpOnly). M-17·M-18이 Bearer와 함께 읽는다. Swagger UI에서 직접 보내는 것은 보장되지 않는다."
                                        + " 요청은 허용된 Origin과 정확히 일치해야 한다."));
        for (Contract contract : contracts) {
            PathItem item =
                    openApi.getPaths() == null ? null : openApi.getPaths().get(contract.path());
            if ((item == null || item.readOperationsMap().get(contract.method()) == null) && contract.optionalPath()) {
                continue;
            }
            Operation op = OpenApiOperationContracts.operation(openApi, contract.path(), contract.method());
            op.setDescription(description(contract));
            List<SecurityRequirement> security = security(contract);
            if (security != null) {
                op.setSecurity(security);
            }
            op.setResponses(responses(contract, op));
        }
    }

    // ---- 규칙 ----

    /** 인증·입력 종류에서 나오는 공통 오류, 표의 도메인 code(같은 code면 표의 문구가 이긴다), 500 순서로 모은다. */
    static List<Problem> problems(Contract c) {
        Map<ErrorCode, String> all = new LinkedHashMap<>();
        if (c.params() || c.body() == Body.JSON) {
            all.put(INVALID_INPUT, "요청 형식·검증 실패(경로 변수·쿼리·본문). 필드 검증 실패는 errors[]를 포함한다.");
        }
        if (c.body() == Body.MULTIPART) {
            all.put(INVALID_IMAGE, "이미지 파일이 비었거나 읽을 수 없거나 허용하지 않는 형식이다. 깨진 multipart 요청도 이 코드다.");
            all.put(IMAGE_TOO_LARGE, "이미지 한 장 최대 크기 또는 multipart 요청 한도 초과.");
        }
        if (c.body() != Body.NONE) {
            all.put(
                    UNSUPPORTED_MEDIA_TYPE,
                    c.body() == Body.JSON
                            ? "Content-Type이 application/json이 아니다."
                            : "Content-Type이 multipart/form-data가 아니다.");
        }
        switch (c.auth()) {
            case OPTIONAL -> {
                all.put(AUTH_UNAUTHORIZED, OPTIONAL_401);
                all.put(AUTH_TOKEN_EXPIRED, EXPIRED_401 + " 보낸 헤더가 만료된 경우뿐이다.");
                all.put(AUTH_STATE_UNAVAILABLE, AUTH_STORE_503);
            }
            case BEARER, ADMIN -> {
                all.put(AUTH_UNAUTHORIZED, BEARER_401);
                all.put(AUTH_TOKEN_EXPIRED, EXPIRED_401);
                all.put(AUTH_STATE_UNAVAILABLE, AUTH_STORE_503);
                if (c.auth() == Auth.ADMIN) {
                    all.put(AUTH_FORBIDDEN, "관리자(ADMIN)가 아니다.");
                }
            }
            case PUBLIC -> {}
        }
        if (c.origin()) {
            all.put(AUTH_FORBIDDEN, ORIGIN_403);
        }
        all.putAll(c.codes());
        all.put(INTERNAL_ERROR, "처리하지 못한 서버 오류. 내부 정보는 노출하지 않는다.");
        List<Problem> problems = new ArrayList<>();
        all.forEach((code, when) -> problems.add(new Problem(code, when)));
        return problems;
    }

    private static ApiResponses responses(Contract c, Operation op) {
        ApiResponse success = success(c, c.success(), op);
        ApiResponses responses = OpenApiOperationContracts.responses(
                c.path(), String.valueOf(c.success()), success, problems(c).toArray(Problem[]::new));
        if (c.alsoSuccess() != 0) {
            // 두 번째 성공 상태를 첫 성공 바로 뒤에 둔다(성공 → 오류 순서 유지).
            ApiResponses ordered = new ApiResponses();
            ordered.addApiResponse(String.valueOf(c.success()), success);
            ordered.addApiResponse(String.valueOf(c.alsoSuccess()), success(c, c.alsoSuccess(), op));
            responses.forEach((status, response) -> {
                if (!ordered.containsKey(status)) {
                    ordered.addApiResponse(status, response);
                }
            });
            responses = ordered;
        }
        if (c.retryAfter() && responses.get("429") != null) {
            responses
                    .get("429")
                    .addHeaderObject(
                            "Retry-After",
                            new Header()
                                    .description("다시 시도할 수 있을 때까지의 초")
                                    .schema(OpenApiOperationContracts.typed("integer")));
        }
        return responses;
    }

    /** 성공 응답 하나. 200은 springdoc이 만든 것을 그대로 쓰고, 201·202는 그 본문을 옮긴다. */
    private static ApiResponse success(Contract c, int status, Operation op) {
        return switch (status) {
            case 200 -> OpenApiOperationContracts.existingSuccess(op, "200");
            case 201 -> {
                ApiResponse created = new ApiResponse()
                        .description(c.location() ? "Created" : "Created. Location 헤더는 없다.")
                        .content(OpenApiOperationContracts.existingSuccess(op, "200")
                                .getContent());
                if (c.location()) {
                    created.addHeaderObject(
                            "Location",
                            new Header().description("생성된 리소스 경로").schema(OpenApiOperationContracts.typed("string")));
                }
                yield created;
            }
            case 202 ->
                new ApiResponse()
                        .description("Accepted")
                        .content(OpenApiOperationContracts.existingSuccess(op, "200")
                                .getContent());
            case 204 -> new ApiResponse().description("No Content");
            case 302 ->
                new ApiResponse()
                        .description("Found. 브라우저 최상위 이동이며 Location 헤더의 주소로 간다. 본문은 없다.")
                        .addHeaderObject(
                                "Location",
                                new Header().description("이동할 주소").schema(OpenApiOperationContracts.typed("string")));
            default -> throw new IllegalStateException("지원하지 않는 성공 상태: " + status + " " + c.path());
        };
    }

    private static List<SecurityRequirement> security(Contract c) {
        return switch (c.auth()) {
            case PUBLIC -> c.cookie() == null ? null : List.of(new SecurityRequirement().addList(c.cookie()));
            case OPTIONAL ->
                List.of(new SecurityRequirement(), new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH));
            case BEARER, ADMIN -> {
                SecurityRequirement requirement = new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH);
                if (c.cookie() != null) {
                    requirement.addList(c.cookie());
                }
                yield List.of(requirement);
            }
        };
    }

    private static String description(Contract c) {
        StringBuilder text =
                new StringBuilder(c.id()).append(' ').append(c.summary()).append(' ');
        text.append(
                switch (c.auth()) {
                    case PUBLIC -> c.cookie() == null ? "공개 API." : "Authorization 헤더는 읽지 않는다.";
                    case OPTIONAL ->
                        "선택 인증: Authorization 헤더가 없으면 비회원으로 응답한다. 헤더가 있는데 받아들일 수 없으면(불량·만료·Bearer가 아닌"
                                + " 형식) 비회원으로 대체하지 않고 401·503으로 응답한다.";
                    case BEARER -> "Bearer 인증 필수.";
                    case ADMIN -> "Bearer 인증 필수이며 관리자(ADMIN)만 호출할 수 있다.";
                });
        if (c.cookie() != null) {
            text.append(" 자격 증명 쿠키(보안 스킴 ").append(c.cookie()).append(")가 필요하다.");
        }
        if (c.origin()) {
            text.append(" Origin 헤더가 허용 목록과 정확히 같아야 한다.");
        }
        boolean protectedOp = c.auth() == Auth.BEARER || c.auth() == Auth.ADMIN;
        if (protectedOp && (c.params() || c.body() != Body.NONE)) {
            text.append(' ').append(PRE_AUTH_ORDER_NOTE);
            if (c.body() == Body.MULTIPART) {
                text.append(MULTIPART_ORDER_NOTE);
            }
        }
        return text.toString();
    }

    private static SecurityScheme cookieScheme(String name, String description) {
        return new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY)
                .in(SecurityScheme.In.COOKIE)
                .name(name)
                .description(description);
    }

    // ---- 표 작성 도우미 ----

    private static Builder op(String id, HttpMethod method, String path, String summary) {
        return new Builder(id, method, path, summary);
    }

    private static final class Builder {
        private final String id;
        private final HttpMethod method;
        private final String path;
        private final String summary;
        private int success = 200;
        private int alsoSuccess;
        private boolean location;
        private Auth auth = Auth.PUBLIC;
        private Body body = Body.NONE;
        private boolean params;
        private boolean origin;
        private String cookie;
        private boolean retryAfter;
        private boolean optionalPath;
        private final Map<ErrorCode, String> codes = new LinkedHashMap<>();

        private Builder(String id, HttpMethod method, String path, String summary) {
            this.id = id;
            this.method = method;
            this.path = path;
            this.summary = summary;
        }

        Builder created() {
            success = 201;
            location = true;
            return this;
        }

        /** 201이지만 {@code Location} 헤더를 보내지 않는다. */
        Builder createdWithoutLocation() {
            success = 201;
            location = false;
            return this;
        }

        /** 결과에 따라 함께 나올 수 있는 두 번째 성공 상태. */
        Builder alsoSuccess(int status) {
            alsoSuccess = status;
            return this;
        }

        Builder accepted() {
            success = 202;
            return this;
        }

        Builder noContent() {
            success = 204;
            return this;
        }

        Builder found() {
            success = 302;
            location = true;
            return this;
        }

        Builder optionalAuth() {
            auth = Auth.OPTIONAL;
            return this;
        }

        Builder bearer() {
            auth = Auth.BEARER;
            return this;
        }

        Builder admin() {
            auth = Auth.ADMIN;
            return this;
        }

        Builder json() {
            body = Body.JSON;
            return this;
        }

        Builder multipart() {
            body = Body.MULTIPART;
            return this;
        }

        Builder params() {
            params = true;
            return this;
        }

        Builder origin() {
            origin = true;
            return this;
        }

        Builder cookie(String scheme) {
            cookie = scheme;
            return this;
        }

        Builder retryAfter() {
            retryAfter = true;
            return this;
        }

        Builder optionalPath() {
            optionalPath = true;
            return this;
        }

        Builder code(ErrorCode code, String when) {
            codes.put(code, when);
            return this;
        }

        Contract build() {
            return new Contract(
                    id,
                    method,
                    path,
                    summary,
                    success,
                    alsoSuccess,
                    location,
                    auth,
                    body,
                    params,
                    origin,
                    cookie,
                    retryAfter,
                    optionalPath,
                    Collections.unmodifiableMap(new LinkedHashMap<>(codes)));
        }
    }
}
