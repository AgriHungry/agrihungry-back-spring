package com.agrihungry.subscription.gateway;

/** 결제사 호출의 결과는 셋 중 하나다. 결과 불명은 처리됐는지 모른다는 뜻이며 승인·취소를 다시 보내지 않는다. */
public sealed interface GatewayResult<T> {

    record Success<T>(T value) implements GatewayResult<T> {}

    /** 처리되지 않았음이 확실하다. @param code 결제사 오류 코드 */
    record Declined<T>(String code) implements GatewayResult<T> {}

    /** 시간 초과·연결 끊김·5xx처럼 처리됐는지 모른다. @param reason 고정 분류값(비밀 값 없음) */
    record Unknown<T>(String reason) implements GatewayResult<T> {}
}
