package com.agrihungry.coaching.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CropCoachingProperties.class)
public class CropCoachingConfig {}
