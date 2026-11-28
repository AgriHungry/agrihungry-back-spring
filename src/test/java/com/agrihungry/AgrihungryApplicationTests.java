package com.agrihungry;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

// Docker가 없는 로컬 환경에서는 건너뛰고, CI(GitHub Actions)에서는 실제 MySQL·Redis 컨테이너로 실행한다.
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class AgrihungryApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("MySQL·Redis·Flyway 설정으로 애플리케이션 컨텍스트가 로드된다")
    void contextLoads() {}

    @Test
    @DisplayName("OpenAPI 문서와 Swagger UI가 제공되고 Bearer 인증 스킴이 등록된다")
    void openApi_isServed() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("AgriHungry API"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme")
                        .value("bearer"));
        mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("없는 경로는 404 RESOURCE_NOT_FOUND ProblemDetail로 응답한다")
    void unknownPath_problemDetail() throws Exception {
        mockMvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.instance").value("/api/v1/does-not-exist"));
    }
}
