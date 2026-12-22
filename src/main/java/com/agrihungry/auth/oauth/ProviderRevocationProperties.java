package com.agrihungry.auth.oauth;

import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 제공자 연결 폐기 작업자 설정(SCRUM-27 §10.2·§10.3). <b>기본은 꺼짐</b>이며 꺼져 있으면 키를 읽지 않고 작업자·클라이언트·암호화 빈도 없다. 제공자 주소는 코드의 고정값이다
 * ({@link ProviderRevocationClient}). 네이버 자격 증명은 기존 {@code app.oauth.naver}를 쓴다.
 *
 * @param keys 키 버전 → Base64(디코딩 32바이트). 환경 변수 {@code APP_OAUTH_REVOCATION_KEYS_<version>}. JWT 키와 달라야 한다. 이전 버전은 복호화에만 쓴다
 * @param activeKeyVersion 새로 암호화할 때 쓰는 버전({@code keys}에 있어야 한다). 작업자는 복호화만 하지만 키 묶음 검증을 위해 켜면 필수다
 * @param worker 스케줄러 설정
 */
@ConfigurationProperties(prefix = "app.oauth.revocation")
public record ProviderRevocationProperties(
        @DefaultValue Map<String, String> keys,
        Integer activeKeyVersion,
        @DefaultValue Worker worker) {

    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]{0,5}");

    /**
     * @param enabled 명시적으로 켤 때만 동작한다
     * @param interval 실행 간격(ISO-8601)
     * @param maxBatch 한 실행에서 가져갈 행 수의 상한(1~100)
     * @param lease 한 행의 임대 길이(30초~10분). 호출 상한(약 8초)보다 충분히 길어야 한다
     */
    public record Worker(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("PT1M") Duration interval,
            @DefaultValue("20") int maxBatch,
            @DefaultValue("PT1M") Duration lease) {

        static final Duration MIN_LEASE = Duration.ofSeconds(30);
        static final Duration MAX_LEASE = Duration.ofMinutes(10);
        static final int MAX_BATCH_LIMIT = 100;

        /** 켤 때만 부른다. 값이 틀리면 기동을 막는다. */
        void validate() {
            if (interval == null || interval.isNegative() || interval.isZero()) {
                throw new IllegalStateException("app.oauth.revocation.worker.interval은 0보다 커야 합니다.");
            }
            if (maxBatch < 1 || maxBatch > MAX_BATCH_LIMIT) {
                throw new IllegalStateException(
                        "app.oauth.revocation.worker.max-batch는 1~" + MAX_BATCH_LIMIT + "이어야 합니다.");
            }
            if (lease == null || lease.compareTo(MIN_LEASE) < 0 || lease.compareTo(MAX_LEASE) > 0) {
                throw new IllegalStateException("app.oauth.revocation.worker.lease는 PT30S~PT10M이어야 합니다.");
            }
        }
    }

    /**
     * 켤 때만 부른다. Base64를 풀어 버전별 키 바이트를 돌려준다. 호출자가 쓴 뒤 지운다. 버전은 문자열로 받아 직접 해석한다(바인딩 단계의 변환 오류가 값을 기동 로그에 남기지
     * 않게). 오류 메시지에는 키 값을 넣지 않는다.
     */
    Map<Integer, byte[]> decodedKeys() {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalStateException("app.oauth.revocation.keys가 필요합니다(작업자를 켰을 때).");
        }
        Map<Integer, byte[]> decoded = new TreeMap<>();
        keys.forEach((version, value) -> {
            if (!VERSION.matcher(version).matches()) {
                throw new IllegalStateException("app.oauth.revocation.keys의 버전은 1~999999 숫자여야 합니다.");
            }
            try {
                decoded.put(Integer.valueOf(version), Base64.getDecoder().decode(value == null ? "" : value.trim()));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("app.oauth.revocation.keys." + version + "는 Base64 형식이어야 합니다.");
            }
        });
        return decoded;
    }

    /** 켤 때만 부른다. */
    int requiredActiveKeyVersion() {
        if (activeKeyVersion == null) {
            throw new IllegalStateException("app.oauth.revocation.active-key-version이 필요합니다(작업자를 켰을 때).");
        }
        return activeKeyVersion;
    }

    /** 키 값은 남기지 않는다. */
    @Override
    public String toString() {
        Object versions = keys == null ? "[]" : keys.keySet();
        return "ProviderRevocationProperties[keyVersions=" + versions + ", activeKeyVersion=" + activeKeyVersion
                + ", worker=" + worker + "]";
    }
}
