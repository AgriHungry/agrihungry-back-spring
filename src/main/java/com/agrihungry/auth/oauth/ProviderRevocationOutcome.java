package com.agrihungry.auth.oauth;

/**
 * 제공자 token 폐기 호출 한 번의 분류(SCRUM-27 §10.3). 응답 본문·예외·token·제공자 오류 문자열은 담지 않는다. 후속 작업자가 재시도·종결 상태로 옮긴다.
 *
 * <p>성공으로 보는 것은 HTTP 200뿐이다. 그 밖의 2xx(202·204 등)는 두 제공자의 명세된 성공이 아니므로 성공으로 보지 않는다. 본문은 최대 4096바이트만 읽는다.
 */
public enum ProviderRevocationOutcome {
    /**
     * HTTP 200이고 본문이 비었거나(공백·탭·CR·LF만) {@code error} 키가 없는 올바른 JSON 객체(Google {@code {}} 등). "제공자가 요청을 받아들였다"이지 연결
     * 해제를 따로 확인한 것은 아니다.
     */
    REVOKED,
    /** 시간 초과·연결 실패·HTTP 429·5xx(본문과 무관). 같은 token으로 다시 보낼 수 있다. */
    RETRYABLE,
    /** Google HTTP 400이고 JSON 객체의 {@code error}가 문자열 {@code invalid_token}. 만료·이미 폐기를 구분할 수 없다. 폐기 증거가 아니며 재시도하지 않는다. */
    TERMINAL_UNCONFIRMED,
    /**
     * 위에 해당하지 않는 모든 응답: 200이라도 {@code error} 키가 있거나(값이 null·객체여도) JSON이 아니거나 객체가 아니거나 4096바이트를 넘는 본문, 200이 아닌
     * 2xx, 3xx(redirect는 따라가지 않는다), 그 밖의 4xx(네이버 {@code invalid_client} 포함), 네이버 자격 증명 없음(호출하지 않는다). 확인하지 못한 결과이며 설정·제공자
     * 동작 점검 대상이다. 재시도하지 않는다.
     */
    TERMINAL_CONFIG
}
