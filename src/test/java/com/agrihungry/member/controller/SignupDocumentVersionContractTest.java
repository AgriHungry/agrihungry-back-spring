package com.agrihungry.member.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.member.config.SignupConsentConfig;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberSignupConsent;
import com.agrihungry.member.mapper.MemberMapper;
import com.agrihungry.member.mapper.MemberSignupConsentMapper;
import com.agrihungry.member.service.MemberService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 가입 문서 버전의 JSON·오류 계약과 저장하는 동의 값(D02)을 실제 컨트롤러·서비스로 확인한다. 저장소는 가짜이며 DB 제약·트랜잭션은
 * {@code MemberSignupIntegrationTest}·{@code SignupDocumentVersionIntegrationTest}가 검증한다. 설정은 전환 단계(승인 v1, 필수 아님)다.
 */
@WebMvcTest(controllers = MemberController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@TestPropertySource(properties = "app.signup-consent.document-version=v1")
@Import({MemberService.class, SignupConsentConfig.class, SignupDocumentVersionContractTest.FixedClock.class})
class SignupDocumentVersionContractTest {

    private static final Instant NOW = Instant.parse("2026-12-03T01:02:03Z");

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneId.of("Asia/Seoul"));
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MemberMapper memberRepository;

    @MockitoBean
    private MemberSignupConsentMapper consentRepository;

    @MockitoBean
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void setUp() {
        when(passwordEncoder.encode(anyString())).thenReturn("{noop}encoded");
        doAnswer(invocation -> {
                    Member member = invocation.getArgument(0);
                    ReflectionTestUtils.setField(member, "id", 1L);
                    member.markCreated(invocation.getArgument(1));
                    return null;
                })
                .when(memberRepository)
                .insert(any(Member.class), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("승인 버전을 보내면 그 버전과 필수 동의·동의 시각(KST)을 저장한다")
    void approvedVersion_isRecorded() throws Exception {
        signUp("{\"terms\":true,\"privacy\":true,\"documentVersion\":\"v1\"}").andExpect(status().isCreated());

        MemberSignupConsent consent = savedConsent();
        assertThat(consent.getDocumentVersion()).isEqualTo("v1");
        assertThat(consent.isTermsAccepted()).isTrue();
        assertThat(consent.isPrivacyAccepted()).isTrue();
        assertThat(consent.getAcceptedAt()).isEqualTo(LocalDateTime.of(2026, 12, 3, 10, 2, 3));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"terms\":true,\"privacy\":true,\"marketing\":false}",
                "{\"terms\":true,\"privacy\":true,\"documentVersion\":null}"
            })
    @DisplayName("기존 요청(필드 없음)과 null은 전환 단계에서 가입되지만 버전은 확인 불가로 남긴다")
    void legacyRequest_isAcceptedWithoutVersion(String agreements) throws Exception {
        signUp(agreements).andExpect(status().isCreated());

        assertThat(savedConsent().getDocumentVersion()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"v2\"", "\"V1\"", "\" v1\"", "\"\"", "\"v1' OR '1'='1\""})
    @DisplayName("승인되지 않았거나 변조된 버전은 400 TERMS_VERSION_MISMATCH이고 아무것도 저장하지 않는다")
    void unapprovedVersion_isRejectedBeforeAnyWrite(String version) throws Exception {
        signUp("{\"terms\":true,\"privacy\":true,\"documentVersion\":" + version + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TERMS_VERSION_MISMATCH"));

        verifyNoInteractions(memberRepository, consentRepository, passwordEncoder);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.0", "true", "{}", "[\"v1\"]"})
    @DisplayName("버전이 JSON 문자열이 아니면 400 INVALID_INPUT이고 아무것도 저장하지 않는다")
    void nonStringVersion_isInvalidInput(String version) throws Exception {
        signUp("{\"terms\":true,\"privacy\":true,\"documentVersion\":" + version + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        verifyNoInteractions(memberRepository, consentRepository, passwordEncoder);
    }

    @Test
    @DisplayName("버전이 맞아도 필수 동의가 없으면 TERMS_REQUIRED가 먼저다")
    void requiredAgreement_isCheckedFirst() throws Exception {
        signUp("{\"terms\":false,\"privacy\":true,\"documentVersion\":\"v2\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));

        verifyNoInteractions(memberRepository, consentRepository, passwordEncoder);
    }

    private ResultActions signUp(String agreements) throws Exception {
        return mockMvc.perform(post("/api/v1/members")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"farmer@example.com\",\"password\":\"correct-horse-1\",\"nickname\":\"농부\","
                        + "\"agreements\":" + agreements + "}"));
    }

    private MemberSignupConsent savedConsent() {
        ArgumentCaptor<MemberSignupConsent> captor = ArgumentCaptor.forClass(MemberSignupConsent.class);
        verify(consentRepository).insert(captor.capture(), eq(LocalDateTime.of(2026, 12, 3, 10, 2, 3)));
        return captor.getValue();
    }
}
