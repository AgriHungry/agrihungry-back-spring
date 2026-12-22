package com.agrihungry.member.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 문서 버전 필수 단계(D02)를 실제 MySQL(Flyway 적용)로 검증한다. {@code v1}은 테스트 전용 설정 값이며 운영 승인을 뜻하지 않는다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {"app.signup-consent.document-version=v1", "app.signup-consent.document-version-required=true"})
class SignupDocumentVersionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
    }

    @Test
    @DisplayName("승인 버전으로 가입하면 회원과 함께 버전·필수 동의·동의 시각을 저장한다")
    void approvedVersion_persisted() throws Exception {
        signUp(",\"documentVersion\":\"v1\"").andExpect(status().isCreated());

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_signup_consent WHERE document_version = 'v1'"
                                + " AND terms_accepted = 1 AND privacy_accepted = 1 AND accepted_at IS NOT NULL",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("버전이 없거나 승인 버전이 아니면 400 TERMS_VERSION_MISMATCH이고 회원도 만들지 않는다")
    void missingOrUnapprovedVersion_savesNothing() throws Exception {
        for (String version : new String[] {"", ",\"documentVersion\":null", ",\"documentVersion\":\"v2\""}) {
            signUp(version)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("TERMS_VERSION_MISMATCH"));
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_signup_consent", Integer.class))
                .isZero();
    }

    private ResultActions signUp(String versionMember) throws Exception {
        return mockMvc.perform(post("/api/v1/members")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"farmer@example.com\",\"password\":\"correct-horse-1\",\"nickname\":\"농부\","
                        + "\"agreements\":{\"terms\":true,\"privacy\":true" + versionMember + "}}"));
    }
}
