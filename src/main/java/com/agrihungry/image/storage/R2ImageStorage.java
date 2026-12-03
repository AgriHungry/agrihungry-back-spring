package com.agrihungry.image.storage;

import com.agrihungry.image.config.ImageProperties.R2;
import java.util.Optional;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * Cloudflare R2 저장소(S3 호환 API, AWS SDK for Java v2). {@code app.image.storage=r2}로 명시했을 때만 만들어진다.
 *
 * <p>Cloudflare의 Java SDK v2 안내를 따른다.
 *
 * <ul>
 *   <li>엔드포인트 {@code https://<accountId>.r2.cloudflarestorage.com}, 리전 {@code auto}, path-style 주소.
 *   <li>chunked(aws-chunked) 인코딩 끔. 요청 체크섬 계산·응답 체크섬 검증은 API가 요구할 때만({@code WHEN_REQUIRED}) — SDK 2.30+의 기본 CRC 체크섬
 *       헤더·trailer를 보내지 않아 R2와 호환된다.
 *   <li>자격 증명은 설정으로 받은 정적 키만 쓴다(기본 자격 증명 체인·인스턴스 메타데이터를 조회하지 않는다).
 * </ul>
 *
 * 생성 시 네트워크 호출을 하지 않는다. 연결·읽기·시도·전체 호출 시간을 모두 제한하며, SDK 예외는 {@link ImageStorageException}으로 바꾼다(키·버킷만 남기고 자격
 * 증명은 메시지에 넣지 않는다). {@link #close()}에서 S3 클라이언트와 HTTP 클라이언트를 함께 닫는다(외부에서 넣은 HTTP 클라이언트는 SDK가 닫지 않으므로).
 */
public class R2ImageStorage implements ImageStorage, AutoCloseable {

    private final S3Client client;
    private final SdkHttpClient httpClient;
    private final String bucket;

    R2ImageStorage(S3Client client, SdkHttpClient httpClient, String bucket) {
        this.client = client;
        this.httpClient = httpClient;
        this.bucket = bucket;
    }

    /** 운영용: JDK HttpURLConnection 기반 HTTP 클라이언트를 설정한 제한 시간으로 만든다. */
    public static R2ImageStorage create(R2 config) {
        return create(config, R2Clients.httpClient(config));
    }

    /** 테스트용 HTTP 클라이언트를 받을 수 있는 생성 경로. 받은 클라이언트의 소유권은 이 저장소로 넘어온다. */
    static R2ImageStorage create(R2 config, SdkHttpClient httpClient) {
        return new R2ImageStorage(R2Clients.s3(config, httpClient), httpClient, config.bucket());
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType)
                .contentLength((long) bytes.length)
                .build();
        try {
            client.putObject(request, RequestBody.fromBytes(bytes));
        } catch (SdkException e) {
            throw new ImageStorageException("r2 put failed. bucket=" + bucket + " key=" + key, e);
        }
    }

    @Override
    public Optional<StoredObject> open(String key) {
        GetObjectRequest request =
                GetObjectRequest.builder().bucket(bucket).key(key).build();
        try {
            ResponseInputStream<GetObjectResponse> body = client.getObject(request);
            Long length = body.response().contentLength();
            if (length == null) {
                body.abort();
                throw new ImageStorageException("r2 get without content length. bucket=" + bucket + " key=" + key);
            }
            return Optional.of(new StoredObject(body, length));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (SdkException e) {
            throw new ImageStorageException("r2 get failed. bucket=" + bucket + " key=" + key, e);
        }
    }

    @Override
    public void delete(String key) {
        DeleteObjectRequest request =
                DeleteObjectRequest.builder().bucket(bucket).key(key).build();
        try {
            client.deleteObject(request);
        } catch (SdkException e) {
            throw new ImageStorageException("r2 delete failed. bucket=" + bucket + " key=" + key, e);
        }
    }

    @Override
    public void close() {
        try {
            client.close();
        } finally {
            httpClient.close();
        }
    }
}
