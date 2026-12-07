package com.agrihungry.auth.security;

import com.agrihungry.auth.service.AccessAuthenticator;
import com.agrihungry.auth.service.AccessAuthenticator.Outcome;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code Authorization: Bearer} access token으로 인증한다. 토큰이 없으면 아무것도 하지 않고(공개·선택 인증), 있으면 JWT·Redis·MySQL을 모두 확인한다.
 *
 * <p>이 필터는 직접 오류 응답을 쓰지 않는다. 실패 사유만 기록하고, 인증이 필요한 경로(예: {@code @PreAuthorize("isAuthenticated()")})에서
 * AuthenticationEntryPoint가 401 {@code AUTH_TOKEN_EXPIRED}·{@code AUTH_UNAUTHORIZED} 또는 503 {@code AUTH_STATE_UNAVAILABLE}로 바꾼다. 그래서 기존 공개 API는 만료·불량
 * 토큰이나 Redis 장애와 무관하게 동작한다. {@code /api/v1/auth/**}는 컨트롤러가 자격 증명을 직접 판단하므로 건너뛴다.
 */
public class BearerAuthenticationFilter extends OncePerRequestFilter {

    private static final String PREFIX = "bearer ";

    private final AccessAuthenticator authenticator;

    public BearerAuthenticationFilter(AccessAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    /** M-15 탈퇴 재인증 시작은 {@code /api/v1/auth/**} 아래지만 본인 Bearer가 필요하다. 이 POST 하나만 인증한다(M-16 콜백·A-* 경로는 그대로 건너뛴다). */
    private static final RequestMatcher WITHDRAWAL_REAUTH_START =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/oauth2/{provider}/reauth");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (WITHDRAWAL_REAUTH_START.matches(request)) {
            return false;
        }
        String uri = request.getRequestURI();
        return uri.equals("/api/v1/auth") || uri.startsWith("/api/v1/auth/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            authenticate(request, header.substring(PREFIX.length()).trim());
        }
        chain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, String token) {
        try {
            Outcome outcome = authenticator.authenticate(token);
            switch (outcome.status()) {
                case AUTHENTICATED -> {
                    AuthenticatedMember principal = outcome.principal();
                    SecurityContext context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                            principal,
                            null,
                            List.of(new SimpleGrantedAuthority(
                                    "ROLE_" + principal.role().name().toUpperCase(Locale.ROOT)))));
                    SecurityContextHolder.setContext(context);
                }
                case EXPIRED -> AuthFailures.record(request, ErrorCode.AUTH_TOKEN_EXPIRED);
                case UNAUTHORIZED -> AuthFailures.record(request, ErrorCode.AUTH_UNAUTHORIZED);
            }
        } catch (BusinessException e) {
            AuthFailures.record(request, e.getErrorCode());
        }
    }
}
