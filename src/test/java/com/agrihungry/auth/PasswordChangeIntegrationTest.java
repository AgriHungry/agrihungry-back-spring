package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/** M-5 비밀번호 변경을 실제 MySQL·Redis로 검증한다: 현재 세션 승격, 다른 세션 무효, 실패 경계, 동시 연산. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PasswordChangeIntegrationTest {

    private static final String EMAIL = "changer@example.com";
    private static final String OLD = "correct-horse-1";
    private static final String NEW = "fresh-battery-2";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String COOKIE = "refresh_token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AccessTokenService accessTokens;

    @Autowired
    private RefreshTokenCodec refreshTokens;

    @MockitoSpyBean
    private AuthSessionStore sessions;

    @MockitoSpyBean
    private AuthRateLimiter rateLimiter;

    private long memberId;

    private record Tokens(String access, String refresh) {
        String sid() {
            return refresh.substring(0, 36);
        }
    }

    @BeforeEach
    void setUp() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, '변경자', 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                EMAIL,
                passwordEncoder.encode(OLD));
        memberId = jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, EMAIL);
    }

    @Test
    @DisplayName("성공: 200 토큰 본문+새 쿠키, 현재 세션만 새 버전으로 이어지고 이전·다른 세션 자격 증명은 거부된다")
    void success_promotesCurrentSessionOnly() throws Exception {
        Tokens current = login(OLD);
        Tokens other = login(OLD);

        MvcResult result = change(current, OLD, NEW);

        Tokens fresh = tokens(result);
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(result.getResponse().getHeader("Set-Cookie"))
                .contains("HttpOnly", "SameSite=Lax", "Path=/api/v1/auth", "Max-Age=1209600");
        assertThat(JsonPath.<Map<String, Object>>read(result.getResponse().getContentAsString(), "$"))
                .containsOnlyKeys("accessToken", "tokenType", "expiresIn");
        assertThat(fresh.sid()).isEqualTo(current.sid());
        assertThat(accessTokens.verify(fresh.access()).orElseThrow().authVersion())
                .isEqualTo(1);
        assertThat(authVersion()).isEqualTo(1);
        assertThat(redis.opsForHash().get("auth:session:" + current.sid(), "authVersion"))
                .isEqualTo("1");

        assertThat(protectedStatus(fresh.access())).isEqualTo(200);
        assertThat(protectedStatus(current.access())).isEqualTo(401);
        assertThat(protectedStatus(other.access())).isEqualTo(401);
        assertThat(refresh(other.refresh()).getResponse().getStatus()).isEqualTo(401);
        Tokens rotated = tokens(refresh(fresh.refresh()));
        assertThat(loginResult(OLD).getResponse().getStatus()).isEqualTo(401);
        assertThat(loginResult(NEW).getResponse().getStatus()).isEqualTo(200);

        // 이전 refresh는 소비된 해시다. 다시 제시하면 기존 재사용 규칙대로 그 세션을 폐기한다.
        assertThat(code(refresh(current.refresh()))).isEqualTo("AUTH_REFRESH_REUSED");
        assertThat(protectedStatus(rotated.access())).isEqualTo(401);
    }

    @Test
    @DisplayName("현재 비밀번호 불일치·72바이트 초과·입력 오류·비로그인·소셜 전용은 아무것도 바꾸지 않는다")
    void rejections() throws Exception {
        String max = "a".repeat(72);
        jdbc.update("UPDATE member SET password_hash = ? WHERE id = ?", passwordEncoder.encode(max), memberId);
        Tokens t = login(max);
        String hash = passwordHash();

        for (String wrong : new String[] {"wrong-password-1", max + "x"}) {
            MvcResult result = change(t, wrong, NEW);
            assertThat(result.getResponse().getStatus()).isEqualTo(400);
            assertThat(code(result)).isEqualTo("INVALID_CURRENT_PASSWORD");
            assertThat(result.getResponse().getHeader("Set-Cookie")).isNull();
        }
        for (String invalid : new String[] {"short", "a".repeat(73)}) {
            assertThat(code(change(t, max, invalid))).isEqualTo("INVALID_INPUT");
        }
        assertThat(code(change(t, "", NEW))).isEqualTo("INVALID_INPUT");
        assertThat(code(change(new Tokens("not-a-token", t.refresh()), max, NEW)))
                .isEqualTo("AUTH_UNAUTHORIZED");
        assertThat(passwordHash()).isEqualTo(hash);
        assertThat(authVersion()).isZero();

        jdbc.update("UPDATE member SET password_hash = NULL WHERE id = ?", memberId);
        assertThat(code(change(t, max, NEW))).isEqualTo("PASSWORD_NOT_SET");
        assertThat(authVersion()).isZero();
    }

    @Test
    @DisplayName("현재 비밀번호 실패는 회원당 5회/15분이며 로그인 카운터와 분리된다. 제한 저장소 장애는 503이고 변경이 없다")
    void currentPasswordAttemptsAreLimited() throws Exception {
        Tokens t = login(OLD);
        for (int i = 0; i < 5; i++) {
            assertThat(change(t, "wrong-password-1", NEW).getResponse().getStatus())
                    .isEqualTo(400);
        }
        MvcResult limited = change(t, OLD, NEW);
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotNull();
        assertThat(loginResult(OLD).getResponse().getStatus()).isEqualTo(200);

        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(rateLimiter)
                .reservePasswordCheck(anyLong(), anyString());
        assertThat(code(change(t, OLD, NEW))).isEqualTo("AUTH_STATE_UNAVAILABLE");
        assertThat(authVersion()).isZero();
    }

    @Test
    @DisplayName("커밋 뒤 승격 저장소 장애는 200 재로그인 필요+쿠키 삭제이며 이전 자격 증명은 거부된다")
    void promotionFailure_requiresReauthentication() throws Exception {
        Tokens t = login(OLD);
        doThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE))
                .when(sessions)
                .promote(anyString(), anyLong(), anyInt(), anyInt(), anyString(), any(), any());

        assertReauthenticationRequired(change(t, OLD, NEW));

        assertThat(authVersion()).isEqualTo(1);
        assertThat(protectedStatus(t.access())).isEqualTo(401);
        assertThat(refresh(t.refresh()).getResponse().getStatus()).isEqualTo(401);
        assertThat(loginResult(NEW).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("승격 직전에 폐기된 세션은 다시 만들지 않는다")
    void concurrentRevocation_isNotRecreated() throws Exception {
        Tokens t = login(OLD);
        doAnswer(invocation -> {
                    sessions.revoke(t.sid(), memberId, null, 0);
                    return invocation.callRealMethod();
                })
                .when(sessions)
                .promote(anyString(), anyLong(), anyInt(), anyInt(), anyString(), any(), any());

        assertReauthenticationRequired(change(t, OLD, NEW));

        assertThat(redis.hasKey("auth:session:" + t.sid())).isFalse();
        assertThat(redis.hasKey("auth:session:" + t.sid() + ":used")).isFalse();
    }

    @Test
    @DisplayName("현재 비밀번호 확인 뒤 버전이 바뀌면 조건부 UPDATE가 거부하고 비밀번호는 그대로다")
    void versionChangedAfterVerification() throws Exception {
        Tokens t = login(OLD);
        String hash = passwordHash();
        doAnswer(invocation -> {
                    jdbc.update("UPDATE member SET auth_version = auth_version + 1 WHERE id = ?", memberId);
                    return invocation.callRealMethod();
                })
                .when(rateLimiter)
                .refundLogin(any());

        MvcResult result = change(t, OLD, NEW);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(passwordHash()).isEqualTo(hash);
        assertThat(authVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 토큰의 동시 변경은 하나만 성공하고 버전은 한 번만 오른다")
    void concurrentChanges_onlyOneWins() throws Exception {
        Tokens t = login(OLD);
        CountDownLatch bothVerified = new CountDownLatch(2);
        // 두 요청 모두 현재 비밀번호 확인까지 통과시킨 뒤 UPDATE에서 겨루게 한다.
        doAnswer(invocation -> {
                    bothVerified.countDown();
                    assertThat(bothVerified.await(30, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(rateLimiter)
                .refundLogin(any());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (String next : new String[] {NEW, "another-staple-3"}) {
                futures.add(pool.submit(() -> change(t, OLD, next).getResponse().getStatus()));
            }
            assertThat(List.of(futures.get(0).get(), futures.get(1).get())).containsExactlyInAnyOrder(200, 401);
        } finally {
            pool.shutdown();
        }
        assertThat(authVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("변경 전에 세션을 읽은 재발급이 낡은 버전을 정리해도 승격된 세션은 남는다")
    void staleRefreshCleanup_keepsPromotedSession() throws Exception {
        Tokens t = login(OLD);
        AtomicBoolean once = new AtomicBoolean();
        AtomicReference<Tokens> fresh = new AtomicReference<>();
        doAnswer(invocation -> {
                    Object state = invocation.callRealMethod();
                    if (once.compareAndSet(false, true)) {
                        fresh.set(tokens(change(t, OLD, NEW)));
                    }
                    return state;
                })
                .when(sessions)
                .find(t.sid());

        assertThat(refresh(t.refresh()).getResponse().getStatus()).isEqualTo(401);

        assertThat(protectedStatus(fresh.get().access())).isEqualTo(200);
        assertThat(refresh(fresh.get().refresh()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("버전 확인을 마친 재발급이 승격 뒤에 회전하면 소비된 해시로 판정되어 세션이 닫힌다(fail closed)")
    void refreshRotatingAfterPromotion_failsClosed() throws Exception {
        Tokens t = login(OLD);
        AtomicReference<Tokens> fresh = new AtomicReference<>();
        doAnswer(invocation -> {
                    fresh.set(tokens(change(t, OLD, NEW)));
                    return invocation.callRealMethod();
                })
                .when(sessions)
                .rotate(anyString(), anyLong(), anyString(), anyString(), anyInt(), any(), any());

        assertThat(code(refresh(t.refresh()))).isEqualTo("AUTH_REFRESH_REUSED");

        assertThat(redis.hasKey("auth:session:" + t.sid())).isFalse();
        assertThat(protectedStatus(t.access())).isEqualTo(401);
        assertThat(protectedStatus(fresh.get().access())).isEqualTo(401);
    }

    @Test
    @DisplayName("승격 직전에 같은 세션이 회전해도 승격되며, 회전으로 나간 이전 버전 자격 증명은 거부된다")
    void refreshRotatingBeforePromotion_oldVersionStaysRejected() throws Exception {
        Tokens t = login(OLD);
        AtomicReference<Tokens> rotated = new AtomicReference<>();
        doAnswer(invocation -> {
                    // 커밋 뒤에는 실제 A-5가 버전 불일치로 막히므로, 커밋 전에 확인을 마친 회전을 저장소 호출로 재현한다.
                    String next = refreshTokens.newToken(t.sid());
                    sessions.rotate(
                            t.sid(),
                            memberId,
                            RefreshTokenCodec.hash(t.refresh()),
                            RefreshTokenCodec.hash(next),
                            0,
                            Instant.now(),
                            Duration.ofDays(14));
                    rotated.set(
                            new Tokens(accessTokens.issue(memberId, t.sid(), 0).value(), next));
                    return invocation.callRealMethod();
                })
                .when(sessions)
                .promote(anyString(), anyLong(), anyInt(), anyInt(), anyString(), any(), any());

        Tokens fresh = tokens(change(t, OLD, NEW));

        assertThat(protectedStatus(fresh.access())).isEqualTo(200);
        assertThat(protectedStatus(rotated.get().access())).isEqualTo(401);
        assertThat(redis.opsForSet()
                        .isMember(
                                "auth:session:" + t.sid() + ":used",
                                RefreshTokenCodec.hash(rotated.get().refresh())))
                .isTrue();
    }

    private void assertReauthenticationRequired(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(result.getResponse().getContentAsString(), "$"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("passwordChanged", true, "reauthenticationRequired", true));
        assertThat(result.getResponse().getHeader("Set-Cookie"))
                .startsWith(COOKIE + "=;")
                .contains("Max-Age=0");
    }

    private int authVersion() {
        return jdbc.queryForObject("SELECT auth_version FROM member WHERE id = ?", Integer.class, memberId);
    }

    private String passwordHash() {
        return jdbc.queryForObject("SELECT password_hash FROM member WHERE id = ?", String.class, memberId);
    }

    private MvcResult loginResult(String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + password + "\"}"))
                .andReturn();
    }

    private Tokens login(String password) throws Exception {
        return tokens(loginResult(password));
    }

    private static Tokens tokens(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        Cookie cookie = result.getResponse().getCookie(COOKIE);
        assertThat(cookie).isNotNull();
        return new Tokens(JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken"), cookie.getValue());
    }

    private MvcResult change(Tokens tokens, String current, String next) throws Exception {
        return mockMvc.perform(patch("/api/v1/members/me/password")
                        .header("Authorization", "Bearer " + tokens.access())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}"))
                .andReturn();
    }

    private MvcResult refresh(String cookie) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .cookie(new Cookie(COOKIE, cookie)))
                .andReturn();
    }

    private int protectedStatus(String access) throws Exception {
        return mockMvc.perform(get("/api/v1/members/me").header("Authorization", "Bearer " + access))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private static String code(MvcResult result) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.code");
    }
}
