package com.agrihungry.coaching.dto;

import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.dto.ChatResponse.Link;
import java.util.List;

/**
 * AI-2 응답. 후보·확신도·체크리스트만 모델이 만든 값이다. 지원 품목 판정, {@code marketNote}의 문장·숫자, {@code notice}는 서버가 만든다. nullable 필드는 생략하지 않고
 * {@code null}, 목록은 빈 배열이다. 계약은 {@code docs/ai/crop-coaching-api.md}.
 */
public record CropCoachingResponse(
        Status status,
        List<Candidate> candidates,
        String confirmToken,
        String crop,
        Long supportedItemId,
        boolean priceSupported,
        List<ChecklistItem> checklist,
        MarketNote marketNote,
        String notice,
        boolean aiGenerated) {

    public enum Status {
        COACHED,
        NEEDS_CONFIRMATION,
        NOT_A_CROP
    }

    public enum Confidence {
        HIGH,
        MEDIUM,
        LOW
    }

    public enum Category {
        STORAGE,
        SORTING,
        PACKING
    }

    public record Candidate(String name, Confidence confidence, Long supportedItemId) {}

    public record ChecklistItem(Category category, String text) {}

    public record MarketNote(String text, List<Evidence> evidence, List<Link> links) {}

    @Override
    public String toString() {
        return "CropCoachingResponse[status=" + status + "]";
    }
}
