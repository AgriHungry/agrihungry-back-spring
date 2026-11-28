package com.agrihungry;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

// Docker가 없는 로컬 환경에서는 건너뛰고, CI(GitHub Actions)에서는 실제 MySQL·Redis 컨테이너로 실행한다.
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class AgrihungryApplicationTests {

    @Test
    @DisplayName("MySQL·Redis·Flyway 설정으로 애플리케이션 컨텍스트가 로드된다")
    void contextLoads() {}
}
