package com.agrihungry.image.config;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 이미지 업로드 설정(W18, SCRUM-32).
 *
 * @param maxBytes 이미지 한 장의 최대 바이트. 필수이며 양수여야 한다. "20 MB"의 정확한 바이트 환산은 D11 미결이라 코드에 기본값을 두지 않는다.
 *     현재 설정값 20,000,000은 두 해석 모두를 넘지 않는 임시 보수값이다.
 * @param storage 저장소 어댑터. 생략하면 {@link StorageType#NONE}이며 업로드는 503으로 실패한다(실수로 디스크·클라우드에 쓰지 않는다).
 * @param localDirectory {@link StorageType#LOCAL} 전용 루트 디렉터리. LOCAL이면 필수다.
 * @param r2 {@link StorageType#R2} 전용 설정. R2일 때만 {@link #requireR2()}로 검증하며 다른 저장소에서는 값이 있어도 쓰지 않는다.
 */
@ConfigurationProperties(prefix = "app.image")
public record ImageProperties(Long maxBytes, StorageType storage, Path localDirectory, R2 r2) {

    public enum StorageType {
        /** 저장소 미설정. 업로드·삭제는 예외로 실패한다. */
        NONE,
        /** 로컬 개발 전용 파일 시스템 저장소. {@code local} 프로필에서만 허용한다({@link ImageConfig}). */
        LOCAL,
        /** Cloudflare R2(S3 호환 API). 명시적으로 선택하고 자격 증명을 모두 줘야 한다. */
        R2
    }

    public ImageProperties {
        if (maxBytes == null || maxBytes <= 0) {
            throw new IllegalArgumentException("app.image.max-bytes는 양수여야 합니다.");
        }
        storage = storage == null ? StorageType.NONE : storage;
        if (localDirectory != null && localDirectory.toString().isBlank()) {
            localDirectory = null;
        }
        if (storage == StorageType.LOCAL && localDirectory == null) {
            throw new IllegalArgumentException("app.image.storage=local이면 app.image.local-directory가 필요합니다.");
        }
    }

    /**
     * R2 설정을 검증해 돌려준다. 생성자(바인딩 중)가 아니라 저장소 빈을 만들 때 부른다. 바인딩 중에 실패하면 Spring Boot 실패 분석기가 마지막으로 바인딩한 속성의 값을
     * 출력할 수 있어 비밀 값이 기동 로그에 남을 수 있기 때문이다.
     */
    public R2 requireR2() {
        if (r2 == null) {
            throw new IllegalArgumentException("app.image.storage=r2이면 app.image.r2.*가 필요합니다.");
        }
        r2.validate();
        return r2;
    }

    /**
     * R2 접속 설정. 비밀 값은 환경 변수로만 주입하며 {@link #toString()}은 자격 증명을 가린다. 검증 오류 메시지에도 값을 넣지 않는다.
     *
     * @param accountId Cloudflare 계정 ID(32자리 16진수). {@code endpoint}가 없으면 {@code https://<accountId>.r2.cloudflarestorage.com}을 쓴다
     * @param endpoint 엔드포인트 직접 지정(선택, 관할 구역 엔드포인트 등). https·호스트 필수, 경로·userinfo·query·fragment 금지
     * @param bucket 버킷 이름(소문자·숫자·하이픈 3~63자)
     * @param connectTimeout TCP 연결 제한(기본 5초)
     * @param socketTimeout 소켓 읽기 제한(기본 30초)
     * @param apiCallAttemptTimeout 시도 한 번의 전체 제한(기본 60초, 20 MB 업로드 포함)
     * @param apiCallTimeout 재시도를 포함한 호출 전체 제한(기본 120초)
     */
    public record R2(
            String accountId,
            String endpoint,
            String bucket,
            String accessKeyId,
            String secretAccessKey,
            Duration connectTimeout,
            Duration socketTimeout,
            Duration apiCallAttemptTimeout,
            Duration apiCallTimeout) {

        private static final Pattern ACCOUNT_ID = Pattern.compile("[0-9a-fA-F]{32}");
        private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]");

        public R2 {
            accountId = blankToNull(accountId);
            endpoint = blankToNull(endpoint);
            bucket = blankToNull(bucket);
            accessKeyId = blankToNull(accessKeyId);
            secretAccessKey = blankToNull(secretAccessKey);
            connectTimeout = connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout;
            socketTimeout = socketTimeout == null ? Duration.ofSeconds(30) : socketTimeout;
            apiCallAttemptTimeout = apiCallAttemptTimeout == null ? Duration.ofSeconds(60) : apiCallAttemptTimeout;
            apiCallTimeout = apiCallTimeout == null ? Duration.ofSeconds(120) : apiCallTimeout;
        }

        /** 실제 접속 엔드포인트. {@link #validate()}를 통과한 값에서만 부른다. */
        public URI endpointUri() {
            return endpoint != null
                    ? URI.create(endpoint)
                    : URI.create("https://" + accountId.toLowerCase(Locale.ROOT) + ".r2.cloudflarestorage.com");
        }

        void validate() {
            if (endpoint == null) {
                if (accountId == null || !ACCOUNT_ID.matcher(accountId).matches()) {
                    throw new IllegalArgumentException(
                            "app.image.r2.account-id는 32자리 16진수여야 합니다(또는 app.image.r2.endpoint 지정).");
                }
            } else {
                validateEndpoint(endpoint);
            }
            if (bucket == null || !BUCKET.matcher(bucket).matches()) {
                throw new IllegalArgumentException("app.image.r2.bucket은 소문자·숫자·하이픈 3~63자여야 합니다.");
            }
            if (accessKeyId == null || secretAccessKey == null) {
                throw new IllegalArgumentException(
                        "app.image.r2.access-key-id와 app.image.r2.secret-access-key가 모두 필요합니다.");
            }
            for (Duration timeout :
                    new Duration[] {connectTimeout, socketTimeout, apiCallAttemptTimeout, apiCallTimeout}) {
                if (timeout.isZero() || timeout.isNegative()) {
                    throw new IllegalArgumentException("app.image.r2.*-timeout은 양수여야 합니다.");
                }
            }
            if (apiCallAttemptTimeout.compareTo(apiCallTimeout) > 0) {
                throw new IllegalArgumentException(
                        "app.image.r2.api-call-attempt-timeout은 api-call-timeout보다 클 수 없습니다.");
            }
        }

        private static void validateEndpoint(String value) {
            String message = "app.image.r2.endpoint는 호스트가 있는 https URL이어야 하며 경로·userinfo·query·fragment를 둘 수 없습니다.";
            URI uri;
            try {
                uri = URI.create(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(message);
            }
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !(path == null || path.isEmpty())) {
                throw new IllegalArgumentException(message);
            }
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }

        /** 자격 증명을 출력하지 않는다(로그·예외·디버거 표시). */
        @Override
        public String toString() {
            return "R2[accountId=" + accountId + ", endpoint=" + endpoint + ", bucket=" + bucket
                    + ", accessKeyId=" + (accessKeyId == null ? null : "****")
                    + ", secretAccessKey=" + (secretAccessKey == null ? null : "****")
                    + ", connectTimeout=" + connectTimeout + ", socketTimeout=" + socketTimeout
                    + ", apiCallAttemptTimeout=" + apiCallAttemptTimeout + ", apiCallTimeout=" + apiCallTimeout + "]";
        }
    }
}
