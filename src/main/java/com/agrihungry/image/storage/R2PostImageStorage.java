package com.agrihungry.image.storage;

import com.agrihungry.image.config.ImageProperties.R2;
import java.io.InputStream;
import java.util.Optional;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * 비공개 게시글 이미지 R2 버킷({@code app.post-image.storage=r2}). 클라이언트 설정은 {@link R2Clients}(프로필 버킷과 동일한 Cloudflare 안내)이며 버킷은
 * 프로필 공개 버킷과 달라야 한다({@code PostImageConfig}가 기동 시 확인).
 *
 * <p>읽기는 스트림으로 넘긴다(20 MB 이미지를 통째로 메모리에 올리지 않는다). 연결·소켓·호출 시간 제한은 프로필 버킷과 같은 설정 형식을 쓴다.
 */
public class R2PostImageStorage implements PostImageStorage, AutoCloseable {

    private final S3Client client;
    private final SdkHttpClient httpClient;
    private final String bucket;

    R2PostImageStorage(S3Client client, SdkHttpClient httpClient, String bucket) {
        this.client = client;
        this.httpClient = httpClient;
        this.bucket = bucket;
    }

    public static R2PostImageStorage create(R2 config) {
        return create(config, R2Clients.httpClient(config));
    }

    static R2PostImageStorage create(R2 config, SdkHttpClient httpClient) {
        return new R2PostImageStorage(R2Clients.s3(config, httpClient), httpClient, config.bucket());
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
            throw new ImageStorageException("r2 post image put failed. bucket=" + bucket + " key=" + key, e);
        }
    }

    @Override
    public Optional<InputStream> open(String key) {
        GetObjectRequest request =
                GetObjectRequest.builder().bucket(bucket).key(key).build();
        try {
            return Optional.of(client.getObject(request));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (SdkException e) {
            throw new ImageStorageException("r2 post image get failed. bucket=" + bucket + " key=" + key, e);
        }
    }

    @Override
    public void delete(String key) {
        DeleteObjectRequest request =
                DeleteObjectRequest.builder().bucket(bucket).key(key).build();
        try {
            client.deleteObject(request);
        } catch (SdkException e) {
            throw new ImageStorageException("r2 post image delete failed. bucket=" + bucket + " key=" + key, e);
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
