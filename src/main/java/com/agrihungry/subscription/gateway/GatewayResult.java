package com.agrihungry.subscription.gateway;

/** 결제사 호출의 결과는 셋 중 하나다. 결과 불명은 처리됐는지 모른다는 뜻이며 승인·취소를 다시 보내지 않는다. */
public sealed interface GatewayResult<T> {

    record Success<T>(T value) implements GatewayResult<T> {}

    /**
     * 처리되지 않았음이 확실하다.
     *
     * @param code 결제사 오류 코드
     * @param providerFault 회원의 카드와 무관한 거절(키·계약·요청 형식). 회원에게 카드 거절로 알리지 않는다
     */
    record Declined<T>(String code, boolean providerFault) implements GatewayResult<T> {

        public Declined(String code) {
            this(code, false);
        }
    }

    /**
     * 시간 초과·연결 끊김·5xx처럼 처리됐는지 모른다.
     *
     * @param reason 고정 분류값(비밀 값 없음)
     * @param outage 결제사에 닿지 못했거나 결제사가 응답하지 못하는 상태(시간 초과·연결 실패·5xx·408·429). 주기 처리는 그 실행의 남은 호출을 멈춘다
     */
    record Unknown<T>(String reason, boolean outage) implements GatewayResult<T> {

        public Unknown(String reason) {
            this(reason, true);
        }
    }
}
