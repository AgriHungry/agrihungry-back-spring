package com.agrihungry.ai.usage;

import com.agrihungry.ai.mapper.AiUsageLogMapper;
import com.agrihungry.global.config.ClockConfig;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** {@code ai_usage_log}에 한 행을 남긴다. 기록 실패는 이미 얻은 답을 버리지 않도록 경고만 남긴다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiUsageRecorder {

    /** TEXT(65,535바이트)에 utf8mb4 4바이트 문자만 있어도 들어가는 길이. */
    static final int MAX_CONTENT_CHARS = 16_000;

    private static final int MAX_MODEL_CHARS = 100;
    private static final int MAX_TOOLS_CHARS = 500;

    private final AiUsageLogMapper logs;

    public void record(AiUsageEntry entry) {
        try {
            logs.insert(new AiUsageLogMapper.NewLog(
                    entry.memberId(),
                    entry.profile(),
                    truncate(entry.model(), MAX_MODEL_CHARS),
                    entry.promptVersion(),
                    entry.usage().inputTokens(),
                    entry.usage().outputTokens(),
                    entry.tools().isEmpty() ? null : truncate(String.join(",", entry.tools()), MAX_TOOLS_CHARS),
                    entry.status().name(),
                    entry.durationMs(),
                    truncate(entry.question(), MAX_CONTENT_CHARS),
                    truncate(entry.answer(), MAX_CONTENT_CHARS),
                    entry.requestedAt()
                            .atZoneSameInstant(ClockConfig.KST)
                            .toLocalDateTime()
                            .truncatedTo(ChronoUnit.MICROS)));
        } catch (RuntimeException e) {
            // 예외 메시지에는 바인딩 값(원문)이 섞일 수 있어 종류만 남긴다.
            log.warn(
                    "ai usage log write failed. profile={} status={} cause={}",
                    entry.profile(),
                    entry.status(),
                    e.getClass().getName());
        }
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        // 대리 쌍을 가운데에서 자르지 않는다.
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }
}
