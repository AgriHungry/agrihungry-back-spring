package com.agrihungry.price.load;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * {@code app.price.load.exit-after-load=true}이면 HTTP 포트를 열지 않게 한다(SCRUM-80). 웹 서버 설정값보다 앞선 속성 원천에 {@code server.port=-1}을 둔다. Boot는
 * {@code -1}이면 웹 서버를 시작하지 않고(웹 컨텍스트와 빈은 서비스와 같게 만든다) 포트를 바인딩하지 않는다. 설정 파일을 읽은 뒤에 실행되도록 가장 늦게 둔다.
 *
 * <p>{@code spring.factories}로 등록한다. 꺼져 있으면 아무것도 하지 않는다.
 */
public class PriceLoadRunOnceEnvironment implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE_NAME = "priceLoadRunOnce";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!PriceLoadRunOnce.requested(environment)) {
            return;
        }
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        SOURCE_NAME, Map.of("server.port", "-1", "management.server.port", "-1")));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
