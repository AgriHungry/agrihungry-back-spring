package com.agrihungry.ai.conversation;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiResponseFormat;
import java.util.List;
import java.util.Objects;

/**
 * 회원의 질문 하나.
 *
 * @param memberId 인증에서 얻은 회원 ID. 요청 본문의 값을 쓰지 않는다
 * @param messages 대화(마지막 {@link AiMessage.User}의 글이 사용량 기록의 질문이 된다). 용도의 프롬프트는 실행기가 앞에 붙이므로 넣지 않는다
 * @param responseFormat 선택
 * @param answerValidator 선택. 최종 답을 기록하기 전에 확인한다
 * @param countsAgainstQuota 하루 한도를 1회 쓰는가. 기본 {@code true}. {@code false}는 <b>이미 한도를 쓴 요청의 이어지는 단계</b>에만 쓰며, 그 자격을 서버가 확인한 뒤에
 *     써야 한다(아니면 한도 없는 호출이 된다). 쓰지 않았으므로 돌려주지도 않는다
 */
public record AiConversationRequest(
        String profile,
        long memberId,
        List<AiMessage> messages,
        AiResponseFormat responseFormat,
        AiAnswerValidator answerValidator,
        boolean countsAgainstQuota) {

    public AiConversationRequest {
        Objects.requireNonNull(profile, "profile");
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages is empty");
        }
        messages = List.copyOf(messages);
    }

    public AiConversationRequest(
            String profile, long memberId, List<AiMessage> messages, AiResponseFormat responseFormat) {
        this(profile, memberId, messages, responseFormat, null, true);
    }

    public AiConversationRequest(String profile, long memberId, List<AiMessage> messages) {
        this(profile, memberId, messages, null);
    }

    public AiConversationRequest validatedBy(AiAnswerValidator validator) {
        return new AiConversationRequest(profile, memberId, messages, responseFormat, validator, countsAgainstQuota);
    }

    public AiConversationRequest withoutQuota() {
        return new AiConversationRequest(profile, memberId, messages, responseFormat, answerValidator, false);
    }

    @Override
    public String toString() {
        return "AiConversationRequest[profile=" + profile + ", memberId=" + memberId + "]";
    }
}
