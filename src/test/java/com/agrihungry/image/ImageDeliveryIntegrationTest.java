package com.agrihungry.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.AccessAuthenticator;
import com.agrihungry.auth.service.AccessAuthenticator.Outcome;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.member.domain.MemberRole;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 단일 비공개 버킷 + 앱 전달(SCRUM-32)의 공개 경계를 실제 MySQL 스키마·SQL로 검증한다. 버킷은 프로필·게시글 저장소가 함께 쓰는 메모리 지도이며 클라우드에 접속하지 않는다.
 * 인증 판정은 대체한다(토큰·세션 검증은 auth 통합 테스트의 몫). 컨트롤러의 {@code @PreAuthorize}와 소유자 판정은 실제 코드다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ImageDeliveryIntegrationTest.SingleBucketConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.image-delivery.base-url=https://api.example.test",
            "app.post-image.public-base-url=https://api.example.test",
            "app.community.image-base-url="
        })
class ImageDeliveryIntegrationTest {

    private static final String API = "https://api.example.test";
    private static final String OLD = "https://pub-0000.r2.example.test/";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 4, 5};

    /** 두 저장소 포트가 같은 객체 지도를 본다(단일 버킷). */
    static class SingleBucket implements PostImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            objects.put(key, bytes.clone());
        }

        @Override
        public Optional<InputStream> open(String key) {
            return Optional.ofNullable(objects.get(key)).map(ByteArrayInputStream::new);
        }

        @Override
        public void delete(String key) {
            objects.remove(key);
        }

        ImageStorage profileView() {
            SingleBucket bucket = this;
            return new ImageStorage() {
                @Override
                public void put(String key, byte[] bytes, String contentType) {
                    bucket.put(key, bytes, contentType);
                }

                @Override
                public Optional<StoredObject> open(String key) {
                    return Optional.ofNullable(bucket.objects.get(key))
                            .map(bytes -> new StoredObject(new ByteArrayInputStream(bytes), bytes.length));
                }

                @Override
                public void delete(String key) {
                    bucket.delete(key);
                }
            };
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SingleBucketConfig {
        @Bean
        @Primary
        SingleBucket singleBucket() {
            return new SingleBucket();
        }

        @Bean
        @Primary
        ImageStorage singleBucketProfileStorage(SingleBucket bucket) {
            return bucket.profileView();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SingleBucket bucket;

    @MockitoBean
    private AccessAuthenticator authenticator;

    private final LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);

    private long alice;
    private long bob;
    private String aliceFile;
    private String aliceKey;

    @BeforeEach
    void setUp() {
        clean();
        bucket.objects.clear();
        aliceFile = UUID.randomUUID() + ".png";
        alice = member("alice1");
        bob = member("bob222");
        aliceKey = "profile-images/" + alice + "/" + aliceFile;
        // 전환 전에 올린 이미지: 저장된 URL은 과거 공개 주소다.
        setProfileImage(alice, aliceKey, OLD + aliceKey);
        bucket.objects.put(aliceKey, PNG);
        signIn("alice-token", alice);
        signIn("bob-token", bob);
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

    @Test
    @DisplayName("모든 읽기 경로가 과거 공개 URL 대신 같은 앱 URL을 내리고, DB의 저장 URL은 바꾸지 않는다")
    void everyReadPathUsesAppUrl() throws Exception {
        String app = API + "/api/v1/profile-images/" + alice + "/" + aliceFile;
        long post = post(alice);
        long comment = insert("comment", Map.of("post_id", post, "member_id", alice, "content", "c"), true);
        insert("follow", Map.of("follower_id", alice, "following_id", bob), true);
        insert(
                "notification",
                Map.of(
                        "recipient_id",
                        bob,
                        "actor_id",
                        alice,
                        "type",
                        "COMMENT",
                        "source_type",
                        "COMMENT",
                        "source_id",
                        comment,
                        "post_id",
                        post,
                        "comment_id",
                        comment),
                true);

        fetch("/api/v1/members/me", "alice-token")
                .andExpect(jsonPath("$.profileImageUrl").value(app));
        fetch("/api/v1/members/" + alice, null)
                .andExpect(jsonPath("$.profileImageUrl").value(app));
        fetch("/api/v1/members?nickname=alice", "bob-token")
                .andExpect(jsonPath("$.content[0].profileImageUrl").value(app));
        fetch("/api/v1/members/" + bob + "/followers", null)
                .andExpect(jsonPath("$.content[0].profileImageUrl").value(app));
        fetch("/api/v1/posts", null)
                .andExpect(jsonPath("$.content[0].author.profileImageUrl").value(app));
        fetch("/api/v1/posts/" + post, null)
                .andExpect(jsonPath("$.author.profileImageUrl").value(app));
        fetch("/api/v1/posts/" + post + "/comments", null)
                .andExpect(jsonPath("$.content[0].author.profileImageUrl").value(app));
        fetch("/api/v1/notifications", "bob-token")
                .andExpect(jsonPath("$.content[0].actor.profileImageUrl").value(app));

        assertThat(jdbc.queryForObject("SELECT profile_image_url FROM member WHERE id = ?", String.class, alice))
                .isEqualTo(OLD + aliceKey);

        // 서비스 소유 키가 없는 외부 URL은 보존한다.
        setProfileImage(bob, null, "https://social.example.test/bob.png");
        fetch("/api/v1/members/" + bob, null)
                .andExpect(jsonPath("$.profileImageUrl").value("https://social.example.test/bob.png"));
    }

    @Test
    @DisplayName("프로필 이미지는 활성 회원의 현재 객체만 200이고, 교체·해제·탈퇴 뒤와 다른 회원 경로는 객체가 남아 있어도 404다")
    void profileDeliveryFollowsMemberState() throws Exception {
        String path = "/api/v1/profile-images/" + alice + "/" + aliceFile;
        fetch(path, null)
                .andExpect(status().isOk())
                .andExpect(content().bytes(PNG))
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Content-Length", String.valueOf(PNG.length)))
                .andExpect(header().string("Cache-Control", "public, no-cache"))
                .andExpect(header().string("ETag", "\"pf-" + aliceFile + "\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"));
        revalidate(path, "\"pf-" + aliceFile + "\"").andExpect(status().isNotModified());

        // 같은 파일명을 다른 회원 경로로, 또는 DB가 가리키지 않는 객체를 요청
        fetch("/api/v1/profile-images/" + bob + "/" + aliceFile, null).andExpect(status().isNotFound());
        String orphan = UUID.randomUUID() + ".png";
        bucket.objects.put("profile-images/" + alice + "/" + orphan, PNG);
        fetch("/api/v1/profile-images/" + alice + "/" + orphan, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));

        // 탈퇴: 객체와 키가 남아 있어도 닫힌다(재검증 요청 포함).
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", base.plusDays(1), alice);
        fetch(path, null).andExpect(status().isNotFound());
        revalidate(path, "\"pf-" + aliceFile + "\"").andExpect(status().isNotFound());
        jdbc.update("UPDATE member SET status = 'ACTIVE', withdrawn_at = NULL WHERE id = ?", alice);

        // M-3: 새 업로드의 URL은 앱 URL이며 바로 읽힌다. 이전 URL은 404.
        String uploaded = mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/members/me/profile-image")
                        .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .header("Authorization", "Bearer alice-token"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String url = JsonPath.read(uploaded, "$.profileImageUrl");
        assertThat(url).startsWith(API + "/api/v1/profile-images/" + alice + "/");
        fetch(url.substring(API.length()), null)
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG));
        bucket.objects.put(aliceKey, PNG);
        fetch(path, null).andExpect(status().isNotFound());

        setProfileImage(alice, null, null);
        fetch(url.substring(API.length()), null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("단일 버킷의 게시글 객체: 임시는 소유자 미리보기만, 첨부는 살아 있는 글만, 레거시 첨부도 앱 경로로 읽고, 프로필 경로로는 읽을 수 없다")
    void postImagesInSharedBucket() throws Exception {
        long live = post(alice);
        long temporary = image(alice, null, null, "PRIVATE", "post-images/" + UUID.randomUUID() + ".png");
        long attached = image(alice, live, 1, "PRIVATE", "post-images/" + UUID.randomUUID() + ".png");
        long legacy = image(alice, live, 2, "LEGACY_PUBLIC", "posts/legacy.jpg");
        bucket.objects.put("posts/legacy.jpg", JPEG);

        publicRead(temporary, null).andExpect(status().isNotFound());
        publicRead(temporary, "alice-token").andExpect(status().isNotFound());
        preview(temporary, null).andExpect(status().isUnauthorized());
        preview(temporary, "bob-token").andExpect(status().isNotFound());
        preview(temporary, "alice-token")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        preview(legacy, "alice-token").andExpect(status().isNotFound());

        publicRead(attached, null)
                .andExpect(status().isOk())
                .andExpect(content().bytes(PNG));
        publicRead(legacy, null)
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG))
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", "public, no-cache"));
        fetch("/api/v1/posts/" + live, null)
                .andExpect(jsonPath("$.images[1].url").value(API + "/api/v1/post-images/" + legacy + "/content"));

        // 게시글 객체 키를 알아도 프로필 경로로는 읽을 수 없다.
        String temporaryKey =
                jdbc.queryForObject("SELECT object_key FROM post_image WHERE id = ?", String.class, temporary);
        fetch("/api/v1/profile-images/" + alice + "/" + temporaryKey.substring("post-images/".length()), null)
                .andExpect(status().isNotFound());

        jdbc.update("UPDATE post SET deleted_at = ? WHERE id = ?", base.plusDays(1), live);
        publicRead(attached, null).andExpect(status().isNotFound());
        publicRead(legacy, null).andExpect(status().isNotFound());
        revalidate("/api/v1/post-images/" + legacy + "/content", "\"pi-" + legacy + "\"")
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions fetch(String path, String token) throws Exception {
        var request = get(path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    private ResultActions revalidate(String path, String etag) throws Exception {
        return mockMvc.perform(get(path).header("If-None-Match", etag));
    }

    private ResultActions publicRead(long imageId, String token) throws Exception {
        return fetch("/api/v1/post-images/" + imageId + "/content", token);
    }

    private ResultActions preview(long imageId, String token) throws Exception {
        return fetch("/api/v1/post-images/" + imageId + "/preview", token);
    }

    private void signIn(String token, long memberId) {
        when(authenticator.authenticate(token))
                .thenReturn(new Outcome(
                        AccessAuthenticator.Status.AUTHENTICATED,
                        new AuthenticatedMember(
                                memberId,
                                "s-" + memberId,
                                0,
                                MemberRole.USER,
                                Instant.now().plusSeconds(600))));
    }

    private long member(String nickname) {
        Map<String, Object> values = new HashMap<>();
        values.put("email", nickname + "@example.com");
        values.put("nickname", nickname);
        values.put("role", "USER");
        values.put("status", "ACTIVE");
        values.put("auth_version", 0);
        return insert("member", values, true);
    }

    private void setProfileImage(long memberId, String key, String url) {
        jdbc.update("UPDATE member SET profile_image_key = ?, profile_image_url = ? WHERE id = ?", key, url, memberId);
    }

    private long post(long memberId) {
        return insert("post", Map.of("member_id", memberId, "category", "FREE", "title", "t", "content", "b"), true);
    }

    private long image(long memberId, Long postId, Integer position, String storage, String key) {
        Map<String, Object> values = new HashMap<>();
        values.put("member_id", memberId);
        values.put("post_id", postId);
        values.put("position", position);
        values.put("storage", storage);
        values.put("object_key", key);
        if (storage.equals("PRIVATE")) {
            values.put("content_type", "image/png");
            values.put("byte_size", PNG.length);
            bucket.objects.put(key, PNG);
        }
        if (postId == null) {
            values.put("expires_at", LocalDateTime.now().plusDays(2));
        }
        return insert("post_image", values, false);
    }

    private long insert(String table, Map<String, Object> values, boolean updatedAt) {
        Map<String, Object> row = new HashMap<>(values);
        row.put("created_at", base);
        if (updatedAt) {
            row.put("updated_at", base);
        }
        return new SimpleJdbcInsert(jdbc)
                .withTableName(table)
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
