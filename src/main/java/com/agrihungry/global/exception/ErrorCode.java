package com.agrihungry.global.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * API 오류 코드. ProblemDetail의 확장 필드 {@code code}로 내려가며 Frontend는 이 값으로 분기한다. (41-5, 35 API 명세 v2 §7)
 *
 * <p>공통·인증 코드만 정의한다. 도메인 코드(POST_NOT_FOUND 등)는 각 도메인 작업에서 추가한다.
 */
@Getter
public enum ErrorCode {

    // 공통
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않습니다."),
    INVALID_CURSOR(HttpStatus.BAD_REQUEST, "커서 값이 올바르지 않습니다."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 HTTP 메서드입니다."),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),
    TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다."),

    // 인증·인가
    AUTH_UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    AUTH_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "인증이 만료되었습니다."),
    AUTH_REFRESH_REUSED(HttpStatus.UNAUTHORIZED, "이미 사용된 인증 정보입니다. 다시 로그인해 주세요."),
    AUTH_INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
    AUTH_FORBIDDEN(HttpStatus.FORBIDDEN, "권한이 없습니다."),
    AUTH_STATE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "인증 서버를 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    /** 재발급 명령을 Redis에 보낸 뒤 결과를 알 수 없다. 기존 쿠키를 자동으로 다시 보내면 안 된다. */
    AUTH_REFRESH_OUTCOME_UNKNOWN(HttpStatus.SERVICE_UNAVAILABLE, "인증 갱신 결과를 확인할 수 없습니다. 다시 로그인해 주세요."),

    /** M-5: 현재 비밀번호 불일치. 401이 아니므로 재발급·로그아웃 흐름과 섞이지 않는다. */
    INVALID_CURRENT_PASSWORD(HttpStatus.BAD_REQUEST, "현재 비밀번호가 올바르지 않습니다."),
    /** M-5: 비밀번호가 없는 계정(소셜 전용). */
    PASSWORD_NOT_SET(HttpStatus.BAD_REQUEST, "비밀번호가 설정되지 않은 계정입니다."),
    /** M-5: DB 커밋 호출이 실패해 변경 여부를 알 수 없다. 자동으로 다시 보내면 안 된다. */
    PASSWORD_CHANGE_OUTCOME_UNKNOWN(
            HttpStatus.SERVICE_UNAVAILABLE, "비밀번호 변경 결과를 확인할 수 없습니다. 자동으로 다시 시도하지 말고 새 비밀번호로 로그인해 확인해 주세요."),

    /** A-10: 메일 발송 수단이 구성되지 않았다. 이메일과 무관하게 같다. */
    PASSWORD_RESET_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "비밀번호 재설정을 지금은 사용할 수 없습니다."),
    /** A-11: 틀림·시도 소진·무효·요청 없음. 코드 이름은 API v2, 400은 잠정이다. */
    RESET_CODE_INVALID(HttpStatus.BAD_REQUEST, "인증 코드가 올바르지 않습니다."),
    /** A-11: 5분이 지난 코드. 대상이 아닌 이메일의 요청도 같게 만료된다. */
    RESET_CODE_EXPIRED(HttpStatus.BAD_REQUEST, "인증 코드가 만료되었습니다. 새 코드를 요청해 주세요."),
    /** A-12: 없음·만료·사용됨·무효가 된 재설정 토큰. */
    RESET_TOKEN_INVALID(HttpStatus.BAD_REQUEST, "재설정 정보가 올바르지 않거나 만료되었습니다. 이메일 인증부터 다시 해 주세요."),
    /** A-12: DB 커밋 호출이 실패해 변경 여부를 알 수 없다. 재설정 토큰은 이미 소비됐다. */
    PASSWORD_RESET_OUTCOME_UNKNOWN(HttpStatus.SERVICE_UNAVAILABLE, "비밀번호 재설정 결과를 확인할 수 없습니다. 새 비밀번호로 로그인해 확인해 주세요."),

    // 회원
    /** M-6: 비밀번호가 없는 계정은 소셜 재인증이 필요하다. */
    REAUTH_REQUIRED(HttpStatus.BAD_REQUEST, "본인 재인증이 필요합니다."),
    /**
     * M-6·M-17: 없음·만료·사용됨이거나 다른 회원·세션·인증 버전에 묶인 재인증 증명. 소셜 재인증(M-15~M-18)이 꺼져 있으면(기본) M-6의 모든 {@code reauthToken}이
     * 해당한다.
     */
    REAUTH_TOKEN_INVALID(HttpStatus.BAD_REQUEST, "재인증 정보가 올바르지 않거나 만료되었습니다."),
    /**
     * M-15·M-18: 소셜 재인증을 지금 쓸 수 없다. 꺼짐(기본)·제공자 꺼짐·그 제공자 연결 없음, 또는 M-18 메일 대체 확인에 쓸 검증된 회원 이메일·발송 수단이 없다. 이때는 운영
     * 지원으로 본인 확인 후 탈퇴를 처리한다(docs/deployment/SCRUM-27-social-withdrawal.md).
     */
    REAUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "지금은 소셜 재인증으로 탈퇴할 수 없습니다. 고객 지원으로 문의해 주세요."),
    TERMS_REQUIRED(HttpStatus.BAD_REQUEST, "필수 약관에 동의해야 가입할 수 있습니다."),
    /** A-3: 가입 문서 버전이 없거나(필수일 때) 승인 버전과 다르다. 코드 이름·상태는 FE 합의 전 잠정이다. */
    TERMS_VERSION_MISMATCH(HttpStatus.BAD_REQUEST, "가입 문서 버전을 확인할 수 없습니다. 가입 화면을 새로고침해 문서를 다시 확인해 주세요."),
    EMAIL_DUPLICATED(HttpStatus.CONFLICT, "이미 사용 중인 이메일입니다."),
    NICKNAME_DUPLICATED(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."),

    // 소셜 로그인(W11, A-7·A-8)
    /** A-7·A-8: 지원하지 않는 제공자 경로. 코드 이름은 API v2. */
    UNSUPPORTED_PROVIDER(HttpStatus.BAD_REQUEST, "지원하지 않는 로그인 제공자입니다."),
    /** A-7·A-8: 해당 제공자의 로그인이 꺼져 있다(기본값). API v2 §7 확정 코드가 아니라 BE 보호용 코드다(잠정). */
    OAUTH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "소셜 로그인을 지금은 사용할 수 없습니다."),

    // 소셜 가입(W11, A-9). 코드 이름은 API v2.
    /** 없음·만료·사용됨인 가입 증명. */
    SIGNUP_TOKEN_INVALID(HttpStatus.BAD_REQUEST, "가입 정보가 올바르지 않거나 만료되었습니다. 소셜 로그인부터 다시 해 주세요."),
    /** 같은 이메일의 활성 계정이 있다. 자동으로 연결하지 않는다. */
    SOCIAL_EMAIL_CONFLICT(HttpStatus.CONFLICT, "같은 이메일의 계정이 있습니다. 기존 로그인 방식을 이용해 주세요."),
    /** A-9: 이메일 확인이 필요한 가입 시도(A-8 {@code NEED_EMAIL_VERIFICATION})인데 A-14를 마치지 않았다. 코드 이름은 API v2, 400은 잠정이다. */
    EMAIL_VERIFICATION_REQUIRED(HttpStatus.BAD_REQUEST, "이메일 인증을 먼저 완료해 주세요."),
    /** A-14: 틀림·무효·발급 없음. 실패 한도 소진은 429 {@code TOO_MANY_REQUESTS}다. 코드 이름은 API v2, 400은 잠정이다. */
    EMAIL_CODE_INVALID(HttpStatus.BAD_REQUEST, "인증 코드가 올바르지 않습니다."),
    /** A-14: 유효 시간이 지난 코드. 코드 이름은 API v2, 400은 잠정이다. */
    EMAIL_CODE_EXPIRED(HttpStatus.BAD_REQUEST, "인증 코드가 만료되었습니다. 새 코드를 요청해 주세요."),
    /** A-13·A-14가 꺼져 있다(기본값) 또는 발송 수단이 없다. API v2 §7 확정 코드가 아니라 BE 보호용 코드다(잠정). */
    SIGNUP_EMAIL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "이메일 인증 가입을 지금은 사용할 수 없습니다."),

    // 팔로우(W23·W24, M-10~M-13)
    CANNOT_FOLLOW_SELF(HttpStatus.BAD_REQUEST, "자기 자신은 팔로우할 수 없습니다."),
    ALREADY_FOLLOWING(HttpStatus.CONFLICT, "이미 팔로우한 회원입니다."),
    NOT_FOLLOWING(HttpStatus.NOT_FOUND, "팔로우하지 않은 회원입니다."),

    // 게시글(W16)
    POST_NOT_FOUND(HttpStatus.NOT_FOUND, "게시글을 찾을 수 없습니다."),
    ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "품목을 찾을 수 없습니다."),
    IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "이미지를 찾을 수 없습니다."),
    /** P-9: 이미 게시글에 첨부된 이미지는 업로드 취소로 지울 수 없다(게시글 수정 P-5로 해제). */
    IMAGE_ALREADY_ATTACHED(HttpStatus.CONFLICT, "이미 게시글에 첨부된 이미지입니다."),

    // 이미지 업로드(W18 SCRUM-32, M-3, 35 API 명세 v2)
    /** 파일 누락·빈 파일·읽을 수 없는 파일·허용하지 않는 형식, 깨진 multipart 요청. */
    INVALID_IMAGE(HttpStatus.BAD_REQUEST, "올바른 이미지 파일이 아닙니다."),
    /** 이미지 한 장 최대 바이트 초과(애플리케이션 검증·컨테이너 multipart 한도 모두). */
    IMAGE_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "이미지 파일이 너무 큽니다."),
    /** 저장소 미설정·쓰기 실패, 공개 URL을 만들 수 없음. */
    IMAGE_STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "이미지 저장소를 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    // 좋아요(W19 SCRUM-63, P-7·P-8)
    ALREADY_LIKED(HttpStatus.CONFLICT, "이미 좋아요한 게시글입니다."),
    LIKE_NOT_FOUND(HttpStatus.NOT_FOUND, "좋아요하지 않은 게시글입니다."),

    // 댓글(W20, R-1~R-3)
    COMMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "댓글을 찾을 수 없습니다."),

    // 알림(W35, N-1~N-4). 미존재·타인 알림을 구분하지 않는다.
    NOTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다."),

    // 챌린지(SCRUM-112, 35 API 명세 6-2 CH-1~CH-11). 삭제된 챌린지는 없는 것과 같게 CHALLENGE_NOT_FOUND다.
    CHALLENGE_NOT_FOUND(HttpStatus.NOT_FOUND, "챌린지를 찾을 수 없습니다."),
    /** 참여하지 않았거나 그만둔 챌린지에서 참여 회원만 할 수 있는 일을 했다(CH-8·CH-9·CH-6, CH-10·CH-11). */
    CHALLENGE_NOT_JOINED(HttpStatus.NOT_FOUND, "참여 중인 챌린지가 아닙니다."),
    /** 내 인증이 아니거나(남의 인증·다른 챌린지의 인증 ID 포함) 없다. 구분하지 않는다. */
    CHECKIN_NOT_FOUND(HttpStatus.NOT_FOUND, "인증을 찾을 수 없습니다."),
    /** CH-5·CH-6: 종료일이 지났다. */
    CHALLENGE_ENDED(HttpStatus.CONFLICT, "이미 종료된 챌린지입니다."),
    /** CH-9~CH-11: 챌린지가 진행 중(시작일~종료일)이 아니다. */
    CHALLENGE_NOT_ONGOING(HttpStatus.CONFLICT, "진행 중인 챌린지가 아닙니다."),
    /** CH-9: 오늘(KST) 이미 인증했다. */
    ALREADY_CHECKED_IN(HttpStatus.CONFLICT, "오늘은 이미 인증했습니다."),

    // 가격 조회(W27 SCRUM-41 I-0~I-3, SCRUM-46 I-4). 품목 미존재는 위의 ITEM_NOT_FOUND를 같이 쓴다.
    REGION_NOT_FOUND(HttpStatus.NOT_FOUND, "지역을 찾을 수 없습니다."),
    ITEM_NOT_AVAILABLE_IN_REGION(HttpStatus.NOT_FOUND, "해당 지역에서 제공하지 않는 품목입니다."),
    /**
     * 가격 조회 API가 꺼져 있다(기본값, {@code app.price.read-api.enabled}). 명시적으로 켜기 전까지 I-0~I-4는 이 코드로만 응답한다. 켜져 있어도 I-4의 간격 라벨이 없으면 I-4는 이 코드다(잠정). API v2
     * §7 확정 코드가 아니라 BE 보호용 코드다(docs/price/price-read-api.md 0장).
     */
    PRICE_API_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "가격 조회 API는 아직 제공하지 않습니다."),

    // 출하 전 시세 지켜보기(SCRUM-118, docs/watch/shipment-watch-contract.md WG-1~WG-8). 다른 회원의 그룹·항목은 없는 것과 같게 404다.
    WATCH_GROUP_NOT_FOUND(HttpStatus.NOT_FOUND, "관찰 그룹을 찾을 수 없습니다."),
    /** 없는 항목, 다른 회원의 항목, 경로의 그룹에 속하지 않은 항목. 구분하지 않는다. */
    WATCH_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "관찰 항목을 찾을 수 없습니다."),
    WATCH_GROUP_NAME_DUPLICATED(HttpStatus.CONFLICT, "같은 이름의 관찰 그룹이 있습니다."),
    /** 같은 그룹에 같은 (지역, 품목, 출하 예정일)이 있다. */
    WATCH_ITEM_DUPLICATED(HttpStatus.CONFLICT, "같은 지역·품목·출하 예정일의 항목이 이미 있습니다."),
    /** 회원당 그룹 20개. */
    WATCH_GROUP_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "관찰 그룹은 20개까지 만들 수 있습니다."),
    /** 그룹당 항목 30개. */
    WATCH_ITEM_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "한 그룹에는 항목을 30개까지 넣을 수 있습니다."),

    // 생성형 AI(SCRUM-106, docs/ai/README.md)
    /** 꺼짐(기본)·키 없음·제공처 오류·연결 실패·제공처 429·도구 반복 초과·한도 저장소 장애. */
    AI_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI 기능을 지금은 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    /** 회원당 하루 한도(용도별, Asia/Seoul 날짜) 초과. 제공처의 429는 {@link #AI_UNAVAILABLE}이다. */
    AI_QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "오늘 사용할 수 있는 횟수를 모두 사용했습니다."),
    /** AI-2 확인 단계: 없음·만료·사용됨이거나 다른 회원의 확인 토큰. 구분하지 않는다(docs/ai/crop-coaching-api.md). */
    AI_CONFIRM_TOKEN_INVALID(HttpStatus.BAD_REQUEST, "확인 시간이 지났거나 이미 사용했습니다. 사진을 다시 올려 주세요."),
    /** 제공처가 제한 시간 안에 응답하지 않았거나 504를 돌려줬다. */
    AI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "AI 응답이 늦어지고 있습니다. 잠시 후 다시 시도해 주세요."),

    // 유료 구독(EXP-subscription 실험, docs/subscription/subscription-contract.md)
    /** 구독 기능이 꺼져 있다(기본값). */
    SUBSCRIPTION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "유료 구독을 지금은 사용할 수 없습니다."),
    SUBSCRIPTION_TERMS_VERSION_MISMATCH(HttpStatus.BAD_REQUEST, "유료 약관 버전을 확인할 수 없습니다. 화면을 새로고침해 약관을 다시 확인해 주세요."),
    /** 살아 있는 구독(또는 환불할 결제)이 없다. */
    SUBSCRIPTION_NOT_FOUND(HttpStatus.NOT_FOUND, "구독 중이 아닙니다."),
    /** 살아 있는 구독이나 결제를 확인 중인 구독이 이미 있다. */
    SUBSCRIPTION_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 구독 중이거나 결제를 확인하고 있습니다."),
    /** 지금 상태에서 할 수 없는 요청(결제 확인 중, 환불 중, 기간이 끝난 뒤의 해지 취소 등). */
    SUBSCRIPTION_STATE_CONFLICT(HttpStatus.CONFLICT, "지금 구독 상태에서는 처리할 수 없습니다."),
    /** 결제사가 카드 등록이나 결제를 거절했다. 청구되지 않았다. */
    SUBSCRIPTION_PAYMENT_DECLINED(HttpStatus.BAD_REQUEST, "카드 등록 또는 결제가 거절되었습니다. 카드를 확인해 주세요."),
    /** 결제 전 단계(카드 등록)에서 결제사의 응답을 받지 못했다. 청구되지 않았다. */
    SUBSCRIPTION_PAYMENT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "결제 서비스에 연결할 수 없습니다. 잠시 후 카드 등록부터 다시 해 주세요."),
    SUBSCRIPTION_REFUND_PERIOD_EXPIRED(HttpStatus.CONFLICT, "환불 가능 기간이 지났습니다."),
    SUBSCRIPTION_REFUND_PAID_USAGE(HttpStatus.CONFLICT, "유료 혜택을 사용해 환불할 수 없습니다."),
    SUBSCRIPTION_REFUND_DECLINED(HttpStatus.CONFLICT, "결제 서비스가 환불을 거절했습니다. 고객 지원으로 문의해 주세요.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }
}
