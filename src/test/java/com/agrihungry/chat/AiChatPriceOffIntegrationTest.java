package com.agrihungry.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.chat.support.ChatApiClient;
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

/** 가격 조회 API가 꺼진 환경(기본값): 앱은 뜨고 도구는 등록되며 실행하면 오류 결과를 돌려준다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.ai.enabled=true",
            "app.ai.provider.api-key=test-key",
            "app.ai.profiles.price-chat.enabled=true"
        })
class AiChatPriceOffIntegrationTest {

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
    @DisplayName("PriceQueryService 빈이 없어도 AI-1은 200이고 도구 결과는 PRICE_API_UNAVAILABLE, 근거·링크는 없다")
    void toolReturnsError() throws Exception {
        assertThat(context.getBeanNamesForType(PriceQueryService.class)).isEmpty();
        ChatApiClient api = new ChatApiClient(mockMvc, jdbc, redis, passwordEncoder);
        GMS.enqueue(FakeGmsServer.toolCall("c1", "get_latest_price", "{\"item\":\"양파\",\"region\":\"춘천\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("지금은 확인할 수 없어요.", 1, 1));

        api.ask(api.newMemberToken(), "춘천 양파값")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("지금은 확인할 수 없어요."))
                .andExpect(jsonPath("$.evidence", hasSize(0)))
                .andExpect(jsonPath("$.links", hasSize(0)));

        assertThat(GMS.requests().get(1).body()).contains("PRICE_API_UNAVAILABLE");
    }
}
