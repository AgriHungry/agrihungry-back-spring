package com.agrihungry.auth.acceptance;

import com.agrihungry.AgrihungryApplication;
import com.agrihungry.TestClassExclusion;
import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.oauth.FakeRevocationServer;
import com.agrihungry.auth.oauth.OAuthConfig;
import com.agrihungry.auth.oauth.OAuthProperties;
import com.agrihungry.auth.oauth.ProviderEndpoints;
import com.agrihungry.auth.oauth.ProviderRevocationProperties;
import com.agrihungry.auth.oauth.ProviderRevocationWorker;
import com.agrihungry.auth.oauth.ProviderRevocationWorkerScheduler;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * <b>소셜 가입·소셜 탈퇴의 로컬 FE 연동 확인 전용(테스트 코드, SCRUM-28).</b> {@code PriceDemoServer}와 같은 방식이다: 새 일회용 MySQL·Redis 컨테이너를 만들고 BE를
 * {@code 127.0.0.1}의 실제 Tomcat에 띄운다. 기존 DB·Redis·서버에는 연결하지 않으며 종료하면 컨테이너를 없앤다. 제공자는 loopback 가짜
 * ({@link FakeOidcProvider} + {@link DemoIdentityProvider}의 인가 화면), 메일은 메모리 대역이다. 실제 Google·네이버·SMTP에는 접속하지 않는다.
 * 폐기 켬({@code OAUTH_DEMO_REVOCATION=true})이면 폐기 작업자도 loopback {@link FakeRevocationServer}만 부른다(SCRUM-27).
 *
 * <p>절차: {@code docs/verification/SCRUM-28-oauth-local-rehearsal.md}, {@code docs/verification/SCRUM-27-social-browser.md}.
 */
public final class OAuthDemoServer implements AutoCloseable {

    static final String PORT = "OAUTH_DEMO_PORT";
    static final String CONTROL_PORT = "OAUTH_DEMO_CONTROL_PORT";
    static final String FE_ORIGIN = "OAUTH_DEMO_FE_ORIGIN";
    static final String REVOCATION = "OAUTH_DEMO_REVOCATION";
    static final String RUN_LABEL = "com.agrihungry.oauth-demo.run";

    private static final String RUN_ID_PROPERTY = "oauth-demo.run-id";
    private static final String LOOPBACK = "127.0.0.1";

    record Options(int port, int controlPort, String feOrigin, boolean revocation) {

        static Options from(Map<String, String> env) {
            return new Options(
                    number(env, PORT, 18080),
                    number(env, CONTROL_PORT, 18081),
                    env.getOrDefault(FE_ORIGIN, "http://localhost:5173"),
                    Boolean.parseBoolean(env.getOrDefault(REVOCATION, "false")));
        }

        private static int number(Map<String, String> env, String name, int fallback) {
            String raw = env.get(name);
            return raw == null || raw.isBlank() ? fallback : Integer.parseInt(raw.strip());
        }

        Options {
            URI origin = URI.create(feOrigin);
            if (!"http".equals(origin.getScheme())
                    || !Set.of("localhost", LOOPBACK).contains(Objects.toString(origin.getHost(), ""))
                    || !origin.getRawPath().isEmpty()) {
                throw new IllegalArgumentException("FE origin은 경로 없는 loopback http여야 합니다.");
            }
        }
    }

    /** 폐기 켬에서 앱 작업자 자리를 대신하는 빈. 실제 제공자 주소의 앱 작업자 빈은 남지만 스케줄러·수동 실행 어디서도 부르지 않는다({@link #requireFakeWorker}). */
    static final String FAKE_REVOCATION_WORKER = "oauthDemoRevocationWorker";

    private final ConfigurableApplicationContext context;
    private final FakeOidcProvider tokens;
    private final DemoIdentityProvider provider;
    private final FakeRevocationServer revocation;
    private final String runId;

    private OAuthDemoServer(
            ConfigurableApplicationContext context,
            FakeOidcProvider tokens,
            DemoIdentityProvider provider,
            FakeRevocationServer revocation,
            String runId) {
        this.context = context;
        this.tokens = tokens;
        this.provider = provider;
        this.revocation = revocation;
        this.runId = runId;
    }

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        Options options = Options.from(System.getenv());
        OAuthDemoServer server = start(options);
        server.provider.connect(server::nextMail, server::rows, () -> {
            server.close();
            System.exit(0);
        });
        System.out.println(server.banner(options));
    }

    static OAuthDemoServer start(Options options) {
        String runId = UUID.randomUUID().toString();
        OffsetClock clock = new OffsetClock();
        CapturingPasswordResetMailer mailer = new CapturingPasswordResetMailer();
        FakeOidcProvider tokens = new FakeOidcProvider();
        tokens.reset();
        DemoIdentityProvider provider = null;
        FakeRevocationServer revocation = null;
        ConfigurableApplicationContext context = null;
        try {
            provider = new DemoIdentityProvider(tokens, clock, options.feOrigin(), options.controlPort());
            revocation = options.revocation() ? fakeRevocationServer() : null;
            FakeRevocationServer fake = revocation;
            OAuthConfig.Endpoints endpoints = endpoints(tokens, provider);
            SpringApplication application = new SpringApplication(AgrihungryApplication.class, Containers.class);
            application.addInitializers(initializing -> {
                initializing
                        .getBeanFactory()
                        .registerSingleton("oauthDemoTestClassExclusion", new TestClassExclusion());
                GenericApplicationContext generic = (GenericApplicationContext) initializing;
                generic.registerBean("oauthDemoClock", Clock.class, () -> clock, bean -> bean.setPrimary(true));
                generic.registerBean(
                        "oauthDemoMailer",
                        CapturingPasswordResetMailer.class,
                        () -> mailer,
                        bean -> bean.setPrimary(true));
                generic.registerBean(
                        "oauthDemoEndpoints",
                        OAuthConfig.Endpoints.class,
                        () -> endpoints,
                        bean -> bean.setPrimary(true));
                if (fake != null) {
                    // 앱 설정이 만든 암호화·outbox 매퍼·트랜잭션·시계를 그대로 쓰고 폐기 클라이언트만 loopback 가짜를 가리킨다.
                    generic.registerBean(
                            FAKE_REVOCATION_WORKER,
                            ProviderRevocationWorker.class,
                            () -> new ProviderRevocationWorker(
                                    generic.getBean(ProviderRevocationOutboxMapper.class),
                                    generic.getBean(TransactionTemplate.class),
                                    clock,
                                    generic.getBean(ProviderTokenCipher.class),
                                    fake.client(generic.getBean(OAuthProperties.class)
                                            .naver()),
                                    generic.getBean(ProviderRevocationProperties.class)
                                            .worker()
                                            .lease()),
                            bean -> bean.setPrimary(true));
                }
            });
            // 명령행 인자는 환경 변수·설정 파일보다 우선한다. 개발자 셸의 설정이 이 서버를 바깥에 열거나 실제 제공자·메일을 쓰게 하지 못한다.
            context = application.run(arguments(options, runId).toArray(String[]::new));
            if (fake != null) {
                ProviderRevocationWorker worker = requireFakeWorker(context);
                provider.connectRevocation(
                        () -> worker.processDue(DemoIdentityProvider.MANUAL_RUN_BATCH),
                        () -> fake.requests().stream()
                                .map(FakeRevocationServer.Request::path)
                                .toList());
            }
            OAuthDemoServer server = new OAuthDemoServer(context, tokens, provider, revocation, runId);
            provider.connect(server::nextMail, server::rows, server::close);
            return server;
        } catch (RuntimeException e) {
            closeAll(context, revocation, provider, tokens);
            throw e;
        }
    }

    private static FakeRevocationServer fakeRevocationServer() {
        try {
            return new FakeRevocationServer();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 스케줄러가 가짜 endpoint 작업자를 쥐었는지 기동 때 확인한다. 아니면 기동을 실패시킨다(호출자가 컨테이너까지 정리한다). 24시간 간격은 그대로지만 안전은 이 확인에 기댄다.
     */
    private static ProviderRevocationWorker requireFakeWorker(ConfigurableApplicationContext context) {
        ProviderRevocationWorker fake = context.getBean(FAKE_REVOCATION_WORKER, ProviderRevocationWorker.class);
        Object scheduled =
                ReflectionTestUtils.getField(context.getBean(ProviderRevocationWorkerScheduler.class), "worker");
        if (scheduled != fake || context.getBean(ProviderRevocationWorker.class) != fake) {
            throw new IllegalStateException("폐기 작업자가 가짜 endpoint를 가리키지 않습니다.");
        }
        return fake;
    }

    /** 앞에서 실패해도 나머지를 닫는다. 컨테이너는 앱 컨텍스트가 닫을 때 정리된다. */
    private static void closeAll(
            ConfigurableApplicationContext context,
            FakeRevocationServer revocation,
            DemoIdentityProvider provider,
            FakeOidcProvider tokens) {
        try {
            if (context != null) {
                context.close();
            }
        } finally {
            try {
                if (revocation != null) {
                    revocation.close();
                }
            } finally {
                try {
                    if (provider != null) {
                        provider.close();
                    }
                } finally {
                    tokens.close();
                }
            }
        }
    }

    private static OAuthConfig.Endpoints endpoints(FakeOidcProvider tokens, DemoIdentityProvider provider) {
        Set<String> issuers = Set.of(DemoIdentityProvider.ISSUER);
        return new OAuthConfig.Endpoints(
                new ProviderEndpoints(
                        provider.uri("/authorize"), tokens.uri("/token"), tokens.uri("/jwks"), null, issuers),
                new ProviderEndpoints(
                        provider.uri("/authorize"),
                        tokens.uri("/token"),
                        tokens.uri("/jwks"),
                        tokens.uri("/userinfo"),
                        issuers));
    }

    private static List<String> arguments(Options options, String runId) {
        String fe = options.feOrigin();
        List<String> arguments = new ArrayList<>(List.of(
                "--spring.profiles.active=test",
                "--server.address=" + LOOPBACK,
                "--server.port=" + options.port(),
                "--spring.flyway.locations=classpath:db/migration",
                "--app.auth.jwt.secret=" + randomBase64(48),
                "--app.auth.cookie.secure=false",
                "--app.auth.trusted-proxies=",
                "--app.cors.allowed-origins=" + fe,
                "--app.oauth.fe-callback-url=" + fe + "/auth/oauth/callback",
                "--app.oauth.callback-base-url=" + fe,
                "--app.oauth.google.enabled=true",
                "--app.oauth.google.client-id=" + DemoIdentityProvider.GOOGLE_CLIENT_ID,
                "--app.oauth.google.client-secret=fake-google-secret",
                "--app.oauth.naver.enabled=true",
                "--app.oauth.naver.client-id=" + DemoIdentityProvider.NAVER_CLIENT_ID,
                "--app.oauth.naver.client-secret=fake-naver-secret",
                "--app.oauth.signup-email.enabled=true",
                "--app.oauth.withdrawal-reauth.enabled=true",
                "--app.oauth.withdrawal-reauth.fe-callback-url=" + fe + "/auth/oauth/reauth",
                "--app.password-reset.mail.enabled=false",
                "--app.image.storage=none",
                "--app.image-delivery.base-url=",
                "--app.post-image.storage=none",
                "--app.post-image.maintenance.enabled=false",
                "--app.kamis.api-key=",
                "--app.oauth.revocation.worker.enabled=" + options.revocation(),
                "--" + RUN_ID_PROPERTY + "=" + runId));
        if (options.revocation()) {
            arguments.add("--app.oauth.revocation.keys.1=" + randomBase64(32));
            arguments.add("--app.oauth.revocation.active-key-version=1");
            // 스케줄러·수동 실행 모두 loopback 가짜 endpoint 작업자를 쓴다(requireFakeWorker). 24시간 간격은 시연 중 자동 실행을 피하려는 것뿐이며
            // 행을 처리하려면 POST /revocation/run 을 쓴다.
            arguments.add("--app.oauth.revocation.worker.interval=PT24H");
        }
        return arguments;
    }

    private static String randomBase64(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private CapturingPasswordResetMailer.Mail nextMail(String kind) {
        CapturingPasswordResetMailer mailer = context.getBean(CapturingPasswordResetMailer.class);
        return switch (kind) {
            case "signup" -> mailer.awaitSignup(0);
            case "withdrawal" -> mailer.awaitWithdrawal(0);
            default -> mailer.await(0);
        };
    }

    /** 회원·연결·폐기 기록의 상태만. 이메일·식별자 값은 내지 않는다. */
    private Object rows() {
        JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
        Map<String, Object> rows = new LinkedHashMap<>();
        rows.put(
                "members",
                jdbc.queryForList("SELECT m.id, m.nickname, m.status, m.password_hash IS NOT NULL AS hasPassword,"
                        + " m.email_verified_at IS NOT NULL AS emailVerified,"
                        + " (SELECT GROUP_CONCAT(CONCAT(s.provider, IF(s.unlinked_at IS NULL, '', ':unlinked')))"
                        + " FROM social_account s WHERE s.member_id = m.id) AS social FROM member m ORDER BY m.id"));
        rows.put(
                "revocationOutbox",
                jdbc.queryForList("SELECT member_id, provider, status, token_ciphertext IS NOT NULL AS hasCiphertext,"
                        + " attempts FROM provider_revocation_outbox ORDER BY id"));
        return rows;
    }

    String url() {
        return "http://" + LOOPBACK + ":" + context.getEnvironment().getRequiredProperty("local.server.port");
    }

    DemoIdentityProvider provider() {
        return provider;
    }

    /** 가짜 폐기 endpoint가 받은 요청(token 포함). 테스트 대조 전용이며 HTTP로는 내지 않는다. 폐기 끔이면 빈 목록. */
    List<FakeRevocationServer.Request> revocationRequests() {
        return revocation == null ? List.of() : revocation.requests();
    }

    String runId() {
        return runId;
    }

    ConfigurableApplicationContext context() {
        return context;
    }

    String banner(Options options) {
        return String.join(
                System.lineSeparator(),
                "",
                "==== AgriHungry OAuth demo (local only, disposable, FAKE provider) ====",
                "API  : " + url(),
                "TOOLS: " + provider.uri("/db") + " , " + provider.uri("/mail") + "?kind=signup|withdrawal|reset",
                "       POST " + provider.uri("/clock") + "?advanceSeconds=360 , POST " + provider.uri("/shutdown"),
                "FE   : VITE_USE_MOCK=false VITE_OAUTH_PROVIDERS=google VITE_SOCIAL_WITHDRAWAL=true",
                "       AGRIHUNGRY_DEV_API_PROXY_TARGET=" + url() + "  (dev server at " + options.feOrigin() + ")",
                "REVOCATION capture/outbox: "
                        + (options.revocation()
                                ? "ON, FAKE loopback revoke endpoint only (scheduler first run after 24h)"
                                : "off"),
                "       GET " + provider.uri("/revocation") + " , POST " + provider.uri("/revocation/run")
                        + (options.revocation() ? "" : " (unavailable while off)"),
                "RUN  : containers carry label " + RUN_LABEL + "=" + runId,
                "STOP : POST /shutdown on TOOLS, or Ctrl+C",
                "======================================================================");
    }

    @Override
    public void close() {
        closeAll(context, revocation, provider, tokens);
    }

    /** 일회용 컨테이너. 로컬 compose·테스트와 같은 이미지 버전이며 포트는 loopback에만 연다. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {

        @Bean
        @ServiceConnection
        MySQLContainer oauthDemoMysql(Environment environment) {
            MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                    .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
                    .withPassword(UUID.randomUUID().toString())
                    .withStartupTimeoutSeconds(TestcontainersConfiguration.MYSQL_STARTUP_TIMEOUT_SECONDS);
            return loopbackOnly(mysql, 3306, environment);
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> oauthDemoRedis(Environment environment) {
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
}
