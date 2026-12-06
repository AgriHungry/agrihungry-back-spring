package com.agrihungry.price.load;

import org.flywaydb.core.Flyway;
import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * "적재만 하고 종료"({@link PriceLoadRunOnce})에서만 켜지는 빈.
 *
 * <ul>
 *   <li>Flyway는 <b>검증만</b> 한다. 이 프로세스가 스키마를 바꾸면 서비스 {@code app}의 마이그레이션 관리와 겹친다. 끄는 대신 검증을 택한 이유: 아직 적용되지 않은
 *       마이그레이션이 있거나 적용 기록이 이 이미지의 파일과 다르면(서비스 {@code app}과 이미지가 다르거나 {@code app}이 아직 새 이미지로 올라오지 않은 경우)
 *       DB에 아무것도 쓰기 전에 기동이 실패한다. JPA {@code ddl-auto=validate}는 그대로다.
 *   <li>적재 중 던져진 예외를 종료 코드로 바꾼다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY, havingValue = "true")
class PriceLoadRunOnceConfiguration {

    @Bean
    FlywayMigrationStrategy validateOnlyFlywayStrategy() {
        return Flyway::validate;
    }

    @Bean
    ExitCodeExceptionMapper priceLoadExitCodeMapper() {
        return PriceLoadRunOnce.exitCodeMapper();
    }
}
