package com.agrihungry.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.chat.support.ChatApiClient;
import com.agrihungry.coaching.support.CoachingRequests;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 기본 설정(AI 꺼짐): AI-1은 503이며 횟수를 쓰지 않고, AI-3은 available=false다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class AiChatDisabledIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("꺼져 있으면 AI-1·AI-2는 503 AI_UNAVAILABLE, AI-3은 available=false와 남은 횟수")
    void disabled() throws Exception {
        ChatApiClient api = new ChatApiClient(mockMvc, jdbc, redis, passwordEncoder);
        String token = api.newMemberToken();

        api.ask(token, "춘천 양파값")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));
        CoachingRequests coaching = new CoachingRequests(mockMvc);
        // 꺼져 있으면 사진을 읽지 않고, 확인 토큰도 보지 않는다.
        coaching.photo(token, new byte[] {1, 2, 3}, null)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));
        coaching.confirm(token, "A".repeat(43), "양파", null)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));
        api.usage(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profiles['price-chat'].available").value(false))
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(30))
                .andExpect(jsonPath("$.profiles['crop-coaching'].available").value(false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_usage_log", Long.class))
                .isZero();
    }
}
