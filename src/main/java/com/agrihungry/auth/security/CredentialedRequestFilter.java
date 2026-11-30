package com.agrihungry.auth.security;

import com.agrihungry.auth.config.AllowedOrigins;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.ErrorResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 쿠키 자격 증명을 쓰는 A-5·A-6의 CSRF 방어. Spring CorsFilter보다 먼저, 세션을 읽기 전에 실행해 ProblemDetail 403 {@code AUTH_FORBIDDEN}을 유지한다.
 *
 * <ul>
 *   <li>A-5: 항상 {@code Origin}이 설정값과 정확히 같아야 한다(없음·불일치·중복 → 403).
 *   <li>A-6: refresh 쿠키가 실려 있으면 같은 규칙. 쿠키가 없으면 Origin 없는 Bearer 전용·빈 자격 증명 요청을 허용하되, Origin이 있으면 정확히 일치해야 한다.
 * </ul>
 *
 * Content-Type(application/json)과 본문 {@code {}} 검사는 모든 A-5·A-6에 대해 MVC 단계에서 기존 415·400 형식으로 처리한다.
 */
public class CredentialedRequestFilter extends OncePerRequestFilter {

    private static final String REFRESH = "/api/v1/auth/refresh";
    private static final String LOGOUT = "/api/v1/auth/logout";

    private final AllowedOrigins allowedOrigins;
    private final String cookieName;
    private final ErrorResponseWriter writer;

    public CredentialedRequestFilter(AllowedOrigins allowedOrigins, String cookieName, ErrorResponseWriter writer) {
        this.allowedOrigins = allowedOrigins;
        this.cookieName = cookieName;
        this.writer = writer;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !"POST".equals(request.getMethod()) || !(REFRESH.equals(uri) || LOGOUT.equals(uri));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        List<String> origins = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
        boolean originRequired = REFRESH.equals(request.getRequestURI()) || hasRefreshCookie(request);
        boolean valid =
                origins.isEmpty() ? !originRequired : origins.size() == 1 && allowedOrigins.matches(origins.get(0));
        if (!valid) {
            writer.write(request, response, ErrorCode.AUTH_FORBIDDEN, "허용되지 않은 Origin입니다.", List.of());
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean hasRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return false;
        }
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                return true;
            }
        }
        return false;
    }
}
