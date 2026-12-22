package com.agrihungry.ai.support;

import com.agrihungry.ai.config.AiProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 테스트용 AI 설정. 용도는 {@code ai-test} 하나다. */
public final class AiTestSettings {

    public static final String PROFILE = "ai-test";
    public static final String KEY = "test-gms-key-DO-NOT-LOG";

    public boolean enabled = true;
    public boolean profileEnabled = true;
    public String apiKey = KEY;
    public Duration connectTimeout = Duration.ofSeconds(2);
    public Duration timeout = Duration.ofSeconds(5);
    public int maxRetries = 1;
    public int maxToolRounds = 3;
    public Duration maxConversationTime = Duration.ofSeconds(45);
    public int dailyLimit = 30;
    public List<String> tools = List.of();
    public AiProperties.Prompt prompt;

    public AiProperties build(String baseUrl) {
        return new AiProperties(
                enabled,
                new AiProperties.Provider(baseUrl, apiKey, connectTimeout, timeout, maxRetries),
                maxToolRounds,
                maxConversationTime,
                Map.of(
                        PROFILE,
                        new AiProperties.Profile(profileEnabled, "gpt-4o-mini", 321, dailyLimit, tools, prompt)),
                new AiProperties.UsageLog(Duration.ofDays(30), true, Duration.ofHours(1)));
    }
}
