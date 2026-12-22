package com.agrihungry.ai.config;

import com.agrihungry.ai.AiClient;
import com.agrihungry.ai.openai.OpenAiCompatibleAiClient;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.tool.AiTool;
import com.agrihungry.ai.tool.AiToolRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 공통 AI 모듈 구성. 꺼져 있어도 빈은 만들고 호출 때 {@code AI_UNAVAILABLE}로 답한다. 설정 오류(없는 도구·프롬프트)는 기동에서 드러난다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

    @Bean
    AiClient aiClient(AiProperties properties) {
        return new OpenAiCompatibleAiClient(properties);
    }

    @Bean
    AiToolRegistry aiToolRegistry(ObjectProvider<AiTool> tools, AiProperties properties) {
        return new AiToolRegistry(tools.orderedStream().toList(), properties);
    }

    @Bean
    AiPromptLoader aiPromptLoader(AiProperties properties) {
        return new AiPromptLoader(properties);
    }
}
