package com.agrihungry.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.challenge.config.CheckinPhotoStorage;
import com.agrihungry.challenge.config.CheckinPhotoStorage.Backing;
import com.agrihungry.coaching.support.TestImages;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 게시글 이미지 저장소가 없고 {@code ImageStorage}가 공개 접두어로 읽히는 구성이면 인증 사진은 어디에도 올리지 않고 503이다. */
@Testcontainers(disabledWithoutDocker = true)
@Import({
    TestcontainersConfiguration.class,
    com.agrihungry.auth.support.MutableClockConfig.class,
    CheckinPhotoStorageTestSupport.StorageConfig.class
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties = {"app.community.image-base-url=https://img.example.test/"})
class CheckinPhotoPublicBucketIntegrationTest extends CheckinPhotoStorageTestSupport {

    @Autowired
    private CheckinPhotoStorage storage;

    @Test
    @DisplayName("공개 버킷 구성에서는 인증 사진을 이미지 저장소에 넣지 않는다: 503 IMAGE_STORAGE_UNAVAILABLE, 인증 행·객체 없음")
    void rejectsPhotoOnPublicBucket() throws Exception {
        assertThat(storage.backing()).isEqualTo(Backing.NONE);
        long id = insertOngoingChallenge();
        join(aliceToken, id);

        checkIn(aliceToken, id, "m", file(TestImages.image("png", 30, 20), "a.png"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("IMAGE_STORAGE_UNAVAILABLE"));

        assertThat(images.objects).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM challenge_checkin", Integer.class))
                .isZero();
        // 사진 없는 인증은 그대로 된다.
        checkIn(aliceToken, id, "메모만", null).andExpect(status().isCreated());
    }
}
