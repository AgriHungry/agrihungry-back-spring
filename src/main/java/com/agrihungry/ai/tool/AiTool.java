package com.agrihungry.ai.tool;

/**
 * 모델이 부를 수 있는 서버 기능. Bean으로 등록하고 용도 설정의 {@code tools}에 이름을 적어야 쓸 수 있다.
 *
 * <p>인자는 모델이 만든 값이라 <b>믿지 않고 검증한다.</b> 누구의 데이터인지는 인자가 아니라 {@link AiToolContext#memberId()}로만 정한다(입력 스키마에 회원 식별자를 두지
 * 않는다). 결과 문자열은 제공처로 전송되므로 비밀·다른 회원의 정보를 넣지 않는다.
 */
public interface AiTool {

    /** {@code [a-zA-Z0-9_-]{1,64}}. 등록된 도구끼리 겹치지 않는다. */
    String name();

    String description();

    /** 입력 JSON 스키마(객체). */
    String inputSchema();

    /**
     * @param argumentsJson 모델이 만든 인자(JSON 객체 문자열)
     * @return 모델에게 돌려줄 결과(JSON 권장)
     */
    String execute(AiToolContext context, String argumentsJson);
}
