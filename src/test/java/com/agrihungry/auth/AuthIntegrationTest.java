package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * A-4·A-5·A-6과 Bearer 인증·요청 제한(W08)을 실제 MySQL·Redis(Testcontainers)로 검증한다. 시계는 {@link MutableClock}으로 고정해 만료·창을 결정적으로 움직인다. 각 테스트는
 * 시작 전에 회원 테이블과 Redis를 비워 다른 테스트 데이터와 독립이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class AuthIntegrationTest {

    private static final String EMAIL = "farmer@example.com";
    private static final String PASSWORD = "correct-horse-1";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String COOKIE = "refresh_token";
    private static final String PROTECTED = "/api/v1/test-auth/protected";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    @Autowired
    private AccessTokenService accessTokens;

    @MockitoSpyBean
    private AuthSessionStore sessionStore;

    @MockitoSpyBean
    private AuthRateLimiter rateLimiter;

    private long memberId;

    private record Tokens(String access, String refresh) {
        String sid() {
            return refresh.substring(0, 36);
        }
    }

    @BeforeEach
    void cleanUp() {
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
        memberId = insertMember(EMAIL, PASSWORD, "농부일", "USER", "ACTIVE");
    }

    // =====================================================================================
    // A-4 로그인
    // =====================================================================================

    @Test
    @DisplayName("로그인하면 access token(30분)과 HttpOnly refresh 쿠키를 내리고 Redis 세션에는 해시만 저장한다")
    void login_success() throws Exception {
        MvcResult result = login(" Farmer@Example.COM ", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(1800))
                .andExpect(jsonPath("$.memberId").doesNotExist())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        String access = JsonPath.read(body, "$.accessToken");
        Cookie cookie = result.getResponse().getCookie(COOKIE);
        assertThat(cookie).isNotNull();
        String refresh = cookie.getValue();
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie)
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/api/v1/auth")
                .contains("Max-Age=1209600")
                .doesNotContain("Secure"); // 테스트 프로필은 HTTP. 운영 프로필은 Secure(설정으로 검증).
        assertThat(body).doesNotContain(PASSWORD).doesNotContain(refresh);

        VerifiedAccessToken claims = accessTokens.verify(access).orElseThrow();
        assertThat(claims.memberId()).isEqualTo(memberId);
        assertThat(claims.sessionId()).isEqualTo(refresh.substring(0, 36));
        assertThat(claims.authVersion()).isZero();
        assertThat(claims.expiresAt()).isEqualTo(expectedExpiry());

        String sessionKey = "auth:session:" + claims.sessionId();
        Map<Object, Object> session = redis.opsForHash().entries(sessionKey);
        assertThat(session)
                .containsKeys("memberId", "refreshHash", "authVersion", "createdAt", "rotatedAt", "refreshExpiresAt");
        assertThat(session.get("refreshHash")).isEqualTo(RefreshTokenCodec.hash(refresh));
        assertThat(session.values().toString()).doesNotContain(refresh);
        assertThat(redis.opsForSet().members("auth:member:" + memberId + ":sessions"))
                .containsExactly(claims.sessionId());
        assertThat(redis.hasKey(sessionKey + ":used")).isFalse();
        assertThat(redis.getExpire(sessionKey))
                .isBetween(
                        Duration.ofDays(14).toSeconds() - 10,
                        Duration.ofDays(14).toSeconds());
        assertThat(redis.getExpire("auth:member:" + memberId + ":sessions"))
                .isBetween(
                        Duration.ofDays(14).toSeconds() - 10,
                        Duration.ofDays(14).toSeconds());
    }

    @Test
    @DisplayName("잘못된 비밀번호·없는 이메일·탈퇴·비밀번호 없는 계정은 모두 같은 401 AUTH_INVALID_CREDENTIALS이고 쿠키가 없다")
    void login_failures_areGeneric() throws Exception {
        insertMember("withdrawn@example.com", PASSWORD, "탈퇴자", "USER", "WITHDRAWN");
        insertMember("social@example.com", null, "소셜전용", "USER", "ACTIVE");

        List<String> bodies = new ArrayList<>();
        for (String[] attempt : new String[][] {
            {EMAIL, "wrong-password-1"},
            {"nobody@example.com", PASSWORD},
            {"withdrawn@example.com", PASSWORD},
            {"social@example.com", PASSWORD},
            {EMAIL, "가".repeat(30)} // 72바이트 초과
        }) {
            MvcResult result = login(attempt[0], attempt[1], "198.51.100." + (bodies.size() + 1))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_INVALID_CREDENTIALS"))
                    .andExpect(header().doesNotExist("Set-Cookie"))
                    .andReturn();
            bodies.add(result.getResponse().getContentAsString().replaceAll("\"instance\":\"[^\"]*\"", ""));
        }
        assertThat(bodies).allMatch(bodies.get(0)::equals);
        assertThat(keys("auth:session:*")).isEmpty();
    }

    @Test
    @DisplayName("로그인 입력 형식 오류는 400 INVALID_INPUT이다")
    void login_invalidInput() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        login("not-an-email", PASSWORD).andExpect(status().isBadRequest());
        login(EMAIL, "").andExpect(status().isBadRequest());
        login(EMAIL, "x".repeat(1001)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("이메일 실패 5회/15분: 6번째는 올바른 비밀번호여도 429+Retry-After, 없는 이메일도 같은 규칙, 창이 지나면 풀린다")
    void login_emailLimit() throws Exception {
        for (String email : new String[] {EMAIL, "ghost@example.com"}) {
            for (int i = 0; i < 5; i++) {
                login(email, "wrong-password-1", "198.51.100." + (i + 1)).andExpect(status().isUnauthorized());
            }
            MvcResult limited = login(email, PASSWORD, "198.51.100.99")
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                    .andReturn();
            long retryAfter = Long.parseLong(limited.getResponse().getHeader("Retry-After"));
            assertThat(retryAfter).isBetween(1L, 900L);
            assertThat(limited.getResponse().getHeader("Set-Cookie")).isNull();
        }
        // 다른 이메일은 영향이 없다.
        insertMember("other@example.com", PASSWORD, "다른농부", "USER", "ACTIVE");
        login("other@example.com", PASSWORD, "198.51.100.77").andExpect(status().isOk());

        // 창이 끝나면(최대 15분 + 여유) 다시 시도할 수 있다. 잠금이 창 밖으로 이어지지 않는다.
        clock.advance(Duration.ofMinutes(16));
        login(EMAIL, PASSWORD, "198.51.100.99").andExpect(status().isOk());
    }

    @Test
    @DisplayName("성공한 로그인은 실패 횟수를 소모하지 않는다(연속 7회 성공)")
    void login_successDoesNotConsumeLimit() throws Exception {
        for (int i = 0; i < 7; i++) {
            login(EMAIL, PASSWORD).andExpect(status().isOk());
        }
        login(EMAIL, "wrong-password-1").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("IP 실패 30회/15분: 이메일이 달라도 31번째는 429이고 X-Forwarded-For 위조는 소용없으며 다른 IP는 영향이 없다")
    void login_ipLimit_ignoresForwardedFor() throws Exception {
        for (int i = 0; i < 30; i++) {
            mockMvc.perform(loginRequest("nobody" + i + "@example.com", PASSWORD, "198.51.100.10")
                            .header("X-Forwarded-For", "203.0.113." + i))
                    .andExpect(status().isUnauthorized());
        }
        // 올바른 계정이어도 같은 IP면 제한(어느 한쪽 초과 = ANY)
        mockMvc.perform(loginRequest(EMAIL, PASSWORD, "198.51.100.10").header("X-Forwarded-For", "203.0.113.200"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        login(EMAIL, PASSWORD, "198.51.100.11").andExpect(status().isOk());
    }

    @Test
    @DisplayName("같은 이메일로 동시에 20번 틀려도 검증은 5번만 수행되고 나머지는 429다(우회 없음)")
    void login_concurrentAttempts_bounded() throws Exception {
        List<Integer> statuses = runConcurrently(
                20,
                () -> login(EMAIL, "wrong-password-1").andReturn().getResponse().getStatus());

        assertThat(statuses.stream().filter(s -> s == 401).count()).isEqualTo(5);
        assertThat(statuses.stream().filter(s -> s == 429).count()).isEqualTo(15);
    }

    @Test
    @DisplayName("제한 저장소가 불가하면 로그인은 503 AUTH_STATE_UNAVAILABLE이고 세션을 만들지 않는다")
    void login_rateStoreDown_is503() throws Exception {
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(rateLimiter)
                .reserveLogin(anyString(), anyString());

        login(EMAIL, PASSWORD)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(keys("auth:session:*")).isEmpty();
    }

    @Test
    @DisplayName("세션 저장에 실패하면 토큰을 발급하지 않고 503이며 실패 횟수도 소모하지 않는다")
    void login_sessionStoreDown_is503() throws Exception {
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .create(anyString(), anyLong(), anyInt(), anyString(), any(), any());

        for (int i = 0; i < 6; i++) {
            login(EMAIL, PASSWORD)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
                    .andExpect(header().doesNotExist("Set-Cookie"));
        }
    }

    // =====================================================================================
    // Bearer 인증 · 보호/선택 경로
    // =====================================================================================

    @Test
    @DisplayName("보호 경로: 토큰 없음·불량은 401 AUTH_UNAUTHORIZED, 유효하면 200. 선택 경로는 항상 통과한다")
    void bearer_protectedAndOptional() throws Exception {
        Tokens t = loginOk(EMAIL);

        mockMvc.perform(get(PROTECTED))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer garbage"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(memberId))
                .andExpect(jsonPath("$.sessionId").value(t.sid()));

        mockMvc.perform(get("/api/v1/test-auth/optional"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));
        mockMvc.perform(get("/api/v1/test-auth/optional").header("Authorization", "Bearer garbage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));
        mockMvc.perform(get("/api/v1/test-auth/optional").header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.memberId").value(memberId));
    }

    @Test
    @DisplayName("권한 검사: USER는 403 AUTH_FORBIDDEN, ADMIN은 통과")
    void bearer_roles() throws Exception {
        insertMember("admin@example.com", PASSWORD, "관리자", "ADMIN", "ACTIVE");
        Tokens user = loginOk(EMAIL);
        Tokens admin = loginOk("admin@example.com");

        mockMvc.perform(get("/api/v1/test-auth/admin").header("Authorization", "Bearer " + user.access()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        mockMvc.perform(get("/api/v1/test-auth/admin").header("Authorization", "Bearer " + admin.access()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("만료된 토큰은 세션·회원·버전이 모두 유효할 때만 AUTH_TOKEN_EXPIRED, 그 밖에는 AUTH_UNAUTHORIZED")
    void bearer_expired_splitsOnLiveSession() throws Exception {
        Tokens t = loginOk(EMAIL);
        clock.advance(Duration.ofMinutes(31));

        expectProtected(t.access(), "AUTH_TOKEN_EXPIRED");

        // 서명이 변조된 만료 토큰은 ‘만료’가 아니라 무효다.
        String forged = t.access().substring(0, t.access().lastIndexOf('.') + 1)
                + flip(t.access().substring(t.access().lastIndexOf('.') + 1));
        expectProtected(forged, "AUTH_UNAUTHORIZED");

        // 비밀번호 재설정 등으로 버전이 올라간 경우
        jdbc.update("UPDATE member SET auth_version = auth_version + 1 WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
        jdbc.update("UPDATE member SET auth_version = auth_version - 1 WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_TOKEN_EXPIRED");

        // 탈퇴한 회원
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
        jdbc.update("UPDATE member SET status = 'ACTIVE', withdrawn_at = NULL WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_TOKEN_EXPIRED");

        // 세션이 사라진 경우(Redis 유실·폐기)
        redis.delete("auth:session:" + t.sid());
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
    }

    @Test
    @DisplayName("만료 전 토큰도 세션 폐기·회원 탈퇴·버전 불일치면 401 AUTH_UNAUTHORIZED(Redis와 MySQL 모두 확인)")
    void bearer_live_requiresRedisAndMysql() throws Exception {
        Tokens t = loginOk(EMAIL);
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk());

        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
        jdbc.update("UPDATE member SET status = 'ACTIVE', withdrawn_at = NULL WHERE id = ?", memberId);

        jdbc.update("UPDATE member SET auth_version = 5 WHERE id = ?", memberId);
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
        jdbc.update("UPDATE member SET auth_version = 0 WHERE id = ?", memberId);
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk());

        redis.delete("auth:session:" + t.sid());
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
    }

    @Test
    @DisplayName("Redis 조회 장애는 보호 경로에서 503 AUTH_STATE_UNAVAILABLE(401과 구분)이고 공개 API는 영향이 없다")
    void bearer_redisDown_is503ForProtectedOnly() throws Exception {
        Tokens t = loginOk(EMAIL);
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .find(anyString());

        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"));
        mockMvc.perform(get("/api/v1/members/email-availability")
                        .param("email", "free@example.com")
                        .header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("기존 공개 API(가입·가용성 조회·OpenAPI)는 만료·불량 Authorization 헤더가 있어도 그대로 동작한다")
    void publicApis_unaffected() throws Exception {
        Tokens t = loginOk(EMAIL);
        clock.advance(Duration.ofMinutes(31));

        for (String authorization : new String[] {"Bearer garbage", "Bearer " + t.access(), "Basic abc"}) {
            mockMvc.perform(get("/api/v1/members/email-availability")
                            .param("email", "free@example.com")
                            .header("Authorization", authorization))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.available").value(true));
            mockMvc.perform(post("/api/v1/members")
                            .header("Authorization", authorization)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"new" + authorization.length() + "@example.com\",\"password\":\""
                                    + PASSWORD
                                    + "\",\"nickname\":\"가입" + authorization.length()
                                    + "\",\"agreements\":{\"terms\":true,\"privacy\":true}}"))
                    .andExpect(status().isCreated());
        }
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }

    // =====================================================================================
    // A-5 재발급
    // =====================================================================================

    @Test
    @DisplayName("재발급하면 refresh를 회전하고 새 access를 내리며 TTL을 문서대로 갱신한다(세션·used 동일, 회원 인덱스는 줄이지 않음)")
    void refresh_rotates() throws Exception {
        Tokens t = loginOk(EMAIL);
        String sessionKey = "auth:session:" + t.sid();
        String indexKey = "auth:member:" + memberId + ":sessions";
        redis.expire(indexKey, Duration.ofDays(20)); // 더 늦게 만료되는 다른 세션이 있는 상황
        redis.expire(sessionKey, Duration.ofDays(1)); // 갱신되는지 보기 위해 일부러 줄여 둔다
        clock.advance(Duration.ofMinutes(5));

        MvcResult result = refresh(t.refresh())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(1800))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        Tokens rotated = tokensFrom(result);

        assertThat(rotated.refresh()).isNotEqualTo(t.refresh());
        assertThat(rotated.sid()).isEqualTo(t.sid());
        assertThat(result.getResponse().getHeader("Set-Cookie"))
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/api/v1/auth")
                .contains("Max-Age=1209600");
        VerifiedAccessToken claims = accessTokens.verify(rotated.access()).orElseThrow();
        assertThat(claims.sessionId()).isEqualTo(t.sid());
        assertThat(claims.expiresAt()).isEqualTo(expectedExpiry());

        assertThat(redis.opsForHash().get(sessionKey, "refreshHash"))
                .isEqualTo(RefreshTokenCodec.hash(rotated.refresh()));
        assertThat(redis.opsForSet().members(sessionKey + ":used"))
                .containsExactly(RefreshTokenCodec.hash(t.refresh()));
        long fullTtl = Duration.ofDays(14).toSeconds();
        long sessionTtl = redis.getExpire(sessionKey);
        long usedTtl = redis.getExpire(sessionKey + ":used");
        assertThat(sessionTtl).isBetween(fullTtl - 10, fullTtl);
        assertThat(Math.abs(sessionTtl - usedTtl)).isLessThanOrEqualTo(2);
        assertThat(redis.getExpire(indexKey)).isGreaterThan(Duration.ofDays(19).toSeconds());
    }

    @Test
    @DisplayName("이미 회전된 refresh를 다시 쓰면 401 AUTH_REFRESH_REUSED로 그 세션만 폐기하고 복구하지 않는다")
    void refresh_reuse_killsOnlyThatSession() throws Exception {
        Tokens first = loginOk(EMAIL);
        Tokens other = loginOk(EMAIL); // 같은 회원의 다른 기기
        Tokens second =
                tokensFrom(refresh(first.refresh()).andExpect(status().isOk()).andReturn());

        MvcResult reused = refresh(first.refresh())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REFRESH_REUSED"))
                .andReturn();
        assertThat(reused.getResponse().getHeader("Set-Cookie"))
                .contains("Max-Age=0")
                .contains("Path=/api/v1/auth");

        assertThat(redis.hasKey("auth:session:" + first.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + first.sid() + ":used")).isFalse();
        assertThat(redis.opsForSet().members("auth:member:" + memberId + ":sessions"))
                .containsExactly(other.sid());

        // 회전으로 받은 새 토큰도 되살아나지 않는다.
        refresh(second.refresh())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        expectProtected(second.access(), "AUTH_UNAUTHORIZED");
        // 다른 기기는 그대로다.
        refresh(other.refresh()).andExpect(status().isOk());
    }

    @Test
    @DisplayName("같은 refresh를 동시에 두 번 보내면 하나만 회전하고 하나는 AUTH_REFRESH_REUSED이며 세션은 닫힌다")
    void refresh_concurrent_oneWins() throws Exception {
        for (int round = 0; round < 3; round++) {
            Tokens t = loginOk(EMAIL);

            List<MvcResult> results =
                    runConcurrently(2, () -> refresh(t.refresh()).andReturn());

            List<Integer> statuses = results.stream()
                    .map(r -> r.getResponse().getStatus())
                    .sorted()
                    .toList();
            assertThat(statuses).containsExactly(200, 401);
            MvcResult loser = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 401)
                    .findFirst()
                    .orElseThrow();
            assertThat((String) JsonPath.read(loser.getResponse().getContentAsString(), "$.code"))
                    .isEqualTo("AUTH_REFRESH_REUSED");
            assertThat(redis.hasKey("auth:session:" + t.sid())).isFalse();
        }
    }

    @Test
    @DisplayName("쿠키 없음·형식 오류·없는 세션·틀린 secret은 401 AUTH_UNAUTHORIZED이고 틀린 secret은 살아 있는 세션을 건드리지 않는다")
    void refresh_unauthorized_cases() throws Exception {
        Tokens t = loginOk(EMAIL);
        String wrongSecret = t.sid() + "." + "A".repeat(43);
        String unknownSid = "00000000-0000-4000-8000-000000000000." + "A".repeat(43);

        for (String cookie :
                new String[] {null, "garbage", unknownSid, wrongSecret, t.sid() + ":used." + "A".repeat(43)}) {
            refresh(cookie)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        }
        assertThat(redis.opsForHash().get("auth:session:" + t.sid(), "refreshHash"))
                .isEqualTo(RefreshTokenCodec.hash(t.refresh()));
        refresh(t.refresh()).andExpect(status().isOk());
    }

    @Test
    @DisplayName("탈퇴·비활성 회원이거나 auth_version이 달라졌으면 재발급은 401 AUTH_UNAUTHORIZED이고 회전하지 않는다")
    void refresh_inactiveOrVersionMismatch() throws Exception {
        Tokens withdrawn = loginOk(EMAIL);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);
        refresh(withdrawn.refresh())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        assertThat(redis.hasKey("auth:session:" + withdrawn.sid())).isFalse();
        jdbc.update("UPDATE member SET status = 'ACTIVE', withdrawn_at = NULL WHERE id = ?", memberId);

        Tokens versioned = loginOk(EMAIL);
        jdbc.update("UPDATE member SET auth_version = auth_version + 1 WHERE id = ?", memberId);
        refresh(versioned.refresh())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        assertThat(redis.hasKey("auth:session:" + versioned.sid())).isFalse();
    }

    @Test
    @DisplayName(
            "저장소 장애는 안전한 503 AUTH_STATE_UNAVAILABLE, 회전 명령 이후의 불명은 503 AUTH_REFRESH_OUTCOME_UNKNOWN이며 둘 다 쿠키를 건드리지 않는다")
    void refresh_503Split() throws Exception {
        Tokens t = loginOk(EMAIL);
        String hashBefore = RefreshTokenCodec.hash(t.refresh());

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .find(anyString());
        refresh(t.refresh())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        org.mockito.Mockito.reset(sessionStore);

        doThrow(new BusinessException(ErrorCode.AUTH_REFRESH_OUTCOME_UNKNOWN))
                .when(sessionStore)
                .rotate(anyString(), anyLong(), anyString(), anyString(), anyInt(), any(), any());
        refresh(t.refresh())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_REFRESH_OUTCOME_UNKNOWN"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        org.mockito.Mockito.reset(sessionStore);

        assertThat(redis.opsForHash().get("auth:session:" + t.sid(), "refreshHash"))
                .isEqualTo(hashBefore);
    }

    @Test
    @DisplayName("A-5·A-6은 설정된 Origin과 정확히 같아야 하고(세션 처리 전에 403), application/json이어야 하며(415) 본문은 {} 뿐이어야 한다(400)")
    void credentialedRequests_originContentTypeBody() throws Exception {
        Tokens t = loginOk(EMAIL);
        String hashBefore = RefreshTokenCodec.hash(t.refresh());

        for (String path : new String[] {"/api/v1/auth/refresh", "/api/v1/auth/logout"}) {
            for (String origin :
                    new String[] {null, "http://evil.example", "http://localhost:5173/", "null", "HTTP://LOCALHOST:5173"
                    }) {
                MockHttpServletRequestBuilder request = post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .cookie(new Cookie(COOKIE, t.refresh()))
                        .header("Authorization", "Bearer " + t.access());
                if (origin != null) {
                    request.header("Origin", origin);
                }
                mockMvc.perform(request)
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"))
                        .andExpect(header().doesNotExist("Set-Cookie"));
            }
            // Origin이 틀리면 Content-Type 오류보다 먼저 403이다.
            mockMvc.perform(post(path)
                            .header("Origin", "http://evil.example")
                            .contentType(MediaType.TEXT_PLAIN)
                            .content("{}"))
                    .andExpect(status().isForbidden());
            // 허용된 두 번째 Origin
            mockMvc.perform(post(path)
                            .header("Origin", "https://app.example.test")
                            .contentType(MediaType.TEXT_PLAIN)
                            .content("{}"))
                    .andExpect(status().isUnsupportedMediaType());

            mockMvc.perform(post(path)
                            .header("Origin", ORIGIN)
                            .contentType(MediaType.TEXT_PLAIN)
                            .content("{}")
                            .cookie(new Cookie(COOKIE, t.refresh())))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
            mockMvc.perform(post(path).header("Origin", ORIGIN).cookie(new Cookie(COOKIE, t.refresh())))
                    .andExpect(status().isUnsupportedMediaType());
            for (String body : new String[] {"{\"a\":1}", "[]", "null", "", "{broken"}) {
                mockMvc.perform(post(path)
                                .header("Origin", ORIGIN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body)
                                .cookie(new Cookie(COOKIE, t.refresh())))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
            }
        }
        // 어떤 거부도 세션을 바꾸지 않았다.
        assertThat(redis.opsForHash().get("auth:session:" + t.sid(), "refreshHash"))
                .isEqualTo(hashBefore);
        assertThat(redis.hasKey("auth:session:" + t.sid() + ":used")).isFalse();
    }

    // =====================================================================================
    // A-6 로그아웃
    // =====================================================================================

    @Test
    @DisplayName("access로 로그아웃하면 현재 기기 세션만 폐기하고 같은 범위의 쿠키를 지운 뒤 204, 다른 기기는 유지된다")
    void logout_currentDeviceOnly() throws Exception {
        Tokens a = loginOk(EMAIL);
        Tokens b = loginOk(EMAIL);

        MvcResult result = logout(a.access(), a.refresh())
                .andExpect(status().isNoContent())
                .andReturn();

        assertThat(result.getResponse().getHeader("Set-Cookie"))
                .startsWith(COOKIE + "=;")
                .contains("Max-Age=0")
                .contains("Path=/api/v1/auth")
                .contains("HttpOnly")
                .contains("SameSite=Lax");
        assertThat(redis.hasKey("auth:session:" + a.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + a.sid() + ":used")).isFalse();
        assertThat(redis.opsForSet().members("auth:member:" + memberId + ":sessions"))
                .containsExactly(b.sid());
        expectProtected(a.access(), "AUTH_UNAUTHORIZED");
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + b.access()))
                .andExpect(status().isOk());
        refresh(b.refresh()).andExpect(status().isOk());

        // 멱등: 이미 없으면 다시 204
        logout(a.access(), a.refresh()).andExpect(status().isNoContent());
        logout(null, null).andExpect(status().isNoContent()).andExpect(header().exists("Set-Cookie"));
    }

    @Test
    @DisplayName("access 없이 refresh 쿠키만으로도 로그아웃할 수 있고, 만료된 access와 함께여도 유효한 refresh가 폐기한다")
    void logout_byRefreshOnly_andExpiredAccess() throws Exception {
        Tokens a = loginOk(EMAIL);
        logout(null, a.refresh()).andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + a.sid())).isFalse();

        Tokens b = loginOk(EMAIL);
        clock.advance(Duration.ofMinutes(31));
        logout(b.access(), b.refresh()).andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + b.sid())).isFalse();
    }

    @Test
    @DisplayName("만료된 access만으로는 폐기하지 못한다(204·쿠키 삭제지만 세션은 그대로)")
    void logout_expiredAccessAlone_cannotRevoke() throws Exception {
        Tokens t = loginOk(EMAIL);
        clock.advance(Duration.ofMinutes(31));

        logout(t.access(), null).andExpect(status().isNoContent()).andExpect(header().exists("Set-Cookie"));

        assertThat(redis.hasKey("auth:session:" + t.sid())).isTrue();
    }

    @Test
    @DisplayName("access와 refresh가 같은 세션이면 한 번만 폐기하고, 서로 다른 세션이면 400 INVALID_INPUT으로 아무것도 바꾸지 않는다")
    void logout_collision() throws Exception {
        Tokens a = loginOk(EMAIL);
        Tokens b = loginOk(EMAIL);

        logout(a.access(), b.refresh())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(redis.hasKey("auth:session:" + a.sid())).isTrue();
        assertThat(redis.hasKey("auth:session:" + b.sid())).isTrue();
        assertThat(redis.opsForSet().members("auth:member:" + memberId + ":sessions"))
                .containsExactlyInAnyOrder(a.sid(), b.sid());

        logout(a.access(), a.refresh()).andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + a.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + b.sid())).isTrue();
    }

    @Test
    @DisplayName("refresh는 sid 문자열이 아니라 실제 제시한 해시로 검증한다(회전 전 토큰·sid만 맞춘 위조는 세션을 폐기하지 못한다)")
    void logout_verifiesPresentedHash() throws Exception {
        Tokens t = loginOk(EMAIL);
        Tokens rotated =
                tokensFrom(refresh(t.refresh()).andExpect(status().isOk()).andReturn());
        String forged = t.sid() + "." + "B".repeat(43);

        logout(null, t.refresh()).andExpect(status().isNoContent()); // 회전 전(소비된) 토큰
        logout(null, forged).andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + t.sid())).isTrue();
        assertThat(redis.opsForHash().get("auth:session:" + t.sid(), "refreshHash"))
                .isEqualTo(RefreshTokenCodec.hash(rotated.refresh()));

        // 유효한 access가 함께 오면 그 access가 usable이므로 폐기된다(낡은 쿠키가 막지 않는다).
        logout(rotated.access(), forged).andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + t.sid())).isFalse();
    }

    @Test
    @DisplayName("비활성 회원의 자격 증명은 usable이 아니므로 로그아웃은 204지만 세션을 건드리지 않는다")
    void logout_inactiveMember_notUsable() throws Exception {
        Tokens t = loginOk(EMAIL);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);

        logout(t.access(), t.refresh()).andExpect(status().isNoContent());

        assertThat(redis.hasKey("auth:session:" + t.sid())).isTrue();
    }

    @Test
    @DisplayName("Redis를 확인할 수 없으면 로그아웃은 503이고 쿠키를 지우지 않는다")
    void logout_redisUncertain_is503() throws Exception {
        Tokens t = loginOk(EMAIL);

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .find(anyString());
        logout(t.access(), t.refresh())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        org.mockito.Mockito.reset(sessionStore);

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessionStore)
                .revoke(anyString(), anyLong(), any(), any());
        logout(t.access(), t.refresh())
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"));
        org.mockito.Mockito.reset(sessionStore);

        assertThat(redis.hasKey("auth:session:" + t.sid())).isTrue();
    }

    @Test
    @DisplayName("검증 뒤 폐기 직전에 refresh가 회전해도, 검증된 sid·회원·authVersion으로 그 세션을 폐기한다(해시 재확인 없음)")
    void logout_revokesEvenIfRefreshRotatesBeforeRevoke() throws Exception {
        Tokens refreshOnly = loginOk(EMAIL);
        Tokens both = loginOk(EMAIL);
        doAnswer(invocation -> {
                    String sid = invocation.getArgument(0);
                    Tokens target = sid.equals(refreshOnly.sid()) ? refreshOnly : both;
                    refresh(target.refresh()).andExpect(status().isOk()); // 검증과 폐기 사이에 회전
                    return invocation.callRealMethod();
                })
                .when(sessionStore)
                .revoke(anyString(), anyLong(), any(), any());

        logout(null, refreshOnly.refresh()).andExpect(status().isNoContent());
        logout(both.access(), both.refresh()).andExpect(status().isNoContent());

        assertThat(redis.hasKey("auth:session:" + refreshOnly.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + both.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + refreshOnly.sid() + ":used")).isFalse();
        assertThat(redis.opsForSet().members("auth:member:" + memberId + ":sessions"))
                .isEmpty();
    }

    // =====================================================================================
    // 일반 가입(HTTP) → 같은 회원 A-4 → A-5 → A-6 단일 흐름
    // =====================================================================================

    @Test
    @DisplayName("HTTP로 가입한 회원은 자동 로그인 없이 저장되고, 그 회원으로 로그인·재발급 회전·로그아웃하면 현재 세션만 닫혀 이후 access·refresh가 401이다")
    void signupThenLoginRefreshLogout_sameMember() throws Exception {
        String signupEmail = "newfarmer@example.com";
        // 기본 테스트 설정은 승인 문서 버전이 없으므로 documentVersion 없이 필수 동의만 보낸다(MemberSignupIntegrationTest와 같은 계약).
        MvcResult signup = mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\" NewFarmer@Example.COM \",\"password\":\"" + PASSWORD
                                + "\",\"nickname\":\"새농부\","
                                + "\"agreements\":{\"terms\":true,\"privacy\":true,\"marketing\":true}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(signupEmail))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andReturn();
        String signupBody = signup.getResponse().getContentAsString();
        long signedUpId = ((Number) JsonPath.read(signupBody, "$.memberId")).longValue();
        assertThat(signedUpId).isNotEqualTo(memberId);
        assertThat(signup.getResponse().getHeader("Location")).isEqualTo("/api/v1/members/" + signedUpId);
        assertThat(signupBody).doesNotContain(PASSWORD).doesNotContainIgnoringCase("token");

        Map<String, Object> row =
                jdbc.queryForMap("SELECT email, role, status, auth_version FROM member WHERE id = ?", signedUpId);
        assertThat(row.get("email")).isEqualTo(signupEmail);
        assertThat(row.get("role")).isEqualTo("USER");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) row.get("auth_version")).intValue()).isZero();
        Map<String, Object> consent =
                jdbc.queryForMap("SELECT * FROM member_signup_consent WHERE member_id = ?", signedUpId);
        assertThat(((Number) consent.get("terms_accepted")).intValue()).isEqualTo(1);
        assertThat(((Number) consent.get("privacy_accepted")).intValue()).isEqualTo(1);
        assertThat(((Number) consent.get("marketing_accepted")).intValue()).isEqualTo(1);
        assertThat(consent.get("accepted_at")).isNotNull();
        assertThat(consent).containsEntry("document_version", null);
        // 가입은 로그인하지 않는다: 세션이 없다.
        assertThat(keys("auth:session:*")).isEmpty();
        assertThat(redis.hasKey("auth:member:" + signedUpId + ":sessions")).isFalse();

        // A-4: 가입한 그 회원으로 로그인한다.
        MvcResult loggedIn = login(signupEmail, PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(1800))
                .andReturn();
        Tokens t = tokensFrom(loggedIn);
        assertThat(loggedIn.getResponse().getHeader("Set-Cookie"))
                .startsWith(COOKIE + "=" + t.refresh())
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/api/v1/auth")
                .contains("Max-Age=1209600");
        VerifiedAccessToken claims = accessTokens.verify(t.access()).orElseThrow();
        assertThat(claims.memberId()).isEqualTo(signedUpId);
        assertThat(claims.sessionId()).isEqualTo(t.sid());
        assertThat(claims.authVersion()).isZero();
        assertThat(claims.expired()).isFalse();
        String sessionKey = "auth:session:" + t.sid();
        String indexKey = "auth:member:" + signedUpId + ":sessions";
        assertThat(redis.opsForHash().entries(sessionKey))
                .containsEntry("memberId", String.valueOf(signedUpId))
                .containsEntry("refreshHash", RefreshTokenCodec.hash(t.refresh()));
        assertThat(redis.opsForSet().members(indexKey)).containsExactly(t.sid());
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(signedUpId))
                .andExpect(jsonPath("$.sessionId").value(t.sid()));

        // 같은 회원의 다른 기기. 로그아웃은 현재 기기만 닫아야 한다.
        Tokens otherDevice = loginOk(signupEmail);
        assertThat(otherDevice.sid()).isNotEqualTo(t.sid());

        // A-5: 회전. 같은 세션에 새 refresh·새 access, 이전 refresh 해시는 used로 옮겨진다.
        clock.advance(Duration.ofMinutes(5));
        MvcResult refreshed = refresh(t.refresh())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(1800))
                .andReturn();
        Tokens rotated = tokensFrom(refreshed);
        assertThat(rotated.refresh()).isNotEqualTo(t.refresh());
        assertThat(rotated.access()).isNotEqualTo(t.access());
        assertThat(rotated.sid()).isEqualTo(t.sid());
        assertThat(refreshed.getResponse().getHeader("Set-Cookie"))
                .startsWith(COOKIE + "=" + rotated.refresh())
                .contains("Path=/api/v1/auth")
                .contains("Max-Age=1209600");
        VerifiedAccessToken rotatedClaims =
                accessTokens.verify(rotated.access()).orElseThrow();
        assertThat(rotatedClaims.memberId()).isEqualTo(signedUpId);
        assertThat(rotatedClaims.sessionId()).isEqualTo(t.sid());
        assertThat(rotatedClaims.expiresAt()).isEqualTo(expectedExpiry());
        assertThat(redis.opsForHash().get(sessionKey, "refreshHash"))
                .isEqualTo(RefreshTokenCodec.hash(rotated.refresh()));
        assertThat(redis.opsForSet().members(sessionKey + ":used"))
                .containsExactly(RefreshTokenCodec.hash(t.refresh()));
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + rotated.access()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(signedUpId));

        // A-6: 회전된 자격 증명으로 로그아웃한다.
        MvcResult loggedOut = logout(rotated.access(), rotated.refresh())
                .andExpect(status().isNoContent())
                .andReturn();
        assertThat(loggedOut.getResponse().getHeader("Set-Cookie"))
                .startsWith(COOKIE + "=;")
                .contains("Max-Age=0")
                .contains("Path=/api/v1/auth");
        assertThat(redis.hasKey(sessionKey)).isFalse();
        assertThat(redis.hasKey(sessionKey + ":used")).isFalse();
        assertThat(redis.opsForSet().members(indexKey)).containsExactly(otherDevice.sid());

        // 로그아웃 후: 이 세션의 access(회전 전·후 모두 아직 만료 전)와 refresh(회전 전·후)는 401 AUTH_UNAUTHORIZED다.
        assertThat(accessTokens.verify(rotated.access()).orElseThrow().expired())
                .isFalse();
        assertThat(accessTokens.verify(t.access()).orElseThrow().expired()).isFalse();
        expectProtected(rotated.access(), "AUTH_UNAUTHORIZED");
        expectProtected(t.access(), "AUTH_UNAUTHORIZED");
        for (String stale : new String[] {rotated.refresh(), t.refresh()}) {
            refresh(stale)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        }
        assertThat(redis.hasKey(sessionKey)).isFalse();

        // 다른 기기와 회원 행은 그대로다(전체 폐기 아님).
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + otherDevice.access()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(signedUpId))
                .andExpect(jsonPath("$.sessionId").value(otherDevice.sid()));
        refresh(otherDevice.refresh()).andExpect(status().isOk());
        assertThat(jdbc.queryForObject(
                        "SELECT status = 'ACTIVE' AND auth_version = 0 FROM member WHERE id = ?",
                        Boolean.class,
                        signedUpId))
                .isTrue();
    }

    // =====================================================================================
    // CORS · Origin 없는 A-6
    // =====================================================================================

    @Test
    @DisplayName("허용된 origin의 브라우저 preflight는 통과(자격 증명 허용)하고, 허용되지 않은 origin은 거부하며, Retry-After를 노출한다")
    void cors_preflightAndExposedHeaders() throws Exception {
        for (String path : new String[] {"/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout"}) {
            for (String origin : new String[] {ORIGIN, "https://app.example.test"}) {
                mockMvc.perform(options(path)
                                .header("Origin", origin)
                                .header("Access-Control-Request-Method", "POST")
                                .header("Access-Control-Request-Headers", "content-type,authorization"))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Access-Control-Allow-Origin", origin))
                        .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
            }
            mockMvc.perform(options(path)
                            .header("Origin", "http://evil.example")
                            .header("Access-Control-Request-Method", "POST"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/v1/members/email-availability")
                        .param("email", "free@example.com")
                        .header("Origin", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().string(
                                "Access-Control-Expose-Headers", org.hamcrest.Matchers.containsString("Retry-After")));
    }

    @Test
    @DisplayName("쿠키 없는 로그아웃은 Origin 없이도 허용(Bearer 전용·빈 자격 증명)하되 Origin이 있으면 정확히 일치해야 하고, JSON 본문 검증은 그대로다")
    void logout_withoutCookie_allowsMissingOrigin() throws Exception {
        Tokens t = loginOk(EMAIL);

        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .header("Authorization", "Bearer " + t.access()))
                .andExpect(status().isNoContent());
        assertThat(redis.hasKey("auth:session:" + t.sid())).isFalse();

        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNoContent())
                .andExpect(header().exists("Set-Cookie"));

        Tokens other = loginOk(EMAIL);
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .header("Origin", "http://evil.example")
                        .header("Authorization", "Bearer " + other.access()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("{}")
                        .header("Authorization", "Bearer " + other.access()))
                .andExpect(status().isUnsupportedMediaType());
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"a\":1}")
                        .header("Authorization", "Bearer " + other.access()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        assertThat(redis.hasKey("auth:session:" + other.sid())).isTrue();

        // A-5는 쿠키가 없어도 Origin이 항상 필요하다.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    }

    // =====================================================================================
    // A-1·A-2 요청 제한
    // =====================================================================================

    @Test
    @DisplayName("가용성 조회(A-1·A-2)는 IP당 30회/분을 공유하고 31번째는 429+Retry-After, 위조 XFF는 무시, 창이 지나면 풀린다")
    void availability_sharedIpLimit() throws Exception {
        for (int i = 0; i < 30; i++) {
            String path = i % 2 == 0 ? "/api/v1/members/email-availability" : "/api/v1/members/nickname-availability";
            String param = i % 2 == 0 ? "email" : "nickname";
            String value = i % 2 == 0 ? "free" + i + "@example.com" : "닉" + i;
            mockMvc.perform(get(path)
                            .param(param, value)
                            .with(remote("198.51.100.20"))
                            .header("X-Forwarded-For", "203.0.113." + i))
                    .andExpect(status().isOk());
        }
        MvcResult limited = mockMvc.perform(get("/api/v1/members/nickname-availability")
                        .param("nickname", "초과")
                        .with(remote("198.51.100.20"))
                        .header("X-Forwarded-For", "203.0.113.250"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andReturn();
        assertThat(Long.parseLong(limited.getResponse().getHeader("Retry-After")))
                .isBetween(1L, 61L);

        mockMvc.perform(get("/api/v1/members/email-availability")
                        .param("email", "a@example.com")
                        .with(remote("198.51.100.21")))
                .andExpect(status().isOk());

        clock.advance(Duration.ofSeconds(61));
        mockMvc.perform(get("/api/v1/members/email-availability")
                        .param("email", "a@example.com")
                        .with(remote("198.51.100.20")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("제한 저장소가 불가하면 가용성 조회는 우회하지 않고 503 AUTH_STATE_UNAVAILABLE이다")
    void availability_rateStoreDown_is503() throws Exception {
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(rateLimiter)
                .checkAvailability(anyString());

        mockMvc.perform(get("/api/v1/members/email-availability").param("email", "a@example.com"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"));
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private long insertMember(String email, String password, String nickname, String role, String status) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, withdrawn_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, 0, ?, NOW(6), NOW(6))",
                email,
                password == null ? null : passwordEncoder.encode(password),
                nickname,
                role,
                status,
                "WITHDRAWN".equals(status) ? LocalDateTime.now() : null);
        Long id =
                jdbc.queryForObject("SELECT id FROM member WHERE email = ? AND status = ?", Long.class, email, status);
        assertThat(id).isNotNull();
        return id;
    }

    /** JWT exp는 초 단위이므로 발급 시각을 초로 내린 뒤 30분을 더한 값이다. */
    private java.time.Instant expectedExpiry() {
        return clock.instant()
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                .plus(Duration.ofMinutes(30));
    }

    private static RequestPostProcessor remote(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private MockHttpServletRequestBuilder loginRequest(String email, String password, String ip) {
        return post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")
                .with(remote(ip));
    }

    private ResultActions login(String email, String password) throws Exception {
        return login(email, password, "127.0.0.1");
    }

    private ResultActions login(String email, String password, String ip) throws Exception {
        return mockMvc.perform(loginRequest(email, password, ip));
    }

    private Tokens loginOk(String email) throws Exception {
        return tokensFrom(login(email, PASSWORD).andExpect(status().isOk()).andReturn());
    }

    private ResultActions refresh(String cookie) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/auth/refresh")
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");
        if (cookie != null) {
            request.cookie(new Cookie(COOKIE, cookie));
        }
        return mockMvc.perform(request);
    }

    private ResultActions logout(String bearer, String cookie) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/auth/logout")
                .header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        if (cookie != null) {
            request.cookie(new Cookie(COOKIE, cookie));
        }
        return mockMvc.perform(request);
    }

    private static Tokens tokensFrom(MvcResult result) throws Exception {
        String access = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
        Cookie cookie = result.getResponse().getCookie(COOKIE);
        assertThat(cookie).isNotNull();
        return new Tokens(access, cookie.getValue());
    }

    private void expectProtected(String accessToken, String code) throws Exception {
        mockMvc.perform(get(PROTECTED).header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(code));
    }

    private java.util.Set<String> keys(String pattern) {
        java.util.Set<String> keys = redis.keys(pattern);
        return keys == null ? java.util.Set.of() : keys;
    }

    private static String flip(String part) {
        return (part.charAt(0) == 'A' ? "B" : "A") + part.substring(1);
    }

    private <T> List<T> runConcurrently(int count, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CountDownLatch ready = new CountDownLatch(count);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdown();
        }
    }
}
