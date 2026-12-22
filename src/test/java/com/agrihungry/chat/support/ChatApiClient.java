package com.agrihungry.chat.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** 챗봇 API 통합 테스트의 회원 준비·로그인·호출. 만들 때 Redis를 비운다. 회원 이메일은 {@code chat-%@example.com}이다. */
public final class ChatApiClient {

    private static final String PASSWORD = "correct-horse-1";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final MockMvc mockMvc;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public ChatApiClient(
            MockMvc mockMvc, JdbcTemplate jdbc, StringRedisTemplate redis, PasswordEncoder passwordEncoder) {
        this.mockMvc = mockMvc;
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    public String newMemberToken() throws Exception {
        int number = SEQUENCE.incrementAndGet();
        String email = "chat-" + number + "@example.com";
        LocalDateTime now = LocalDateTime.of(2026, 12, 1, 0, 0);
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", "chat" + number);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("created_at", now);
        row.put("updated_at", now);
        new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(row.keySet().toArray(String[]::new))
                .execute(row);
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    public ResultActions ask(String token, String question) throws Exception {
        String content = JsonMapper.builder().build().writeValueAsString(question);
        return send(token, "{\"messages\":[{\"role\":\"user\",\"content\":" + content + "}]}");
    }

    public ResultActions send(String token, String json) throws Exception {
        return perform(
                post("/api/v1/ai/chat").contentType(MediaType.APPLICATION_JSON).content(json), token);
    }

    public ResultActions usage(String token) throws Exception {
        return perform(get("/api/v1/ai/usage"), token);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request);
    }
}
