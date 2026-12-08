package com.agrihungry.coaching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.chat.support.ChatApiClient;
import com.agrihungry.coaching.support.CoachingRequests;
import com.agrihungry.coaching.support.TestImages;
import com.agrihungry.price.service.PriceQueryService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 가격 조회 API가 꺼진 환경(기본값): 코칭은 되고 지원 품목 판정과 marketNote가 없다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.ai.enabled=true",
            "app.ai.provider.api-key=test-key",
            "app.ai.profiles.crop-coaching.enabled=true"
        })
class CropCoachingPriceOffIntegrationTest {

    private static final FakeGmsServer GMS = new FakeGmsServer();

    @DynamicPropertySource
    static void gms(DynamicPropertyRegistry registry) {
        registry.add("app.ai.provider.base-url", GMS::baseUrl);
    }

    @AfterAll
    static void closeGms() {
        GMS.close();
    }

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("가격 API가 꺼져 있으면 지원 품목 이름이어도 priceSupported=false, marketNote 없이 코칭한다")
    void coachingWithoutPrices() throws Exception {
        assertThat(context.getBeanNamesForType(PriceQueryService.class)).isEmpty();
        ChatApiClient api = new ChatApiClient(mockMvc, jdbc, redis, passwordEncoder);
        GMS.enqueue(FakeGmsServer.text(
                "{\"isCrop\":true,\"candidates\":[{\"name\":\"양파\",\"confidence\":\"HIGH\"}],\"checklist\":["
                        + "{\"category\":\"STORAGE\",\"text\":\"서늘하게 둬요\"},"
                        + "{\"category\":\"SORTING\",\"text\":\"하나씩 살펴요\"},"
                        + "{\"category\":\"PACKING\",\"text\":\"바람이 통하게 담아요\"}]}",
                1,
                1));

        new CoachingRequests(mockMvc)
                .photo(api.newMemberToken(), TestImages.image("png", 40, 40), "3211")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COACHED"))
                .andExpect(jsonPath("$.checklist", hasSize(3)))
                .andExpect(jsonPath("$.priceSupported").value(false))
                .andExpect(jsonPath("$.supportedItemId").value(nullValue()))
                .andExpect(jsonPath("$.candidates[0].supportedItemId").value(nullValue()))
                .andExpect(jsonPath("$.marketNote").value(nullValue()))
                .andExpect(
                        jsonPath("$.notice").value("AI가 만든 일반 정보이며 지금은 시세를 보여 드릴 수 없어요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요."));
    }
}
