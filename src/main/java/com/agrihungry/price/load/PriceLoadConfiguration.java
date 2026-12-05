package com.agrihungry.price.load;

import com.agrihungry.global.config.JpaAuditingConfig;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 적재 빈은 {@code app.price.load.enabled=true}일 때만 만든다. 프로필·값 검사는 {@link PriceLoadGate}가 한다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = PriceLoadGate.ENABLED_PROPERTY, havingValue = "true")
@EnableConfigurationProperties(PriceLoadProperties.class)
class PriceLoadConfiguration {

    @Bean
    PriceWriteJdbcRepository priceWriteJdbcRepository(NamedParameterJdbcTemplate jdbc) {
        return new PriceWriteJdbcRepository(jdbc);
    }

    @Bean
    PriceLoadJournal priceLoadJournal(PriceLoadProperties properties, PriceLoadGate gate, Clock clock) {
        if (properties.reportDir() == null || properties.reportDir().isBlank()) {
            throw new IllegalStateException("app.price.load.report-dir가 필요합니다(적재 성공·거부·실패 기록 폴더).");
        }
        return new PriceLoadJournal(
                Path.of(properties.reportDir()), gate.dataOrigin().source(), gate.productionApproval(), kst(clock));
    }

    @Bean
    ActualLoadService actualLoadService(
            PriceWriteJdbcRepository repository,
            PlatformTransactionManager transactionManager,
            PriceLoadJournal journal,
            Clock clock) {
        return new ActualLoadService(repository, new TransactionTemplate(transactionManager), journal, kst(clock));
    }

    @Bean
    PredictionLoadService predictionLoadService(
            PriceWriteJdbcRepository repository,
            PlatformTransactionManager transactionManager,
            PriceLoadJournal journal,
            Clock clock) {
        return new PredictionLoadService(repository, new TransactionTemplate(transactionManager), journal, kst(clock));
    }

    @Bean
    PriceLoadRunner priceLoadRunner(
            PriceLoadProperties properties,
            ActualLoadService actuals,
            PredictionLoadService predictions,
            PriceLoadGate gate) {
        return new PriceLoadRunner(properties, actuals, predictions, gate.actualScopeList(), gate.production());
    }

    /** {@code DATETIME(6)}에 넣는 시각은 KST 벽시계이며 마이크로초까지다(price.md §2). */
    private static Clock kst(Clock clock) {
        return Clock.tick(clock.withZone(JpaAuditingConfig.KST), Duration.ofNanos(1_000));
    }
}
