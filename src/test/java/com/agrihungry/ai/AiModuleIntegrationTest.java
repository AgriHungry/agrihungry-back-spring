package com.agrihungry.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.ai.conversation.AiConversationRequest;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.ai.support.RecordingTool;
import com.agrihungry.ai.usage.AiUsageContentCleanup;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.auth.support.RedisFaultProxy;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * SCRUM-106: 실제 MySQL(Flyway)·Redis와 가짜 GMS로 하루 한도(Asia/Seoul 경계·용도 분리·동시성·Redis 장애), 사용량 기록, 원문 30일 정리, 사진 미저장을 확인한다.
 * Redis는 장애 중계({@link RedisFaultProxy})를 거친다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({AiModuleIntegrationTest.Stores.class, MutableClockConfig.class})
@ActiveProfiles("test")
@SpringBootTest(
        properties = {
            "app.ai.enabled=true",
            "app.ai.provider.api-key=test-key",
            "app.ai.usage-log.cleanup-enabled=true",
            "app.ai.profiles.price-chat.enabled=true",
            "app.ai.profiles.price-chat.tools=lookup",
            "app.ai.profiles.crop-coaching.enabled=true"
        })
class AiModuleIntegrationTest {

    private static final FakeGmsServer GMS = new FakeGmsServer();

    @TestConfiguration(proxyBeanMethods = false)
    static class Stores {

        @Bean
        @ServiceConnection
        MySQLContainer mysqlContainer() {
            return new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                    .withTmpFs(TestcontainersConfiguration.MYSQL_DATA_TMPFS)
                    .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
                    .withStartupTimeoutSeconds(TestcontainersConfiguration.MYSQL_STARTUP_TIMEOUT_SECONDS);
        }

        /** {@code @ServiceConnection}을 붙이지 않는다. 앱은 중계로만 접속한다. */
        @Bean
        GenericContainer<?> proxiedRedis() {
            return new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
        }

        @Bean(destroyMethod = "close")
        RedisFaultProxy redisProxy(@Qualifier("proxiedRedis") GenericContainer<?> redis) throws IOException {
            redis.start();
            return new RedisFaultProxy(redis.getHost(), redis.getMappedPort(6379));
        }

        @Bean
        DynamicPropertyRegistrar redisThroughProxy(RedisFaultProxy proxy) {
            return registry -> {
                registry.add("spring.data.redis.host", proxy::host);
                registry.add("spring.data.redis.port", proxy::port);
            };
        }

        @Bean
        RecordingTool lookupTool() {
            return new RecordingTool("lookup");
        }
    }

    @DynamicPropertySource
    static void gms(DynamicPropertyRegistry registry) {
        registry.add("app.ai.provider.base-url", GMS::baseUrl);
    }

    @AfterAll
    static void closeGms() {
        GMS.close();
    }

    @Autowired
    private AiConversationRunner runner;

    @Autowired
    private AiQuota quota;

    @Autowired
    private AiUsageContentCleanup cleanup;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MutableClock clock;

    @Autowired
    private RedisFaultProxy proxy;

    @Autowired
    private RecordingTool lookup;

    private long member;
    private long otherMember;

    @BeforeEach
    void setUp() {
        proxy.restore();
        GMS.reset();
        lookup.calls.clear();
        lookup.behavior = arguments -> "{\"ok\":true}";
        flushRedis();
        clock.setTo(Instant.parse("2026-12-08T03:00:00Z"));
        member = insertMember("ai-one");
        otherMember = insertMember("ai-two");
    }

    @AfterEach
    void tearDown() {
        proxy.restore();
        jdbc.update("DELETE FROM ai_usage_log");
        jdbc.update("DELETE FROM member WHERE email LIKE 'ai-%@example.com'");
    }

    @Test
    @DisplayName("도구를 쓴 질문 하나는 기록 한 행: 회원·용도·모델·토큰 합·도구·상태·원문·KST 시각")
    void recordsOneRowPerQuestion() {
        GMS.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{\"item\":\"onion\"}", 20, 5));
        GMS.enqueue(FakeGmsServer.text("양파 답 🧅", 40, 8));

        AiConversationResult result = runner.run(ask("price-chat", member, "양파값 🧅"));

        assertThat(result.text()).isEqualTo("양파 답 🧅");
        assertThat(lookup.calls)
                .singleElement()
                .satisfies(call -> assertThat(call.context().memberId()).isEqualTo(member));
        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row)
                    .containsEntry("member_id", member)
                    .containsEntry("profile", "price-chat")
                    .containsEntry("model", "gpt-4o-mini-2024-07-18")
                    .containsEntry("prompt_version", "price-chat.v3")
                    .containsEntry("input_tokens", 60)
                    .containsEntry("output_tokens", 13)
                    .containsEntry("tools", "lookup")
                    .containsEntry("status", "SUCCESS")
                    .containsEntry("question", "양파값 🧅")
                    .containsEntry("answer", "양파 답 🧅")
                    .containsEntry("created_at", LocalDateTime.parse("2026-12-08T12:00:00"));
            assertThat((Long) row.get("duration_ms")).isNotNegative();
        });
    }

    @Test
    @DisplayName("사진은 어느 열에도 남지 않고 테이블에는 이진 열이 없다")
    void imageIsNotStored() {
        byte[] image = "PHOTO-SENTINEL-BYTES".getBytes(StandardCharsets.UTF_8);

        runner.run(new AiConversationRequest(
                "crop-coaching", member, List.of(new AiMessage.User("이 작물 뭐야", new AiImage(image, "image/jpeg")))));

        String base64 = Base64.getEncoder().encodeToString(image);
        assertThat(GMS.requests().getFirst().body()).contains(base64);
        assertThat(rows().getFirst().values().toString())
                .doesNotContain(base64)
                .doesNotContain("PHOTO-SENTINEL")
                .doesNotContain("data:image");
        assertThat(jdbc.queryForList(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                                + " AND table_name = 'ai_usage_log'"
                                + " AND (data_type LIKE '%blob%' OR data_type LIKE '%binary%')",
                        String.class))
                .isEmpty();
    }

    @Test
    @DisplayName("하루 한도: 용도별·회원별로 따로 세고 Asia/Seoul 자정에 새로 센다. 초과는 429 AI_QUOTA_EXCEEDED")
    void dailyQuota() {
        // 2026-12-08 23:59:59 KST (UTC로는 같은 날 14:59:59)
        clock.setTo(Instant.parse("2026-12-08T14:59:59Z"));
        assertThat(quota.remaining("crop-coaching", member)).isEqualTo(10);
        assertThat(quota.remaining("price-chat", member)).isEqualTo(30);

        for (int i = 0; i < 10; i++) {
            consume("crop-coaching", member);
        }

        assertThat(quota.remaining("crop-coaching", member)).isZero();
        assertCode(() -> consume("crop-coaching", member), ErrorCode.AI_QUOTA_EXCEEDED);
        assertThat(ErrorCode.AI_QUOTA_EXCEEDED.getStatus().value()).isEqualTo(429);
        assertThat(quota.remaining("price-chat", member)).isEqualTo(30);
        assertThat(quota.remaining("crop-coaching", otherMember)).isEqualTo(10);

        assertCode(() -> runner.run(ask("crop-coaching", member, "q")), ErrorCode.AI_QUOTA_EXCEEDED);
        assertThat(GMS.requests()).isEmpty();
        assertThat(rows()).isEmpty();

        // 2026-12-09 00:00:00 KST. UTC 날짜는 아직 12-08이다.
        clock.setTo(Instant.parse("2026-12-08T15:00:00Z"));
        assertThat(quota.remaining("crop-coaching", member)).isEqualTo(10);
        consume("crop-coaching", member);
        assertThat(quota.remaining("crop-coaching", member)).isEqualTo(9);
        assertThat(redis.getExpire("ai:quota:crop-coaching:2026-12-09:" + member))
                .isBetween(1L, 48 * 3600L);
    }

    @Test
    @DisplayName("동시 요청이 몰려도 한도만큼만 통과한다")
    void concurrentConsume() throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            calls.add(() -> {
                try {
                    consume("crop-coaching", member);
                    return true;
                } catch (BusinessException e) {
                    return false;
                }
            });
        }
        int passed = 0;
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (Future<Boolean> future : executor.invokeAll(calls)) {
                passed += future.get() ? 1 : 0;
            }
        }
        assertThat(passed).isEqualTo(10);
    }

    @Test
    @DisplayName("Redis를 쓸 수 없으면 막는다: AI_UNAVAILABLE, 제공처를 부르지 않고 UNAVAILABLE로 기록한다")
    void redisOutageFailsClosed() {
        proxy.down();

        assertCode(() -> consume("price-chat", member), ErrorCode.AI_UNAVAILABLE);
        assertCode(() -> quota.remaining("price-chat", member), ErrorCode.AI_UNAVAILABLE);
        assertCode(() -> runner.run(ask("price-chat", member, "q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(GMS.requests()).isEmpty();
        assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("status", "UNAVAILABLE"));
    }

    @Test
    @DisplayName("자정을 넘는 질문: 기록 시각과 한도 날짜는 질문을 받아들인 날이다")
    void questionAcrossMidnightKeepsAcceptedDate() {
        // 2026-12-08 23:59:59 KST에 받고, 도구 실행 중에 날짜가 넘어간다.
        clock.setTo(Instant.parse("2026-12-08T14:59:59Z"));
        lookup.behavior = arguments -> {
            clock.setTo(Instant.parse("2026-12-08T15:00:05Z"));
            return "{}";
        };
        GMS.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("답", 1, 1));

        runner.run(ask("price-chat", member, "q"));

        assertThat(rows())
                .singleElement()
                .satisfies(
                        row -> assertThat(row).containsEntry("created_at", LocalDateTime.parse("2026-12-08T23:59:59")));
        assertThat(redis.opsForValue().get("ai:quota:price-chat:2026-12-08:" + member))
                .isEqualTo("1");
        assertThat(quota.remaining("price-chat", member)).isEqualTo(30);
    }

    @Test
    @DisplayName("시간 초과·제공처 장애·429로 끝난 질문은 횟수를 돌려주고 상태를 기록한다")
    void systemFailureRefundsQuota() {
        for (int status : new int[] {504, 503, 429}) {
            GMS.always(FakeGmsServer.Reply.of(status, "{}"));
            assertCode(
                    () -> runner.run(ask("price-chat", member, "q")),
                    status == 504 ? ErrorCode.AI_TIMEOUT : ErrorCode.AI_UNAVAILABLE);
            assertThat(quota.remaining("price-chat", member))
                    .as("status %s", status)
                    .isEqualTo(30);
        }
        assertThat(rows())
                .extracting(row -> row.get("status"))
                .containsExactly("TIMEOUT", "UNAVAILABLE", "UNAVAILABLE");
    }

    @Test
    @DisplayName("제공처 4xx로 끝난 질문은 같은 AI_UNAVAILABLE이어도 횟수를 돌려주지 않는다")
    void providerRejectionKeepsQuota() {
        GMS.always(FakeGmsServer.Reply.of(400, "{}"));

        assertCode(() -> runner.run(ask("price-chat", member, "q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(quota.remaining("price-chat", member)).isEqualTo(29);
        assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("status", "UNAVAILABLE"));
    }

    @Test
    @DisplayName("도구 반복 초과로 끝난 질문은 횟수를 돌려주지 않는다")
    void toolLimitKeepsQuota() {
        GMS.always(FakeGmsServer.Reply.of(200, FakeGmsServer.toolCall("call_x", "lookup", "{}", 1, 1)));

        assertCode(() -> runner.run(ask("price-chat", member, "q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(quota.remaining("price-chat", member)).isEqualTo(29);
        assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("status", "TOOL_LIMIT"));
    }

    @Test
    @DisplayName("반환은 받아들인 날짜의 키에서 1회만 빼고 0 아래로 내려가지 않으며 만료를 유지한다")
    void refundStaysOnDateKeyAndAboveZero() {
        OffsetDateTime accepted = OffsetDateTime.parse("2026-12-08T23:59:59+09:00");
        String key = "ai:quota:price-chat:2026-12-08:" + member;

        quota.refund("price-chat", member, accepted);
        assertThat(redis.hasKey(key)).isFalse();

        quota.consume("price-chat", member, accepted);
        quota.consume("price-chat", member, accepted);
        clock.setTo(Instant.parse("2026-12-08T15:00:05Z"));
        quota.refund("price-chat", member, accepted);
        assertThat(redis.opsForValue().get(key)).isEqualTo("1");
        assertThat(redis.getExpire(key)).isBetween(1L, 48 * 3600L);

        quota.refund("price-chat", member, accepted);
        quota.refund("price-chat", member, accepted);
        assertThat(redis.opsForValue().get(key)).isEqualTo("0");
        assertThat(redis.hasKey("ai:quota:price-chat:2026-12-09:" + member)).isFalse();
    }

    @Test
    @DisplayName("반환 중 Redis 장애가 나도 원래 예외(AI_TIMEOUT)를 그대로 던진다")
    void refundOutageKeepsOriginalError() {
        lookup.behavior = arguments -> {
            proxy.down();
            return "{}";
        };
        GMS.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        GMS.enqueue(FakeGmsServer.Reply.of(504, "{}"));

        assertCode(() -> runner.run(ask("price-chat", member, "q")), ErrorCode.AI_TIMEOUT);

        proxy.restore();
        assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("status", "TIMEOUT"));
    }

    @Test
    @DisplayName("원문 정리: 30일보다 오래된 행의 질문·답만 지우고 정확히 30일인 행과 토큰 수는 남긴다")
    void contentCleanupBoundary() {
        LocalDateTime now = LocalDateTime.parse("2026-12-08T12:00:00");
        LocalDateTime boundary = now.minusDays(30);
        insertLog("expired", boundary.minusNanos(1_000));
        insertLog("boundary", boundary);
        insertLog("recent", now.minusDays(1));

        assertThat(cleanup.purgeExpired()).isEqualTo(1);
        assertThat(cleanup.purgeExpired()).isZero();

        assertThat(jdbc.queryForList(
                        "SELECT model, question, answer, input_tokens, output_tokens, content_created_at IS NULL AS"
                                + " purged FROM ai_usage_log ORDER BY created_at"))
                .extracting(
                        row -> row.get("model"),
                        row -> row.get("question"),
                        row -> row.get("answer"),
                        row -> row.get("input_tokens"),
                        row -> row.get("output_tokens"),
                        row -> ((Number) row.get("purged")).intValue())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("expired", null, null, 7, 3, 1),
                        org.assertj.core.groups.Tuple.tuple("boundary", "q", "a", 7, 3, 0),
                        org.assertj.core.groups.Tuple.tuple("recent", "q", "a", 7, 3, 0));
    }

    /** 앞 테스트가 중계를 끊었으면 재접속까지 잠시 걸린다. */
    private void flushRedis() {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try {
                redis.execute(
                        connection -> {
                            connection.serverCommands().flushDb();
                            return null;
                        },
                        true);
                return;
            } catch (DataAccessException e) {
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
            }
        }
    }

    private void consume(String profile, long memberId) {
        quota.consume(profile, memberId, OffsetDateTime.now(clock));
    }

    private static AiConversationRequest ask(String profile, long memberId, String question) {
        return new AiConversationRequest(profile, memberId, List.of(new AiMessage.User(question)));
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("SELECT * FROM ai_usage_log ORDER BY id");
    }

    private void insertLog(String model, LocalDateTime createdAt) {
        jdbc.update(
                "INSERT INTO ai_usage_log (member_id, profile, model, input_tokens, output_tokens, status,"
                        + " duration_ms, question, answer, created_at)"
                        + " VALUES (?, 'price-chat', ?, 7, 3, 'SUCCESS', 1, 'q', 'a', ?)",
                member,
                model,
                createdAt);
    }

    private long insertMember(String name) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', NOW(6), NOW(6))",
                name + "@example.com",
                name);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, name + "@example.com");
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
