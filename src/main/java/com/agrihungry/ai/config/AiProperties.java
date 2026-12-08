package com.agrihungry.ai.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 공통 AI 모듈 설정({@code app.ai.*}, SCRUM-106). 전체 스위치와 용도 스위치는 모두 기본 꺼짐이다. 키는 환경 변수로만 받는다. 설정 표는 {@code docs/ai/README.md}.
 *
 * @param enabled 전체 스위치
 * @param maxToolRounds 한 질문에서 도구 결과를 모델에 돌려주는 최대 횟수
 * @param maxConversationTime 질문 하나의 전체 시간 예산(모델 호출·재시도·도구 실행 합). 운영 앞단의 시간 제한보다 짧게 둔다
 * @param profiles 용도 이름별 설정
 */
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue Provider provider,
        @DefaultValue("3") int maxToolRounds,
        @DefaultValue("45s") Duration maxConversationTime,
        Map<String, Profile> profiles,
        @DefaultValue UsageLog usageLog) {

    /** 사용량 기록의 {@code profile} 열 길이 안이며 Redis 키에 그대로 쓸 수 있는 이름. */
    private static final Pattern PROFILE_NAME = Pattern.compile("[a-z0-9-]{1,40}");

    private static final int MAX_TOOL_ROUNDS = 10;

    public AiProperties {
        profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
        require(maxToolRounds >= 0 && maxToolRounds <= MAX_TOOL_ROUNDS, "max-tool-rounds는 0~10이어야 합니다.");
        require(
                maxConversationTime != null && maxConversationTime.toMillis() > 0,
                "max-conversation-time은 0보다 커야 합니다.");
        profiles.forEach((name, profile) -> {
            require(PROFILE_NAME.matcher(name).matches(), "용도 이름은 소문자·숫자·하이픈 40자 이내여야 합니다: " + name);
            String key = "profiles." + name + ".";
            require(profile.model() != null && !profile.model().isBlank(), key + "model이 필요합니다.");
            require(profile.maxOutputTokens() >= 1, key + "max-output-tokens는 1 이상이어야 합니다.");
            require(profile.dailyLimit() >= 1, key + "daily-limit은 1 이상이어야 합니다.");
        });
    }

    /** @throws IllegalArgumentException 등록되지 않은 용도 */
    public Profile profile(String name) {
        Profile profile = profiles.get(name);
        if (profile == null) {
            throw new IllegalArgumentException("unknown ai profile: " + name);
        }
        return profile;
    }

    /** 지금 이 용도로 모델을 부를 수 있는가: 전체 스위치·용도 스위치가 켜져 있고 키가 있다. */
    public boolean available(String name) {
        return enabled && profile(name).enabled() && !provider.apiKey().isEmpty();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException("app.ai." + message);
        }
    }

    /**
     * @param baseUrl OpenAI Chat Completions 호환 주소. {@code /chat/completions}를 붙여 부른다. 비어 있으면 SSAFY GMS
     * @param apiKey 비밀 값. 비어 있으면 호출하지 않는다
     * @param connectTimeout TCP·TLS 연결 제한
     * @param timeout 요청을 보낸 뒤 응답을 기다리는 제한
     * @param maxRetries 연결 실패·504가 아닌 5xx에 한한 재시도 횟수(0 또는 1)
     */
    public record Provider(
            String baseUrl,
            String apiKey,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("20s") Duration timeout,
            @DefaultValue("1") int maxRetries) {

        public static final String DEFAULT_BASE_URL = "https://gms.ssafy.io/gmsapi/api.openai.com/v1";

        public Provider {
            baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.strip();
            String scheme = URI.create(baseUrl).getScheme();
            require("https".equals(scheme) || "http".equals(scheme), "provider.base-url은 http(s) 절대 URL이어야 합니다.");
            // Windows에서 만든 env 파일의 줄 끝 CR이 헤더에 섞이지 않게 한다.
            apiKey = apiKey == null ? "" : apiKey.strip();
            require(positive(connectTimeout), "provider.connect-timeout은 0보다 커야 합니다.");
            require(positive(timeout), "provider.timeout은 0보다 커야 합니다.");
            require(maxRetries == 0 || maxRetries == 1, "provider.max-retries는 0 또는 1이어야 합니다.");
        }

        @Override
        public String toString() {
            // 기본 record toString은 키를 드러낸다.
            return "Provider[timeout=" + timeout + ", apiKey=" + (apiKey.isEmpty() ? "none" : "set") + "]";
        }

        private static boolean positive(Duration value) {
            return value != null && value.toMillis() > 0;
        }
    }

    /**
     * 용도 하나.
     *
     * @param dailyLimit 회원당 하루(Asia/Seoul) 질문 수
     * @param tools 이 용도에서 쓸 수 있는 도구 이름. 등록되지 않은 이름이 있으면 기동 실패
     * @param prompt 시스템 프롬프트 파일. 없으면 붙이지 않는다
     */
    public record Profile(
            @DefaultValue("false") boolean enabled,
            String model,
            @DefaultValue("800") int maxOutputTokens,
            int dailyLimit,
            List<String> tools,
            Prompt prompt) {

        public Profile {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }

    /** {@code ai/prompts/<name>.v<version>.md}. */
    public record Prompt(String name, int version) {}

    /**
     * @param contentRetention 질문·답 원문 보관 기간. 지난 원문만 지우고 토큰 수 등은 남긴다
     * @param cleanupEnabled 원문 정리 스케줄러
     * @param cleanupInterval 정리 간격
     */
    public record UsageLog(
            @DefaultValue("P30D") Duration contentRetention,
            @DefaultValue("true") boolean cleanupEnabled,
            @DefaultValue("PT1H") Duration cleanupInterval) {

        public UsageLog {
            require(
                    contentRetention != null && contentRetention.compareTo(Duration.ofDays(1)) >= 0,
                    "usage-log.content-retention은 1일 이상이어야 합니다.");
            require(
                    cleanupInterval != null && cleanupInterval.compareTo(Duration.ofMinutes(1)) >= 0,
                    "usage-log.cleanup-interval은 1분 이상이어야 합니다.");
        }
    }
}
