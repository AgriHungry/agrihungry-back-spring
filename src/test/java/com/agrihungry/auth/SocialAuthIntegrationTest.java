package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.service.SocialLoginService;
import com.agrihungry.auth.service.SocialLoginService.SocialLoginResult;
import com.agrihungry.auth.service.SocialLoginService.Status;
import com.agrihungry.auth.service.VerifiedProviderIdentity;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.dto.SignupRequest.Agreements;
import com.agrihungry.member.repository.MemberSignupConsentRepository;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.agrihungry.member.service.SocialSignupService;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * W11(SCRUM-25) 첫 조각: 검증을 마친 제공자 식별 결과의 계정 분기(A-8)와 소셜 최초 가입(A-9)을 실제 MySQL·Redis로 검증한다. 제공자 어댑터와 HTTP 콜백이
 * 없으므로 {@link VerifiedProviderIdentity}를 직접 만들어 서비스를 호출한다. 세션은 기존 A-5·M-1로 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties = "app.signup-consent.document-version=test-v1")
class SocialAuthIntegrationTest {

    private static final String PROOF_KEYS = "auth:social-signup:proof:*";
    private static final Agreements AGREED = new Agreements(true, true, false, null);

    @Autowired
    private SocialLoginService socialLogin;

    @Autowired
    private SocialSignupService socialSignup;

    @Autowired
    private MemberWithdrawalService withdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MutableClock clock;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoSpyBean
    private SocialSignupProofStore proofs;

    @MockitoSpyBean
    private MemberSignupConsentRepository consents;

    @BeforeEach
    void setUp() {
        clock.reset();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        deleteRows();
    }

    @AfterEach
    void tearDown() {
        reset(proofs, consents);
        deleteRows();
    }

    // ---- A-7·A-8 HTTP: 기본 설정은 꺼짐(켠 흐름은 OAuthCallbackIntegrationTest) ----

    @Test
    @DisplayName("A-7·A-8: 기본 설정에서는 503 OAUTH_UNAVAILABLE이고 이동·쿠키·시도 기록이 없다")
    void oauthHttpIsDisabledByDefault() throws Exception {
        for (String path : List.of("google", "naver", "google/callback?code=c&state=s")) {
            MockHttpServletResponse response = mockMvc.perform(get("/api/v1/auth/oauth2/" + path))
                    .andReturn()
                    .getResponse();

            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getContentAsString()).contains("\"code\":\"OAUTH_UNAVAILABLE\"");
            assertThat(response.getHeader("Location")).isNull();
            assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        }
        assertThat(redis.keys("auth:oauth:*")).isEmpty();
    }

    @Test
    @DisplayName("A-9: 제공자가 모두 꺼진 기본 설정에서는 Origin이 맞아도 503 OAUTH_UNAVAILABLE이고 증명을 읽거나 지우지 않는다")
    void socialSignupHttpIsDisabledByDefault() throws Exception {
        String token = needProfile("sub-new", "new@example.com");

        MockHttpServletResponse response = mockMvc.perform(post("/api/v1/auth/oauth2/signup")
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"newbie\",\"agreements\":{\"terms\":true,\"privacy\":true}}")
                        .cookie(new Cookie("signup_proof", token)))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("\"code\":\"OAUTH_UNAVAILABLE\"");
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        verify(proofs, never()).find(any());
        verify(proofs, never()).consume(any());
        assertThat(redis.keys(PROOF_KEYS)).hasSize(1);
        assertThat(count("member")).isZero();
    }

    @Test
    @DisplayName("A-9: 증명의 제공자가 꺼져 있으면 증명을 소비하지 않고 OAUTH_UNAVAILABLE이다")
    void socialSignupRejectsDisabledProvider() {
        String token = needProfile("sub-new", "new@example.com");

        assertError(
                () -> socialSignup.signUp(token, "newbie", AGREED, provider -> provider != SocialProvider.GOOGLE),
                ErrorCode.OAUTH_UNAVAILABLE);

        verify(proofs, never()).consume(any());
        assertThat(count("member")).isZero();
        assertThat(socialSignup.signUp(token, "newbie", AGREED, provider -> true))
                .isNotNull();
        assertAccounts(1);
    }

    // ---- A-8 분기 ----

    @Test
    @DisplayName("기존 식별자: 이메일이 없거나 바뀌었거나 남의 계정과 같아도 (provider, subject)의 회원으로 W08 세션을 만든다")
    void existingIdentityLogsInRegardlessOfEmail() throws Exception {
        long linked = member("linked@example.com", "linked1");
        link(linked, SocialProvider.GOOGLE, "sub-1");
        member("other@example.com", "other1");

        for (VerifiedProviderIdentity identity : List.of(
                google("sub-1", "linked@example.com", true),
                google("sub-1", null, false),
                google("sub-1", "other@example.com", true),
                google("sub-1", "changed@example.com", false))) {
            SocialLoginResult result = socialLogin.handle(identity);

            assertThat(result.status()).isEqualTo(Status.SUCCESS);
            assertThat(result.signupToken()).isNull();
            assertThat(result.toString()).doesNotContain(result.session().refreshToken());
            assertThat(me(result)).contains("\"memberId\":" + linked);
            assertThat(refresh(result).getStatus()).isEqualTo(200);
        }
        assertThat(count("member")).isEqualTo(2);
        assertThat(count("social_account")).isEqualTo(1);
        assertThat(redis.keys(PROOF_KEYS)).isEmpty();
    }

    @Test
    @DisplayName("이메일 일치: 식별자가 없으면 같은 이메일의 활성 계정에 연결하지 않고 EMAIL_CONFLICT다")
    void matchingEmailNeverAutoLinks() {
        long emailAccount = member("farmer@example.com", "farmer1");
        long socialAccount = member("naver@example.com", "naver1");
        link(socialAccount, SocialProvider.NAVER, "shared-sub");

        for (VerifiedProviderIdentity identity : List.of(
                google("new-sub", "farmer@example.com", true),
                google("new-sub", "  FARMER@Example.com ", true),
                // 같은 subject라도 제공자가 다르면 다른 식별자다.
                google("shared-sub", "naver@example.com", true),
                // subject는 대소문자를 구분한다.
                new VerifiedProviderIdentity(SocialProvider.NAVER, "Shared-Sub", "naver@example.com", true))) {
            SocialLoginResult result = socialLogin.handle(identity);

            assertThat(result.status()).isEqualTo(Status.EMAIL_CONFLICT);
            assertThat(result.session()).isNull();
            assertThat(result.signupToken()).isNull();
        }
        assertThat(count("social_account")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM social_account WHERE member_id = ?", Long.class, emailAccount))
                .isZero();
        assertThat(redis.keys("auth:*")).isEmpty();
    }

    @Test
    @DisplayName("미검증: 이메일이 없거나 검증을 확인할 수 없거나 형식이 아니면 NEED_EMAIL_VERIFICATION이고 충돌 여부도 드러내지 않는다")
    void untrustedEmailNeedsVerification() {
        member("taken@example.com", "taken1");

        for (VerifiedProviderIdentity identity : List.of(
                google("s", null, true),
                google("s", "   ", true),
                google("s", "not-an-email", true),
                google("s", "fresh@example.com", false),
                google("s", "taken@example.com", false))) {
            SocialLoginResult result = socialLogin.handle(identity);

            assertThat(result.status()).isEqualTo(Status.NEED_EMAIL_VERIFICATION);
            assertThat(result.session()).isNull();
            assertThat(result.signupToken()).isNull();
        }
        assertThat(count("member")).isEqualTo(1);
        assertThat(redis.keys("auth:*")).isEmpty();
    }

    @Test
    @DisplayName("실패: 쓸 수 없는 식별 값, 닫힌 회원, 비활성 회원의 남은 연결에는 세션도 증명도 만들지 않는다")
    void unusableIdentityFails() {
        long linked = member("linked@example.com", "linked1");
        link(linked, SocialProvider.GOOGLE, "sub-1");

        assertThat(socialLogin.handle(null).status()).isEqualTo(Status.FAILED);
        assertThat(socialLogin
                        .handle(new VerifiedProviderIdentity(null, "s", "a@example.com", true))
                        .status())
                .isEqualTo(Status.FAILED);
        // 뒤 공백은 DB 비교에서 무시될 수 있으므로 기존 식별자에 맞춰 주지 않는다.
        for (String subject : new String[] {null, "", " ", "sub-1 ", "sub 1", "한글", "a".repeat(256)}) {
            assertThat(socialLogin
                            .handle(google(subject, "a@example.com", true))
                            .status())
                    .isEqualTo(Status.FAILED);
        }
        assertThat(redis.keys("auth:*")).isEmpty();

        redis.opsForValue().set("auth:member:" + linked + ":closed", "1");
        assertThat(socialLogin.handle(google("sub-1", null, false)).status()).isEqualTo(Status.FAILED);
        redis.delete("auth:member:" + linked + ":closed");

        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", linked);
        assertThat(socialLogin.handle(google("sub-1", "a@example.com", true)).status())
                .isEqualTo(Status.FAILED);
        assertThat(redis.keys("auth:*")).isEmpty();
    }

    // ---- A-9 ----

    @Test
    @DisplayName("최초 가입: 증명 발급 때는 계정이 없고, 가입이 회원·소셜 연결·동의를 함께 만들며 세션은 만들지 않는다")
    void firstSignupCreatesMemberIdentityAndConsent() throws Exception {
        SocialLoginResult first = socialLogin.handle(google("sub-new", " New@Example.com ", true));

        assertThat(first.status()).isEqualTo(Status.NEED_PROFILE);
        assertThat(first.session()).isNull();
        assertThat(first.toString()).doesNotContain(first.signupToken());
        assertThat(count("member")).isZero();
        Set<String> keys = redis.keys(PROOF_KEYS);
        assertThat(keys).hasSize(1);
        String key = keys.iterator().next();
        assertThat(key).doesNotContain(first.signupToken());
        assertThat(redis.opsForHash().values(key)).doesNotContain(first.signupToken());
        assertThat(redis.getExpire(key)).isBetween(1L, SocialSignupProofStore.PROOF_TTL.toSeconds());

        Member created = socialSignup.signUp(first.signupToken(), "새내기1", new Agreements(true, true, true, "test-v1"));

        assertThat(created.getId()).isNotNull();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(jdbc.queryForMap("SELECT * FROM member WHERE id = ?", created.getId()))
                .containsEntry("email", "new@example.com")
                .containsEntry("nickname", "새내기1")
                .containsEntry("role", "USER")
                .containsEntry("status", "ACTIVE")
                .containsEntry("password_hash", null)
                .containsEntry("email_verified_at", null);
        assertThat(jdbc.queryForMap("SELECT * FROM social_account WHERE member_id = ?", created.getId()))
                .containsEntry("provider", "GOOGLE")
                .containsEntry("subject", "sub-new")
                .containsEntry("provider_email", "new@example.com")
                .containsEntry("unlinked_at", null);
        Map<String, Object> consent =
                jdbc.queryForMap("SELECT * FROM member_signup_consent WHERE member_id = ?", created.getId());
        assertThat(consent.get("document_version")).isEqualTo("test-v1");
        assertThat(consent.get("accepted_at")).isNotNull();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_signup_consent WHERE member_id = ?"
                                + " AND terms_accepted = 1 AND privacy_accepted = 1 AND marketing_accepted = 1",
                        Long.class,
                        created.getId()))
                .isEqualTo(1);
        assertThat(redis.keys("auth:*")).isEmpty();

        SocialLoginResult again = socialLogin.handle(google("sub-new", "new@example.com", true));
        assertThat(again.status()).isEqualTo(Status.SUCCESS);
        assertThat(me(again)).contains("\"hasPassword\":false").contains("GOOGLE");
        // 소셜 전용 계정은 비밀번호로 로그인할 수 없다.
        assertThat(mockMvc.perform(post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"new@example.com\",\"password\":\"correct-horse-1\"}"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(401);
    }

    @Test
    @DisplayName("W07 검증: 닉네임·약관·문서 버전·중복 오류는 증명을 소비하지 않아 고쳐서 가입할 수 있다")
    void validationFailuresKeepProof() {
        member("old@example.com", "taken1");
        String token = needProfile("sub-new", "new@example.com");

        for (String nickname : new String[] {null, "a", "공 백", "a".repeat(13)}) {
            assertError(() -> socialSignup.signUp(token, nickname, AGREED), ErrorCode.INVALID_INPUT);
        }
        for (Agreements agreements : new Agreements[] {
            null, new Agreements(null, true, false, null), new Agreements(true, false, false, null)
        }) {
            assertError(() -> socialSignup.signUp(token, "newbie", agreements), ErrorCode.TERMS_REQUIRED);
        }
        assertError(
                () -> socialSignup.signUp(token, "newbie", new Agreements(true, true, false, "other")),
                ErrorCode.TERMS_VERSION_MISMATCH);
        assertError(() -> socialSignup.signUp(token, "TAKEN1", AGREED), ErrorCode.NICKNAME_DUPLICATED);
        assertThat(count("member")).isEqualTo(1);

        Member created = socialSignup.signUp(token, "newbie", AGREED);

        assertThat(jdbc.queryForObject(
                        "SELECT document_version FROM member_signup_consent WHERE member_id = ?",
                        String.class,
                        created.getId()))
                .isNull();
    }

    @Test
    @DisplayName("증명: 없음·형식 오류·재사용·만료는 SIGNUP_TOKEN_INVALID이고 만료 직전까지는 유효하다")
    void proofIsSingleUseAndExpires() {
        for (String token : new String[] {null, "", "short", "A".repeat(43)}) {
            assertError(() -> socialSignup.signUp(token, "newbie", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);
        }

        String used = needProfile("sub-1", "one@example.com");
        socialSignup.signUp(used, "first1", AGREED);
        assertError(() -> socialSignup.signUp(used, "again1", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);

        String expiring = needProfile("sub-2", "two@example.com");
        String expired = needProfile("sub-3", "three@example.com");
        clock.advance(SocialSignupProofStore.PROOF_TTL.minusMillis(1));
        socialSignup.signUp(expiring, "second", AGREED);
        clock.advance(Duration.ofMillis(1));
        assertError(() -> socialSignup.signUp(expired, "third3", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);
        assertThat(count("member")).isEqualTo(2);
    }

    @Test
    @DisplayName("발급 뒤 변화: 이메일이 선점되면 SOCIAL_EMAIL_CONFLICT, 식별자가 이미 가입되면 SIGNUP_TOKEN_INVALID다")
    void stateChangedAfterIssue() {
        String emailLost = needProfile("sub-1", "late@example.com");
        member("late@example.com", "early1");
        assertError(() -> socialSignup.signUp(emailLost, "newbie", AGREED), ErrorCode.SOCIAL_EMAIL_CONFLICT);

        String winner = needProfile("sub-2", "two@example.com");
        String loser = needProfile("sub-2", "other@example.com");
        socialSignup.signUp(winner, "winner", AGREED);
        assertError(() -> socialSignup.signUp(loser, "loser1", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);
        assertThat(count("member")).isEqualTo(2);
        assertThat(count("social_account")).isEqualTo(1);
    }

    @Test
    @DisplayName("경합: 검사 뒤에 생긴 이메일·닉네임·식별자 중복은 UNIQUE가 막고 부분 저장 없이 도메인 오류가 되며 증명은 소비된다")
    void uniqueConstraintsAreFinalGuard() {
        String email = needProfile("sub-email", "race@example.com");
        beforeConsume(() -> member("race@example.com", "rival1"));
        assertError(() -> socialSignup.signUp(email, "newbie", AGREED), ErrorCode.SOCIAL_EMAIL_CONFLICT);

        String nickname = needProfile("sub-nick", "nick@example.com");
        beforeConsume(() -> member("rival2@example.com", "wanted"));
        assertError(() -> socialSignup.signUp(nickname, "wanted", AGREED), ErrorCode.NICKNAME_DUPLICATED);

        String identity = needProfile("sub-taken", "mine@example.com");
        beforeConsume(() -> link(member("rival3@example.com", "rival3"), SocialProvider.GOOGLE, "sub-taken"));
        assertError(() -> socialSignup.signUp(identity, "newbie", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);

        assertThat(count("member")).isEqualTo(3);
        assertThat(count("social_account")).isEqualTo(1);
        assertThat(count("member_signup_consent")).isZero();
        assertThat(redis.keys(PROOF_KEYS)).isEmpty();
    }

    @Test
    @DisplayName("원자성: 동의 저장이 실패하면 회원·소셜 연결도 남지 않고 소비한 증명은 되살리지 않는다")
    void consentFailureRollsBackEverything() {
        String token = needProfile("sub-1", "one@example.com");
        doThrow(new IllegalStateException("injected failure")).when(consents).save(any());

        assertThatThrownBy(() -> socialSignup.signUp(token, "newbie", AGREED)).hasMessageContaining("injected failure");

        assertThat(count("member")).isZero();
        assertThat(count("social_account")).isZero();
        assertThat(count("member_signup_consent")).isZero();
        assertError(() -> socialSignup.signUp(token, "newbie", AGREED), ErrorCode.SIGNUP_TOKEN_INVALID);
    }

    @Test
    @DisplayName("바깥 트랜잭션 안의 가입은 증명을 소비하기 전에 거부한다")
    void refusesOuterTransaction() {
        String token = needProfile("sub-1", "one@example.com");

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                        .execute(status -> socialSignup.signUp(token, "newbie", AGREED)))
                .isInstanceOf(IllegalTransactionStateException.class);

        socialSignup.signUp(token, "newbie", AGREED);
    }

    @Test
    @DisplayName("동시 재사용: 사전 검사를 함께 통과한 같은 증명의 요청 8개 중 하나만 가입한다")
    void concurrentReplayOfOneProof() throws Exception {
        String token = needProfile("sub-1", "one@example.com");
        List<Supplier<Member>> attempts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String nickname = "racer" + i;
            attempts.add(() -> socialSignup.signUp(token, nickname, AGREED));
        }

        List<Object> outcomes = raceAtConsume(attempts);

        assertThat(outcomes).filteredOn(Member.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(ErrorCode.SIGNUP_TOKEN_INVALID::equals).hasSize(7);
        assertAccounts(1);
    }

    @Test
    @DisplayName("동시 가입: 같은 식별자의 서로 다른 증명은 하나의 계정만 만든다")
    void concurrentProofsOfOneIdentity() throws Exception {
        String first = needProfile("sub-1", "one@example.com");
        String second = needProfile("sub-1", "two@example.com");

        List<Object> outcomes = raceAtConsume(List.of(
                () -> socialSignup.signUp(first, "first1", AGREED),
                () -> socialSignup.signUp(second, "second", AGREED)));

        assertThat(outcomes).filteredOn(Member.class::isInstance).hasSize(1);
        assertThat(outcomes).contains(ErrorCode.SIGNUP_TOKEN_INVALID);
        assertAccounts(1);
    }

    @Test
    @DisplayName("동시 가입: 다른 식별자가 같은 이메일을 다투면 하나만 성공한다")
    void concurrentSignupsCompetingForEmail() throws Exception {
        String first = needProfile("sub-1", "same@example.com");
        String second = needProfile("sub-2", "same@example.com");

        List<Object> outcomes = raceAtConsume(List.of(
                () -> socialSignup.signUp(first, "first1", AGREED),
                () -> socialSignup.signUp(second, "second", AGREED)));

        assertThat(outcomes).filteredOn(Member.class::isInstance).hasSize(1);
        assertThat(outcomes).contains(ErrorCode.SOCIAL_EMAIL_CONFLICT);
        assertAccounts(1);
    }

    @Test
    @DisplayName("동시 가입: 다른 식별자가 같은 닉네임을 다투면 하나만 성공한다")
    void concurrentSignupsCompetingForNickname() throws Exception {
        String first = needProfile("sub-1", "one@example.com");
        String second = needProfile("sub-2", "two@example.com");

        List<Object> outcomes = raceAtConsume(List.of(
                () -> socialSignup.signUp(first, "wanted", AGREED),
                () -> socialSignup.signUp(second, "wanted", AGREED)));

        assertThat(outcomes).filteredOn(Member.class::isInstance).hasSize(1);
        assertThat(outcomes).contains(ErrorCode.NICKNAME_DUPLICATED);
        assertAccounts(1);
    }

    @Test
    @DisplayName("탈퇴 후 재사용: 같은 식별자·이메일·닉네임은 새 회원 id로 다시 가입하며 이전 세션과 연결은 되살아나지 않는다")
    void withdrawnIdentityIsReusedAsNewMember() throws Exception {
        Member old = socialSignup.signUp(needProfile("sub-1", "one@example.com"), "farmer", AGREED);
        SocialLoginResult session = socialLogin.handle(google("sub-1", "one@example.com", true));

        withdrawals.withdraw(old.getId());

        assertThat(refresh(session).getStatus()).isEqualTo(401);
        Member rejoined = socialSignup.signUp(needProfile("sub-1", "one@example.com"), "farmer", AGREED);
        assertThat(rejoined.getId()).isNotEqualTo(old.getId());
        assertThat(count("social_account")).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT member_id FROM social_account WHERE unlinked_at IS NULL", Long.class))
                .containsExactly(rejoined.getId());
        SocialLoginResult after = socialLogin.handle(google("sub-1", null, false));
        assertThat(after.status()).isEqualTo(Status.SUCCESS);
        assertThat(me(after)).contains("\"memberId\":" + rejoined.getId());
    }

    // ---- 도우미 ----

    private static VerifiedProviderIdentity google(String subject, String email, boolean verified) {
        return new VerifiedProviderIdentity(SocialProvider.GOOGLE, subject, email, verified);
    }

    private String needProfile(String subject, String email) {
        SocialLoginResult result = socialLogin.handle(google(subject, email, true));
        assertThat(result.status()).isEqualTo(Status.NEED_PROFILE);
        return result.signupToken();
    }

    /** 사전 검사를 통과한 뒤, 증명을 소비하기 직전에 경쟁 쓰기를 커밋한다. */
    private void beforeConsume(Runnable rivalWrite) {
        doAnswer(invocation -> {
                    rivalWrite.run();
                    return invocation.callRealMethod();
                })
                .when(proofs)
                .consume(anyString());
    }

    /** 모든 요청이 사전 검사를 마칠 때까지 기다렸다가 동시에 소비·저장하게 한다. @return 요청별 {@link Member} 또는 {@link ErrorCode} */
    private List<Object> raceAtConsume(List<Supplier<Member>> attempts) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(attempts.size());
        doAnswer(invocation -> {
                    barrier.await(20, TimeUnit.SECONDS);
                    return invocation.callRealMethod();
                })
                .when(proofs)
                .consume(anyString());
        ExecutorService pool = Executors.newFixedThreadPool(attempts.size());
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Supplier<Member> attempt : attempts) {
                futures.add(pool.submit(() -> {
                    try {
                        return attempt.get();
                    } catch (BusinessException e) {
                        return e.getErrorCode();
                    }
                }));
            }
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertError(Supplier<?> call, ErrorCode expected) {
        assertThatThrownBy(call::get)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    private void assertAccounts(long expected) {
        assertThat(count("member")).isEqualTo(expected);
        assertThat(count("social_account")).isEqualTo(expected);
        assertThat(count("member_signup_consent")).isEqualTo(expected);
    }

    private long member(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', NOW(6), NOW(6))",
                email,
                nickname);
        return jdbc.queryForObject("SELECT id FROM member WHERE active_email = ?", Long.class, email);
    }

    private void link(long memberId, SocialProvider provider, String subject) {
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, NOW(6), NOW(6))",
                memberId,
                provider.name(),
                subject);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private String me(SocialLoginResult result) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/api/v1/members/me")
                        .header(
                                "Authorization",
                                "Bearer " + result.session().access().value()))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString();
    }

    private MockHttpServletResponse refresh(SocialLoginResult result) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("refresh_token", result.session().refreshToken()))
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn()
                .getResponse();
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM auth_session_cleanup");
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
    }
}
