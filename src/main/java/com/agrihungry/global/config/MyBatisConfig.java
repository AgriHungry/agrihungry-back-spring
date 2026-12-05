package com.agrihungry.global.config;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis 매퍼 스캔. {@code com.agrihungry.<도메인>.mapper} 패키지의 {@link Mapper} 인터페이스만 등록하므로 Spring Data JPA 저장소 스캔과 겹치지 않는다.
 * 관례는 {@code docs/db/mybatis.md}.
 */
@Configuration(proxyBeanMethods = false)
@MapperScan(basePackages = "com.agrihungry.**.mapper", annotationClass = Mapper.class)
public class MyBatisConfig {}
