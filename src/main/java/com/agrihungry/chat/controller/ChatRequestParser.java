package com.agrihungry.chat.controller;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.chat.dto.ChatRequest;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.List;

/**
 * AI-1 요청 검증. 클라이언트가 보낸 대화는 {@code user}·{@code assistant} 글로만 옮긴다(system·developer·tool 역할은 거절). 길이는 코드 포인트로 센다.
 */
final class ChatRequestParser {

    /** 최근 10턴. */
    static final int MAX_MESSAGES = 20;

    static final int MAX_USER_LENGTH = 500;

    /** 이전 답을 그대로 되돌려 보낼 수 있어야 하므로 응답의 answer 상한과 같다. */
    static final int MAX_ASSISTANT_LENGTH = 2000;

    static final int MAX_TOTAL_LENGTH = 8000;

    private ChatRequestParser() {}

    static List<AiMessage> parse(ChatRequest request) {
        List<ChatRequest.Message> messages = request.messages();
        if (messages == null || messages.isEmpty()) {
            throw new InvalidRequestException("messages", "messages는 필수입니다.");
        }
        if (messages.size() > MAX_MESSAGES) {
            throw new InvalidRequestException("messages", "messages는 " + MAX_MESSAGES + "개까지 보낼 수 있습니다.");
        }
        List<FieldErrorDetail> errors = new ArrayList<>();
        List<AiMessage> parsed = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < messages.size(); i++) {
            ChatRequest.Message message = messages.get(i);
            String field = "messages[" + i + "]";
            if (message == null) {
                errors.add(new FieldErrorDetail(field, "메시지가 비어 있습니다."));
                continue;
            }
            boolean user = "user".equals(message.role());
            if (!user && !"assistant".equals(message.role())) {
                errors.add(new FieldErrorDetail(field + ".role", "role은 user 또는 assistant여야 합니다."));
                continue;
            }
            String content = message.content();
            if (content == null || content.isBlank()) {
                errors.add(new FieldErrorDetail(field + ".content", "content는 필수입니다."));
                continue;
            }
            int length = content.codePointCount(0, content.length());
            int limit = user ? MAX_USER_LENGTH : MAX_ASSISTANT_LENGTH;
            if (length > limit) {
                errors.add(new FieldErrorDetail(field + ".content", "content는 " + limit + "자까지 보낼 수 있습니다."));
                continue;
            }
            total += length;
            parsed.add(user ? new AiMessage.User(content) : new AiMessage.Assistant(content));
        }
        ChatRequest.Message last = messages.getLast();
        if (last != null && !"user".equals(last.role())) {
            errors.add(new FieldErrorDetail("messages", "마지막 메시지는 user여야 합니다."));
        }
        if (total > MAX_TOTAL_LENGTH) {
            errors.add(new FieldErrorDetail("messages", "대화 전체는 " + MAX_TOTAL_LENGTH + "자까지 보낼 수 있습니다."));
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return parsed;
    }
}
