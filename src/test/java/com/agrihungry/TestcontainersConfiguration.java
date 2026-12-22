package com.agrihungry;

import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * MySQL 8.4 첫 기동(초기화 → 임시 서버 → 본 서버)은 느린 로컬 Docker에서 2분 가까이 걸려 JDBC 접속 대기 기본 120초와 경합한다(SCRUM-77 실측, {@code withStartupTimeout}이 아니라 이 값이 그 대기다). 준비되면 바로 진행하므로
     * 빠른 환경에는 영향이 없다.
     */
    public static final int MYSQL_STARTUP_TIMEOUT_SECONDS = 300;

    /**
     * MySQL 데이터 폴더(공식 이미지의 {@code /var/lib/mysql})를 메모리(tmpfs)에 둔다. 테스트 컨테이너는 쓰고 버리는 데이터라 디스크 내구성이 필요 없고, 초기화·Flyway 마이그레이션의 디스크 쓰기를 없애 기동을 줄인다. 컨테이너가 멈추면
     * 데이터가 사라지므로 멈췄다 다시 띄워 데이터가 남아야 하는 테스트에는 쓰지 않는다(pause는 괜찮다). 사용한 만큼 메모리를 쓰고(컨테이너당 데이터 폴더 크기), {@code size=1g}는 폭주 시 호스트 메모리를 다 쓰지 않게 하는 상한이다.
     * 컨텍스트 캐시 상한(8)으로 동시에 최대 약 20개가 떠도 상한 합이 실행기 메모리 안에 든다는 가정은 CI 수치로 확인한다.
     */
    public static final Map<String, String> MYSQL_DATA_TMPFS = Map.of("/var/lib/mysql", "rw,size=1g");

    // 로컬 docker compose와 같은 이미지 버전을 사용한다.
    @Bean
    @ServiceConnection
    MySQLContainer mysqlContainer() {
        // 캐시된 테스트 컨텍스트마다 MySQL이 떠 있다(캐시 상한은 src/test/resources/spring.properties, 8개). 컨텍스트가 캐시에서 밀려나 닫히면 빈 소멸로 컨테이너도
        // 멈춘다.
        // 컨테이너가 많이 남으면 CI 실행기의 커널 AIO 한도(fs.aio-max-nr)를 다 써 io_setup EAGAIN으로 기동에 실패한다. 네이티브 AIO를 끈다.
        return new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                .withTmpFs(MYSQL_DATA_TMPFS)
                .withCommand(
                        "--character-set-server=utf8mb4",
                        "--collation-server=utf8mb4_0900_ai_ci",
                        "--innodb-use-native-aio=0")
                .withStartupTimeoutSeconds(MYSQL_STARTUP_TIMEOUT_SECONDS);
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
    }
}
