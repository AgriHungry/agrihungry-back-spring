package com.agrihungry.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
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
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.challenge.service.ChallengeImageCleanup;
import com.agrihungry.coaching.support.TestImages;
import com.agrihungry.image.storage.ImageStorage;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.image.storage.PostImageStorage;
import com.agrihungry.member.service.AdminRoleSynchronizer;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 챌린지 1단계(CH-1~CH-11, SCRUM-112)를 실제 MySQL·Redis로 검증한다. 시계는 {@link MutableClock}으로 2026-12-09 12:00 KST에 고정하고, 저장소는 실제 R2 대신 메모리 기록용 가짜 둘(대표 이미지 =
 * 공개, 인증 사진 = 비공개)을 쓴다. 클라우드·자격 증명은 쓰지 않는다. 관리자 맞추기(기동 설정 {@code app.admin.emails})와 회원 탈퇴의 참여·인증 정리도 이 클래스에서 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class, ChallengeApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.community.image-base-url=https://img.example.test/",
            "app.post-image.public-base-url=https://api.example.test",
            "app.admin.emails= Boss@Example.com , ghost@example.com ,"
        })
class ChallengeApiIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String BOSS = "boss@example.com";
    private static final Instant NOW = Instant.parse("2026-12-09T03:00:00Z"); // 2026-12-09 12:00 KST
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 12, 1, 9, 0);
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] WEBP = "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 0, 0};
    private static final String API = "https://api.example.test";

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        RecordingImageStorage recordingImageStorage() {
            return new RecordingImageStorage();
        }

        @Bean
        @Primary
        RecordingPostImageStorage recordingPostImageStorage() {
            return new RecordingPostImageStorage();
        }
    }

    /** 대표 이미지용(공개) 메모리 저장소. */
    static class RecordingImageStorage implements ImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();
        volatile boolean failPut;
        volatile boolean failDelete;
        volatile boolean configured = true;

        @Override
        public boolean configured() {
            return configured;
        }

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            if (failPut) {
                throw new ImageStorageException("injected put failure");
            }
            objects.put(key, bytes.clone());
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
            deleted.clear();
            failPut = false;
            failDelete = false;
            configured = true;
        }
    }

    /** 인증 사진용(비공개) 메모리 저장소. */
    static class RecordingPostImageStorage implements PostImageStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        final Map<String, String> contentTypes = new ConcurrentHashMap<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();
        volatile boolean failPut;
        volatile boolean failDelete;
        volatile boolean configured = true;

        @Override
        public boolean configured() {
            return configured;
        }

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            if (failPut) {
                throw new ImageStorageException("injected put failure");
            }
            objects.put(key, bytes.clone());
            contentTypes.put(key, contentType);
        }

        @Override
        public Optional<InputStream> open(String key) {
            return Optional.ofNullable(objects.get(key)).map(ByteArrayInputStream::new);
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
            failPut = false;
            failDelete = false;
            configured = true;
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
    private RecordingImageStorage covers;

    @Autowired
    private RecordingPostImageStorage photos;

    @Autowired
    private ChallengeImageCleanup cleanup;

    @Autowired
    private AdminRoleSynchronizer adminSync;

    @Autowired
    private MemberWithdrawalService withdrawals;

    private long boss;
    private long alice;
    private long bob;
    private String bossToken;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        covers.reset();
        photos.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        clock.setTo(NOW);
        boss = member(BOSS, "boss11", "ADMIN");
        alice = member("alice@example.com", "alice1", "USER");
        bob = member("bob@example.com", "bob222", "USER");
        bossToken = login(BOSS);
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
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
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

    // ------------------------------------------------------------------ CH-1

    @Test
    @DisplayName("CH-1: 관리자가 등록하면 201 + Location + ChallengeDetail(type 생략 = CHECKIN, my null, canDelete true)")
    void adminCreates() throws Exception {
        var created = createChallenge(bossToken, "겨울 하우스 점검 8회", "2026-12-10", "2027-01-06", "8", null)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.type").value("CHECKIN"))
                .andExpect(jsonPath("$.title").value("겨울 하우스 점검 8회"))
                .andExpect(jsonPath("$.description").value("4주 동안 하우스를 8번 점검하고 인증해요."))
                .andExpect(jsonPath("$.imageUrl").value(nullValue()))
                .andExpect(jsonPath("$.startDate").value("2026-12-10"))
                .andExpect(jsonPath("$.endDate").value("2027-01-06"))
                .andExpect(jsonPath("$.goalCount").value(8))
                .andExpect(jsonPath("$.status").value("UPCOMING"))
                .andExpect(jsonPath("$.participantCount").value(0))
                .andExpect(jsonPath("$.deleted").value(false))
                .andExpect(jsonPath("$.my").value(nullValue()))
                .andExpect(jsonPath("$.canDelete").value(true))
                .andExpect(jsonPath("$.createdAt").value("2026-12-09T12:00:00+09:00"))
                .andReturn()
                .getResponse();
        long id = ((Number) JsonPath.read(created.getContentAsString(), "$.challengeId")).longValue();
        assertThat(created.getHeader("Location")).isEqualTo("/api/v1/challenges/" + id);

        assertThat(jdbc.queryForObject("SELECT type FROM challenge WHERE id = ?", String.class, id))
                .isEqualTo("CHECKIN");
        assertThat(jdbc.queryForObject("SELECT created_by FROM challenge WHERE id = ?", Long.class, id))
                .isEqualTo(boss);
        assertThat(jdbc.queryForObject(
                        "SELECT item_id IS NULL AND region_id IS NULL FROM challenge WHERE id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    @DisplayName("CH-1: 일반 회원은 403 AUTH_FORBIDDEN, 비로그인은 401 AUTH_UNAUTHORIZED이며 아무것도 저장하지 않는다")
    void onlyAdminCreates() throws Exception {
        expectError(createChallenge(aliceToken, "제목", "2026-12-10", "2026-12-12", "3", null), 403, "AUTH_FORBIDDEN");
        expectError(createChallenge(null, "제목", "2026-12-10", "2026-12-12", "3", null), 401, "AUTH_UNAUTHORIZED");

        assertThat(count("challenge")).isZero();
    }

    @Test
    @DisplayName("CH-1: 검증 오류는 400 INVALID_INPUT (유형·기간·목표 횟수·제목·설명)")
    void createValidation() throws Exception {
        Map<String, String> bad = new HashMap<>(challengeParams("제목", "2026-12-10", "2026-12-12", "3"));
        for (String[] change : new String[][] {
            {"type", "PRICE_GUESS"},
            {"title", "  "},
            {"title", "가".repeat(51)},
            {"description", "가".repeat(1001)},
            {"startDate", "2026-12-13"}, // 시작 > 종료
            {"endDate", "2026-12-08"}, // 종료일이 어제(시작일보다 이르다)
            {"startDate", "2026-12-08"}, // 시작일이 어제(종료일은 미래)
            {"startDate", "+10000-01-01"}, // 5자리 연도: 500이 아니라 400
            {"endDate", "10000-01-01"},
            {"startDate", "2026-1-10"},
            {"goalCount", "4"}, // 기간(3일)보다 많다
            {"goalCount", "0"},
        }) {
            Map<String, String> params = new HashMap<>(bad);
            params.put(change[0], change[1]);
            expectError(mockMvc.perform(multipartPost("/api/v1/challenges", bossToken, params)), 400, "INVALID_INPUT");
        }
        Map<String, String> tooLong = new HashMap<>(bad);
        tooLong.put("startDate", "2026-12-09");
        tooLong.put("endDate", "2027-12-10"); // 367일
        tooLong.put("goalCount", "1");
        expectError(mockMvc.perform(multipartPost("/api/v1/challenges", bossToken, tooLong)), 400, "INVALID_INPUT");

        assertThat(count("challenge")).isZero();
    }

    @Test
    @DisplayName("CH-1: 과거 시작일은 400 INVALID_INPUT(field=startDate)이고, 종료일과 겹치는 메시지는 없다. 5자리 연도도 400이다")
    void createRejectsPastStartAndFiveDigitYear() throws Exception {
        Map<String, String> past = new HashMap<>(challengeParams("제목", "2026-12-08", "2027-01-08", "3"));
        mockMvc.perform(multipartPost("/api/v1/challenges", bossToken, past))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[*].field").value(contains("startDate")));
        Map<String, String> fiveDigits = new HashMap<>(challengeParams("제목", "+10000-01-01", "+10000-01-05", "3"));
        mockMvc.perform(multipartPost("/api/v1/challenges", bossToken, fiveDigits))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[*].field").value(containsInAnyOrder("startDate", "endDate")));

        assertThat(count("challenge")).isZero();
    }

    @Test
    @DisplayName("CH-1: 366일·목표 = 날 수·시작일 = 종료일 = 오늘은 받는다")
    void createBoundaries() throws Exception {
        createChallenge(bossToken, "일 년", "2026-12-09", "2027-12-09", "366", null)
                .andExpect(status().isCreated());
        createChallenge(bossToken, "하루", "2026-12-09", "2026-12-09", "1", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ONGOING"));
    }

    @Test
    @DisplayName("CH-1: 대표 이미지는 공개 저장소에 새 키로 저장되고 imageUrl로 내려가며, 삭제(CH-4)하면 객체가 정리된다")
    void coverImageLifecycle() throws Exception {
        String body = createChallenge(
                        bossToken, "사진 챌린지", "2026-12-10", "2026-12-12", "3", file("image", PNG, "cover.png"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imageUrl", startsWith("https://img.example.test/challenge-images/")))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.challengeId")).longValue();
        String key = jdbc.queryForObject("SELECT image_key FROM challenge WHERE id = ?", String.class, id);
        assertThat(key).matches("challenge-images/[0-9a-f-]{36}\\.png");
        assertThat(covers.objects).containsOnlyKeys(key);
        assertThat(JsonPath.<String>read(body, "$.imageUrl")).isEqualTo("https://img.example.test/" + key);

        mockMvc.perform(delete("/api/v1/challenges/" + id).header("Authorization", "Bearer " + bossToken))
                .andExpect(status().isNoContent());

        assertThat(covers.objects).isEmpty();
        assertThat(covers.deleted).containsExactly(key);
        assertThat(jdbc.queryForObject("SELECT image_key FROM challenge WHERE id = ?", String.class, id))
                .isNull();
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    @Test
    @DisplayName(
            "CH-1: 이미지 오류 — 형식 400 INVALID_IMAGE, 20,000,000바이트 초과 413 IMAGE_TOO_LARGE, 저장소 실패 503 IMAGE_STORAGE_UNAVAILABLE(행 없음)")
    void coverImageErrors() throws Exception {
        expectError(
                createChallenge(bossToken, "t", "2026-12-10", "2026-12-12", "3", file("image", GIF, "a.gif")),
                400,
                "INVALID_IMAGE");
        byte[] huge = new byte[20_000_001];
        System.arraycopy(PNG, 0, huge, 0, PNG.length);
        expectError(
                createChallenge(bossToken, "t", "2026-12-10", "2026-12-12", "3", file("image", huge, "big.png")),
                413,
                "IMAGE_TOO_LARGE");
        covers.failPut = true;
        expectError(
                createChallenge(bossToken, "t", "2026-12-10", "2026-12-12", "3", file("image", PNG, "a.png")),
                503,
                "IMAGE_STORAGE_UNAVAILABLE");

        assertThat(count("challenge")).isZero();
        assertThat(covers.objects).isEmpty();
    }

    @Test
    @DisplayName("CH-1: 저장 뒤 DB 쓰기가 실패하면 올린 객체를 지운다(고아 없음)")
    void coverRollbackDeletesObject() throws Exception {
        // 업로드 뒤의 INSERT를 CHECK 제약으로 실패시킨다.
        jdbc.update("ALTER TABLE challenge ADD CONSTRAINT ck_test_never CHECK (title <> '실패')");
        try {
            createChallenge(bossToken, "실패", "2026-12-10", "2026-12-12", "3", file("image", PNG, "a.png"))
                    .andExpect(status().is5xxServerError());
        } finally {
            jdbc.update("ALTER TABLE challenge DROP CHECK ck_test_never");
        }

        assertThat(count("challenge")).isZero();
        assertThat(covers.objects).isEmpty();
        assertThat(covers.deleted).hasSize(1);
    }

    // ------------------------------------------------------------------ CH-2 · CH-3

    @Test
    @DisplayName("CH-2: 게스트도 200이며 my는 null, 시작일 내림차순(같으면 ID 내림차순), 삭제된 챌린지는 빠지고 status로 거른다")
    void guestListsChallenges() throws Exception {
        long ended = insertChallenge("끝난", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 5);
        long ongoing = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        long upcomingA = insertChallenge("예정A", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), 5);
        long upcomingB = insertChallenge("예정B", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), 5);
        long gone = insertChallenge("삭제", LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 31), 5);
        jdbc.update("UPDATE challenge SET deleted_at = ? WHERE id = ?", BASE.plusDays(1), gone);

        mockMvc.perform(get("/api/v1/challenges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$.content[*].challengeId",
                        contains((int) upcomingB, (int) upcomingA, (int) ongoing, (int) ended)))
                .andExpect(jsonPath("$.content[0].my").value(nullValue()))
                .andExpect(jsonPath("$.content[0].status").value("UPCOMING"))
                .andExpect(jsonPath("$.content[2].status").value("ONGOING"))
                .andExpect(jsonPath("$.content[3].status").value("ENDED"))
                .andExpect(jsonPath("$.content[0].description").doesNotExist())
                .andExpect(jsonPath("$.content[0].canDelete").doesNotExist())
                .andExpect(jsonPath("$.content[0].createdAt").doesNotExist())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(4));
        mockMvc.perform(get("/api/v1/challenges").param("status", "ONGOING"))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].challengeId").value(ongoing));
        mockMvc.perform(get("/api/v1/challenges").param("status", "ENDED"))
                .andExpect(jsonPath("$.content[0].challengeId").value(ended))
                .andExpect(jsonPath("$.totalElements").value(1));
        mockMvc.perform(get("/api/v1/challenges").param("page", "2").param("size", "3"))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalPages").value(2));
        mockMvc.perform(get("/api/v1/challenges").param("page", "9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    @DisplayName("CH-2: 잘못된 status·page·size는 400 INVALID_INPUT, 깨진 토큰은 401")
    void listValidation() throws Exception {
        expectError(mockMvc.perform(get("/api/v1/challenges").param("status", "QUIT")), 400, "INVALID_INPUT");
        expectError(mockMvc.perform(get("/api/v1/challenges").param("status", "ongoing")), 400, "INVALID_INPUT");
        expectError(mockMvc.perform(get("/api/v1/challenges").param("page", "0")), 400, "INVALID_INPUT");
        expectError(mockMvc.perform(get("/api/v1/challenges").param("size", "101")), 400, "INVALID_INPUT");
        expectError(
                mockMvc.perform(get("/api/v1/challenges").header("Authorization", "Bearer not-a-token")),
                401,
                "AUTH_UNAUTHORIZED");
    }

    @Test
    @DisplayName("CH-3: 게스트도 200(my null, canDelete false), 로그인 회원은 my, 관리자는 canDelete true. 없는 ID·삭제된 챌린지는 404")
    void detail() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);

        mockMvc.perform(get("/api/v1/challenges/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.my").value(nullValue()))
                .andExpect(jsonPath("$.canDelete").value(false))
                .andExpect(jsonPath("$.description").value("설명"))
                .andExpect(jsonPath("$.deleted").value(false));
        mockMvc.perform(get("/api/v1/challenges/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.my").value(nullValue())) // 참여한 적 없는 회원
                .andExpect(jsonPath("$.canDelete").value(false));
        mockMvc.perform(get("/api/v1/challenges/" + id).header("Authorization", "Bearer " + bossToken))
                .andExpect(jsonPath("$.canDelete").value(true));

        expectError(mockMvc.perform(get("/api/v1/challenges/999999")), 404, "CHALLENGE_NOT_FOUND");
        jdbc.update("UPDATE challenge SET deleted_at = ? WHERE id = ?", BASE.plusDays(1), id);
        expectError(mockMvc.perform(get("/api/v1/challenges/" + id)), 404, "CHALLENGE_NOT_FOUND");
    }

    // ------------------------------------------------------------------ CH-4

    @Test
    @DisplayName(
            "CH-4: 관리자만 삭제(204, soft delete). 일반 회원 403, 비로그인 401, 없는·이미 삭제된 챌린지 404. 이후 CH-2에서 빠지고 CH-3·CH-5·CH-6·CH-8~CH-11은 404")
    void deleteChallenge() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id).andExpect(status().isOk());
        long checkin = checkinId(checkIn(aliceToken, id, "메모", null).andExpect(status().isCreated()));

        expectError(deleteChallengeRequest(aliceToken, id), 403, "AUTH_FORBIDDEN");
        expectError(deleteChallengeRequest(null, id), 401, "AUTH_UNAUTHORIZED");
        expectError(deleteChallengeRequest(bossToken, 999999), 404, "CHALLENGE_NOT_FOUND");
        deleteChallengeRequest(bossToken, id).andExpect(status().isNoContent());
        expectError(deleteChallengeRequest(bossToken, id), 404, "CHALLENGE_NOT_FOUND");

        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM challenge WHERE id = ?", Boolean.class, id))
                .isTrue();
        mockMvc.perform(get("/api/v1/challenges"))
                .andExpect(jsonPath("$.totalElements").value(0));
        expectError(mockMvc.perform(get("/api/v1/challenges/" + id)), 404, "CHALLENGE_NOT_FOUND");
        expectError(join(bobToken, id), 404, "CHALLENGE_NOT_FOUND");
        expectError(quit(aliceToken, id), 404, "CHALLENGE_NOT_FOUND");
        expectError(listCheckins(aliceToken, id), 404, "CHALLENGE_NOT_FOUND");
        expectError(checkIn(aliceToken, id, "x", null), 404, "CHALLENGE_NOT_FOUND");
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("memo", "y"), null), 404, "CHALLENGE_NOT_FOUND");
        expectError(deleteCheckin(aliceToken, id, checkin), 404, "CHALLENGE_NOT_FOUND");
        // 참여·인증 행은 남는다.
        assertThat(count("challenge_participation")).isEqualTo(1);
        assertThat(count("challenge_checkin")).isEqualTo(1);
    }

    @Test
    @DisplayName(
            "CH-4: 삭제하면 참여자의 인증 사진 키가 비워지고 정리 대상(PRIVATE)에 기록되며 요청 안에서는 저장소를 지우지 않는다. 인증 행·메모·CH-7의 인증 수는 그대로이고, 작업자가 나중에 지운다")
    void deleteChallengeQueuesCheckinPhotos() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        join(bobToken, id);
        long alicePhoto =
                checkinId(checkIn(aliceToken, id, "앨리스", file("image", TestImages.image("png", 30, 20), "a.png")));
        long bobPhoto = checkinId(checkIn(bobToken, id, "밥", file("image", TestImages.image("png", 30, 20), "b.png")));
        long bobNoPhoto = insertCheckin(
                jdbc.queryForObject("SELECT id FROM challenge_participation WHERE member_id = ?", Long.class, bob),
                LocalDate.of(2026, 12, 8),
                "사진 없음");
        String aliceKey = storedPhotoKey(alicePhoto);
        String bobKey = storedPhotoKey(bobPhoto);
        // 다른 챌린지의 사진은 건드리지 않는다.
        long other = insertChallenge("다른", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, other);
        long otherPhoto =
                checkinId(checkIn(aliceToken, other, "다른", file("image", TestImages.image("png", 30, 20), "o.png")));
        String otherKey = storedPhotoKey(otherPhoto);

        deleteChallengeRequest(bossToken, id).andExpect(status().isNoContent());

        assertThat(photos.deleted).as("요청 안에서 저장소를 지우지 않는다").isEmpty();
        assertThat(photos.objects).containsKeys(aliceKey, bobKey, otherKey);
        assertThat(jdbc.queryForList(
                        "SELECT image_key FROM challenge_checkin WHERE id IN (?, ?, ?)",
                        String.class,
                        alicePhoto,
                        bobPhoto,
                        bobNoPhoto))
                .containsOnlyNulls();
        assertThat(storedPhotoKey(otherPhoto)).isEqualTo(otherKey);
        assertThat(jdbc.queryForList(
                        "SELECT object_key FROM challenge_image_cleanup WHERE storage = 'PRIVATE'", String.class))
                .containsExactlyInAnyOrder(aliceKey, bobKey);
        // 인증 행·메모는 남고 CH-7의 인증 수도 그대로다.
        assertThat(jdbc.queryForObject("SELECT memo FROM challenge_checkin WHERE id = ?", String.class, alicePhoto))
                .isEqualTo("앨리스");
        mockMvc.perform(get("/api/v1/members/me/challenges").header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.content[?(@.challengeId == " + id + ")].deleted")
                        .value(contains(true)))
                .andExpect(jsonPath("$.content[?(@.challengeId == " + id + ")].my.checkinCount")
                        .value(contains(1)));
        mockMvc.perform(get("/api/v1/members/me/challenges").header("Authorization", "Bearer " + bobToken))
                .andExpect(jsonPath("$.content[0].my.checkinCount").value(2));

        assertThat(cleanup.processDue(10)).isEqualTo(2);
        assertThat(photos.objects).containsOnlyKeys(otherKey);
        assertThat(photos.deleted).containsExactlyInAnyOrder(aliceKey, bobKey);
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("정리 작업: 설정되지 않은 저장소의 항목은 가져가지 않는다(시도 횟수·백오프를 쓰지 않는다). PUBLIC·PRIVATE를 따로 판단한다")
    void cleanupSkipsUnconfiguredStorage() throws Exception {
        String coverKey = "challenge-images/" + java.util.UUID.randomUUID() + ".png";
        String photoKey = "challenge-checkins/1/" + java.util.UUID.randomUUID() + ".jpg";
        covers.objects.put(coverKey, PNG);
        photos.objects.put(photoKey, PNG);
        jdbc.update(
                "INSERT INTO challenge_image_cleanup (storage, object_key, attempts, next_attempt_at, created_at)"
                        + " VALUES ('PUBLIC', ?, 0, ?, ?), ('PRIVATE', ?, 0, ?, ?)",
                coverKey,
                BASE,
                BASE,
                photoKey,
                BASE,
                BASE);

        photos.configured = false;
        assertThat(cleanup.processDue(10)).isEqualTo(1); // 공개 항목만
        assertThat(covers.objects).isEmpty();
        assertThat(photos.objects).containsKey(photoKey);
        assertThat(jdbc.queryForMap("SELECT attempts, last_error FROM challenge_image_cleanup"))
                .containsEntry("attempts", 0)
                .containsEntry("last_error", null);

        covers.configured = false;
        assertThat(cleanup.processDue(10)).isZero(); // 둘 다 꺼짐: 아무것도 가져가지 않는다
        assertThat(jdbc.queryForMap("SELECT attempts, last_error FROM challenge_image_cleanup"))
                .containsEntry("attempts", 0)
                .containsEntry("last_error", null);

        photos.configured = true;
        assertThat(cleanup.processDue(10)).isEqualTo(1); // 비공개만 켜짐
        assertThat(photos.objects).isEmpty();
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("CH-4: 대표 이미지 삭제가 실패해도 204이며 정리 기록이 남고, 백오프 뒤 재시도가 지우고 기록을 없앤다")
    void coverCleanupRetry() throws Exception {
        long id = insertChallenge("사진", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        String key = "challenge-images/" + java.util.UUID.randomUUID() + ".png";
        jdbc.update("UPDATE challenge SET image_key = ? WHERE id = ?", key, id);
        covers.objects.put(key, PNG);
        covers.failDelete = true;

        deleteChallengeRequest(bossToken, id).andExpect(status().isNoContent());

        assertThat(covers.objects).containsKey(key);
        Map<String, Object> row =
                jdbc.queryForMap("SELECT storage, object_key, attempts, last_error FROM challenge_image_cleanup");
        assertThat(row)
                .containsEntry("storage", "PUBLIC")
                .containsEntry("object_key", key)
                .containsEntry("attempts", 1)
                .containsEntry("last_error", "ImageStorageException");
        assertThat(cleanup.processDue(10)).as("백오프 전에는 가져가지 않는다").isZero();

        covers.failDelete = false;
        jdbc.update("UPDATE challenge_image_cleanup SET next_attempt_at = ?", BASE);
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(covers.objects).isEmpty();
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    // ------------------------------------------------------------------ CH-5 · CH-6

    @Test
    @DisplayName("CH-5: 참여하면 200(JOINED), 이미 참여 중이면 그대로 200, participantCount는 한 번만 센다. 시작 전에도 참여할 수 있다")
    void join() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        long upcoming = insertChallenge("예정", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), 5);

        join(aliceToken, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.my.status").value("JOINED"))
                .andExpect(jsonPath("$.my.checkinCount").value(0))
                .andExpect(jsonPath("$.my.checkedInToday").value(false))
                .andExpect(jsonPath("$.my.joinedAt").value("2026-12-09T12:00:00+09:00"))
                .andExpect(jsonPath("$.participantCount").value(1));
        join(aliceToken, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.my.status").value("JOINED"))
                .andExpect(jsonPath("$.participantCount").value(1));
        join(bobToken, id).andExpect(jsonPath("$.participantCount").value(2));
        join(aliceToken, upcoming)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UPCOMING"))
                .andExpect(jsonPath("$.my.status").value("JOINED"));

        assertThat(count("challenge_participation")).isEqualTo(3);
        expectError(join(null, id), 401, "AUTH_UNAUTHORIZED");
        expectError(join(aliceToken, 999999), 404, "CHALLENGE_NOT_FOUND");
    }

    @Test
    @DisplayName("CH-5·CH-6: 종료 뒤 참여·그만두기는 409 CHALLENGE_ENDED, 종료일 당일은 가능하다")
    void endedChallenge() throws Exception {
        long ended = insertChallenge("끝", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 8), 5);
        long lastDay = insertChallenge("마지막날", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 9), 5);

        expectError(join(aliceToken, ended), 409, "CHALLENGE_ENDED");
        expectError(quit(aliceToken, ended), 409, "CHALLENGE_ENDED");
        join(aliceToken, lastDay).andExpect(status().isOk());
        quit(aliceToken, lastDay).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("CH-6: 그만두면 204, participantCount가 줄고 my.status는 QUIT. 다시 그만두거나 참여한 적 없으면 404 CHALLENGE_NOT_JOINED")
    void quitChallenge() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        join(bobToken, id);

        quit(aliceToken, id).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/challenges/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.my.status").value("QUIT"))
                .andExpect(jsonPath("$.participantCount").value(1));
        expectError(quit(aliceToken, id), 404, "CHALLENGE_NOT_JOINED");
        expectError(quit(member2Token("carol@example.com"), id), 404, "CHALLENGE_NOT_JOINED");
        expectError(quit(null, id), 401, "AUTH_UNAUTHORIZED");
        expectError(quit(bobToken, 999999), 404, "CHALLENGE_NOT_FOUND");
    }

    @Test
    @DisplayName("재참여: 그만둔 뒤 다시 참여하면 같은 참여 행을 되살려 이전 인증 기록이 이어진다(joinedAt 유지)")
    void rejoinKeepsRecords() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        checkIn(aliceToken, id, "첫날", null).andExpect(status().isCreated());
        long participation = jdbc.queryForObject("SELECT id FROM challenge_participation", Long.class);
        quit(aliceToken, id).andExpect(status().isNoContent());

        clock.advance(java.time.Duration.ofMinutes(10));
        join(aliceToken, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.my.status").value("JOINED"))
                .andExpect(jsonPath("$.my.checkinCount").value(1))
                .andExpect(jsonPath("$.my.checkedInToday").value(true))
                .andExpect(jsonPath("$.my.joinedAt").value("2026-12-09T12:00:00+09:00"))
                .andExpect(jsonPath("$.participantCount").value(1));

        assertThat(jdbc.queryForList("SELECT id FROM challenge_participation", Long.class))
                .containsExactly(participation);
        listCheckins(aliceToken, id).andExpect(jsonPath("$.content[0].memo").value("첫날"));
    }

    @Test
    @DisplayName("CH-5: 같은 회원의 동시 참여 요청은 모두 200이고 참여 행은 하나다(유니크 제약이 500으로 새지 않는다)")
    void concurrentJoin() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        List<Integer> statuses = parallel(
                () -> join(aliceToken, id).andReturn().getResponse().getStatus(),
                () -> join(aliceToken, id).andReturn().getResponse().getStatus(),
                () -> join(aliceToken, id).andReturn().getResponse().getStatus());

        assertThat(statuses).containsOnly(200);
        assertThat(count("challenge_participation")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ CH-9

    @Test
    @DisplayName("CH-9: 인증하면 201 + Location, 날짜는 서버의 오늘(KST). 메모·사진 모두 없어도 되고, 메모는 줄바꿈 정규화·공백만이면 없음")
    void checkIn() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);

        String body = checkIn(aliceToken, id, "환기창 점검\r\n끝", null)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.date").value("2026-12-09"))
                .andExpect(jsonPath("$.memo").value("환기창 점검\n끝"))
                .andExpect(jsonPath("$.imageUrl").value(nullValue()))
                .andExpect(jsonPath("$.createdAt").value("2026-12-09T12:00:00+09:00"))
                .andExpect(jsonPath("$.updatedAt").value("2026-12-09T12:00:00+09:00"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long checkin = ((Number) JsonPath.read(body, "$.checkinId")).longValue();
        assertThat(count("challenge_checkin")).isEqualTo(1);
        assertThat(checkin).isPositive();

        clock.setTo(Instant.parse("2026-12-10T03:00:00Z"));
        aliceToken = login("alice@example.com");
        checkIn(aliceToken, id, "   ", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.date").value("2026-12-10"))
                .andExpect(jsonPath("$.memo").value(nullValue()));
        clock.setTo(Instant.parse("2026-12-11T03:00:00Z"));
        aliceToken = login("alice@example.com");
        checkIn(aliceToken, id, null, null).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/challenges/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.my.checkinCount").value(3));
    }

    @Test
    @DisplayName("CH-9: 같은 날 두 번째 인증은 409 ALREADY_CHECKED_IN. KST 자정이 지나면 다시 할 수 있다")
    void alreadyCheckedIn() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        checkIn(aliceToken, id, "1", null).andExpect(status().isCreated());

        expectError(checkIn(aliceToken, id, "2", null), 409, "ALREADY_CHECKED_IN");
        mockMvc.perform(get("/api/v1/challenges/" + id).header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.my.checkedInToday").value(true));
        assertThat(count("challenge_checkin")).isEqualTo(1);

        // 14:59:30Z = KST 23:59:30 — 아직 12월 9일. 15:00:30Z = KST 12월 10일 00:00:30.
        clock.setTo(Instant.parse("2026-12-09T14:59:30Z"));
        aliceToken = login("alice@example.com");
        expectError(checkIn(aliceToken, id, "2", null), 409, "ALREADY_CHECKED_IN");
        clock.setTo(Instant.parse("2026-12-09T15:00:30Z"));
        aliceToken = login("alice@example.com");
        checkIn(aliceToken, id, "3", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.date").value("2026-12-10"));
    }

    @Test
    @DisplayName("CH-9: 같은 날 동시 인증은 하나만 201이고 나머지는 409 ALREADY_CHECKED_IN(500 없음)")
    void concurrentCheckIn() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        CyclicBarrier barrier = new CyclicBarrier(3);
        List<Integer> statuses = parallel(
                () -> raced(barrier, () -> checkIn(aliceToken, id, "a", null)),
                () -> raced(barrier, () -> checkIn(aliceToken, id, "b", null)),
                () -> raced(barrier, () -> checkIn(aliceToken, id, "c", null)));

        assertThat(statuses).containsOnly(201, 409).filteredOn(s -> s == 201).hasSize(1);
        assertThat(count("challenge_checkin")).isEqualTo(1);
    }

    @Test
    @DisplayName("CH-9: 참여하지 않았거나 그만둔 회원은 404 CHALLENGE_NOT_JOINED, 시작 전·종료 후는 409 CHALLENGE_NOT_ONGOING")
    void checkInPreconditions() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        long upcoming = insertChallenge("예정", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), 5);
        long ended = insertChallenge("끝", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 8), 5);

        expectError(checkIn(aliceToken, id, "x", null), 404, "CHALLENGE_NOT_JOINED");
        join(aliceToken, id);
        quit(aliceToken, id);
        expectError(checkIn(aliceToken, id, "x", null), 404, "CHALLENGE_NOT_JOINED");

        join(aliceToken, upcoming);
        expectError(checkIn(aliceToken, upcoming, "x", null), 409, "CHALLENGE_NOT_ONGOING");
        long participation = insertParticipation(ended, alice, null);
        expectError(checkIn(aliceToken, ended, "x", null), 409, "CHALLENGE_NOT_ONGOING");
        assertThat(participation).isPositive();

        expectError(checkIn(aliceToken, 999999, "x", null), 404, "CHALLENGE_NOT_FOUND");
        expectError(checkIn(null, id, "x", null), 401, "AUTH_UNAUTHORIZED");
        expectError(checkIn(aliceToken, id, "가".repeat(201), null), 400, "INVALID_INPUT");
        assertThat(count("challenge_checkin")).isZero();
    }

    @Test
    @DisplayName("CH-9: 인증 사진은 서버가 다시 인코딩해 EXIF(위치정보)를 지우고 긴 변을 1,600px로 줄여 비공개 저장소에 추측 불가 키로 저장한다")
    void checkInPhotoStripsExif() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        byte[] original = TestImages.jpegWithExif(2400, 1200, 1);
        assertThat(new String(original, StandardCharsets.ISO_8859_1)).contains(TestImages.EXIF_SENTINEL);

        String body = checkIn(aliceToken, id, "사진", file("image", original, "me.jpg"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long checkin = ((Number) JsonPath.read(body, "$.checkinId")).longValue();
        long participation = jdbc.queryForObject("SELECT id FROM challenge_participation", Long.class);

        String key = jdbc.queryForObject("SELECT image_key FROM challenge_checkin WHERE id = ?", String.class, checkin);
        assertThat(key).matches("challenge-checkins/" + participation + "/[0-9a-f-]{36}\\.jpg");
        assertThat(photos.objects).containsOnlyKeys(key);
        assertThat(covers.objects).isEmpty(); // 공개 저장소에는 올리지 않는다.
        byte[] stored = photos.objects.get(key);
        assertThat(photos.contentTypes.get(key)).isEqualTo("image/jpeg");
        assertThat(new String(stored, StandardCharsets.ISO_8859_1))
                .doesNotContain(TestImages.EXIF_SENTINEL)
                .doesNotContain("Exif");
        assertThat(stored).startsWith((byte) 0xFF, (byte) 0xD8, (byte) 0xFF);
        var decoded = TestImages.decode(stored);
        assertThat(decoded.getWidth()).isEqualTo(1600);
        assertThat(decoded.getHeight()).isEqualTo(800);

        String url = JsonPath.read(body, "$.imageUrl");
        assertThat(url).isEqualTo(API + "/api/v1/challenges/" + id + "/checkins/" + checkin + "/image");
        // 본인만 읽는다: Bearer 필요, 남은 404, 비로그인 401.
        mockMvc.perform(get("/api/v1/challenges/" + id + "/checkins/" + checkin + "/image")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
        expectError(
                mockMvc.perform(get("/api/v1/challenges/" + id + "/checkins/" + checkin + "/image")
                        .header("Authorization", "Bearer " + bobToken)),
                404,
                "CHECKIN_NOT_FOUND");
        expectError(
                mockMvc.perform(get("/api/v1/challenges/" + id + "/checkins/" + checkin + "/image")),
                401,
                "AUTH_UNAUTHORIZED");
        // 목록(CH-8)에도 같은 URL이 내려간다.
        listCheckins(aliceToken, id).andExpect(jsonPath("$.content[0].imageUrl").value(url));
    }

    @Test
    @DisplayName("CH-9: 사진 오류 — 형식 400 INVALID_IMAGE, 20,000,000바이트 초과 413 IMAGE_TOO_LARGE, 저장소 실패 503(인증 행 없음)")
    void checkInPhotoErrors() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);

        expectError(checkIn(aliceToken, id, "x", file("image", GIF, "a.gif")), 400, "INVALID_IMAGE");
        checkIn(aliceToken, id, "x", file("image", GIF, "a.gif"))
                .andExpect(jsonPath("$.detail").value("JPEG, PNG 사진만 올릴 수 있습니다."));
        // WebP는 시그니처가 맞아도 인증 사진에는 받지 않는다. 다른 확인(참여·진행 여부)보다 먼저 400이며 안내가 JPEG, PNG뿐이다.
        checkIn(aliceToken, id, "x", file("image", WEBP, "a.webp"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IMAGE"))
                .andExpect(jsonPath("$.detail").value("JPEG, PNG 사진만 올릴 수 있습니다."));
        expectError(checkIn(bobToken, id, "x", file("image", WEBP, "a.webp")), 400, "INVALID_IMAGE"); // 참여 전에도
        // 시그니처는 맞지만 디코드할 수 없는 파일도 400.
        expectError(checkIn(aliceToken, id, "x", file("image", PNG, "broken.png")), 400, "INVALID_IMAGE");
        byte[] huge = new byte[20_000_001];
        System.arraycopy(PNG, 0, huge, 0, PNG.length);
        expectError(checkIn(aliceToken, id, "x", file("image", huge, "big.png")), 413, "IMAGE_TOO_LARGE");
        photos.failPut = true;
        expectError(
                checkIn(aliceToken, id, "x", file("image", TestImages.image("png", 20, 20), "a.png")),
                503,
                "IMAGE_STORAGE_UNAVAILABLE");

        assertThat(count("challenge_checkin")).isZero();
        assertThat(photos.objects).isEmpty();
    }

    // ------------------------------------------------------------------ CH-8

    @Test
    @DisplayName("CH-8: 내 인증 전체를 날짜 내림차순으로 준다. 남의 인증은 없고, 그만둔 회원도 자기 기록을 보며, 참여 행이 없으면 404 CHALLENGE_NOT_JOINED")
    void listMyCheckins() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        long aliceParticipation = insertParticipation(id, alice, null);
        long bobParticipation = insertParticipation(id, bob, null);
        insertCheckin(aliceParticipation, LocalDate.of(2026, 12, 3), "셋째 날 전");
        insertCheckin(aliceParticipation, LocalDate.of(2026, 12, 8), "어제");
        insertCheckin(aliceParticipation, LocalDate.of(2026, 12, 5), null);
        insertCheckin(bobParticipation, LocalDate.of(2026, 12, 8), "밥의 기록");

        listCheckins(aliceToken, id)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.content[*].date", contains("2026-12-08", "2026-12-05", "2026-12-03")))
                .andExpect(jsonPath("$.content[0].memo").value("어제"))
                .andExpect(jsonPath("$.content[1].memo").value(nullValue()));
        quit(aliceToken, id);
        listCheckins(aliceToken, id).andExpect(jsonPath("$.content", hasSize(3)));

        expectError(listCheckins(member2Token("carol@example.com"), id), 404, "CHALLENGE_NOT_JOINED");
        expectError(listCheckins(aliceToken, 999999), 404, "CHALLENGE_NOT_FOUND");
        expectError(listCheckins(null, id), 401, "AUTH_UNAUTHORIZED");
    }

    // ------------------------------------------------------------------ CH-10 · CH-11

    @Test
    @DisplayName("CH-10: memo는 생략하면 유지, 값이면 바꾸고, 빈 값이면 삭제한다. updatedAt이 갱신되고 오류는 400·404")
    void patchMemo() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        long checkin = checkinId(checkIn(aliceToken, id, "처음", null).andExpect(status().isCreated()));
        clock.advance(java.time.Duration.ofMinutes(5));

        patchCheckin(aliceToken, id, checkin, Map.of("memo", "고침"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memo").value("고침"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-09T12:00:00+09:00"))
                .andExpect(jsonPath("$.updatedAt").value("2026-12-09T12:05:00+09:00"));
        patchCheckin(aliceToken, id, checkin, Map.of(), null)
                .andExpect(jsonPath("$.memo").value("고침")); // 유지
        patchCheckin(aliceToken, id, checkin, Map.of("memo", "  "), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memo").value(nullValue()));
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("memo", "가".repeat(201)), null), 400, "INVALID_INPUT");
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("removeImage", "maybe"), null), 400, "INVALID_INPUT");
        expectError(patchCheckin(aliceToken, id, 999999, Map.of("memo", "x"), null), 404, "CHECKIN_NOT_FOUND");
        expectError(patchCheckin(null, id, checkin, Map.of("memo", "x"), null), 401, "AUTH_UNAUTHORIZED");
    }

    @Test
    @DisplayName("CH-10: 사진 교체는 새 객체를 올리고 이전 객체를 정리하며, removeImage=true는 사진을 빼고, 새 사진과 함께 오면 400")
    void patchImage() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        byte[] photo = TestImages.image("png", 30, 20);
        long checkin = checkinId(checkIn(aliceToken, id, "m", file("image", photo, "a.png")));
        String first = storedPhotoKey(checkin);

        patchCheckin(aliceToken, id, checkin, Map.of(), file("image", TestImages.image("jpg", 30, 20), "b.jpg"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memo").value("m"))
                .andExpect(jsonPath("$.imageUrl")
                        .value(API + "/api/v1/challenges/" + id + "/checkins/" + checkin + "/image"));
        String second = storedPhotoKey(checkin);
        assertThat(second).isNotEqualTo(first);
        assertThat(photos.objects).containsOnlyKeys(second);
        assertThat(photos.deleted).containsExactly(first);
        assertThat(count("challenge_image_cleanup")).isZero();

        expectError(
                patchCheckin(aliceToken, id, checkin, Map.of("removeImage", "true"), file("image", photo, "c.png")),
                400,
                "INVALID_INPUT");
        expectError(patchCheckin(aliceToken, id, checkin, Map.of(), file("image", GIF, "c.gif")), 400, "INVALID_IMAGE");
        assertThat(photos.objects).containsOnlyKeys(second);

        patchCheckin(aliceToken, id, checkin, Map.of("removeImage", "true"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageUrl").value(nullValue()))
                .andExpect(jsonPath("$.memo").value("m"));
        assertThat(photos.objects).isEmpty();
        assertThat(photos.deleted).containsExactly(first, second);
        assertThat(storedPhotoKey(checkin)).isNull();
    }

    @Test
    @DisplayName("CH-10·CH-11: 남의 인증·다른 챌린지의 인증 ID는 404 CHECKIN_NOT_FOUND")
    void notMyCheckin() throws Exception {
        long one = insertChallenge("하나", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        long two = insertChallenge("둘", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, one);
        join(bobToken, one);
        join(bobToken, two);
        long alicesCheckin = checkinId(checkIn(aliceToken, one, "앨리스", null));
        long bobsOnTwo = checkinId(checkIn(bobToken, two, "밥", null));

        expectError(patchCheckin(bobToken, one, alicesCheckin, Map.of("memo", "해킹"), null), 404, "CHECKIN_NOT_FOUND");
        expectError(deleteCheckin(bobToken, one, alicesCheckin), 404, "CHECKIN_NOT_FOUND");
        // 같은 회원이어도 다른 챌린지의 경로로는 찾지 못한다.
        expectError(patchCheckin(bobToken, one, bobsOnTwo, Map.of("memo", "x"), null), 404, "CHECKIN_NOT_FOUND");
        expectError(deleteCheckin(bobToken, one, bobsOnTwo), 404, "CHECKIN_NOT_FOUND");

        assertThat(jdbc.queryForObject("SELECT memo FROM challenge_checkin WHERE id = ?", String.class, alicesCheckin))
                .isEqualTo("앨리스");
        assertThat(count("challenge_checkin")).isEqualTo(2);
    }

    @Test
    @DisplayName("CH-10·CH-11: 챌린지가 진행 중이 아니면 409 CHALLENGE_NOT_ONGOING, 그만둔 상태면 404 CHALLENGE_NOT_JOINED")
    void editPreconditions() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        long checkin = checkinId(checkIn(aliceToken, id, "m", null));

        quit(aliceToken, id);
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("memo", "x"), null), 404, "CHALLENGE_NOT_JOINED");
        expectError(deleteCheckin(aliceToken, id, checkin), 404, "CHALLENGE_NOT_JOINED");
        join(aliceToken, id);

        jdbc.update("UPDATE challenge SET end_date = '2026-12-08' WHERE id = ?", id); // 종료됨
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("memo", "x"), null), 409, "CHALLENGE_NOT_ONGOING");
        expectError(deleteCheckin(aliceToken, id, checkin), 409, "CHALLENGE_NOT_ONGOING");
        jdbc.update("UPDATE challenge SET end_date = '2026-12-31', start_date = '2026-12-10' WHERE id = ?", id); // 시작 전
        expectError(patchCheckin(aliceToken, id, checkin, Map.of("memo", "x"), null), 409, "CHALLENGE_NOT_ONGOING");
        expectError(deleteCheckin(aliceToken, id, checkin), 409, "CHALLENGE_NOT_ONGOING");
        assertThat(jdbc.queryForObject("SELECT memo FROM challenge_checkin WHERE id = ?", String.class, checkin))
                .isEqualTo("m");
    }

    @Test
    @DisplayName("CH-11: 삭제하면 204이고 같은 날 다시 인증할 수 있으며, 인증 사진 객체는 정리된다")
    void deleteCheckinCleansPhoto() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        long checkin = checkinId(checkIn(aliceToken, id, "m", file("image", TestImages.image("png", 30, 20), "a.png")));
        String key = storedPhotoKey(checkin);

        deleteCheckin(aliceToken, id, checkin).andExpect(status().isNoContent());

        assertThat(count("challenge_checkin")).isZero();
        assertThat(photos.objects).isEmpty();
        assertThat(photos.deleted).containsExactly(key);
        expectError(deleteCheckin(aliceToken, id, checkin), 404, "CHECKIN_NOT_FOUND");
        checkIn(aliceToken, id, "다시", null).andExpect(status().isCreated());
    }

    // ------------------------------------------------------------------ CH-7

    @Test
    @DisplayName("CH-7: 내가 참여한 챌린지(그만둔 것·삭제된 것 포함)를 달성도와 함께 준다. 삭제된 것은 deleted:true, status:ENDED")
    void myChallenges() throws Exception {
        long ongoing = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 3);
        long completed = insertChallenge("달성", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 2);
        long failed = insertChallenge("실패", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 3);
        long quit = insertChallenge("그만둠", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31), 3);
        long deleted = insertChallenge("삭제됨", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 31), 3);
        long notJoined = insertChallenge("안 함", LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31), 3);

        long pOngoing = insertParticipation(ongoing, alice, null);
        insertCheckin(pOngoing, LocalDate.of(2026, 12, 9), "오늘");
        insertCheckin(pOngoing, LocalDate.of(2026, 12, 8), null);
        long pCompleted = insertParticipation(completed, alice, null);
        insertCheckin(pCompleted, LocalDate.of(2026, 11, 2), null);
        insertCheckin(pCompleted, LocalDate.of(2026, 11, 3), null);
        insertCheckin(pCompleted, LocalDate.of(2026, 11, 4), null); // 목표(2)를 넘겨도 실제 수 3
        long pFailed = insertParticipation(failed, alice, null);
        insertCheckin(pFailed, LocalDate.of(2026, 10, 2), null);
        long pQuit = insertParticipation(quit, alice, BASE.plusDays(3));
        insertCheckin(pQuit, LocalDate.of(2026, 9, 2), null);
        long pDeleted = insertParticipation(deleted, alice, null);
        insertCheckin(pDeleted, LocalDate.of(2026, 8, 2), null);
        jdbc.update("UPDATE challenge SET deleted_at = ? WHERE id = ?", BASE.plusDays(5), deleted);
        insertParticipation(ongoing, bob, null); // 참여자 수에만 센다

        mockMvc.perform(get("/api/v1/members/me/challenges").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath(
                        "$.content[*].challengeId",
                        contains((int) ongoing, (int) completed, (int) failed, (int) quit, (int) deleted)))
                .andExpect(jsonPath("$.content[0].my.status").value("JOINED"))
                .andExpect(jsonPath("$.content[0].my.checkinCount").value(2))
                .andExpect(jsonPath("$.content[0].my.checkedInToday").value(true))
                .andExpect(jsonPath("$.content[0].participantCount").value(2))
                .andExpect(jsonPath("$.content[1].my.status").value("COMPLETED"))
                .andExpect(jsonPath("$.content[1].my.checkinCount").value(3))
                .andExpect(jsonPath("$.content[1].status").value("ENDED"))
                .andExpect(jsonPath("$.content[2].my.status").value("FAILED"))
                .andExpect(jsonPath("$.content[3].my.status").value("QUIT"))
                .andExpect(jsonPath("$.content[3].participantCount").value(0))
                .andExpect(jsonPath("$.content[4].deleted").value(true))
                .andExpect(jsonPath("$.content[4].status").value("ENDED"))
                .andExpect(jsonPath("$.content[4].my.status").value("FAILED"))
                .andExpect(jsonPath("$.content[4].my.checkinCount").value(1))
                .andExpect(jsonPath("$.content[*].description").doesNotExist());
        assertThat(notJoined).isPositive();

        mockMvc.perform(get("/api/v1/members/me/challenges")
                        .param("page", "2")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.totalPages").value(3));
        mockMvc.perform(get("/api/v1/members/me/challenges").header("Authorization", "Bearer " + bobToken))
                .andExpect(jsonPath("$.totalElements").value(1));
        expectError(
                mockMvc.perform(get("/api/v1/members/me/challenges")
                        .param("page", "0")
                        .header("Authorization", "Bearer " + aliceToken)),
                400,
                "INVALID_INPUT");
        expectError(mockMvc.perform(get("/api/v1/members/me/challenges")), 401, "AUTH_UNAUTHORIZED");
    }

    // ------------------------------------------------------------------ 탈퇴

    @Test
    @DisplayName("탈퇴: 그 회원의 참여·인증 행이 지워지고 인증 사진 객체가 정리되며, 다른 회원의 기록과 참여자 수는 그대로다")
    void withdrawalDeletesParticipationAndCheckins() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        join(bobToken, id);
        long alicesCheckin =
                checkinId(checkIn(aliceToken, id, "m", file("image", TestImages.image("png", 30, 20), "a.png")));
        String photoKey = storedPhotoKey(alicesCheckin);
        checkIn(bobToken, id, "밥", file("image", TestImages.image("png", 30, 20), "b.png"));
        mockMvc.perform(get("/api/v1/challenges/" + id))
                .andExpect(jsonPath("$.participantCount").value(2));

        withdrawals.withdraw(alice);

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM challenge_participation WHERE member_id = ?", Integer.class, alice))
                .isZero();
        assertThat(count("challenge_checkin")).isEqualTo(1);
        // 인증 사진은 요청 안에서 지우지 않고 정리 대상에 기록만 한다. 삭제는 스케줄러(processDue)가 한다.
        assertThat(photos.deleted).isEmpty();
        assertThat(photos.objects).hasSize(2).containsKey(photoKey);
        assertThat(jdbc.queryForList("SELECT storage FROM challenge_image_cleanup", String.class))
                .containsExactly("PRIVATE");
        assertThat(jdbc.queryForObject("SELECT object_key FROM challenge_image_cleanup", String.class))
                .isEqualTo(photoKey);
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(photos.objects).hasSize(1).doesNotContainKey(photoKey);
        assertThat(photos.deleted).containsExactly(photoKey);
        assertThat(count("challenge_image_cleanup")).isZero();
        mockMvc.perform(get("/api/v1/challenges/" + id))
                .andExpect(jsonPath("$.participantCount").value(1));
        // 등록한 챌린지는 건드리지 않는다.
        withdrawals.withdraw(boss);
        assertThat(count("challenge")).isEqualTo(1);
    }

    @Test
    @DisplayName("탈퇴: 사진은 기록만 하고, 작업자의 삭제가 실패해도 기록이 남아 백오프 뒤 다시 지운다")
    void withdrawalPhotoCleanupDeferred() throws Exception {
        long id = insertChallenge("진행", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 5);
        join(aliceToken, id);
        long checkin = checkinId(checkIn(aliceToken, id, "m", file("image", TestImages.image("png", 30, 20), "a.png")));
        String key = storedPhotoKey(checkin);
        photos.failDelete = true;

        withdrawals.withdraw(alice);

        assertThat(count("challenge_checkin")).isZero();
        assertThat(photos.objects).containsKey(key);
        assertThat(jdbc.queryForObject("SELECT storage FROM challenge_image_cleanup", String.class))
                .isEqualTo("PRIVATE");
        assertThat(jdbc.queryForObject("SELECT attempts FROM challenge_image_cleanup", Integer.class))
                .as("탈퇴 요청은 저장소를 건드리지 않았다")
                .isZero();

        assertThat(cleanup.processDue(10)).isZero(); // 작업자의 첫 시도가 실패한다.
        assertThat(jdbc.queryForObject("SELECT last_error FROM challenge_image_cleanup", String.class))
                .isEqualTo("ImageStorageException");
        photos.failDelete = false;
        jdbc.update("UPDATE challenge_image_cleanup SET next_attempt_at = ?", BASE);
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(photos.objects).isEmpty();
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    // ------------------------------------------------------------------ 관리자 지정

    @Test
    @DisplayName("관리자 맞추기: 목록의 활성 회원은 ADMIN, 목록에 없는 ADMIN은 USER가 되고 미가입 이메일은 건너뛴다. 기존 토큰으로 다음 요청부터 역할이 바뀐다(재로그인 불필요)")
    void adminRoleSync() throws Exception {
        // setUp: boss(ADMIN, 목록에 있음), alice·bob(USER). 목록에는 boss와 가입하지 않은 ghost가 있다.
        long stale = member("stale@example.com", "stale1", "ADMIN");
        long late = member("late@example.com", "late11", "USER");
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", BASE, late);

        var first = adminSync.synchronize();

        assertThat(first.applied()).isTrue();
        assertThat(first.listed()).isEqualTo(2);
        assertThat(first.found()).isEqualTo(1);
        assertThat(first.missing()).isEqualTo(1);
        assertThat(first.promoted()).isZero();
        assertThat(first.demoted()).isEqualTo(1);
        assertThat(role(boss)).isEqualTo("ADMIN");
        assertThat(role(stale)).isEqualTo("USER");
        assertThat(role(alice)).isEqualTo("USER");

        // 강등: alice를 임시 관리자로 만들고 CH-1을 한 뒤, 맞추기가 USER로 돌리면 같은 토큰이 403이 된다.
        jdbc.update("UPDATE member SET role = 'ADMIN' WHERE id = ?", alice);
        createChallenge(aliceToken, "제목", "2026-12-10", "2026-12-12", "3", null).andExpect(status().isCreated());
        adminSync.synchronize();
        expectError(createChallenge(aliceToken, "제목", "2026-12-10", "2026-12-12", "3", null), 403, "AUTH_FORBIDDEN");

        // 승격: 가입 전이던 ghost가 가입하면 다음 맞추기에서 ADMIN이 된다. 이미 받은 토큰으로 바로 쓸 수 있다.
        long ghost = member("ghost@example.com", "ghost1", "USER");
        String ghostToken = login("ghost@example.com");
        expectError(createChallenge(ghostToken, "제목", "2026-12-10", "2026-12-12", "3", null), 403, "AUTH_FORBIDDEN");
        var second = adminSync.synchronize();
        assertThat(second.missing()).isZero();
        assertThat(second.promoted()).isEqualTo(1);
        assertThat(role(ghost)).isEqualTo("ADMIN");
        createChallenge(ghostToken, "제목", "2026-12-10", "2026-12-12", "3", null).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/members/me").header("Authorization", "Bearer " + ghostToken))
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    // ------------------------------------------------------------------ 헬퍼

    private String role(long memberId) {
        return jdbc.queryForObject("SELECT role FROM member WHERE id = ?", String.class, memberId);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private String storedPhotoKey(long checkinId) {
        return jdbc.queryForObject("SELECT image_key FROM challenge_checkin WHERE id = ?", String.class, checkinId);
    }

    private long checkinId(ResultActions actions) throws Exception {
        String body = actions.andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.checkinId")).longValue();
    }

    private void expectError(ResultActions actions, int status, String code) throws Exception {
        actions.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private static Map<String, String> challengeParams(String title, String start, String end, String goal) {
        Map<String, String> params = new HashMap<>();
        params.put("title", title);
        params.put("description", "4주 동안 하우스를 8번 점검하고 인증해요.");
        params.put("startDate", start);
        params.put("endDate", end);
        params.put("goalCount", goal);
        return params;
    }

    private ResultActions createChallenge(
            String token, String title, String start, String end, String goal, MockMultipartFile image)
            throws Exception {
        var request = multipartPost("/api/v1/challenges", token, challengeParams(title, start, end, goal));
        if (image != null) {
            request.file(image);
        }
        return mockMvc.perform(request);
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder multipartPost(
            String path, String token, Map<String, String> params) {
        var builder = multipart(HttpMethod.POST, path);
        params.forEach(builder::param);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    private ResultActions checkIn(String token, long challengeId, String memo, MockMultipartFile image)
            throws Exception {
        var builder = multipart(HttpMethod.POST, "/api/v1/challenges/" + challengeId + "/checkins");
        if (memo != null) {
            builder.param("memo", memo);
        }
        if (image != null) {
            builder.file(image);
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions patchCheckin(
            String token, long challengeId, long checkinId, Map<String, String> params, MockMultipartFile image)
            throws Exception {
        var builder = multipart(HttpMethod.PATCH, "/api/v1/challenges/" + challengeId + "/checkins/" + checkinId);
        params.forEach(builder::param);
        if (image != null) {
            builder.file(image);
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions deleteCheckin(String token, long challengeId, long checkinId) throws Exception {
        var builder = delete("/api/v1/challenges/" + challengeId + "/checkins/" + checkinId);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions listCheckins(String token, long challengeId) throws Exception {
        var builder = get("/api/v1/challenges/" + challengeId + "/checkins");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions join(String token, long challengeId) throws Exception {
        var builder = put("/api/v1/challenges/" + challengeId + "/participation");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions quit(String token, long challengeId) throws Exception {
        var builder = delete("/api/v1/challenges/" + challengeId + "/participation");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private ResultActions deleteChallengeRequest(String token, long challengeId) throws Exception {
        var builder = delete("/api/v1/challenges/" + challengeId);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(builder);
    }

    private static MockMultipartFile file(String part, byte[] bytes, String name) {
        return new MockMultipartFile(part, name, "application/octet-stream", bytes);
    }

    private String member2Token(String email) throws Exception {
        member(email, email.substring(0, email.indexOf('@')), "USER");
        return login(email);
    }

    @FunctionalInterface
    private interface Call<T> {
        T get() throws Exception;
    }

    @SafeVarargs
    private List<Integer> parallel(Call<Integer>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            List<Future<Integer>> futures = new java.util.ArrayList<>();
            for (Call<Integer> call : calls) {
                futures.add(pool.submit(call::get));
            }
            List<Integer> statuses = new java.util.ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(60, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private int raced(CyclicBarrier barrier, Call<ResultActions> request) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        return request.get().andReturn().getResponse().getStatus();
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

    private long member(String email, String nickname, String role) {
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

    private long insertChallenge(String title, LocalDate start, LocalDate end, int goal) {
        Map<String, Object> row = new HashMap<>();
        row.put("type", "CHECKIN");
        row.put("title", title);
        row.put("description", "설명");
        row.put("start_date", start);
        row.put("end_date", end);
        row.put("goal_count", goal);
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

    private long insertParticipation(long challengeId, long memberId, LocalDateTime quitAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("challenge_id", challengeId);
        row.put("member_id", memberId);
        row.put("joined_at", BASE);
        row.put("quit_at", quitAt);
        row.put("created_at", BASE);
        row.put("updated_at", BASE);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("challenge_participation")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }

    private long insertCheckin(long participationId, LocalDate date, String memo) {
        Map<String, Object> row = new HashMap<>();
        row.put("participation_id", participationId);
        row.put("checkin_date", date);
        row.put("memo", memo);
        row.put("created_at", BASE);
        row.put("updated_at", BASE);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("challenge_checkin")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }
}
