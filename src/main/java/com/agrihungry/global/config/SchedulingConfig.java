package com.agrihungry.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * {@code @Scheduled} 정리 작업(세션·프로필 이미지·게시글 이미지·알림 보관)을 켜는 유일한 곳. 서비스 인스턴스에서만 켠다({@link ConditionalOnServiceInstance}): "적재만 하고
 * 종료" 프로세스에서는 스케줄 후처리기 자체가 없어 어떤 {@code @Scheduled}도 실행되지 않는다. 이전에는 {@code PostImageConfig}에 붙어 있었고 서비스 인스턴스에서의 동작은 같다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnServiceInstance
public class SchedulingConfig {}
