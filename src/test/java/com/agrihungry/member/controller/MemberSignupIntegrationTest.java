package com.agrihungry.member.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.mapper.MemberMapper;
import com.agrihungry.member.mapper.MemberSignupConsentMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 이메일 가입(W07)의 HTTP 계약·저장·중복·재가입을 실제 MySQL(Flyway 적용)로 검증한다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class MemberSignupIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String AGREED = "{\"terms\":true,\"privacy\":true,\"marketing\":false}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoSpyBean
    private MemberMapper memberMapper;

    @MockitoSpyBean
    private MemberSignupConsentMapper consentMapper;

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
    }

    // ---- 가입 성공 ----

    @Test
    @DisplayName("가입하면 201과 Location을 응답하고 회원·동의 기록이 함께 저장되며 토큰·세션은 만들지 않는다")
    void signUp_success_persistsMemberAndConsent_withoutAuth() throws Exception {
        MvcResult result = signUp("  Farmer@Example.COM ", PASSWORD, "영농새내기", "{\"terms\":true,\"privacy\":true}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("farmer@example.com"))
                .andExpect(jsonPath("$.nickname").value("영농새내기"))
                .andExpect(jsonPath("$.createdAt").value(endsWith("+09:00")))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(header().doesNotExist("Authorization"))
                .andReturn();

        Long id = jdbc.queryForObject("SELECT id FROM member WHERE email = 'farmer@example.com'", Long.class);
        assertThat(id).isNotNull();
        assertThat(result.getResponse().getHeader("Location")).isEqualTo("/api/v1/members/" + id);
        assertThat(result.getRequest().getSession(false)).isNull();

        // 응답은 memberId·email·nickname·createdAt만 담는다(비밀번호·토큰 없음).
        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain(PASSWORD).doesNotContainIgnoringCase("token");
        assertThat(body).contains("\"memberId\":" + id);
        OffsetDateTime createdAt = OffsetDateTime.parse(jsonString(body, "createdAt"));
        assertThat(createdAt.getOffset().getTotalSeconds()).isEqualTo(9 * 3600);
        assertThat(Duration.between(createdAt.toInstant(), Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT email, password_hash, role, status, auth_version, email_verified_at FROM member WHERE id = ?",
                id);
        assertThat(row.get("email")).isEqualTo("farmer@example.com");
        assertThat(row.get("role")).isEqualTo("USER");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) row.get("auth_version")).intValue()).isZero();
        assertThat(row.get("email_verified_at")).isNull();
        String hash = (String) row.get("password_hash");
        assertThat(hash).startsWith("{bcrypt}").doesNotContain(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();

        Map<String, Object> consent = jdbc.queryForMap("SELECT * FROM member_signup_consent WHERE member_id = ?", id);
        assertThat(((Number) consent.get("terms_accepted")).intValue()).isEqualTo(1);
        assertThat(((Number) consent.get("privacy_accepted")).intValue()).isEqualTo(1);
        assertThat(((Number) consent.get("marketing_accepted")).intValue()).isZero(); // 요청에 없으면 false
        assertThat(consent.get("accepted_at")).isNotNull();
        assertThat(consent).containsEntry("document_version", null); // 버전을 보내지 않은 가입은 확인 불가
    }

    @Test
    @DisplayName("마케팅 동의 true는 그대로 저장한다")
    void signUp_marketingTrue_stored() throws Exception {
        signUp("m@example.com", PASSWORD, "마케팅", "{\"terms\":true,\"privacy\":true,\"marketing\":true}")
                .andExpect(status().isCreated());

        assertThat(jdbc.queryForObject(
                        "SELECT marketing_accepted FROM member_signup_consent c JOIN member m ON m.id = c.member_id"
                                + " WHERE m.email = 'm@example.com'",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("비밀번호는 공백을 제거하지 않고 해시하며 한글 24자(72바이트)까지 허용한다")
    void signUp_passwordNotTrimmed_and72ByteBoundary() throws Exception {
        String spaced = "  pass word  ";
        signUp("a@example.com", spaced, "농부에이", AGREED).andExpect(status().isCreated());
        String hash =
                jdbc.queryForObject("SELECT password_hash FROM member WHERE email = 'a@example.com'", String.class);
        assertThat(passwordEncoder.matches(spaced, hash)).isTrue();
        assertThat(passwordEncoder.matches(spaced.trim(), hash)).isFalse();

        signUp("b@example.com", "가".repeat(24), "농부비", AGREED).andExpect(status().isCreated());
        signUp("c@example.com", "가".repeat(25), "농부씨", AGREED).andExpect(status().isBadRequest());
    }

    // ---- 검증 실패 ----

    @Test
    @DisplayName("잘못된 입력은 400 INVALID_INPUT과 필드 상세를 응답하고 아무것도 저장하지 않는다")
    void signUp_invalidInput_returnsFieldErrors() throws Exception {
        signUp("not-an-email", PASSWORD, "농부", AGREED).andExpect(invalid("email"));
        signUp("   ", PASSWORD, "농부", AGREED).andExpect(invalid("email"));
        signUp("a".repeat(250) + "@b.com", PASSWORD, "농부", AGREED).andExpect(invalid("email"));
        signUp("a@example.com", "short-9ch", "농부", AGREED).andExpect(invalid("password"));
        signUp("a@example.com", "a".repeat(73), "농부", AGREED).andExpect(invalid("password"));
        signUp("a@example.com", PASSWORD, "가", AGREED).andExpect(invalid("nickname"));
        signUp("a@example.com", PASSWORD, "가".repeat(13), AGREED).andExpect(invalid("nickname"));
        signUp("a@example.com", PASSWORD, " 농부", AGREED).andExpect(invalid("nickname"));
        signUp("a@example.com", PASSWORD, "농 부", AGREED).andExpect(invalid("nickname"));
        signUp("a@example.com", PASSWORD, "ㄱㄴㄷ", AGREED).andExpect(invalid("nickname"));
        signUp("a@example.com", PASSWORD, "농부!", AGREED).andExpect(invalid("nickname"));

        // 필드 누락·잘못된 JSON
        mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[*].field").value(hasItem("email")))
                .andExpect(jsonPath("$.errors[*].field").value(hasItem("password")))
                .andExpect(jsonPath("$.errors[*].field").value(hasItem("nickname")));
        mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        assertThat(count("member")).isZero();
        assertThat(count("member_signup_consent")).isZero();
    }

    @Test
    @DisplayName("필수 약관에 동의하지 않았거나 agreements가 없으면 400 TERMS_REQUIRED")
    void signUp_termsNotAccepted_returnsTermsRequired() throws Exception {
        for (String agreements : new String[] {
            "{\"terms\":false,\"privacy\":true}",
            "{\"terms\":true,\"privacy\":false}",
            "{\"privacy\":true}",
            "{\"terms\":true}",
            "{\"marketing\":true}",
            "{}"
        }) {
            signUp("a@example.com", PASSWORD, "농부", agreements)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
        }
        mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\",\"password\":\"" + PASSWORD + "\",\"nickname\":\"농부\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));

        assertThat(count("member")).isZero();
        assertThat(count("member_signup_consent")).isZero();
    }

    @Test
    @DisplayName("약관 동의 값이 JSON boolean이 아니면(문자열·숫자) 400 INVALID_INPUT이고 저장하지 않는다")
    void signUp_nonBooleanConsent_invalidInput() throws Exception {
        for (String agreements : new String[] {
            "{\"terms\":\"true\",\"privacy\":true}",
            "{\"terms\":true,\"privacy\":\"true\"}",
            "{\"terms\":1,\"privacy\":true}",
            "{\"terms\":true,\"privacy\":1}",
            "{\"terms\":true,\"privacy\":true,\"marketing\":\"true\"}",
            "{\"terms\":true,\"privacy\":true,\"marketing\":1}",
            "{\"terms\":true,\"privacy\":true,\"marketing\":0}"
        }) {
            signUp("a@example.com", PASSWORD, "농부", agreements)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        // null은 '동의하지 않음'으로 처리한다(필수는 TERMS_REQUIRED, 선택은 false).
        signUp("a@example.com", PASSWORD, "농부", "{\"terms\":null,\"privacy\":true}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
        signUp("a@example.com", PASSWORD, "농부", "{\"terms\":true,\"privacy\":true,\"marketing\":null}")
                .andExpect(status().isCreated());

        assertThat(count("member")).isEqualTo(1);
        assertThat(count("member_signup_consent")).isEqualTo(1);
    }

    @Test
    @DisplayName("승인 버전이 설정되지 않은 기본 상태에서는 v1을 보내도 400 TERMS_VERSION_MISMATCH이고 저장하지 않는다")
    void signUp_unconfiguredVersion_rejected() throws Exception {
        signUp("a@example.com", PASSWORD, "농부", "{\"terms\":true,\"privacy\":true,\"documentVersion\":\"v1\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TERMS_VERSION_MISMATCH"));

        assertThat(count("member")).isZero();
        assertThat(count("member_signup_consent")).isZero();
    }

    // ---- 중복·재가입 ----

    @Test
    @DisplayName("활성 회원과 이메일(대소문자·공백 무시)이 같으면 409 EMAIL_DUPLICATED")
    void signUp_duplicateEmail_conflict() throws Exception {
        signUp("farmer@example.com", PASSWORD, "농부일", AGREED).andExpect(status().isCreated());

        signUp(" FARMER@example.com ", PASSWORD, "농부이", AGREED)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATED"));

        assertThat(count("member")).isEqualTo(1);
        assertThat(count("member_signup_consent")).isEqualTo(1);
    }

    @Test
    @DisplayName("활성 회원과 닉네임이 같으면 409 NICKNAME_DUPLICATED")
    void signUp_duplicateNickname_conflict() throws Exception {
        signUp("a@example.com", PASSWORD, "Farmer", AGREED).andExpect(status().isCreated());

        signUp("b@example.com", PASSWORD, "Farmer", AGREED)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATED"));
        // 콜레이션(대소문자 무시)을 따른다.
        signUp("b@example.com", PASSWORD, "FARMER", AGREED)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATED"));

        assertThat(count("member")).isEqualTo(1);
    }

    @Test
    @DisplayName("탈퇴한 회원의 이메일·닉네임으로 즉시 재가입하면 새 id가 발급되고 기존 행은 유지된다")
    void signUp_afterWithdrawal_createsNewMember() throws Exception {
        signUp("farmer@example.com", PASSWORD, "영농새내기", AGREED).andExpect(status().isCreated());
        Long oldId = jdbc.queryForObject("SELECT id FROM member", Long.class);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", oldId);

        emailAvailability("farmer@example.com")
                .andExpect(jsonPath("$.available").value(true));
        nicknameAvailability("영농새내기").andExpect(jsonPath("$.available").value(true));

        signUp("farmer@example.com", PASSWORD, "영농새내기", AGREED).andExpect(status().isCreated());

        Long newId = jdbc.queryForObject("SELECT id FROM member WHERE status = 'ACTIVE'", Long.class);
        assertThat(newId).isNotEqualTo(oldId);
        assertThat(count("member")).isEqualTo(2);
        assertThat(count("member_signup_consent")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, oldId))
                .isEqualTo("WITHDRAWN");
    }

    @Test
    @DisplayName("같은 이메일을 동시에 가입 요청해도 한 건만 만들어지고 나머지는 409 EMAIL_DUPLICATED(500 없음)")
    void signUp_concurrentSameEmail_onlyOneCreated() throws Exception {
        for (int round = 0; round < 3; round++) {
            String email = "race" + round + "@example.com";
            int threads = 2;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String nickname = "경쟁" + round + i;
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return signUp(email, PASSWORD, nickname, AGREED)
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }
            ready.await();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) {
                statuses.add(f.get());
            }
            pool.shutdown();

            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE email = ?", Integer.class, email))
                    .isEqualTo(1);
        }
        assertThat(count("member_signup_consent")).isEqualTo(count("member"));
    }

    @Test
    @DisplayName("사전 검사를 지나친 이메일·닉네임 중복은 UNIQUE 위반이 409 EMAIL_DUPLICATED·NICKNAME_DUPLICATED가 되고 아무것도 더 남지 않는다")
    void signUp_uniqueViolationAfterPreCheck_conflict() throws Exception {
        signUp("farmer@example.com", PASSWORD, "농부일", AGREED).andExpect(status().isCreated());
        // 동시 가입처럼 사전 검사가 중복을 못 본 상태를 만든다.
        doReturn(0L).when(memberMapper).countActiveByEmail(anyString());
        doReturn(0L).when(memberMapper).countActiveByNickname(anyString());

        signUp("farmer@example.com", PASSWORD, "농부이", AGREED)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATED"));
        signUp("other@example.com", PASSWORD, "농부일", AGREED)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATED"));

        assertThat(count("member")).isEqualTo(1);
        assertThat(count("member_signup_consent")).isEqualTo(1);
    }

    @Test
    @DisplayName("동의 저장이 실패하면 이미 INSERT한 회원도 같은 트랜잭션에서 롤백된다")
    void signUp_consentFailure_rollsBackMember() throws Exception {
        doThrow(new IllegalStateException("injected failure"))
                .when(consentMapper)
                .insert(any(), any());

        signUp("farmer@example.com", PASSWORD, "농부일", AGREED).andExpect(status().isInternalServerError());

        assertThat(count("member")).isZero();
        assertThat(count("member_signup_consent")).isZero();
    }

    // ---- 사용 가능 여부 조회 ----

    @Test
    @DisplayName("이메일 조회: 없으면 available=true·reason=null, 활성 회원이 있으면 DUPLICATED(정규화 적용)")
    void emailAvailability_activeOnly() throws Exception {
        emailAvailability("farmer@example.com")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.reason").value(nullValue()));

        signUp("farmer@example.com", PASSWORD, "농부", AGREED).andExpect(status().isCreated());

        emailAvailability(" Farmer@Example.com ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.reason").value("DUPLICATED"));
    }

    @Test
    @DisplayName("닉네임 조회: 없으면 available=true·reason=null, 활성 회원이 있으면 DUPLICATED")
    void nicknameAvailability_activeOnly() throws Exception {
        nicknameAvailability("농부")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.reason").value(nullValue()));

        signUp("farmer@example.com", PASSWORD, "농부", AGREED).andExpect(status().isCreated());

        nicknameAvailability("농부")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.reason").value("DUPLICATED"));
    }

    @Test
    @DisplayName("조회 파라미터가 잘못되거나 없으면 400 INVALID_INPUT")
    void availability_invalidParam_badRequest() throws Exception {
        emailAvailability("nope")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        emailAvailability("   ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        nicknameAvailability("가")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        nicknameAvailability(" 농부")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mockMvc.perform(get("/api/v1/members/email-availability"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mockMvc.perform(get("/api/v1/members/nickname-availability"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    // ---- helpers ----

    private ResultActions signUp(String email, String password, String nickname, String agreementsJson)
            throws Exception {
        String body = "{\"email\":\"%s\",\"password\":\"%s\",\"nickname\":\"%s\",\"agreements\":%s}"
                .formatted(email, password, nickname, agreementsJson);
        return mockMvc.perform(
                post("/api/v1/members").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions emailAvailability(String email) throws Exception {
        return mockMvc.perform(get("/api/v1/members/email-availability").param("email", email));
    }

    private ResultActions nicknameAvailability(String nickname) throws Exception {
        return mockMvc.perform(get("/api/v1/members/nickname-availability").param("nickname", nickname));
    }

    private ResultMatcher invalid(String field) {
        return result -> {
            status().isBadRequest().match(result);
            jsonPath("$.code").value("INVALID_INPUT").match(result);
            jsonPath("$.errors[*].field").value(hasItem(field)).match(result);
        };
    }

    private int count(String table) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return count == null ? 0 : count;
    }

    private static String jsonString(String body, String field) {
        Matcher m = Pattern.compile("\"" + field + "\":\"([^\"]*)\"").matcher(body);
        assertThat(m.find()).as("field %s in %s", field, body).isTrue();
        return m.group(1);
    }
}
