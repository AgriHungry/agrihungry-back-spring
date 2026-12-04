package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.member.service.ProfileImageCleanup;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 프로필 이미지 교체·해제(M-3·M-4)를 실제 MySQL·Redis로 검증한다. 저장소는 실제 R2 대신 메모리 기록용 가짜({@link RecordingImageStorage})를 쓴다.
 * 클라우드·자격 증명은 사용하지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties = "app.community.image-base-url=https://img.example.test/")
class ProfileImageApiIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String PATH = "/api/v1/members/me/profile-image";
    private static final String BASE = "https://img.example.test/";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 4, 5};
    private static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 0, 0};

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        RecordingImageStorage recordingImageStorage() {
            return new RecordingImageStorage();
        }
    }

    /** 메모리 저장소. 업로드 직후 훅·삭제 실패를 주입할 수 있다. */
    static class RecordingImageStorage implements ImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final Map<String, String> contentTypes = new ConcurrentHashMap<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();
        volatile Runnable afterPut = () -> {};
        volatile boolean failPut;
        volatile boolean failDelete;
        volatile boolean unconfigured;
        volatile Runnable beforeDelete = () -> {};

        @Override
        public boolean configured() {
            return !unconfigured;
        }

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
        public Optional<StoredObject> open(String key) {
            return Optional.ofNullable(objects.get(key))
                    .map(bytes -> new StoredObject(new ByteArrayInputStream(bytes), bytes.length));
        }

        @Override
        public void delete(String key) {
            beforeDelete.run();
            if (failDelete || unconfigured) {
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
            unconfigured = false;
            beforeDelete = () -> {};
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
    private RecordingImageStorage storage;

    @Autowired
    private ProfileImageCleanup cleanup;

    @Autowired
    private TransactionTemplate tx;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);

    private long alice;
    private String aliceToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        storage.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        alice = member("alice@example.com", "alice1");
        member("bob@example.com", "bob222");
        aliceToken = login("alice@example.com");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "profile_image_cleanup",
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

    // ------------------------------------------------------------------ M-3

    @Test
    @DisplayName("M-3: 업로드하면 200 profileImageUrl, 저장소에는 판정한 Content-Type으로, DB에는 키·URL이 함께 저장되고 M-1에 보인다")
    void uploadStoresAndExposes() throws Exception {
        String body = upload(aliceToken, file(PNG, "image/jpeg", "me.jpg"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.profileImageUrl", startsWith(BASE + "profile-images/" + alice + "/")))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("profileImageUrl");
        String url = JsonPath.read(body, "$.profileImageUrl");

        String key = storedKey(alice);
        assertThat(key).matches("profile-images/" + alice + "/[0-9a-f-]{36}\\.png");
        assertThat(url).isEqualTo(BASE + key);
        assertThat(storage.objects).containsOnlyKeys(key);
        assertThat(storage.objects.get(key)).isEqualTo(PNG);
        assertThat(storage.contentTypes.get(key)).isEqualTo("image/png");
        assertThat(storedUrl(alice)).isEqualTo(url);

        mockMvc.perform(get("/api/v1/members/me").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(url));
    }

    @Test
    @DisplayName("M-3: 교체하면 새 키로 저장하고 커밋 뒤 이전 객체를 지운다(회원당 한 장)")
    void replaceDeletesPrevious() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String first = storedKey(alice);
        upload(aliceToken, file(JPEG, "image/jpeg", "b.jpg")).andExpect(status().isOk());
        String second = storedKey(alice);

        assertThat(second).isNotEqualTo(first).endsWith(".jpg");
        assertThat(storage.deleted).containsExactly(first);
        assertThat(storage.objects).containsOnlyKeys(second);
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("M-3: 이전 객체 삭제가 실패해도 200이며 삭제 기록이 남고, 저장소가 회복되면 처리 시각 뒤에 작업자가 지운다")
    void previousDeleteFailureStillSucceeds() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String first = storedKey(alice);
        storage.failDelete = true;

        upload(aliceToken, file(JPEG, "image/jpeg", "b.jpg")).andExpect(status().isOk());

        String second = storedKey(alice);
        assertThat(second).isNotEqualTo(first);
        assertThat(storage.objects).containsOnlyKeys(first, second);
        assertPending(first, 1);

        storage.failDelete = false;
        assertThat(cleanup.processDue(100)).as("재시도 시각 전에는 가져가지 않는다").isZero();
        assertThat(storage.objects).containsOnlyKeys(first, second);

        makeDue();
        assertThat(cleanup.processDue(100)).isEqualTo(1);
        assertThat(storage.objects).containsOnlyKeys(second);
        assertThat(storedKey(alice)).isEqualTo(second);
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("M-3: 서비스가 만들지 않은 기존 URL(키 없음)은 교체 시 저장소 삭제 대상이 아니다")
    void legacyUrlIsNotDeleted() throws Exception {
        jdbc.update("UPDATE member SET profile_image_url = 'https://legacy.example.test/a.png' WHERE id = ?", alice);

        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());

        assertThat(storage.deleted).isEmpty();
        assertThat(storedUrl(alice)).isEqualTo(BASE + storedKey(alice));
    }

    @Test
    @DisplayName("M-3: 허용하지 않는 형식·빈 파일·누락은 400 INVALID_IMAGE, 최대 바이트 초과는 413 IMAGE_TOO_LARGE이며 저장소·DB를 건드리지 않는다")
    void invalidFilesRejected() throws Exception {
        expectInvalidImage(upload(aliceToken, file(GIF, "image/png", "a.png")));
        expectInvalidImage(upload(aliceToken, file(new byte[0], "image/png", "a.png")));
        expectInvalidImage(mockMvc.perform(multipart(HttpMethod.PUT, PATH)
                .file(new MockMultipartFile("other", "a.png", "image/png", PNG))
                .header("Authorization", "Bearer " + aliceToken)));
        byte[] oversized = Arrays.copyOf(PNG, 20_000_001);
        upload(aliceToken, file(oversized, "image/png", "big.png"))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("IMAGE_TOO_LARGE"));

        assertThat(storage.objects).isEmpty();
        assertThat(storedKey(alice)).isNull();
        assertThat(storedUrl(alice)).isNull();
    }

    @Test
    @DisplayName("M-3: 저장소 쓰기 실패는 503 IMAGE_STORAGE_UNAVAILABLE이며 DB와 기존 이미지를 유지한다")
    void storageWriteFailure() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String first = storedKey(alice);
        String firstUrl = storedUrl(alice);
        storage.failPut = true;

        upload(aliceToken, file(JPEG, "image/jpeg", "b.jpg"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IMAGE_STORAGE_UNAVAILABLE"));

        assertThat(storedKey(alice)).isEqualTo(first);
        assertThat(storedUrl(alice)).isEqualTo(firstUrl);
        assertThat(storage.objects).containsOnlyKeys(first);
        assertThat(storage.deleted).isEmpty();
    }

    @Test
    @DisplayName("M-3: 최대 바이트(20,000,000)와 같은 파일은 허용한다")
    void exactMaxAccepted() throws Exception {
        upload(aliceToken, file(Arrays.copyOf(PNG, 20_000_000), "image/png", "max.png"))
                .andExpect(status().isOk());
        assertThat(storage.objects.get(storedKey(alice))).hasSize(20_000_000);
    }

    @Test
    @DisplayName("M-3: multipart가 아니면 415, 인증이 없으면 401이며 저장하지 않는다")
    void protocolAndAuthErrors() throws Exception {
        mockMvc.perform(multipart(HttpMethod.PUT, PATH).file(file(PNG, "image/png", "a.png")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(put(PATH)
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        assertThat(storage.objects).isEmpty();
    }

    @Test
    @DisplayName("M-3: 업로드 직후 탈퇴가 먼저 커밋되면 401이고 방금 올린 객체를 지운다(롤백 확정 시 보상 삭제)")
    void withdrawnDuringUploadCompensates() throws Exception {
        storage.afterPut = () -> jdbc.update(
                "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base.plusDays(1), alice);

        upload(aliceToken, file(PNG, "image/png", "a.png"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));

        assertThat(storage.objects).isEmpty();
        assertThat(storage.deleted).hasSize(1).allMatch(key -> key.startsWith("profile-images/" + alice + "/"));
        assertThat(storedKey(alice)).isNull();
    }

    // ------------------------------------------------------------------ M-4

    @Test
    @DisplayName("M-4: 해제하면 204, DB 키·URL이 비고 객체를 지운다. 다시 해제해도 204다")
    void detach() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        assertThat(storedKey(alice)).isNull();
        assertThat(storedUrl(alice)).isNull();
        assertThat(storage.deleted).containsExactly(key);
        assertThat(storage.objects).isEmpty();

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        assertThat(storage.deleted).containsExactly(key);
        mockMvc.perform(get("/api/v1/members/me").header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.profileImageUrl", nullValue()));
    }

    @Test
    @DisplayName("M-4: 커밋 뒤 저장소 삭제가 실패해도 204이고 DB는 해제되며, 실패가 이어지면 간격을 늘려 계속 재시도한다")
    void detachStorageFailureStillNoContent() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);
        storage.failDelete = true;

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        assertThat(storedKey(alice)).isNull();
        assertThat(storedUrl(alice)).isNull();
        assertThat(storage.objects).containsOnlyKeys(key);
        assertPending(key, 1);

        makeDue();
        LocalDateTime before = kstNow();
        assertThat(cleanup.processDue(100)).isZero();
        assertPending(key, 2);
        assertThat(nextAttemptAt(key)).isAfterOrEqualTo(before.plusMinutes(4));

        storage.failDelete = false;
        makeDue();
        assertThat(cleanup.processDue(100)).isEqualTo(1);
        assertThat(storage.objects).isEmpty();
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("M-4: 키 없는 기존 URL은 지우되 저장소는 호출하지 않는다. 인증 없으면 401")
    void detachLegacyAndAuth() throws Exception {
        jdbc.update("UPDATE member SET profile_image_url = 'https://legacy.example.test/a.png' WHERE id = ?", alice);
        mockMvc.perform(delete(PATH)).andExpect(status().isUnauthorized());
        assertThat(storedUrl(alice)).isNotNull();

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        assertThat(storedUrl(alice)).isNull();
        assertThat(storage.deleted).isEmpty();
    }

    // ------------------------------------------------------------------ 삭제 기록·재시도

    @Test
    @DisplayName("삭제 기록: 저장소가 미설정이면 해제는 204이고 기록을 건드리지 않고 남기며, 설정된 뒤 지운다")
    void unconfiguredStorageKeepsRecord() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);
        storage.unconfigured = true;

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        assertThat(cleanup.processDue(100)).isZero();
        assertThat(cleanupRows())
                .singleElement()
                .satisfies(row -> assertThat(row)
                        .containsEntry("object_key", key)
                        .containsEntry("attempts", 0)
                        .containsEntry("last_error", null));

        storage.unconfigured = false;
        assertThat(cleanup.processDue(100)).isEqualTo(1);
        assertThat(storage.objects).isEmpty();
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("삭제 기록: 기록을 저장하지 못하면 해제·교체도 커밋되지 않고, 교체에서 올린 새 객체는 지운다")
    void recordFailureRollsBackUnlink() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);
        String url = storedUrl(alice);

        // 이 테스트 전용 컨테이너 DB에서 대기열 INSERT만 실패하게 한다.
        jdbc.execute("RENAME TABLE profile_image_cleanup TO profile_image_cleanup_hidden");
        try {
            mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                    .andExpect(status().isInternalServerError());
            upload(aliceToken, file(JPEG, "image/jpeg", "b.jpg")).andExpect(status().isInternalServerError());
        } finally {
            jdbc.execute("RENAME TABLE profile_image_cleanup_hidden TO profile_image_cleanup");
        }

        assertThat(storedKey(alice)).isEqualTo(key);
        assertThat(storedUrl(alice)).isEqualTo(url);
        assertThat(storage.objects).containsOnlyKeys(key);
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("삭제 작업자: 임대한 항목은 삭제가 진행되는 동안 다시 가져가지 않는다")
    void claimedRecordIsNotTakenTwice() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        List<Integer> nested = new CopyOnWriteArrayList<>();
        storage.beforeDelete = () -> nested.add(cleanup.processDue(100));

        mockMvc.perform(delete(PATH).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        assertThat(nested).containsExactly(0);
        assertThat(storage.deleted).hasSize(1);
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("삭제 작업자: 회원의 현재 이미지를 가리키는 기록은 객체를 지우지 않고 버린다")
    void currentImageIsNeverDeleted() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);
        tx.executeWithoutResult(status -> cleanup.schedule(alice, key));

        assertThat(cleanup.processDue(100)).isZero();

        assertThat(storage.objects).containsOnlyKeys(key);
        assertThat(storage.deleted).isEmpty();
        assertThat(cleanupRows()).isEmpty();
    }

    @Test
    @DisplayName("탈퇴 모사(M-6 미구현): 해제와 같은 트랜잭션의 삭제 기록은 롤백되면 없고, 커밋되면 탈퇴 상태에서도 작업자가 지운다")
    void withdrawalSimulationUsesSameRecord() throws Exception {
        upload(aliceToken, file(PNG, "image/png", "a.png")).andExpect(status().isOk());
        String key = storedKey(alice);

        tx.executeWithoutResult(status -> {
            unlinkAndWithdraw(alice, key);
            status.setRollbackOnly();
        });
        assertThat(storedKey(alice)).isEqualTo(key);
        assertThat(cleanupRows()).isEmpty();

        tx.executeWithoutResult(status -> unlinkAndWithdraw(alice, key));
        assertThat(storage.objects).containsOnlyKeys(key);
        assertThat(cleanup.processDue(100)).isEqualTo(1);
        assertThat(storage.objects).isEmpty();
        assertThat(cleanupRows()).isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    /** 실제 M-6이 아니다. 회원 행 잠금 → 이미지 해제·삭제 기록 → 탈퇴 상태 전환을 한 트랜잭션으로 흉내 낸다. */
    private void unlinkAndWithdraw(long memberId, String key) {
        jdbc.queryForObject("SELECT id FROM member WHERE id = ? FOR UPDATE", Long.class, memberId);
        cleanup.schedule(memberId, key);
        jdbc.update(
                "UPDATE member SET profile_image_key = NULL, profile_image_url = NULL, status = 'WITHDRAWN',"
                        + " withdrawn_at = ? WHERE id = ?",
                base.plusDays(1),
                memberId);
    }

    private List<Map<String, Object>> cleanupRows() {
        return jdbc.queryForList(
                "SELECT member_id, object_key, attempts, last_error FROM profile_image_cleanup ORDER BY id");
    }

    private void assertPending(String key, int attempts) {
        assertThat(cleanupRows())
                .singleElement()
                .satisfies(row -> assertThat(row)
                        .containsEntry("member_id", alice)
                        .containsEntry("object_key", key)
                        .containsEntry("attempts", attempts)
                        .containsEntry("last_error", "ImageStorageException"));
        assertThat(nextAttemptAt(key)).isAfter(kstNow());
    }

    private LocalDateTime nextAttemptAt(String key) {
        return jdbc.queryForObject(
                "SELECT next_attempt_at FROM profile_image_cleanup WHERE object_key = ?", LocalDateTime.class, key);
    }

    private void makeDue() {
        jdbc.update("UPDATE profile_image_cleanup SET next_attempt_at = ?", kstNow().minusSeconds(1));
    }

    private static LocalDateTime kstNow() {
        return LocalDateTime.now(JpaAuditingConfig.KST);
    }

    private void expectInvalidImage(ResultActions actions) throws Exception {
        actions.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
    }

    private ResultActions upload(String token, MockMultipartFile file) throws Exception {
        return mockMvc.perform(multipart(HttpMethod.PUT, PATH).file(file).header("Authorization", "Bearer " + token));
    }

    private static MockMultipartFile file(byte[] bytes, String contentType, String name) {
        return new MockMultipartFile("file", name, contentType, bytes);
    }

    private String storedKey(long memberId) {
        return jdbc.queryForObject("SELECT profile_image_key FROM member WHERE id = ?", String.class, memberId);
    }

    private String storedUrl(long memberId) {
        return jdbc.queryForObject("SELECT profile_image_url FROM member WHERE id = ?", String.class, memberId);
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
