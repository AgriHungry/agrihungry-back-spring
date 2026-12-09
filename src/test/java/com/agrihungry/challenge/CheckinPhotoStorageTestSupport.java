package com.agrihungry.challenge;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 인증 사진 저장소 선택({@code CheckinPhotoStorage}) 통합 테스트의 공용 부분. 게시글 이미지 저장소({@code PostImageStorage})는 만들지 않고(기본 설정 = 꺼짐) 이미지 저장소
 * ({@code ImageStorage})만 메모리 가짜로 바꾼다. 구성(앱 전달·공개 접두어)은 하위 클래스의 {@code @SpringBootTest} 속성이 정한다.
 */
abstract class CheckinPhotoStorageTestSupport {

    static final String PASSWORD = "correct-horse-1";
    static final Instant NOW = Instant.parse("2026-12-09T03:00:00Z"); // 2026-12-09 12:00 KST
    static final LocalDateTime BASE = LocalDateTime.of(2026, 12, 1, 9, 0);
    static final String API = "https://api.example.test";

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        RecordingImageStorage recordingImageStorage() {
            return new RecordingImageStorage();
        }
    }

    /** 프로필·대표 이미지 저장소({@code ImageStorage})의 메모리 가짜. */
    static class RecordingImageStorage implements ImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final Map<String, String> contentTypes = new ConcurrentHashMap<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();
        volatile boolean failDelete;

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            objects.put(key, bytes.clone());
            contentTypes.put(key, contentType);
        }

        @Override
        public Optional<StoredObject> open(String key) {
            return Optional.ofNullable(objects.get(key))
                    .map(bytes -> new StoredObject(new ByteArrayInputStream(bytes), bytes.length));
        }

        @Override
        public void delete(String key) {
            if (failDelete) {
                throw new ImageStorageException("injected delete failure");
            }
            deleted.add(key);
            objects.remove(key);
        }

        void reset() {
            objects.clear();
            contentTypes.clear();
            deleted.clear();
            failDelete = false;
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    MutableClock clock;

    @Autowired
    RecordingImageStorage images;

    long boss;
    long alice;
    long bob;
    String aliceToken;
    String bobToken;

    @BeforeEach
    void setUpBase() throws Exception {
        clean();
        images.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        clock.setTo(NOW);
        boss = member("boss@example.com", "boss11", "ADMIN");
        alice = member("alice@example.com", "alice1", "USER");
        bob = member("bob@example.com", "bob222", "USER");
        aliceToken = login("alice@example.com");
        bobToken = login("bob@example.com");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "challenge_image_cleanup",
                "challenge_checkin",
                "challenge_participation",
                "challenge",
                "notification",
                "post_image",
                "post",
                "follow",
                "member_signup_consent",
                "social_account",
                "profile_image_cleanup",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
        clock.reset();
    }

    ResultActions checkIn(String token, long challengeId, String memo, MockMultipartFile image) throws Exception {
        var builder = multipart(HttpMethod.POST, "/api/v1/challenges/" + challengeId + "/checkins");
        if (memo != null) {
            builder.param("memo", memo);
        }
        if (image != null) {
            builder.file(image);
        }
        builder.header("Authorization", "Bearer " + token);
        return mockMvc.perform(builder);
    }

    ResultActions patchCheckin(
            String token, long challengeId, long checkinId, Map<String, String> params, MockMultipartFile image)
            throws Exception {
        var builder = multipart(HttpMethod.PATCH, "/api/v1/challenges/" + challengeId + "/checkins/" + checkinId);
        params.forEach(builder::param);
        if (image != null) {
            builder.file(image);
        }
        builder.header("Authorization", "Bearer " + token);
        return mockMvc.perform(builder);
    }

    ResultActions deleteCheckin(String token, long challengeId, long checkinId) throws Exception {
        return mockMvc.perform(delete("/api/v1/challenges/" + challengeId + "/checkins/" + checkinId)
                .header("Authorization", "Bearer " + token));
    }

    ResultActions deleteChallenge(String token, long challengeId) throws Exception {
        return mockMvc.perform(delete("/api/v1/challenges/" + challengeId).header("Authorization", "Bearer " + token));
    }

    void join(String token, long challengeId) throws Exception {
        mockMvc.perform(put("/api/v1/challenges/" + challengeId + "/participation")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().is2xxSuccessful());
    }

    static MockMultipartFile file(byte[] bytes, String name) {
        return new MockMultipartFile("image", name, "application/octet-stream", bytes);
    }

    long checkinId(ResultActions actions) throws Exception {
        String body = actions.andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.checkinId")).longValue();
    }

    String storedPhotoKey(long checkinId) {
        return jdbc.queryForObject("SELECT image_key FROM challenge_checkin WHERE id = ?", String.class, checkinId);
    }

    String login(String email) throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    long member(String email, String nickname, String role) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", role);
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("withdrawn_at", null);
        row.put("created_at", BASE);
        row.put("updated_at", BASE);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }

    /** 오늘(2026-12-09)이 진행 중인 챌린지. */
    long insertOngoingChallenge() {
        Map<String, Object> row = new HashMap<>();
        row.put("type", "CHECKIN");
        row.put("title", "진행");
        row.put("description", "설명");
        row.put("start_date", LocalDate.of(2026, 12, 1));
        row.put("end_date", LocalDate.of(2026, 12, 31));
        row.put("goal_count", 5);
        row.put("created_by", boss);
        row.put("created_at", BASE);
        row.put("updated_at", BASE);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("challenge")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }
}
