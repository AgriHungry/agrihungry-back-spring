package com.agrihungry.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.challenge.config.CheckinPhotoStorage;
import com.agrihungry.challenge.config.CheckinPhotoStorage.Backing;
import com.agrihungry.challenge.service.ChallengeImageCleanup;
import com.agrihungry.coaching.support.TestImages;
import com.agrihungry.member.service.MemberWithdrawalService;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 게시글 이미지 저장소가 없고 {@code ImageStorage}가 비공개 앱 전달 구성({@code app.image-delivery.base-url}, 공개 접두어 없음)일 때 인증 사진은 {@code ImageStorage}에 들어간다
 * (운영 구성). 정리 대기열의 저장소 값은 PUBLIC(= 이미지 저장소)이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    com.agrihungry.auth.support.MutableClockConfig.class,
    CheckinPhotoStorageTestSupport.StorageConfig.class
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties = {"app.image-delivery.base-url=" + CheckinPhotoStorageTestSupport.API})
class CheckinPhotoImageStorageIntegrationTest extends CheckinPhotoStorageTestSupport {

    @Autowired
    private CheckinPhotoStorage storage;

    @Autowired
    private ChallengeImageCleanup cleanup;

    @Autowired
    private MemberWithdrawalService withdrawals;

    private static final byte[] PHOTO = TestImages.image("png", 30, 20);

    @Test
    @DisplayName("선택: 게시글 이미지 저장소 없음 + 비공개 전달 구성이면 이미지 저장소를 쓰고 정리 대기열은 PUBLIC이다")
    void selectsImageStorage() {
        assertThat(storage.backing()).isEqualTo(Backing.IMAGE);
        assertThat(storage.cleanupStorage()).isEqualTo(ChallengeImageCleanup.PUBLIC);
    }

    @Test
    @DisplayName("CH-9·CH-10: 사진 업로드가 성공하고(201·200) 본인 읽기 200, 남은 404, 비로그인 401. 교체·삭제하면 이전 객체를 지운다")
    void uploadReadReplaceDelete() throws Exception {
        long id = insertOngoingChallenge();
        join(aliceToken, id);

        long checkin =
                checkinId(checkIn(aliceToken, id, "m", file(PHOTO, "a.png")).andExpect(status().isCreated()));
        String first = storedPhotoKey(checkin);
        long participation = jdbc.queryForObject("SELECT id FROM challenge_participation", Long.class);
        assertThat(first).matches("challenge-checkins/" + participation + "/[0-9a-f-]{36}\\.jpg");
        assertThat(images.objects).containsOnlyKeys(first);
        assertThat(images.contentTypes.get(first)).isEqualTo("image/jpeg");

        String path = "/api/v1/challenges/" + id + "/checkins/" + checkin + "/image";
        mockMvc.perform(get(path).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mockMvc.perform(get(path).header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CHECKIN_NOT_FOUND"));
        mockMvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));

        // CH-10 교체: 새 객체, 이전 객체는 커밋 뒤 바로 지우고 대기열은 비어 있다.
        patchCheckin(aliceToken, id, checkin, Map.of(), file(TestImages.image("jpg", 30, 20), "b.jpg"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageUrl").value(API + path));
        String second = storedPhotoKey(checkin);
        assertThat(second).isNotEqualTo(first);
        assertThat(images.objects).containsOnlyKeys(second);
        assertThat(images.deleted).containsExactly(first);
        assertThat(count("challenge_image_cleanup")).isZero();

        // 삭제가 실패하면 PUBLIC(= 이미지 저장소)으로 기록이 남고 작업자가 지운다.
        images.failDelete = true;
        patchCheckin(aliceToken, id, checkin, Map.of("removeImage", "true"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageUrl").value(nullValue()));
        assertThat(jdbc.queryForList("SELECT storage FROM challenge_image_cleanup", String.class))
                .containsExactly("PUBLIC");
        assertThat(images.objects).containsKey(second);
        images.failDelete = false;
        jdbc.update("UPDATE challenge_image_cleanup SET next_attempt_at = ?", BASE);
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(images.objects).isEmpty();
        assertThat(count("challenge_image_cleanup")).isZero();

        // CH-11: 사진이 있는 인증을 지우면 객체도 지운다.
        join(bobToken, id);
        long bobs = checkinId(checkIn(bobToken, id, "b", file(PHOTO, "c.png")));
        String bobKey = storedPhotoKey(bobs);
        deleteCheckin(bobToken, id, bobs).andExpect(status().isNoContent());
        assertThat(images.objects).doesNotContainKey(bobKey);
        assertThat(images.deleted).contains(bobKey);
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("CH-9: 사진이 없는 인증은 저장소를 쓰지 않는다")
    void withoutPhoto() throws Exception {
        long id = insertOngoingChallenge();
        join(aliceToken, id);

        checkIn(aliceToken, id, "메모만", null).andExpect(status().isCreated());

        assertThat(images.objects).isEmpty();
    }

    @Test
    @DisplayName("공개 전달 경로(대표 이미지·프로필·레거시 게시글 이미지)는 인증 사진 키를 내보내지 않는다")
    void checkinKeyNeverServedPublicly() throws Exception {
        long id = insertOngoingChallenge();
        join(aliceToken, id);
        long checkin = checkinId(checkIn(aliceToken, id, "m", file(PHOTO, "a.png")));
        String key = storedPhotoKey(checkin);
        String name = key.substring(key.lastIndexOf('/') + 1);
        long participation = jdbc.queryForObject("SELECT id FROM challenge_participation", Long.class);
        // 프로필 이미지가 이 키를 가리키는 비정상 행이 있어도 프로필 전달은 키 접두어·파일명 형식으로 거른다.
        jdbc.update("UPDATE member SET profile_image_key = ? WHERE id = ?", key, alice);

        for (String path : new String[] {
            "/api/v1/challenge-images/" + id + "/" + name,
            "/api/v1/challenge-images/" + participation + "/" + name,
            "/api/v1/profile-images/" + alice + "/" + name,
            "/api/v1/post-images/" + checkin + "/content",
            "/api/v1/post-images/" + participation + "/preview",
        }) {
            int status = mockMvc.perform(get(path)).andReturn().getResponse().getStatus();
            assertThat(status).as(path).isIn(401, 404);
        }
        // 키를 아는 것만으로는 읽을 수 없다: 대표 이미지가 이 키를 가리켜도(비정상) 접두어가 달라 내보내지 않는다.
        jdbc.update("UPDATE challenge SET image_key = ? WHERE id = ?", key, id);
        mockMvc.perform(get("/api/v1/challenge-images/" + id + "/" + name)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("CH-4: 챌린지를 삭제하면 인증 사진 정리 기록이 이미지 저장소(PUBLIC)를 가리키고 작업자가 객체를 지운다")
    void deleteChallengeQueuesToImageStorage() throws Exception {
        long id = insertOngoingChallenge();
        join(aliceToken, id);
        join(bobToken, id);
        String aliceKey = storedPhotoKey(checkinId(checkIn(aliceToken, id, "a", file(PHOTO, "a.png"))));
        String bobKey = storedPhotoKey(checkinId(checkIn(bobToken, id, "b", file(PHOTO, "b.png"))));
        String bossToken = login("boss@example.com");

        deleteChallenge(bossToken, id).andExpect(status().isNoContent());

        assertThat(images.deleted).as("요청 안에서 저장소를 지우지 않는다").isEmpty();
        assertThat(jdbc.queryForList(
                        "SELECT object_key FROM challenge_image_cleanup WHERE storage = 'PUBLIC'", String.class))
                .containsExactlyInAnyOrder(aliceKey, bobKey);
        assertThat(jdbc.queryForList("SELECT 1 FROM challenge_image_cleanup WHERE storage = 'PRIVATE'"))
                .isEmpty();
        assertThat(cleanup.processDue(10)).isEqualTo(2);
        assertThat(images.objects).isEmpty();
        assertThat(count("challenge_image_cleanup")).isZero();
    }

    @Test
    @DisplayName("탈퇴: 인증 사진 정리 기록이 이미지 저장소(PUBLIC)를 가리키고 작업자가 객체를 지운다")
    void withdrawalQueuesToImageStorage() throws Exception {
        long id = insertOngoingChallenge();
        join(aliceToken, id);
        String key = storedPhotoKey(checkinId(checkIn(aliceToken, id, "a", file(PHOTO, "a.png"))));

        withdrawals.withdraw(alice);

        assertThat(images.deleted).isEmpty();
        assertThat(jdbc.queryForObject("SELECT storage FROM challenge_image_cleanup", String.class))
                .isEqualTo("PUBLIC");
        assertThat(jdbc.queryForObject("SELECT object_key FROM challenge_image_cleanup", String.class))
                .isEqualTo(key);
        assertThat(cleanup.processDue(10)).isEqualTo(1);
        assertThat(images.objects).isEmpty();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
