package com.agrihungry.member;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.mapper.MemberPurgeMapper;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 정리 통합 테스트(SCRUM-143)가 한 Spring 컨텍스트(MySQL·Redis 컨테이너 한 쌍)를 함께 쓰게 하는 기반 클래스다. 컨텍스트 캐시 키는 프로퍼티·Import·스파이 구성으로 정해지므로 이 구성은 여기에만 둔다.
 * 구성이 다른 클래스가 더 생기면 컨테이너 쌍이 늘어 CI 실행기 자원을 넘길 수 있다.
 *
 * <p>풀 크기 3은 커넥션 수 테스트가 필요로 하는 값이고, 나머지 정리 테스트에도 충분하다(정리는 한 번에 커넥션 하나만 쓴다). 스케줄은 테스트 중에 돌지 않는 cron(1월 1일 0시)이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.connection-timeout=3000",
            "app.member.withdrawal-purge.enabled=true",
            "app.member.withdrawal-purge.batch-size=3",
            "app.member.withdrawal-purge.cron=0 0 0 1 1 *"
        })
abstract class WithdrawnMemberPurgeContextBase {

    @MockitoSpyBean
    protected RecordingImageStorage storage;

    @MockitoSpyBean
    protected MemberPurgeMapper mapper;

    @MockitoSpyBean
    protected ProfileImageCleanupMapper imageQueue;
}
