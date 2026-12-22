package com.agrihungry.auth.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.config.AllowedOrigins;
import com.agrihungry.global.exception.ErrorResponseWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** A-9 Origin 검사 대상은 MVC와 같이 애플리케이션 context 기준 경로로 고른다. */
class CredentialedRequestFilterTest {

    private static final String ORIGIN = "http://localhost:5173";
    private static final String SIGNUP = "/api/v1/auth/oauth2/signup";

    private final CredentialedRequestFilter filter = new CredentialedRequestFilter(
            new AllowedOrigins(ORIGIN),
            "refresh_token",
            new ErrorResponseWriter(JsonMapper.builder().build()));

    @Test
    @DisplayName("A-9: context 아래에 배치돼도 POST는 Origin이 없거나 다르면 403이다")
    void contextMountedSignupRequiresOrigin() throws Exception {
        for (String origin : new String[] {null, "https://evil.example.test"}) {
            MockHttpServletRequest request = mounted("POST");
            if (origin != null) {
                request.addHeader("Origin", origin);
            }
            MockFilterChain chain = new MockFilterChain();
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString()).contains("\"code\":\"AUTH_FORBIDDEN\"");
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Test
    @DisplayName("A-9: context 아래 POST에 허용 Origin이 있으면 통과한다")
    void contextMountedSignupWithAllowedOriginPasses() throws Exception {
        MockHttpServletRequest request = mounted("POST");
        request.addHeader("Origin", ORIGIN);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isSameAs(request);
    }

    @Test
    @DisplayName("A-9: POST가 아니거나 context 기준 경로가 다르면 검사하지 않는다")
    void otherRequestsAreNotSelected() throws Exception {
        MockHttpServletRequest get = mounted("GET");
        MockHttpServletRequest prefixed = new MockHttpServletRequest("POST", "/prefix" + SIGNUP);
        for (MockHttpServletRequest request : new MockHttpServletRequest[] {get, prefixed}) {
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).isSameAs(request);
        }
    }

    private static MockHttpServletRequest mounted(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/app" + SIGNUP);
        request.setContextPath("/app");
        return request;
    }
}
