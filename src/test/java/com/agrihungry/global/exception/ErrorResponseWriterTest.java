package com.agrihungry.global.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class ErrorResponseWriterTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final ErrorResponseWriter writer = new ErrorResponseWriter(jsonMapper);

    @Test
    @DisplayName("필터 단계 인증 오류도 컨트롤러와 같은 ProblemDetail 형식으로 쓴다")
    void write_authError_problemJson() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/members/me");
        var response = new MockHttpServletResponse();

        writer.write(request, response, ErrorCode.AUTH_TOKEN_EXPIRED);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        Map<String, Object> body = jsonMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
        assertThat(body)
                .containsEntry("type", "about:blank")
                .containsEntry("title", "Unauthorized")
                .containsEntry("status", 401)
                .containsEntry("detail", "인증이 만료되었습니다.")
                .containsEntry("instance", "/api/v1/members/me")
                .containsEntry("code", "AUTH_TOKEN_EXPIRED")
                .doesNotContainKey("errors");
    }

    @Test
    @DisplayName("Redis 장애는 503 AUTH_STATE_UNAVAILABLE, 검증 오류는 errors를 포함한다")
    void write_stateUnavailableAndErrors() throws Exception {
        var response = new MockHttpServletResponse();

        writer.write(
                new MockHttpServletRequest("POST", "/api/v1/auth/refresh"),
                response,
                ErrorCode.AUTH_STATE_UNAVAILABLE,
                null,
                List.of(new FieldErrorDetail("token", "필수입니다.")));

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"AUTH_STATE_UNAVAILABLE\"")
                .contains("\"errors\":[{\"field\":\"token\",\"message\":\"필수입니다.\"}]");
    }
}
