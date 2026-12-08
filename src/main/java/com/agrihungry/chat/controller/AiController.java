package com.agrihungry.chat.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.chat.dto.AiUsageResponse;
import com.agrihungry.chat.dto.ChatRequest;
import com.agrihungry.chat.dto.ChatResponse;
import com.agrihungry.chat.service.AiUsageQueryService;
import com.agrihungry.chat.service.PriceChatService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 도우미 API(SCRUM-107): AI-1 시세 질문, AI-3 남은 횟수. 모두 회원 전용이며 응답이 회원별이므로 공용 캐시를 금지한다. 계약은 {@code docs/ai/chat-api.md}.
 */
@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class AiController {

    private final PriceChatService priceChat;
    private final AiUsageQueryService usage;

    /** AI-1. 대화는 서버에 두지 않는다. FE가 최근 대화를 함께 보낸다. */
    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(
            @AuthenticationPrincipal AuthenticatedMember member, @RequestBody ChatRequest request) {
        return noStore(priceChat.answer(member.memberId(), ChatRequestParser.parse(request)));
    }

    /** AI-3. */
    @GetMapping("/usage")
    public ResponseEntity<AiUsageResponse> usage(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(usage.of(member.memberId()));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(body);
    }
}
