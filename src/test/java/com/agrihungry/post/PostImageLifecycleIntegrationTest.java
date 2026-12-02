package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.post.domain.PostPatchCommand;
import com.agrihungry.post.service.PostCommandService;
import com.agrihungry.post.service.PostImageMaintenance;
import com.agrihungry.post.service.PostImageService;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 게시글 이미지 수명주기(P-3·P-9·P-4·P-5 첨부·읽기 경로·만료·삭제 대기열, D11)를 실제 MySQL·Redis로 검증한다. 비공개 버킷은 메모리 가짜 저장소이며 클라우드에 접속하지
 * 않는다. 스케줄러는 꺼 두고 {@link PostImageMaintenance}를 직접 호출한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    MutableClockConfig.class,
    PostImageLifecycleIntegrationTest.StorageConfig.class
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.post-image.public-base-url=https://api.example.test",
            "app.community.image-base-url=https://img.example.test"
        })
class PostImageLifecycleIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String IMAGES = "/api/v1/post-images";
    private static final String POSTS = "/api/v1/posts";
    private static final String API = "https://api.example.test";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 4, 5};

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        RecordingPostImageStorage recordingPostImageStorage() {
            return new RecordingPostImageStorage();
        }
    }

    /** 비공개 버킷 가짜. 업로드 직후 훅·실패를 주입할 수 있다. */
    static class RecordingPostImageStorage implements PostImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final Map<String, String> contentTypes = new ConcurrentHashMap<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();
        volatile Runnable afterPut = () -> {};
        volatile boolean failPut;
        volatile boolean failDelete;

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            if (failPut) {
                throw new ImageStorageException("injected put failure");
            }
            objects.put(key, bytes.clone());
            contentTypes.put(key, contentType);
            afterPut.run();
        }

        @Override
        public Optional<InputStream> open(String key) {
            byte[] bytes = objects.get(key);
            return bytes == null ? Optional.empty() : Optional.of(new ByteArrayInputStream(bytes));
        }

        @Override
        public void delete(String key) {
            if (failDelete) {
                throw new ImageStorageException("injected delete failure");
            }
            deleted.add(key);
            objects.remove(key);
            contentTypes.remove(key);
        }

        void reset() {
            objects.clear();
            contentTypes.clear();
            deleted.clear();
            afterPut = () -> {};
            failPut = false;
            failDelete = false;
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    @Autowired
    private RecordingPostImageStorage storage;

    @Autowired
    private PostImageMaintenance maintenance;

    @Autowired
    private PostImageService postImages;

    @Autowired
    private PostCommandService commands;

    @Autowired
    private TransactionTemplate tx;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);

    private long alice;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        clock.reset();
        storage.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        alice = member("alice@example.com", "alice1");
        member("bob@example.com", "bob222");
        aliceToken = login("alice@example.com");
        bobToken = login("bob@example.com");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "post_image_cleanup",
                "notification",
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
                "post_image",
                "post",
                "follow",
                "member_signup_consent",
                "social_account",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    // ------------------------------------------------------------------ P-3

    @Test
    @DisplayName(
            "P-3: 201 {imageId,url,expiresAt}+Location(미리보기), 소유자·24h 만료 임시 행, 판정한 Content-Type으로 저장, 업로드 예약은 소비된다")
    void uploadCreatesTemporaryImage() throws Exception {
        var response = upload(aliceToken, PNG)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andReturn()
                .getResponse();
        String body = response.getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.imageId")).longValue();
        String url = JsonPath.read(body, "$.url");
        assertThat(url).isEqualTo(API + IMAGES + "/" + id + "/preview");
        assertThat(response.getHeader("Location")).isEqualTo(url);
        assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("imageId", "url", "expiresAt");
        OffsetDateTime expiresAt = OffsetDateTime.parse(JsonPath.read(body, "$.expiresAt"));
        assertThat(expiresAt.getOffset().getTotalSeconds()).isEqualTo(9 * 3600);
        assertThat(Duration.between(clock.instant(), expiresAt.toInstant()).abs())
                .isLessThan(Duration.ofHours(24).plusSeconds(1))
                .isGreaterThan(Duration.ofHours(24).minusSeconds(1));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM post_image WHERE id = ?", id);
        assertThat(row.get("post_id")).isNull();
        assertThat(row.get("position")).isNull();
        assertThat(((Number) row.get("member_id")).longValue()).isEqualTo(alice);
        assertThat(row.get("storage")).isEqualTo("PRIVATE");
        assertThat(row.get("content_type")).isEqualTo("image/png");
        assertThat(((Number) row.get("byte_size")).intValue()).isEqualTo(PNG.length);
        String key = (String) row.get("object_key");
        assertThat(key).matches("post-images/[0-9a-f-]{36}\\.png");
        assertThat(storage.objects.get(key)).isEqualTo(PNG);
        assertThat(storage.contentTypes.get(key)).isEqualTo("image/png");
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("P-3: 잘못된 파일 400 INVALID_IMAGE, 인증 없음 401이며 저장소·DB를 건드리지 않는다")
    void uploadRejections() throws Exception {
        upload(aliceToken, new byte[] {'G', 'I', 'F', '8', '9', 'a'})
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
        mockMvc.perform(multipart(HttpMethod.POST, IMAGES).file(file(PNG))).andExpect(status().isUnauthorized());
        assertThat(storage.objects).isEmpty();
        assertThat(count("post_image")).isZero();
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("P-3: 저장소 실패는 503이며 행은 없고, 남은 예약은 즉시 처리 가능해져 작업자가 정리한다")
    void uploadStorageFailureLeavesDueReservation() throws Exception {
        storage.failPut = true;
        upload(aliceToken, PNG)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IMAGE_STORAGE_UNAVAILABLE"));
        assertThat(count("post_image")).isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT reason FROM post_image_cleanup WHERE next_attempt_at <= ?", String.class, now()))
                .isEqualTo("UPLOAD_PENDING");

        storage.failPut = false;
        assertThat(maintenance.processCleanup(10)).isEqualTo(1);
        assertThat(storage.deleted).hasSize(1).allMatch(k -> k.startsWith("post-images/"));
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("P-3: 업로드가 예약 지연보다 오래 걸려 작업자가 예약을 먼저 가져가면 503이고 참조 행을 만들지 않는다(객체는 작업자가 지움)")
    void uploadReservationClaimedByCleanup() throws Exception {
        storage.afterPut = () -> {
            clock.advance(Duration.ofHours(2));
            maintenance.processCleanup(10);
        };
        upload(aliceToken, PNG)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IMAGE_STORAGE_UNAVAILABLE"));
        assertThat(count("post_image")).isZero();
        assertThat(storage.objects).isEmpty();
        assertThat(storage.deleted).hasSize(1);
    }

    // ------------------------------------------------------------------ 미리보기

    @Test
    @DisplayName("미리보기: 업로더만 200(바이트·형식·nosniff·no-store), 다른 회원 404, 비인증 401, 만료 후 404")
    void preview() throws Exception {
        long id = uploadId(aliceToken, JPEG);

        mockMvc.perform(get(IMAGES + "/" + id + "/preview").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Content-Length", String.valueOf(JPEG.length)))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(JPEG));
        mockMvc.perform(get(IMAGES + "/" + id + "/preview").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        mockMvc.perform(get(IMAGES + "/" + id + "/preview")).andExpect(status().isUnauthorized());
        // 임시 업로드는 공개 읽기 경로로 볼 수 없다.
        mockMvc.perform(get(IMAGES + "/" + id + "/content")).andExpect(status().isNotFound());

        clock.advance(Duration.ofHours(24));
        String fresh = login("alice@example.com");
        mockMvc.perform(get(IMAGES + "/" + id + "/preview").header("Authorization", "Bearer " + fresh))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ P-4 첨부·공개 읽기

    @Test
    @DisplayName("P-4: 본인 임시 업로드를 요청 순서대로 같은 id로 첨부하고, 공개 읽기는 살아 있는 글만 200(ETag 재검증 304), 삭제된 글은 404이며 행·객체는 유지된다")
    void createAttachesAndPublicRead() throws Exception {
        long a = uploadId(aliceToken, PNG);
        long b = uploadId(aliceToken, JPEG);

        String body = send(post(POSTS), aliceToken, postJson(b, a))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.images[*].imageId", contains((int) b, (int) a)))
                .andExpect(jsonPath("$.images[0].url").value(API + IMAGES + "/" + b + "/content"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long postId = ((Number) JsonPath.read(body, "$.postId")).longValue();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post_image WHERE post_id = ? AND expires_at IS NULL",
                        Integer.class,
                        postId))
                .isEqualTo(2);
        mockMvc.perform(get(POSTS))
                .andExpect(jsonPath("$.content[0].thumbnailUrl").value(API + IMAGES + "/" + b + "/content"));

        mockMvc.perform(get(IMAGES + "/" + a + "/content"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", "public, no-cache"))
                .andExpect(header().string("ETag", "\"pi-" + a + "\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(PNG));
        mockMvc.perform(get(IMAGES + "/" + a + "/content").header("If-None-Match", "\"pi-" + a + "\""))
                .andExpect(status().isNotModified());
        // 업로더 본인이라도 첨부 후에는 P-9로 지울 수 없다.
        mockMvc.perform(delete(IMAGES + "/" + a).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IMAGE_ALREADY_ATTACHED"));

        send(delete(POSTS + "/" + postId), aliceToken, null).andExpect(status().isNoContent());
        mockMvc.perform(get(IMAGES + "/" + a + "/content")).andExpect(status().isNotFound());
        mockMvc.perform(get(IMAGES + "/" + a + "/content").header("If-None-Match", "\"pi-" + a + "\""))
                .andExpect(status().isNotFound());
        assertThat(count("post_image")).isEqualTo(2);
        assertThat(storage.objects).hasSize(2);
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("P-4: 다른 회원의 임시 업로드·만료된 업로드·없는 ID는 404 IMAGE_NOT_FOUND이고 글은 만들어지지 않으며 이미지는 임시 상태로 남는다")
    void createRejectsForeignAndExpired() throws Exception {
        long bobs = uploadId(bobToken, PNG);
        long mine = uploadId(aliceToken, PNG);

        send(post(POSTS), aliceToken, postJson(mine, bobs))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        send(post(POSTS), aliceToken, postJson(999_999L)).andExpect(status().isNotFound());
        assertThat(count("post")).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_image WHERE post_id IS NULL", Integer.class))
                .isEqualTo(2);

        clock.advance(Duration.ofHours(24));
        String fresh = login("alice@example.com");
        send(post(POSTS), fresh, postJson(mine))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        assertThat(count("post")).isZero();
    }

    // ------------------------------------------------------------------ P-5

    @Test
    @DisplayName("P-5: 기존 첨부 순서 유지·재배치와 새 첨부를 한 번에, 빠진 첨부는 해제되어 삭제 대기열에 들어가고 작업자가 객체를 지운다")
    void updateRetainsReordersAttachesAndDetaches() throws Exception {
        long a = uploadId(aliceToken, PNG);
        long b = uploadId(aliceToken, JPEG);
        long postId = createPost(aliceToken, a, b);
        long c = uploadId(aliceToken, PNG);
        String keyA = key(a);
        String keyB = key(b);

        send(patch(POSTS + "/" + postId), aliceToken, "{\"imageIds\":[" + b + "," + c + "," + a + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images[*].imageId", contains((int) b, (int) c, (int) a)))
                .andExpect(jsonPath("$.edited").value(true));
        assertThat(positions(postId)).containsExactly(Map.entry(b, 1), Map.entry(c, 2), Map.entry(a, 3));
        assertThat(key(a)).isEqualTo(keyA); // 재배치해도 id·객체 키 유지

        send(patch(POSTS + "/" + postId), aliceToken, "{\"imageIds\":[" + c + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images[*].imageId", contains((int) c)));
        assertThat(jdbc.queryForList(
                        "SELECT object_key FROM post_image_cleanup WHERE reason = 'DETACHED'", String.class))
                .containsExactlyInAnyOrder(keyA, keyB);
        mockMvc.perform(get(IMAGES + "/" + a + "/content")).andExpect(status().isNotFound());

        assertThat(maintenance.processCleanup(10)).isEqualTo(2);
        assertThat(storage.deleted).containsExactlyInAnyOrder(keyA, keyB);
        assertThat(storage.objects).containsOnlyKeys(key(c));
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("P-5: 다른 회원의 임시 업로드는 404이고 같은 요청의 다른 변경·기존 첨부는 그대로다. 6장은 400")
    void updateRejectsForeignAtomically() throws Exception {
        long a = uploadId(aliceToken, PNG);
        long postId = createPost(aliceToken, a);
        long bobs = uploadId(bobToken, PNG);

        send(patch(POSTS + "/" + postId), aliceToken, "{\"title\":\"바뀜\",\"imageIds\":[" + a + "," + bobs + "]}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT title FROM post WHERE id = ?", String.class, postId))
                .isEqualTo("제목");
        assertThat(positions(postId)).containsExactly(Map.entry(a, 1));
        assertThat(jdbc.queryForObject("SELECT post_id FROM post_image WHERE id = ?", Long.class, bobs))
                .isNull();

        send(patch(POSTS + "/" + postId), aliceToken, "{\"imageIds\":[1,2,3,4,5,6]}")
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ P-9

    @Test
    @DisplayName("P-9: 업로더만 204(행 삭제·CANCELLED 예약 → 작업자가 객체 삭제). 다른 회원·없는 ID·이미 취소한 ID는 404")
    void cancel() throws Exception {
        long id = uploadId(aliceToken, PNG);
        String key = key(id);

        mockMvc.perform(delete(IMAGES + "/" + id).header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        mockMvc.perform(delete(IMAGES + "/" + id)).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(IMAGES + "/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(IMAGES + "/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(IMAGES + "/999999").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNotFound());

        assertThat(count("post_image")).isZero();
        assertThat(jdbc.queryForObject("SELECT reason FROM post_image_cleanup WHERE object_key = ?", String.class, key))
                .isEqualTo("CANCELLED");
        assertThat(maintenance.processCleanup(10)).isEqualTo(1);
        assertThat(storage.objects).isEmpty();
        // 취소한 ID는 첨부할 수 없다.
        send(post(POSTS), aliceToken, postJson(id)).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ 만료·작업자

    @Test
    @DisplayName("만료: 24시간이 지난 임시 업로드는 행 삭제 + EXPIRED 예약이며 이후 첨부는 404. 첨부된 이미지는 만료되지 않는다")
    void expiry() throws Exception {
        long temp = uploadId(aliceToken, PNG);
        long attached = uploadId(aliceToken, JPEG);
        createPost(aliceToken, attached);

        clock.advance(Duration.ofHours(23));
        assertThat(maintenance.expireTemporary(10)).isZero();
        clock.advance(Duration.ofHours(1));
        assertThat(maintenance.expireTemporary(10)).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT id FROM post_image", Long.class)).containsExactly(attached);
        assertThat(jdbc.queryForObject("SELECT reason FROM post_image_cleanup", String.class))
                .isEqualTo("EXPIRED");
        assertThat(maintenance.processCleanup(10)).isEqualTo(1);
        assertThat(storage.objects).containsOnlyKeys(key(attached));

        String fresh = login("alice@example.com");
        send(post(POSTS), fresh, postJson(temp)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("만료 경계: 만료 1µs 전에는 첨부(P-4)·취소(P-9)가 성공하고, 만료 시각 정각에는 둘 다 404다")
    void expiryBoundary() throws Exception {
        long a = uploadId(aliceToken, PNG);
        long b = uploadId(aliceToken, PNG);
        long c = uploadId(aliceToken, PNG);

        clock.advance(Duration.ofHours(24).minusNanos(1_000));
        String token = login("alice@example.com");
        send(post(POSTS), token, postJson(a)).andExpect(status().isCreated());
        mockMvc.perform(delete(IMAGES + "/" + b).header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        clock.advance(Duration.ofNanos(1_000));
        send(post(POSTS), token, postJson(c))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
        mockMvc.perform(delete(IMAGES + "/" + c).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT post_id IS NULL FROM post_image WHERE id = ?", Boolean.class, c))
                .isTrue();
    }

    @Test
    @DisplayName("잠금 대기 중 만료: 다른 트랜잭션이 임시 행을 잡고 있는 동안 만료 시각이 지나면, 잠금을 얻은 뒤의 시각으로 판정해 첨부·취소 모두 404다")
    void expiryIsJudgedAfterAcquiringRowLock() throws Exception {
        long attachTarget = uploadId(aliceToken, PNG);
        long cancelTarget = uploadId(aliceToken, PNG);
        long postId = createPost(aliceToken);
        clock.advance(Duration.ofHours(24).minusSeconds(1));

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(status -> {
                jdbc.queryForList(
                        "SELECT id FROM post_image WHERE id IN (?, ?) FOR UPDATE",
                        Long.class,
                        attachTarget,
                        cancelTarget);
                locked.countDown();
                await(release);
            }));
            await(locked);

            Future<ErrorCode> attach = pool.submit(() -> codeOf(() -> commands.update(
                    alice, postId, new PostPatchCommand(null, null, null, false, null, List.of(attachTarget)))));
            Future<ErrorCode> cancel = pool.submit(() -> codeOf(() -> postImages.cancel(alice, cancelTarget)));
            Thread.sleep(500);
            assertThat(attach.isDone()).as("첨부는 이미지 행 잠금을 기다려야 한다").isFalse();
            assertThat(cancel.isDone()).as("취소는 이미지 행 잠금을 기다려야 한다").isFalse();

            clock.advance(Duration.ofSeconds(2)); // 대기 중 만료 시각이 지난다
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);

            assertThat(attach.get(30, TimeUnit.SECONDS)).isEqualTo(ErrorCode.IMAGE_NOT_FOUND);
            assertThat(cancel.get(30, TimeUnit.SECONDS)).isEqualTo(ErrorCode.IMAGE_NOT_FOUND);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post_image WHERE id IN (?, ?) AND post_id IS NULL",
                        Integer.class,
                        attachTarget,
                        cancelTarget))
                .isEqualTo(2);
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("작업자: 참조 중인 객체 키의 삭제 항목은 객체를 지우지 않고 버린다(커밋 결과가 불확실했던 경우 대비)")
    void cleanupNeverDeletesReferencedObject() throws Exception {
        long a = uploadId(aliceToken, PNG);
        createPost(aliceToken, a);
        String key = key(a);
        jdbc.update(
                "INSERT INTO post_image_cleanup (object_key, reason, attempts, next_attempt_at, created_at)"
                        + " VALUES (?, 'DETACHED', 0, ?, ?)",
                key,
                now(),
                now());

        assertThat(maintenance.processCleanup(10)).isZero();
        assertThat(storage.deleted).isEmpty();
        assertThat(storage.objects).containsKey(key);
        assertThat(count("post_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("작업자: 저장소 삭제 실패는 시도 횟수·오류 종류를 남기고 백오프 뒤 다시 시도한다(멱등)")
    void cleanupRetriesWithBackoff() throws Exception {
        long id = uploadId(aliceToken, PNG);
        mockMvc.perform(delete(IMAGES + "/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        storage.failDelete = true;

        assertThat(maintenance.processCleanup(10)).isZero();
        Map<String, Object> row =
                jdbc.queryForMap("SELECT attempts, last_error, next_attempt_at FROM post_image_cleanup");
        assertThat(((Number) row.get("attempts")).intValue()).isEqualTo(1);
        assertThat(row.get("last_error")).isEqualTo("ImageStorageException");
        assertThat(maintenance.processCleanup(10)).isZero(); // 백오프 중에는 다시 가져가지 않는다

        storage.failDelete = false;
        clock.advance(Duration.ofMinutes(3));
        assertThat(maintenance.processCleanup(10)).isEqualTo(1);
        assertThat(count("post_image_cleanup")).isZero();
        assertThat(storage.objects).isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    private static ErrorCode codeOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private ResultActions upload(String token, byte[] bytes) throws Exception {
        return mockMvc.perform(
                multipart(HttpMethod.POST, IMAGES).file(file(bytes)).header("Authorization", "Bearer " + token));
    }

    private long uploadId(String token, byte[] bytes) throws Exception {
        String body = upload(token, bytes)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return ((Number) JsonPath.read(body, "$.imageId")).longValue();
    }

    private long createPost(String token, long... imageIds) throws Exception {
        String body = send(post(POSTS), token, postJson(imageIds))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return ((Number) JsonPath.read(body, "$.postId")).longValue();
    }

    private static String postJson(long... imageIds) {
        StringBuilder ids = new StringBuilder();
        for (long id : imageIds) {
            ids.append(ids.isEmpty() ? "" : ",").append(id);
        }
        return "{\"category\":\"FREE\",\"title\":\"제목\",\"content\":\"내용\",\"imageIds\":[" + ids + "]}";
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, String json) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mockMvc.perform(request);
    }

    private static MockMultipartFile file(byte[] bytes) {
        return new MockMultipartFile("file", "a.bin", "application/octet-stream", bytes);
    }

    private String key(long imageId) {
        return jdbc.queryForObject("SELECT object_key FROM post_image WHERE id = ?", String.class, imageId);
    }

    private List<Map.Entry<Long, Integer>> positions(long postId) {
        return jdbc.query(
                "SELECT id, position FROM post_image WHERE post_id = ? ORDER BY position",
                (rs, i) -> Map.entry(rs.getLong("id"), rs.getInt("position")),
                postId);
    }

    private int count(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return n == null ? 0 : n;
    }

    /**
     * 서비스와 같은 마이크로초 절단 시각. 나노초를 남기면 MySQL DATETIME(6)이 반올림해 저장값이 서비스의 {@code now}보다 1µs 늦어질 수 있다(시계 시작값에 따라
     * 간헐 실패).
     */
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
    }

    private String login(String email) throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private long member(String email, String nickname) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("withdrawn_at", null);
        row.put("created_at", base);
        row.put("updated_at", base);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }
}
