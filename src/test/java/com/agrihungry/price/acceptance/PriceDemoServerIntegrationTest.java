package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.support.AuthTestController;
import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.acceptance.PriceDemoServer.DemoData;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 시연 서버를 <b>합성</b> 자료로 실제 포트에 띄워 HTTP로 본다. 실제 소매가의 근거가 아니다. */
@Testcontainers(disabledWithoutDocker = true)
class PriceDemoServerIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("loopback HTTP로 I-0~I-3이 SYNTHETIC을 내고, 테스트용 빈 없이 일회용 컨테이너를 loopback에만 열었다가 없앤다")
    void servesSyntheticDataOnLoopbackAndCleansUp() throws Exception {
        DemoData data = PriceDemoServer.load(Map.of());
        String runId;

        try (PriceDemoServer server = PriceDemoServer.start(data, 0);
                HttpClient client = HttpClient.newHttpClient()) {
            runId = server.runId();
            assertThat(server.url()).startsWith("http://127.0.0.1:");
            assertThat(server.context().getEnvironment().getProperty("server.address"))
                    .isEqualTo("127.0.0.1");
            assertThat(server.context().getBeanNamesForType(AuthTestController.class))
                    .as("테스트 클래스는 컴포넌트 스캔에서 빠진다")
                    .isEmpty();

            // 마이그레이션의 서비스 지역 14곳(5 + 9)과 합성 지역 2곳. 초기 지역에는 일회용 허용 목록이 없어 품목이 없다.
            List<String> regions = new ArrayList<>();
            get(client, server, "/price-regions")
                    .forEach(r -> regions.add(r.get("regionCode").asString()));
            // I-0은 지역 ID 오름차순이다. 합성 지역은 ID 1·2를 받아 서비스 지역(101~114)보다 앞에 온다.
            List<String> expected = new ArrayList<>(List.of("9101", "9102"));
            expected.addAll(ServiceCatalogFixture.REGION_CODES_IN_API_ORDER);
            assertThat(regions).containsExactlyElementsOf(expected);
            assertThat(get(client, server, "/items?region=3211").size()).isZero();
            assertThat(get(client, server, "/items?region=9101").size()).isEqualTo(2);
            assertThat(get(client, server, "/items?region=9102").size()).isEqualTo(1);
            assertThat(get(client, server, "/prices/latest?region=9101")
                            .get("source")
                            .asString())
                    .isEqualTo("SYNTHETIC");
            JsonNode series = get(client, server, "/prices?region=9101&itemId=1&from=2026-11-01&to=2026-11-30");
            assertThat(series.get("source").asString()).isEqualTo("SYNTHETIC");
            assertThat(series.get("collectedAt").isNull()).isTrue();
            assertThat(series.get("prices").size()).isEqualTo(3);

            var containers = DockerClientFactory.instance()
                    .client()
                    .listContainersCmd()
                    .withLabelFilter(Map.of(PriceDemoServer.RUN_LABEL, runId))
                    .exec();
            assertThat(containers)
                    .hasSize(2)
                    .allSatisfy(container -> assertThat(List.of(container.getPorts()))
                            .filteredOn(port -> port.getPublicPort() != null)
                            .isNotEmpty()
                            .allSatisfy(port -> assertThat(port.getIp()).isEqualTo("127.0.0.1")));
        }

        assertThat(DockerClientFactory.instance()
                        .client()
                        .listContainersCmd()
                        .withShowAll(true)
                        .withLabelFilter(Map.of(PriceDemoServer.RUN_LABEL, runId))
                        .exec())
                .as("종료하면 이 실행의 컨테이너가 남지 않는다")
                .isEmpty();
    }

    private static JsonNode get(HttpClient client, PriceDemoServer server, String path)
            throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(server.url() + "/api/v1" + path))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return JSON.readTree(response.body());
    }
}
