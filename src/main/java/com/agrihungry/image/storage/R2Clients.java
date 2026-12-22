package com.agrihungry.image.storage;

import com.agrihungry.image.config.ImageProperties.R2;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/**
 * R2용 S3 클라이언트 생성(프로필 공개 버킷·게시글 비공개 버킷 공용). Cloudflare Java SDK v2 안내: 계정 엔드포인트, 리전 {@code auto}, path-style, chunked 인코딩
 * 끔, 요청·응답 체크섬 {@code WHEN_REQUIRED}, 정적 자격 증명만. 생성 시 네트워크 호출은 없다.
 */
final class R2Clients {

    static final Region REGION = Region.of("auto");

    private R2Clients() {}

    /** 운영용 HTTP 클라이언트(JDK HttpURLConnection). 연결·읽기 제한 시간을 건다. */
    static SdkHttpClient httpClient(R2 config) {
        return UrlConnectionHttpClient.builder()
                .connectionTimeout(config.connectTimeout())
                .socketTimeout(config.socketTimeout())
                .build();
    }

    /** 실패하면 넘겨받은 HTTP 클라이언트를 닫고 예외를 다시 던진다. */
    static S3Client s3(R2 config, SdkHttpClient httpClient) {
        try {
            return S3Client.builder()
                    .endpointOverride(config.endpointUri())
                    .region(REGION)
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create(config.accessKeyId(), config.secretAccessKey())))
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true)
                            .chunkedEncodingEnabled(false)
                            .build())
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    .httpClient(httpClient)
                    .overrideConfiguration(o -> o.apiCallAttemptTimeout(config.apiCallAttemptTimeout())
                            .apiCallTimeout(config.apiCallTimeout()))
                    .build();
        } catch (RuntimeException e) {
            httpClient.close();
            throw e;
        }
    }
}
