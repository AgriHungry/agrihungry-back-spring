package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 기본(운영) 구성에는 메일 발송 수단이 없다. A-10은 이메일과 무관하게 닫히고 코드를 만들지 않는다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PasswordResetUnavailableIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void setUp() {
        // 같은 컨텍스트·Redis를 쓰는 앞선 테스트가 남긴 키(예: auth:rl:login:*)가 아래 단언을 깨지 않게 비운다.
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    @Test
    @DisplayName("발송 수단이 없으면 가입 여부와 관계없이 503이고 Redis에 아무것도 남기지 않는다")
    void failsClosed() throws Exception {
        jdbc.update("INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at,"
                + " updated_at) VALUES ('closed@example.com', '{noop}x', '닫힘', 'USER', 'ACTIVE', 0, NOW(6), NOW(6))");

        for (String email : new String[] {"closed@example.com", "nobody@example.com"}) {
            MockHttpServletResponse response = mockMvc.perform(post("/api/v1/auth/password-reset/codes")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\"}"))
                    .andReturn()
                    .getResponse();
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(JsonPath.<String>read(response.getContentAsString(), "$.code"))
                    .isEqualTo("PASSWORD_RESET_UNAVAILABLE");
        }
        assertThat(redis.keys("auth:*")).isEmpty();
    }
}
