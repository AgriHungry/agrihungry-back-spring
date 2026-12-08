package com.agrihungry.ai.usage;

import com.agrihungry.ai.AiUsage;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 질문 하나의 사용량. 사진을 담는 항목이 없다. {@code question}·{@code answer}는 보관 기간 뒤 지운다.
 *
 * @param requestedAt 질문을 받은 시각(한도 날짜를 정한 시각). {@code created_at}이 된다
 */
public record AiUsageEntry(
        long memberId,
        String profile,
        String model,
        String promptVersion,
        AiUsage usage,
        List<String> tools,
        AiUsageStatus status,
        long durationMs,
        String question,
        String answer,
        OffsetDateTime requestedAt) {

    @Override
    public String toString() {
        return "AiUsageEntry[profile=" + profile + ", status=" + status + "]";
    }
}
