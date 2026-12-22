package com.agrihungry.ai.prompt;

import com.agrihungry.ai.config.AiProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;

/**
 * {@code resources/ai/prompts/<이름>.v<버전>.md}를 읽어 캐시한다. 용도 설정이 가리키는 파일은 기동할 때 모두 읽으므로 없거나 비어 있으면 기동에 실패한다. 파일을 고칠 때는
 * 버전을 올려 새 파일을 둔다(사용량 기록의 버전이 가리키는 내용이 바뀌지 않게).
 */
public class AiPromptLoader {

    private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,40}");

    private final AiProperties properties;
    private final Map<String, AiPrompt> cache = new ConcurrentHashMap<>();

    public AiPromptLoader(AiProperties properties) {
        this.properties = properties;
        properties.profiles().keySet().forEach(this::forProfile);
    }

    /** 용도의 프롬프트. 설정에 {@code prompt}가 없으면 비어 있다. */
    public Optional<AiPrompt> forProfile(String profile) {
        AiProperties.Prompt prompt = properties.profile(profile).prompt();
        return prompt == null ? Optional.empty() : Optional.of(load(prompt.name(), prompt.version()));
    }

    public AiPrompt load(String name, int version) {
        if (name == null || !NAME.matcher(name).matches() || version < 1) {
            throw new IllegalStateException("invalid prompt reference: name=" + name + " version=" + version);
        }
        return cache.computeIfAbsent(name + ".v" + version, AiPromptLoader::read);
    }

    private static AiPrompt read(String id) {
        String path = "ai/prompts/" + id + ".md";
        try {
            String text = new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
            if (text.isBlank()) {
                throw new IllegalStateException("prompt file is empty: " + path);
            }
            return new AiPrompt(id, text);
        } catch (IOException e) {
            throw new IllegalStateException("prompt file not found: " + path, e);
        }
    }
}
