package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.image.storage.ImageStorage;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-36(W22) 독립 인수 교차 검증 — PR #19(SCRUM-32) 병합 후 프로필 이미지가 프로필 읽기 경로에 어떻게 노출되는지 본다. 팀 {@code
 * ProfileImageApiIntegrationTest}는 M-3·M-4 자체와 M-1 반영을 검증한다. 이 클래스는 그와 겹치지 않게 <b>다른 조회자·다른 읽기 경로</b>만 본다.
 *
 * <ul>
 *   <li>실제 M-3 응답 URL이 M-1, M-7(게스트·다른 회원), M-8·M-9 작성자 요약에 같은 값으로 보이고 객체 키 컬럼({@code profile_image_key})은 어떤
 *       응답에도 필드로 나가지 않는다. M-1·M-7 키 집합은 PR #19 전과 같다
 *   <li>M-3·M-4는 네 통계를 바꾸지 않는다. M-4 뒤 모든 경로가 {@code null}
 *   <li>탈퇴 회원은 이미지 키·URL이 남아 있어도 작성자 요약에서 {@code profileImageUrl:null}, M-7은 404(API v2 §2 탈퇴 처리)
 * </ul>
 *
 * 저장소는 메모리 가짜이며 클라우드·자격 증명은 쓰지 않는다. 탈퇴는 M-6 미구현(W13)이라 상태 컬럼 변경으로 모사한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageExposureCrossCheckIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties = "app.community.image-base-url=https://img.example.test/")
class ProfileImageExposureCrossCheckIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String IMAGE_PATH = "/api/v1/members/me/profile-image";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final List<String> PUBLIC_KEYS = List.of(
            "memberId",
            "nickname",
            "bio",
            "profileImageUrl",
            "postCount",
            "receivedLikeCount",
            "followingCount",
            "followerCount",
            "joinedAt",
            "isMe",
            "isFollowing");
    private static final List<String> OWNER_KEYS = List.of(
            "memberId",
            "nickname",
            "bio",
            "profileImageUrl",
            "postCount",
            "receivedLikeCount",
            "followingCount",
            "followerCount",
            "email",
            "socialProviders",
            "hasPassword",
            "role",
            "createdAt",
            "tier");

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        MemoryImageStorage memoryImageStorage() {
            return new MemoryImageStorage();
        }
    }

    static class MemoryImageStorage implements ImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            objects.put(key, bytes.clone());
        }

        @Override
        public Optional<StoredObject> open(String key) {
            return Optional.ofNullable(objects.get(key))
                    .map(bytes -> new StoredObject(new ByteArrayInputStream(bytes), bytes.length));
        }

        @Override
        public void delete(String key) {
            objects.remove(key);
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
    private MemoryImageStorage storage;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);

    private long alice;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        storage.objects.clear();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        alice = member("pi-alice@example.com", "pialice");
        member("pi-bob@example.com", "pibob1");
        aliceToken = login("pi-alice@example.com");
        bobToken = login("pi-bob@example.com");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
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

    @Test
    @DisplayName("M-3 URL이 M-1·M-7(게스트·회원)·M-8·M-9 작성자 요약에 같게 보이고 키는 노출되지 않으며, 통계는 그대로이고 M-4 뒤 모두 null이다")
    void uploadAndDetach_sameUrlOnEveryProfileReadPath() throws Exception {
        long p = writePost(alice, base);
        send(post("/api/v1/posts/" + p + "/likes"), bobToken).andExpect(status().isCreated());
        Map<String, Object> statsBefore = stats(body(fetch("/api/v1/members/me", aliceToken)));

        String uploaded = body(send(upload(), aliceToken).andExpect(status().isOk()));
        String url = JsonPath.read(uploaded, "$.profileImageUrl");
        assertThat(url).startsWith("https://img.example.test/profile-images/" + alice + "/");
        String key = jdbc.queryForObject("SELECT profile_image_key FROM member WHERE id = ?", String.class, alice);
        assertThat(key).isNotNull();

        String mine = body(fetch("/api/v1/members/me", aliceToken).andExpect(status().isOk()));
        String guest = body(fetch("/api/v1/members/" + alice, null).andExpect(status().isOk()));
        String viewer = body(fetch("/api/v1/members/" + alice, bobToken).andExpect(status().isOk()));
        String posts = body(fetch("/api/v1/members/" + alice + "/posts", null).andExpect(status().isOk()));
        String liked = body(fetch("/api/v1/members/me/liked-posts", bobToken).andExpect(status().isOk()));

        assertThat(JsonPath.<Map<String, Object>>read(mine, "$")).containsOnlyKeys(OWNER_KEYS);
        assertThat(JsonPath.<Map<String, Object>>read(guest, "$")).containsOnlyKeys(PUBLIC_KEYS);
        assertThat(JsonPath.<Map<String, Object>>read(viewer, "$")).containsOnlyKeys(PUBLIC_KEYS);
        for (String json : List.of(mine, guest, viewer)) {
            assertThat((String) JsonPath.read(json, "$.profileImageUrl")).isEqualTo(url);
        }
        assertThat((String) JsonPath.read(posts, "$.content[0].author.profileImageUrl"))
                .isEqualTo(url);
        assertThat((String) JsonPath.read(liked, "$.content[0].author.profileImageUrl"))
                .isEqualTo(url);
        for (String json : List.of(uploaded, mine, guest, viewer, posts, liked)) {
            assertThat(json).doesNotContain("profileImageKey").doesNotContain("\"" + key + "\"");
        }
        assertThat(stats(mine)).isEqualTo(statsBefore);
        assertThat(stats(viewer)).isEqualTo(statsBefore);

        send(delete(IMAGE_PATH), aliceToken).andExpect(status().isNoContent());

        mine = body(fetch("/api/v1/members/me", aliceToken).andExpect(status().isOk()));
        guest = body(fetch("/api/v1/members/" + alice, null).andExpect(status().isOk()));
        posts = body(fetch("/api/v1/members/" + alice + "/posts", null).andExpect(status().isOk()));
        liked = body(fetch("/api/v1/members/me/liked-posts", bobToken).andExpect(status().isOk()));
        for (String json : List.of(mine, guest)) {
            assertThat((Object) JsonPath.read(json, "$.profileImageUrl")).isNull();
        }
        assertThat((Object) JsonPath.read(posts, "$.content[0].author.profileImageUrl"))
                .isNull();
        assertThat((Object) JsonPath.read(liked, "$.content[0].author.profileImageUrl"))
                .isNull();
        assertThat(stats(mine)).isEqualTo(statsBefore);
    }

    @Test
    @DisplayName("탈퇴 회원은 이미지가 남아 있어도 작성자 요약에서 profileImageUrl이 null이고 M-7은 404다")
    void withdrawnAuthor_imageHiddenAndProfileNotFound() throws Exception {
        long p = writePost(alice, base);
        send(post("/api/v1/posts/" + p + "/likes"), bobToken).andExpect(status().isCreated());
        send(upload(), aliceToken).andExpect(status().isOk());

        // M-6(W13) 미구현: 탈퇴 상태만 모사한다. 이미지 연결 해제는 M-6 몫이므로 키·URL을 일부러 남긴다.
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base, alice);

        fetch("/api/v1/members/" + alice, bobToken).andExpect(status().isNotFound());
        String liked = body(fetch("/api/v1/members/me/liked-posts", bobToken).andExpect(status().isOk()));
        assertThat((Boolean) JsonPath.read(liked, "$.content[0].author.withdrawn"))
                .isTrue();
        assertThat((Object) JsonPath.read(liked, "$.content[0].author.profileImageUrl"))
                .isNull();
        assertThat((Object) JsonPath.read(liked, "$.content[0].author.memberId"))
                .isNull();
    }

    private static Map<String, Object> stats(String json) {
        Map<String, Object> body = JsonPath.read(json, "$");
        Map<String, Object> stats = new HashMap<>();
        for (String k : List.of("postCount", "receivedLikeCount", "followingCount", "followerCount")) {
            stats.put(k, body.get(k));
        }
        return stats;
    }

    private AbstractMockHttpServletRequestBuilder<?> upload() {
        return multipart(HttpMethod.PUT, IMAGE_PATH)
                .file(new MockMultipartFile("file", "a.png", MediaType.IMAGE_PNG_VALUE, PNG));
    }

    private ResultActions fetch(String url, String token) throws Exception {
        return send(get(url), token);
    }

    private ResultActions send(AbstractMockHttpServletRequestBuilder<?> request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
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
        row.put("created_at", base);
        row.put("updated_at", base);
        return insert("member", row);
    }

    private long writePost(long memberId, LocalDateTime createdAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("member_id", memberId);
        row.put("category", "FREE");
        row.put("title", "제목");
        row.put("content", "본문");
        row.put("created_at", createdAt);
        row.put("updated_at", createdAt);
        return insert("post", row);
    }

    private long insert(String table, Map<String, Object> row) {
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
