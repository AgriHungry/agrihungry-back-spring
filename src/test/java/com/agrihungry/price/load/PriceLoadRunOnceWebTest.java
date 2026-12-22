package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.boot.web.server.autoconfigure.servlet.ServletWebServerConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * SCRUM-80: 실제 {@code SpringApplication}(EnvironmentPostProcessor를 {@code spring.factories}로 읽는다)에 서블릿 웹 서버만 올려, 적재만 하고 종료 모드가 HTTP 포트를
 * 열지 않는지 본다. DB·Redis 없음. 대조군은 같은 구성에서 모드를 끈 경우.
 */
class PriceLoadRunOnceWebTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ServerProperties.class)
    @Import({
        ServletWebServerConfiguration.class,
        TomcatServletWebServerAutoConfiguration.class,
        DispatcherServletAutoConfiguration.class
    })
    static class WebOnly {}

    private static ConfigurableApplicationContext start(String exitAfterLoad) {
        // 명령행 인자는 설정 파일(server.port: ${SERVER_PORT:8080})보다 앞선다. 켜면 그래도 이긴다.
        return new SpringApplicationBuilder(WebOnly.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--" + PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY + "=" + exitAfterLoad,
                        "--spring.main.banner-mode=off",
                        "--server.port=0");
    }

    /** Tomcat의 수신 소켓(Connector)이 실제로 시작됐는가. {@code getPort()}만으로는 시작 전 기본값과 구분되지 않는다. */
    private static boolean listening(ConfigurableApplicationContext context) {
        TomcatWebServer server = (TomcatWebServer) ((ServletWebServerApplicationContext) context).getWebServer();
        return server.getTomcat().getConnector().getState().isAvailable() && server.getPort() > 0;
    }

    @Test
    @DisplayName("끄면 포트가 열리고(대조), 켜면 server.port=0 인자가 있어도 포트를 열지 않는다")
    void noPortWhenRunOnce() {
        try (ConfigurableApplicationContext off = start("false")) {
            assertThat(listening(off)).as("control: 모드를 끄면 포트가 열린다").isTrue();
        }
        try (ConfigurableApplicationContext on = start("true")) {
            assertThat(listening(on)).as("적재만 하고 종료: 포트 없음").isFalse();
            assertThat(on.getEnvironment().getProperty("server.port")).isEqualTo("-1");
        }
    }
}
