package com.agrihungry.auth.config;

import com.agrihungry.auth.controller.RefreshCookieFactory;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.security.AvailabilityRateLimitFilter;
import com.agrihungry.auth.security.BearerAuthenticationFilter;
import com.agrihungry.auth.security.CredentialedRequestFilter;
import com.agrihungry.auth.security.SecurityErrorHandlers;
import com.agrihungry.auth.service.AccessAuthenticator;
import com.agrihungry.global.exception.ErrorResponseWriter;
import com.agrihungry.global.idempotency.IdempotencyKeys;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * Spring Security 설정(W08). 무상태 Bearer 인증이다.
 *
 * <ul>
 *   <li>기본은 모두 허용({@code permitAll})이라 기존 공개 API는 그대로 동작한다. 유효한 Bearer가 있으면 인증 정보({@code AuthenticatedMember})를 채운다(선택 인증).
 *   <li>보호 경로는 컨트롤러·서비스 메서드에 {@code @PreAuthorize("isAuthenticated()")}(필요 시 {@code hasRole})를 붙인다. 거부 시 401·403·503은 ProblemDetail이다.
 *   <li>CSRF 토큰은 쓰지 않는다. 쿠키를 읽는 A-5·A-6·A-9는 Origin 정확 일치 + application/json 본문 + SameSite=Lax로 방어한다.
 *   <li>CORS: {@code /api/v1/**}에 설정된 origin만 정확히 허용하고 자격 증명을 허용하며 {@code Retry-After}를 노출한다. A-5·A-6·A-9의 Origin 확인은 {@link CorsFilter}보다 앞에서
 *       실행되어 ProblemDetail 403을 유지한다.
 * </ul>
 *
 * 필터는 빈으로 등록하지 않고 체인에만 넣는다(서블릿 컨테이너에 중복 등록되지 않게 하고, WebMvc 슬라이스 테스트에 끌려가지 않게 한다).
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableConfigurationProperties(AuthProperties.class)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AccessAuthenticator authenticator,
            ErrorResponseWriter writer,
            AllowedOrigins allowedOrigins,
            AuthRateLimiter rateLimiter,
            ClientIpResolver ipResolver,
            RefreshCookieFactory cookies)
            throws Exception {
        SecurityErrorHandlers errors = new SecurityErrorHandlers(writer);
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource(allowedOrigins)))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .exceptionHandling(
                        handling -> handling.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .addFilterBefore(
                        new CredentialedRequestFilter(allowedOrigins, cookies.name(), writer), CorsFilter.class)
                .addFilterBefore(
                        new AvailabilityRateLimitFilter(rateLimiter, ipResolver, writer),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(
                        new BearerAuthenticationFilter(authenticator), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static CorsConfigurationSource corsConfigurationSource(AllowedOrigins allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins.values());
        configuration.setAllowedMethods(List.of(
                HttpMethod.GET.name(),
                HttpMethod.POST.name(),
                HttpMethod.PUT.name(),
                HttpMethod.PATCH.name(),
                HttpMethod.DELETE.name(),
                HttpMethod.OPTIONS.name()));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, IdempotencyKeys.HEADER));
        // Location: P-3(201) 응답의 임시 업로드 미리보기 경로를 교차 출처 FE가 읽을 수 있게 한다.
        configuration.setExposedHeaders(List.of(HttpHeaders.RETRY_AFTER, HttpHeaders.LOCATION));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", configuration);
        return source;
    }
}
