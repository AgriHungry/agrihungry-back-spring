package com.agrihungry.image.config;

import com.agrihungry.image.config.ImageProperties.R2;
import com.agrihungry.image.config.ImageProperties.StorageType;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 게시글 이미지(비공개 버킷) 설정(W18, SCRUM-32, D11). 기본은 꺼짐({@link StorageType#NONE})이며 명시적으로 켠다. 이미지 한 장 최대 바이트는
 * {@code app.image.max-bytes}(20,000,000)를 함께 쓴다.
 *
 * @param storage 비공개 게시글 이미지 저장소. {@code local}은 local 프로필 전용, {@code r2}는 프로필 공개 버킷과 다른 버킷이어야 한다
 * @param localDirectory local 전용 루트(프로필 디렉터리와 분리 권장)
 * @param r2 r2 전용. 형식·검증은 프로필 버킷과 같다({@link #requireR2()}, 빈 생성 시 검증)
 * @param publicBaseUrl API 서버의 공개 origin(예: {@code https://api.example.com}). 이미지 URL({@code /api/v1/post-images/{id}/content}·
 *     {@code /preview})의 접두어다. 저장소를 켜면 필수다. 요청의 Host 헤더로 URL을 만들지 않는다
 * @param maintenance 만료 정리·삭제 대기열 작업자
 */
@ConfigurationProperties(prefix = "app.post-image")
public record PostImageProperties(
        StorageType storage, Path localDirectory, R2 r2, String publicBaseUrl, Maintenance maintenance) {

    /**
     * @param enabled 스케줄러 사용 여부(저장소가 꺼져 있으면 켜져 있어도 아무것도 하지 않는다)
     * @param interval 실행 간격(기본 1분)
     * @param batchSize 한 번에 처리할 만료 행·삭제 항목 수(기본 100)
     */
    public record Maintenance(Boolean enabled, Duration interval, Integer batchSize) {
        public Maintenance {
            enabled = enabled == null || enabled;
            interval = interval == null ? Duration.ofMinutes(1) : interval;
            batchSize = batchSize == null ? 100 : batchSize;
            if (interval.isZero() || interval.isNegative() || batchSize <= 0) {
                throw new IllegalArgumentException("app.post-image.maintenance.interval·batch-size는 양수여야 합니다.");
            }
        }
    }

    public PostImageProperties {
        storage = storage == null ? StorageType.NONE : storage;
        if (localDirectory != null && localDirectory.toString().isBlank()) {
            localDirectory = null;
        }
        if (storage == StorageType.LOCAL && localDirectory == null) {
            throw new IllegalArgumentException("app.post-image.storage=local이면 app.post-image.local-directory가 필요합니다.");
        }
        publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
        if (storage != StorageType.NONE && publicBaseUrl == null) {
            throw new IllegalArgumentException("app.post-image.storage를 켜면 app.post-image.public-base-url이 필요합니다.");
        }
        maintenance = maintenance == null ? new Maintenance(null, null, null) : maintenance;
    }

    /** 빈 생성 시 검증한다(바인딩 실패 분석기가 비밀 값을 출력하지 않도록, {@link ImageProperties#requireR2()}와 같은 이유). */
    public R2 requireR2() {
        if (r2 == null) {
            throw new IllegalArgumentException("app.post-image.storage=r2이면 app.post-image.r2.*가 필요합니다.");
        }
        r2.validate();
        return r2;
    }

    private static String normalizeBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String message =
                "app.post-image.public-base-url은 호스트가 있는 http(s) origin이어야 하며 경로·userinfo·query·fragment를 둘 수 없습니다.";
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(message);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath();
        if (!(scheme.equals("https") || scheme.equals("http"))
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !(path == null || path.isEmpty())) {
            throw new IllegalArgumentException(message);
        }
        return trimmed;
    }
}
