package com.agrihungry.auth.config;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 쿠키를 쓰는 요청(A-5·A-6)에서 허용하는 Origin. {@code app.cors.allowed-origins}(쉼표 구분)를 그대로 쓰며 {@code *}는 허용하지 않는다. 비교는 문자열 정확
 * 일치다.
 */
@Component
public class AllowedOrigins {

    private final Set<String> origins;

    public AllowedOrigins(@Value("${app.cors.allowed-origins}") String configured) {
        this.origins = Arrays.stream(configured.split(","))
                .map(String::trim)
                .filter(o -> !o.isEmpty())
                .map(o -> o.endsWith("/") ? o.substring(0, o.length() - 1) : o)
                .collect(Collectors.toUnmodifiableSet());
        if (origins.isEmpty() || origins.stream().anyMatch(o -> o.contains("*"))) {
            throw new IllegalStateException("app.cors.allowed-origins에는 와일드카드 없는 origin이 하나 이상 필요합니다.");
        }
    }

    /** CORS에 등록할 정확한 origin 목록. */
    public List<String> values() {
        return List.copyOf(origins);
    }

    /** 요청의 Origin 헤더 값이 설정된 값과 정확히 같은지. */
    public boolean matches(String origin) {
        return origin != null && origins.contains(origin);
    }
}
