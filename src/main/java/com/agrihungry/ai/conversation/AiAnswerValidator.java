package com.agrihungry.ai.conversation;

import java.util.Optional;

/** 기능이 요구한 형식의 답인지 실행기가 기록 전에 확인한다. 모델 JSON은 스키마를 지정해도 다시 검증해야 한다. */
@FunctionalInterface
public interface AiAnswerValidator {

    /** @return 거부하면 사유 <b>코드</b>(로그에 남으므로 모델이 쓴 글을 담지 않는다), 받아들이면 비어 있다 */
    Optional<String> rejection(AiConversationResult result);
}
