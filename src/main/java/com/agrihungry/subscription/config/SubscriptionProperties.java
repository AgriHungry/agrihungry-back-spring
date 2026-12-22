package com.agrihungry.subscription.config;

import com.agrihungry.ai.config.AiProperties;
import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 유료 구독 설정({@code app.subscription.*}). 기본은 꺼짐이다. 값 검사는 켤 때만 한다({@link SubscriptionConfig}): 꺼져 있으면 어떤 값도 기동을 막지 않는다.
 *
 * @param gateway {@code fake} 또는 {@code toss}
 * @param scheduler 주기 처리(갱신·만료·맞추기·빌링키 삭제)
 * @param renewal 갱신 결제 실패 처리
 * @param notice 결제 실패 안내 메일
 */
@ConfigurationProperties(prefix = "app.subscription")
public record SubscriptionProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("fake") String gateway,
        @DefaultValue Plan plan,
        @DefaultValue Toss toss,
        @DefaultValue Encryption encryption,
        @DefaultValue Scheduler scheduler,
        @DefaultValue Renewal renewal,
        @DefaultValue Notice notice) {

    public static final String ENABLED_PROPERTY = "app.subscription.enabled";
    public static final String SCHEDULER_ENABLED_PROPERTY = "app.subscription.scheduler.enabled";

    /**
     * @param enabled 이 인스턴스에서 주기 처리를 돌릴지(구독이 켜진 서비스 인스턴스에서만 의미가 있다)
     * @param interval 실행 간격
     * @param batchSize 한 실행에서 종류별로 처리할 행 수의 상한
     * @param lease 가져간 행을 다시 가져가지 않는 시간. 결제사 호출의 응답 제한보다 길어야 한다
     * @param reconcileAfter 결과를 모르는 행을 이만큼 지난 뒤에 맞춘다(요청이 아직 진행 중일 수 있다)
     * @param alertAfter 이만큼 지나도 맞추지 못하면 ERROR
     * @param maxDeleteAttempts 빌링키 삭제가 실패할 때의 시도 상한
     * @param runBudget 한 실행이 이 시간을 넘으면 새 행을 가져가지 않는다
     * @param maxApprovalsPerRun 한 실행에서 보내는 승인의 상한
     * @param maxRefundAttempts 자동 환불 취소를 보내는 상한
     */
    public record Scheduler(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("PT1M") Duration interval,
            @DefaultValue("20") int batchSize,
            @DefaultValue("PT3M") Duration lease,
            @DefaultValue("PT5M") Duration reconcileAfter,
            @DefaultValue("P1D") Duration alertAfter,
            @DefaultValue("5") int maxDeleteAttempts,
            @DefaultValue("PT2M") Duration runBudget,
            @DefaultValue("5") int maxApprovalsPerRun,
            @DefaultValue("5") int maxRefundAttempts) {

        void validate(Toss toss) {
            require(positive(interval), "scheduler.interval은 0보다 커야 합니다.");
            require(batchSize > 0, "scheduler.batch-size는 0보다 커야 합니다.");
            require(maxDeleteAttempts > 0, "scheduler.max-delete-attempts는 0보다 커야 합니다.");
            require(positive(alertAfter), "scheduler.alert-after는 0보다 커야 합니다.");
            require(positive(runBudget), "scheduler.run-budget은 0보다 커야 합니다.");
            require(maxApprovalsPerRun > 0, "scheduler.max-approvals-per-run은 0보다 커야 합니다.");
            require(maxRefundAttempts > 0, "scheduler.max-refund-attempts는 0보다 커야 합니다.");
            // 진행 중인 요청의 행을 다른 실행이 건드리지 않게 한다.
            Duration longestCall = toss.responseTimeout().plus(toss.shortResponseTimeout());
            require(lease != null && lease.compareTo(longestCall) > 0, "scheduler.lease는 결제사 응답 제한의 합보다 길어야 합니다.");
            require(
                    reconcileAfter != null && reconcileAfter.compareTo(longestCall) > 0,
                    "scheduler.reconcile-after는 결제사 응답 제한의 합보다 길어야 합니다.");
        }
    }

    /**
     * @param retryDelays 첫 실패 시각부터 각 재시도까지. 개수가 재시도 횟수다
     * @param grace 첫 실패 뒤 혜택을 유지하는 시간
     * @param providerErrorDelay 회원 탓이 아닌 이유로 청구하지 못했을 때 다음 시도까지(그 회차의 처음 {@code providerErrorWindow} 동안)
     * @param providerErrorWindow 그 회차에서 처음 그렇게 실패한 뒤 짧은 간격을 쓰는 시간
     * @param providerErrorSlowDelay 그 시간이 지난 뒤의 간격
     * @param lateStartAfter 혜택이 끊긴 시간(기간 끝부터 다시 이어질 때까지)이 이보다 길거나, 혜택이 끝난 뒤 이보다 늦게 갱신이 승인되면 새 기간을 승인 시각부터 잡는다
     */
    public record Renewal(
            @DefaultValue({"P1D", "P3D"}) List<Duration> retryDelays,
            @DefaultValue("P3D") Duration grace,
            @DefaultValue("PT1H") Duration providerErrorDelay,
            @DefaultValue("P1D") Duration providerErrorWindow,
            @DefaultValue("P1D") Duration providerErrorSlowDelay,
            @DefaultValue("PT1H") Duration lateStartAfter) {

        void validate() {
            require(retryDelays != null && !retryDelays.isEmpty(), "renewal.retry-delays가 필요합니다.");
            Duration previous = Duration.ZERO;
            for (Duration delay : retryDelays) {
                require(delay != null && delay.compareTo(previous) > 0, "renewal.retry-delays는 0보다 크고 점점 길어야 합니다.");
                previous = delay;
            }
            require(positive(grace), "renewal.grace는 0보다 커야 합니다.");
            require(positive(providerErrorDelay), "renewal.provider-error-delay는 0보다 커야 합니다.");
            require(positive(providerErrorWindow), "renewal.provider-error-window는 0보다 커야 합니다.");
            require(positive(providerErrorSlowDelay), "renewal.provider-error-slow-delay는 0보다 커야 합니다.");
            require(positive(lateStartAfter), "renewal.late-start-after는 0보다 커야 합니다.");
        }
    }

    /**
     * 결제 실패 안내 메일. 발송 수단·발신 주소는 {@code app.password-reset.mail}(SMTP)을 함께 쓴다. 그 메일이 꺼져 있으면 안내 행은 남기되 보내지 않는다.
     *
     * @param manageUrl 메일에 넣을 구독 관리 화면(FE)의 절대 주소. 비우면 링크 없이 안내한다
     * @param retryDelay 전달되지 않은 것이 확실한 발송의 다음 시도까지
     * @param maxAttempts 그런 발송의 시도 상한. 넘으면 ERROR를 남기고 그만둔다
     * @param maxAge 안내를 만든 뒤 이 시간이 지나도록 보내지 못했으면 보내지 않는다
     */
    public record Notice(
            String manageUrl,
            @DefaultValue("PT10M") Duration retryDelay,
            @DefaultValue("5") int maxAttempts,
            @DefaultValue("P1D") Duration maxAge) {

        public Notice {
            manageUrl = manageUrl == null ? "" : manageUrl.strip();
        }

        void validate() {
            require(positive(retryDelay), "notice.retry-delay는 0보다 커야 합니다.");
            require(maxAttempts > 0, "notice.max-attempts는 0보다 커야 합니다.");
            require(positive(maxAge), "notice.max-age는 0보다 커야 합니다.");
            if (!manageUrl.isEmpty()) {
                URI uri;
                try {
                    uri = URI.create(manageUrl);
                } catch (IllegalArgumentException e) {
                    uri = null;
                }
                require(
                        uri != null
                                && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                                && uri.getHost() != null,
                        "notice.manage-url은 http(s) 절대 URL이어야 합니다.");
            }
        }
    }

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
            @DefaultValue("65s") Duration responseTimeout,
            @DefaultValue("15s") Duration shortResponseTimeout) {

        public Toss {
            // Windows에서 만든 env 파일의 줄 끝 CR이 헤더에 섞이지 않게 한다.
            secretKey = secretKey == null ? "" : secretKey.strip();
        }

        /** {@code toss}를 고르고 켰을 때만 부른다. 오류 문구에 키를 넣지 않는다. */
        void validate() {
            require(!secretKey.isEmpty(), "toss.secret-key가 필요합니다(gateway=toss).");
            // 실제 결제 계약이 없다. 실제 돈이 움직이는 키는 받지 않는다.
            require(secretKey.startsWith("test_"), "toss.secret-key는 test_로 시작하는 테스트 키만 허용합니다.");
            String scheme = URI.create(baseUrl).getScheme();
            require("https".equals(scheme) || "http".equals(scheme), "toss.base-url은 http(s) 절대 URL이어야 합니다.");
            require(
                    positive(connectTimeout) && positive(responseTimeout) && positive(shortResponseTimeout),
                    "toss의 시간 제한은 0보다 커야 합니다.");
        }

        @Override
        public String toString() {
            return "Toss[secretKey=" + (secretKey.isEmpty() ? "none" : "set") + "]";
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

    private static boolean positive(Duration value) {
        return value != null && value.toMillis() > 0;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("app.subscription." + message);
        }
    }
}
