package com.agrihungry.subscription.config;

import com.agrihungry.ai.config.AiProperties;
import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 유료 구독 설정({@code app.subscription.*}). 기본은 꺼짐이다. 값 검사는 켤 때만 한다({@link SubscriptionConfig}): 꺼져 있으면 어떤 값도 기동을 막지 않는다.
 *
 * @param gateway {@code fake} 또는 {@code toss}
 */
@ConfigurationProperties(prefix = "app.subscription")
public record SubscriptionProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("fake") String gateway,
        @DefaultValue Plan plan,
        @DefaultValue Toss toss,
        @DefaultValue Encryption encryption) {

    public static final String ENABLED_PROPERTY = "app.subscription.enabled";

    /**
     * 요금제 하나.
     *
     * @param dailyLimits 플러스의 용도별 하루 한도. 없는 용도는 무료 한도 그대로다
     */
    public record Plan(
            @DefaultValue("plus-monthly") String code,
            @DefaultValue("agrimate 플러스") String name,
            @DefaultValue("990") int amount,
            @DefaultValue("plus-2026-12-11") String termsVersion,
            @DefaultValue("P7D") Duration refundWindow,
            Map<String, Integer> dailyLimits) {

        public Plan {
            dailyLimits = dailyLimits == null ? Map.of() : Map.copyOf(dailyLimits);
        }

        /** 플러스 한도가 무료 한도보다 작거나 없는 용도를 가리키면 기동을 막는다. */
        void validate(AiProperties ai) {
            require(code.matches("[a-z0-9-]{1,40}"), "plan.code는 소문자·숫자·하이픈 40자 이내여야 합니다.");
            // 결제 주문 이름(100자 이내)으로도 쓴다.
            require(!name.isBlank() && name.length() <= 100, "plan.name은 1~100자여야 합니다.");
            require(amount > 0, "plan.amount는 0보다 커야 합니다.");
            require(!termsVersion.isBlank() && termsVersion.length() <= 40, "plan.terms-version은 1~40자여야 합니다.");
            require(refundWindow != null && !refundWindow.isNegative(), "plan.refund-window는 0 이상이어야 합니다.");
            dailyLimits.forEach((profile, limit) -> {
                require(ai.profiles().containsKey(profile), "plan.daily-limits에 없는 AI 용도가 있습니다: " + profile);
                int free = ai.profile(profile).dailyLimit();
                require(
                        limit != null && limit >= free,
                        "plan.daily-limits." + profile + "는 무료 한도(" + free + ") 이상이어야 합니다.");
            });
        }
    }

    /** @param secretKey 비밀 값. 환경 변수로만 받는다 */
    public record Toss(
            @DefaultValue("https://api.tosspayments.com") String baseUrl,
            String secretKey,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("65s") Duration responseTimeout) {

        public Toss {
            // Windows에서 만든 env 파일의 줄 끝 CR이 헤더에 섞이지 않게 한다.
            secretKey = secretKey == null ? "" : secretKey.strip();
        }

        /** {@code toss}를 고르고 켰을 때만 부른다. 오류 문구에 키를 넣지 않는다. */
        void validate() {
            require(!secretKey.isEmpty(), "toss.secret-key가 필요합니다(gateway=toss).");
            // 실험 구현이다. 실제 돈이 움직이는 키는 받지 않는다.
            require(secretKey.startsWith("test_"), "toss.secret-key는 test_로 시작하는 테스트 키만 허용합니다.");
            String scheme = URI.create(baseUrl).getScheme();
            require("https".equals(scheme) || "http".equals(scheme), "toss.base-url은 http(s) 절대 URL이어야 합니다.");
            require(positive(connectTimeout) && positive(responseTimeout), "toss의 시간 제한은 0보다 커야 합니다.");
        }

        @Override
        public String toString() {
            return "Toss[secretKey=" + (secretKey.isEmpty() ? "none" : "set") + "]";
        }

        private static boolean positive(Duration value) {
            return value != null && value.toMillis() > 0;
        }
    }

    /**
     * 빌링키 저장 암호화 키.
     *
     * @param keys 키 버전 → Base64(디코딩 32바이트). 이전 버전은 복호화에만 쓴다
     * @param activeKeyVersion 새로 암호화할 때 쓰는 버전
     */
    public record Encryption(@DefaultValue Map<String, String> keys, Integer activeKeyVersion) {

        private static final Pattern VERSION = Pattern.compile("[1-9][0-9]{0,5}");

        /** 버전을 문자열로 받아 직접 해석한다. 오류 문구에 키 값을 넣지 않는다. */
        Map<Integer, byte[]> decodedKeys() {
            require(keys != null && !keys.isEmpty(), "encryption.keys가 필요합니다(구독을 켰을 때).");
            Map<Integer, byte[]> decoded = new TreeMap<>();
            keys.forEach((version, value) -> {
                require(VERSION.matcher(version).matches(), "encryption.keys의 버전은 1~999999 숫자여야 합니다.");
                try {
                    decoded.put(
                            Integer.valueOf(version), Base64.getDecoder().decode(value == null ? "" : value.trim()));
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException(
                            "app.subscription.encryption.keys." + version + "는 Base64 형식이어야 합니다.");
                }
            });
            return decoded;
        }

        int requiredActiveKeyVersion() {
            require(activeKeyVersion != null, "encryption.active-key-version이 필요합니다(구독을 켰을 때).");
            return activeKeyVersion;
        }

        @Override
        public String toString() {
            return "Encryption[keyVersions=" + (keys == null ? "[]" : keys.keySet()) + "]";
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("app.subscription." + message);
        }
    }
}
