package com.agrihungry.price.acceptance;

import com.agrihungry.AgrihungryApplication;
import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.price.acceptance.FrozenRetailSample.Day;
import com.agrihungry.price.acceptance.FrozenRetailSample.Item;
import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import com.agrihungry.price.service.ConfiguredRegionItemAvailability;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * <b>로컬 시연·FE 연동 확인 전용(테스트 코드).</b> 새 일회용 MySQL·Redis 컨테이너를 만들고, 표본을 검증·적재한 뒤, 가격 조회 API를 켠 BE를 {@code 127.0.0.1}에
 * 띄운다. 기존 DB·Redis·서버에는 연결하지 않으며(접속 정보는 {@code @ServiceConnection}이 설정·환경 변수보다 우선한다) 종료하면 컨테이너를 없앤다.
 *
 * <ul>
 *   <li>표본 경로 환경 변수가 <b>없으면</b> {@link SyntheticSnapshot}의 지어낸 값을 넣고 응답 {@code source=SYNTHETIC}.
 *   <li>{@code PRICE_ACCEPTANCE_SNAPSHOT_DIR}·{@code PRICE_ACCEPTANCE_RUN_DIR}가 <b>둘 다</b> 있으면 고정한 소매 표본({@link Pins#REAL_SAMPLES})만 받아 넣고
 *       {@code source=KAMIS}. 해시가 하나라도 다르면 기동하지 않는다. 하나만 있어도 합성으로 넘어가지 않고 실패한다.
 * </ul>
 *
 * <p>표본의 이용·재배포 조건은 확인되지 않았다. 실제 표본 서버는 표본을 가진 사람의 PC 안에서만 쓰고 배포·외부 공개에 쓰지 않는다. 절차:
 * {@code docs/verification/SCRUM-77-frozen-retail-price-acceptance.md}.
 */
public final class PriceDemoServer implements AutoCloseable {

    static final String SNAPSHOT_DIR = RealSamplePriceAcceptanceIntegrationTest.SNAPSHOT_DIR;
    static final String RUN_DIR = RealSamplePriceAcceptanceIntegrationTest.RUN_DIR;
    static final String PORT = "PRICE_DEMO_PORT";
    static final int DEFAULT_PORT = 18080;
    /** 이 서버가 만든 컨테이너를 알아보는 라벨. 값은 실행마다 새로 만든다. */
    static final String RUN_LABEL = "com.agrihungry.price-demo.run";

    private static final String RUN_ID_PROPERTY = "price-demo.run-id";
    private static final String LOOPBACK = "127.0.0.1";

    /** 검증을 마친 자료와 그 출처 선언. */
    record DemoData(FrozenRetailSample sample, Pins pins, PriceDataOrigin origin) {

        LocalDate firstDate() {
            return sample.days.stream()
                    .map(Day::date)
                    .min(Comparator.naturalOrder())
                    .orElseThrow();
        }

        LocalDate lastDate() {
            return sample.days.stream()
                    .map(Day::date)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
        }
    }

    private final ConfigurableApplicationContext context;
    private final String runId;

    private PriceDemoServer(ConfigurableApplicationContext context, String runId) {
        this.context = context;
        this.runId = runId;
    }

    public static void main(String[] args) throws IOException {
        // 서비스 main과 같은 시간대(41-6). 여기서는 그 main을 거치지 않으므로 직접 고정한다.
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        Map<String, String> env = System.getenv();
        DemoData data = load(env);
        PriceDemoServer server = start(data, port(env));
        // 웹 서버 스레드가 JVM을 유지한다. Ctrl+C로 종료하면 Spring 종료 훅이 컨테이너를 없앤다.
        System.out.println(banner(
                data,
                server.url(),
                server.runId(),
                server.context().getEnvironment().getRequiredProperty("app.cors.allowed-origins")));
    }

    static int port(Map<String, String> env) {
        String raw = env.get(PORT);
        return raw == null || raw.isBlank() ? DEFAULT_PORT : Integer.parseInt(raw.strip());
    }

    /** 자료를 고르고 검증한다. 출처 선언은 자료 종류에 묶여 있고 따로 설정할 수 없다. */
    static DemoData load(Map<String, String> env) throws IOException {
        String snapshotDir = env.getOrDefault(SNAPSHOT_DIR, "");
        String runDir = env.getOrDefault(RUN_DIR, "");
        FrozenRetailSample.require(snapshotDir.isBlank() == runDir.isBlank(), "SET_BOTH_SAMPLE_PATHS_OR_NEITHER");
        if (!snapshotDir.isBlank()) {
            Pins pins = Pins.realSampleFor(Path.of(snapshotDir));
            FrozenRetailSample sample = FrozenRetailSample.load(Path.of(snapshotDir), Path.of(runDir), pins);
            return new DemoData(sample, pins, PriceDataOrigin.KAMIS);
        }
        Path directory = Files.createTempDirectory("agrihungry-price-demo-synthetic-");
        try {
            SyntheticSnapshot synthetic = SyntheticSnapshot.write(directory);
            FrozenRetailSample sample =
                    FrozenRetailSample.load(synthetic.snapshotDir, synthetic.runDir, synthetic.pins);
            return new DemoData(sample, synthetic.pins, PriceDataOrigin.SYNTHETIC);
        } finally {
            deleteTree(directory);
        }
    }

    /** 컨테이너 생성 → 앱 기동(Flyway) → 적재 → DB 대조. 어느 단계든 실패하면 만든 것을 닫고 예외를 낸다. */
    static PriceDemoServer start(DemoData data, int port) {
        String runId = UUID.randomUUID().toString();
        SpringApplication application = new SpringApplication(AgrihungryApplication.class, Containers.class);
        application.addInitializers(context ->
                context.getBeanFactory().registerSingleton("priceDemoTestClassExclusion", new TestClassExclusion()));
        // 명령행 인자는 환경 변수·설정 파일보다 우선한다. 개발자 셸의 설정이 이 서버를 바깥에 열거나 외부 저장소를 쓰게 하지 못한다.
        ConfigurableApplicationContext context =
                application.run(arguments(data, port, runId).toArray(String[]::new));
        try {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            FrozenRetailSeeder.seed(jdbc, data.sample());
            FrozenRetailSample.require(
                    FrozenRetailSample.digest(FrozenRetailSeeder.storedAggregateLines(jdbc))
                            .equals(data.pins().aggregateSha256()),
                    "STORED_ROWS_DO_NOT_MATCH_SAMPLE");
            return new PriceDemoServer(context, runId);
        } catch (RuntimeException e) {
            context.close();
            throw e;
        }
    }

    private static List<String> arguments(DemoData data, int port, String runId) {
        byte[] secret = new byte[48];
        new SecureRandom().nextBytes(secret);
        List<String> arguments = new ArrayList<>(List.of(
                "--spring.profiles.active=test",
                "--server.address=" + LOOPBACK,
                "--server.port=" + port,
                "--spring.flyway.locations=classpath:db/migration",
                "--app.auth.jwt.secret=" + Base64.getEncoder().encodeToString(secret),
                "--app.image.storage=none",
                "--app.image-delivery.base-url=",
                "--app.post-image.storage=none",
                "--app.post-image.maintenance.enabled=false",
                "--app.kamis.api-key=",
                "--" + PriceReadApiGate.ENABLED_PROPERTY + "=true",
                "--" + PriceReadApiGate.DATA_ORIGIN_PROPERTY + "="
                        + data.origin().configValue(),
                "--" + RUN_ID_PROPERTY + "=" + runId));
        // 일회용 허용 목록: 표본에 행이 있는 지역 × 품목. 운영·팀 승인 목록이 아니다.
        Map<Item, Long> itemIds = FrozenRetailSeeder.itemIds(data.sample());
        data.sample()
                .regions
                .keySet()
                .forEach(region -> arguments.add("--"
                        + ConfiguredRegionItemAvailability.REGIONS_PROPERTY + "." + region + "="
                        + FrozenRetailSeeder.offeredItems(data.sample(), region).stream()
                                .map(item -> itemIds.get(item).toString())
                                .collect(Collectors.joining(","))));
        return arguments;
    }

    String url() {
        return "http://" + LOOPBACK + ":" + context.getEnvironment().getRequiredProperty("local.server.port");
    }

    String runId() {
        return runId;
    }

    ConfigurableApplicationContext context() {
        return context;
    }

    @Override
    public void close() {
        context.close();
    }

    /** 가격 값은 출력하지 않는다. FE 설정은 자료 종류에 따라 다르다(FE는 한 모드에서 한 가지 {@code source}만 받는다). */
    static String banner(DemoData data, String url, String runId, String allowedOrigins) {
        boolean real = data.origin() == PriceDataOrigin.KAMIS;
        return String.join(
                System.lineSeparator(),
                "",
                "==== AgriHungry price demo (local only, disposable) ====",
                real
                        ? "DATA : frozen KAMIS retail sample (source=KAMIS). NOT current prices."
                        : "DATA : SYNTHETIC, made-up values (source=SYNTHETIC). NOT KAMIS prices.",
                "DATES: " + data.firstDate() + " .. " + data.lastDate() + " (survey dates in the loaded data)",
                "SCOPE: " + data.sample().regions.size() + " regions "
                        + data.sample().regions.keySet() + ", "
                        + data.sample().items.size() + " items; itemId values are valid only in this run",
                "URL  : " + url + "/api/v1/price-regions",
                "RUN  : containers carry label " + RUN_LABEL + "=" + runId,
                real
                        ? "TERMS: reuse/redistribution terms are unverified. Do not deploy, expose, record or share."
                        : "TERMS: made-up test values. Never present them as real prices.",
                real
                        ? "FE   : plain live mode, synthetic mode OFF. Local dev server only (never --host)."
                        : "FE   : local synthetic mode (FE draft PR #33), dev server only. Plain live mode rejects this data.",
                "       VITE_USE_MOCK=false VITE_PRICE_API=live AGRIHUNGRY_DEV_API_PROXY_TARGET=" + url
                        + " AGRIHUNGRY_DEV_SYNTHETIC_PRICE=" + !real,
                "CORS : allowed origins " + allowedOrigins,
                "       To change, set APP_CORS_ALLOWED_ORIGINS before start (CORS_ALLOWED_ORIGINS has no effect).",
                "STOP : Ctrl+C",
                "========================================================");
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /** 일회용 컨테이너. 로컬 compose·테스트와 같은 이미지 버전이며 포트는 loopback에만 연다. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {

        @Bean
        @ServiceConnection
        MySQLContainer priceDemoMysql(Environment environment) {
            MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                    .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
                    .withPassword(UUID.randomUUID().toString())
                    .withStartupTimeoutSeconds(TestcontainersConfiguration.MYSQL_STARTUP_TIMEOUT_SECONDS);
            return loopbackOnly(mysql, 3306, environment);
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> priceDemoRedis(Environment environment) {
            GenericContainer<?> redis =
                    new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
            return loopbackOnly(redis, 6379, environment);
        }

        private static <T extends GenericContainer<?>> T loopbackOnly(T container, int port, Environment environment) {
            container.withLabel(RUN_LABEL, environment.getRequiredProperty(RUN_ID_PROPERTY));
            container.withCreateContainerCmdModifier(command -> Objects.requireNonNull(command.getHostConfig())
                    .withPortBindings(new PortBinding(Ports.Binding.bindIp(LOOPBACK), new ExposedPort(port))));
            return container;
        }
    }

    /**
     * 테스트 클래스패스에서 앱을 띄우면 컴포넌트 스캔이 테스트용 컨트롤러·설정(예: 인증 시험 경로, 가짜 메일 발송)까지 잡는다. 테스트 출력 디렉터리의 클래스를 스캔에서
     * 뺀다. {@link Containers}는 직접 등록하므로 영향이 없다.
     */
    static final class TestClassExclusion extends TypeExcludeFilter {

        private final Path testClasses = testClassesDirectory();

        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            var resource = reader.getResource();
            return resource.isFile() && resource.getFile().toPath().startsWith(testClasses);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof TestClassExclusion;
        }

        @Override
        public int hashCode() {
            return TestClassExclusion.class.hashCode();
        }

        private static Path testClassesDirectory() {
            try {
                return Path.of(PriceDemoServer.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI());
            } catch (java.net.URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
