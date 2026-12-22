package com.agrihungry.global.config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * 서비스 인스턴스일 때만 만든다. {@code app.price.load.exit-after-load=true}로 뜬 "적재만 하고 종료" 프로세스(SCRUM-80)에서는 만들지 않는다. 그 프로세스는 서비스
 * {@code app}과 같은 DB·Redis를 보므로 정리 일정·알림 스트림 같은 서비스용 백그라운드 일이 중복되면 안 된다. 속성이 없으면 서비스 인스턴스다.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ConditionalOnProperty(name = "app.price.load.exit-after-load", havingValue = "false", matchIfMissing = true)
public @interface ConditionalOnServiceInstance {}
