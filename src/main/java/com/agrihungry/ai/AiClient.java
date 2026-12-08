package com.agrihungry.ai;

/**
 * 기능 코드가 보는 유일한 생성형 AI 호출 경계(SCRUM-106). 모델 호출 한 번이다. 제공처 전용 형식은 구현체 밖으로 나오지 않는다.
 *
 * <p>회원당 하루 한도·사용량 기록·도구 반복은 여기에 없다. 회원 요청은 {@link com.agrihungry.ai.conversation.AiConversationRunner}를 쓴다.
 */
public interface AiClient {

    /**
     * @throws com.agrihungry.global.exception.BusinessException {@code AI_UNAVAILABLE}(꺼짐·키 없음·제공처 오류·연결 실패),
     *     {@code AI_TIMEOUT}(응답 시간 초과·{@link AiRequest#timeLimit()} 초과·제공처 504). 응답 시간 초과·연결 실패·제공처 5xx·429는 하위 타입 {@link AiTransientException}으로 던진다(구현체의 의무: 이
     *     타입일 때만 하루 횟수를 돌려준다)
     * @throws IllegalArgumentException 등록되지 않은 용도, 그 용도에 허용되지 않은 도구(코드 오류). 잘못된 JSON 스키마는 {@link AiResponseFormat}·{@link
     *     AiToolDefinition}을 만들 때 던진다
     */
    AiResponse chat(AiRequest request);
}
