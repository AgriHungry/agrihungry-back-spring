package com.agrihungry.notification.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.notification.repository.NotificationJdbcRepository;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * 알림 보관 기간 정리 스위치의 빈 구성과 기동 거부를 실제 조건 평가로 본다(DB 없음, 저장소는 대역). 운영(prod)에서는 어떤 값으로도 정리 빈이 생기지 않아야 한다(D25 미확정).
 */
class NotificationRetentionGateTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(NotificationJdbcRepository.class, () -> mock(NotificationJdbcRepository.class))
            .withBean(Clock.class, () -> Clock.system(JpaAuditingConfig.KST))
            .withUserConfiguration(
                    NotificationRetentionGate.class, NotificationRetention.class, NotificationRetentionScheduler.class);

    @ParameterizedTest
    @ValueSource(strings = {"test", "local", "prod", "default"})
    @DisplayName("기본(값 없음): 어느 프로필에서도 정리 빈이 없다 = 아무것도 지우지 않는다")
    void defaultOff(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(NotificationRetention.class);
            assertThat(context).doesNotHaveBean(NotificationRetentionScheduler.class);
            NotificationRetentionProperties properties = context.getBean(NotificationRetentionProperties.class);
            assertThat(properties.retention()).isEqualTo(Duration.ofDays(90));
            assertThat(properties.interval()).isEqualTo(Duration.ofHours(1));
            assertThat(properties.batchSize()).isEqualTo(500);
            assertThat(properties.maxBatchesPerRun()).isEqualTo(20);
        });
    }

    @Test
    @DisplayName("명시적 false는 prod 프로필에서도 기동하고 정리 빈이 없다")
    void explicitFalseInProd() {
        runner.withPropertyValues("spring.profiles.active=prod", NotificationRetentionGate.ENABLED_PROPERTY + "=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(NotificationRetention.class);
                    assertThat(context).doesNotHaveBean(NotificationRetentionScheduler.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"test", "local", "local,test"})
    @DisplayName("local·test 프로필에서 명시적 true: 정리 빈과 스케줄러가 생긴다")
    void enabledInDevOrTest(String profiles) {
        runner.withPropertyValues(
                        "spring.profiles.active=" + profiles, NotificationRetentionGate.ENABLED_PROPERTY + "=TRUE")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(NotificationRetention.class);
                    assertThat(context).hasSingleBean(NotificationRetentionScheduler.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,local", "test,prod", "staging", "default"})
    @DisplayName("prod가 있거나 local·test가 없으면 true는 기동 실패(운영 데이터를 지우지 않는다)")
    void enabledOutsideDevOrTest_fails(String profiles) {
        runner.withPropertyValues(
                        "spring.profiles.active=" + profiles, NotificationRetentionGate.ENABLED_PROPERTY + "=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining(NotificationRetentionGate.ENABLED_PROPERTY)
                            .hasMessageContaining("D25");
                });
    }

    @Test
    @DisplayName("프로필이 하나도 없으면 true는 기동 실패")
    void enabledWithoutProfile_fails() {
        runner.withPropertyValues(NotificationRetentionGate.ENABLED_PROPERTY + "=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "on", "1", "enabled"})
    @DisplayName("true/false 외 값은 조건 판정과 어긋날 수 있어 기동 실패")
    void ambiguousValue_fails(String value) {
        runner.withPropertyValues(
                        "spring.profiles.active=test", NotificationRetentionGate.ENABLED_PROPERTY + "=" + value)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("true 또는 false");
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "app.notification.retention.retention=PT23H",
                "app.notification.retention.retention=P0D",
                "app.notification.retention.interval=PT59S",
                "app.notification.retention.batch-size=0",
                "app.notification.retention.batch-size=1001",
                "app.notification.retention.max-batches-per-run=0"
            })
    @DisplayName("값 검증은 꺼져 있어도 기동 시 한다(보관 1일 이상, 간격 1분 이상, 묶음 1~1000)")
    void invalidValues_fail(String property) {
        runner.withPropertyValues("spring.profiles.active=test", property)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("저장소의 공통·prod·local 예시 설정은 정리를 켜지 않는다")
    void shippedConfigDoesNotEnable() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (String file : List.of("application.yml", "application-prod.yml", "application-local.example.yml")) {
            List<PropertySource<?>> sources = loader.load(file, new ClassPathResource(file));
            assertThat(sources).as(file).isNotEmpty();
            for (PropertySource<?> source : sources) {
                Object value = source.getProperty(NotificationRetentionGate.ENABLED_PROPERTY);
                assertThat(value == null || "false".equalsIgnoreCase(value.toString()))
                        .as("%s: %s=%s", file, NotificationRetentionGate.ENABLED_PROPERTY, value)
                        .isTrue();
            }
        }
    }
}
