package com.agrihungry.auth.security;

import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorResponseWriter;
import com.agrihungry.global.exception.RateLimitExceededException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * A-1·A-2(이메일·닉네임 가용성 조회)의 공통 IP 제한(D04, 30회/분). 초과 시 429 {@code TOO_MANY_REQUESTS}와 {@code Retry-After}(초), 제한 저장소 장애 시 503
 * {@code AUTH_STATE_UNAVAILABLE}이며 제한 없이 통과시키지 않는다.
 */
public class AvailabilityRateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> PATHS =
            Set.of("/api/v1/members/email-availability", "/api/v1/members/nickname-availability");

    private final AuthRateLimiter limiter;
    private final ClientIpResolver ipResolver;
    private final ErrorResponseWriter writer;

    public AvailabilityRateLimitFilter(
            AuthRateLimiter limiter, ClientIpResolver ipResolver, ErrorResponseWriter writer) {
        this.limiter = limiter;
        this.ipResolver = ipResolver;
        this.writer = writer;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod()) || !PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            limiter.checkAvailability(ipResolver.resolve(request));
        } catch (RateLimitExceededException e) {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()));
            writer.write(request, response, e.getErrorCode());
            return;
        } catch (BusinessException e) {
            writer.write(request, response, e.getErrorCode());
            return;
        }
        chain.doFilter(request, response);
    }
}
