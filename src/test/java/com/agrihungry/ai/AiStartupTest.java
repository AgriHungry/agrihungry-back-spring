package com.agrihungry.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.ai.config.AiConfig;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.support.RecordingTool;
import com.agrihungry.ai.tool.AiTool;
import com.agrihungry.ai.tool.AiToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

/** DB·Redis 없이 {@link AiConfig}를 띄워 기동 검사(도구·프롬프트·값)와 저장소 기본 설정을 확인한다. */
class AiStartupTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(AiConfig.class)
            .withPropertyValues("app.ai.profiles.ai-test.model=m", "app.ai.profiles.ai-test.daily-limit=3");

    @Test
    @DisplayName("기본은 꺼짐이며 설정한 도구가 Bean으로 등록돼 있으면 기동한다")
    void startsWithRegisteredTool() {
        context.withBean(AiTool.class, () -> new RecordingTool("lookup"))
                .withPropertyValues("app.ai.profiles.ai-test.tools=lookup")
                .run(started -> {
                    assertThat(started).hasNotFailed();
                    AiProperties properties = started.getBean(AiProperties.class);
                    assertThat(properties.enabled()).isFalse();
                    assertThat(properties.maxToolRounds()).isEqualTo(3);
                    assertThat(properties.profile("ai-test").enabled()).isFalse();
                    AiToolRegistry registry = started.getBean(AiToolRegistry.class);
                    assertThat(registry.find("ai-test", "lookup")).isPresent();
                    assertThat(registry.find("ai-test", "other")).isEmpty();
                    assertThat(registry.definitions("ai-test"))
                            .extracting(AiToolDefinition::name)
                            .containsExactly("lookup");
                });
    }

    @Test
    @DisplayName("설정의 도구 이름이 등록돼 있지 않으면(용도가 꺼져 있어도) 기동 실패")
    void unknownToolFailsStartup() {
        context.withPropertyValues("app.ai.profiles.ai-test.tools=missing_tool")
                .run(started -> assertThat(started).getFailure().rootCause().hasMessageContaining("missing_tool"));
    }

    @Test
    @DisplayName("도구 이름이 겹치면 기동 실패")
    void duplicateToolFailsStartup() {
        context.withBean("first", AiTool.class, () -> new RecordingTool("lookup"))
                .withBean("second", AiTool.class, () -> new RecordingTool("lookup"))
                .run(started -> assertThat(started).getFailure().rootCause().hasMessageContaining("duplicate"));
    }

    @Test
    @DisplayName("프롬프트 파일을 읽어 캐시하고, 없는 버전을 설정하면 기동 실패")
    void promptLoader() {
        context.withPropertyValues(
                        "app.ai.profiles.ai-test.prompt.name=ai-test", "app.ai.profiles.ai-test.prompt.version=1")
                .run(started -> {
                    AiPromptLoader loader = started.getBean(AiPromptLoader.class);
                    assertThat(loader.forProfile("ai-test")).hasValueSatisfying(prompt -> {
                        assertThat(prompt.id()).isEqualTo("ai-test.v1");
                        assertThat(prompt.text()).contains("테스트용 도우미");
                    });
                    assertThat(loader.load("ai-test", 1)).isSameAs(loader.load("ai-test", 1));
                    assertThatThrownBy(() -> loader.load("../application", 1))
                            .isInstanceOf(IllegalStateException.class);
                });
        context.withPropertyValues(
                        "app.ai.profiles.ai-test.prompt.name=ai-test", "app.ai.profiles.ai-test.prompt.version=9")
                .run(started -> assertThat(started).getFailure().hasStackTraceContaining("ai/prompts/ai-test.v9.md"));
    }

    @Test
    @DisplayName("한도·모델이 없거나 재시도가 1을 넘으면 기동 실패")
    void invalidValuesFailStartup() {
        for (String invalid : new String[] {
            "app.ai.profiles.ai-test.daily-limit=0",
            "app.ai.profiles.ai-test.model=",
            "app.ai.provider.max-retries=2",
            "app.ai.max-tool-rounds=-1",
            "app.ai.max-conversation-time=0s"
        }) {
            context.withPropertyValues(invalid)
                    .run(started -> assertThat(started).as(invalid).hasFailed());
        }
    }

    @Test
    @DisplayName("저장소의 application.yml: 두 용도 모두 꺼짐, gpt-4o-mini, 하루 30·10, 키 없음, GMS 주소")
    void repositoryDefaults() {
        new ApplicationContextRunner()
                .withUserConfiguration(AiConfig.class)
                // 설정의 가격 도구 이름만 채운다. 실제 도구 Bean의 등록은 챗봇 통합 테스트가 본다.
                .withBean("latest", AiTool.class, () -> new RecordingTool("get_latest_price"))
                .withBean("change", AiTool.class, () -> new RecordingTool("get_price_change"))
                .withBean("compare", AiTool.class, () -> new RecordingTool("compare_regions"))
                .withInitializer(started -> {
                    try {
                        // 개발자 셸의 AI_* 값과 무관하게 파일의 기본값만 본다.
                        var sources = started.getEnvironment().getPropertySources();
                        sources.remove("systemEnvironment");
                        sources.addLast(new YamlPropertySourceLoader()
                                .load("app", new ClassPathResource("application.yml"))
                                .getFirst());
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .run(started -> {
                    AiProperties properties = started.getBean(AiProperties.class);
                    assertThat(properties.enabled()).isFalse();
                    assertThat(properties.provider().apiKey()).isEmpty();
                    assertThat(properties.provider().baseUrl()).isEqualTo(AiProperties.Provider.DEFAULT_BASE_URL);
                    assertThat(properties.profiles()).containsOnlyKeys("price-chat", "crop-coaching");
                    assertThat(properties.profiles().values()).allSatisfy(profile -> {
                        assertThat(profile.enabled()).isFalse();
                        assertThat(profile.model()).isEqualTo("gpt-4o-mini");
                    });
                    assertThat(properties.profile("price-chat").dailyLimit()).isEqualTo(30);
                    assertThat(properties.profile("crop-coaching").dailyLimit()).isEqualTo(10);
                    assertThat(properties.profile("price-chat").tools())
                            .containsExactly("get_latest_price", "get_price_change", "compare_regions");
                    assertThat(started.getBean(AiPromptLoader.class).forProfile("price-chat"))
                            .hasValueSatisfying(prompt -> {
                                assertThat(prompt.id()).isEqualTo("price-chat.v3");
                                // 지원 품목은 프롬프트에 적지 않고 도구로 확인한다.
                                assertThat(prompt.text())
                                        .contains("supportedItems", "supportedRegions")
                                        .doesNotContain("양파", "후지");
                                // 가격 변화는 이전 → 최근 순서와 해요체로 말하게 한다(SCRUM-111).
                                assertThat(prompt.text())
                                        .contains("baseObservedAt", "basePrice", "changeRate", "올랐어요", "해요체");
                            });
                    assertThat(started.getBean(AiPromptLoader.class).forProfile("crop-coaching"))
                            .hasValueSatisfying(
                                    prompt -> assertThat(prompt.id()).isEqualTo("crop-coaching.v3"));
                    assertThat(properties.maxConversationTime()).isEqualTo(java.time.Duration.ofSeconds(45));
                });
    }
}
