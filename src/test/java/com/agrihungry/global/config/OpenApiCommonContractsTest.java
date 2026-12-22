package com.agrihungry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.config.OpenApiCommonContracts.Contract;
import com.agrihungry.global.config.OpenApiOperationContracts.Problem;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link OpenApiCommonContracts} 단위 테스트(Spring 컨텍스트 없음). 설정으로 켜지는 가격 조회 API(I-0~I-4)와 유료 구독 API(S-1~S-9)는 테스트 프로필 문서에
 * 없으므로 합성 문서로 규칙을 확인한다.
 */
class OpenApiCommonContractsTest {

    private final OpenApiCommonContracts common = new OpenApiCommonContracts("signup-proof", "reauth-pending");

    private static List<Contract> priceContracts() {
        return OpenApiCommonContracts.contracts().stream()
                .filter(c -> c.id().startsWith("I-"))
                .toList();
    }

    private static List<Contract> subscriptionContracts() {
        return OpenApiCommonContracts.contracts().stream()
                .filter(c -> c.id().startsWith("S-"))
                .toList();
    }

    private static Contract contract(String id) {
        return OpenApiCommonContracts.contracts().stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("설정으로 켜지는 연산은 가격 조회 I-0~I-4와 유료 구독 S-1~S-9뿐이고, 문서에 없으면 실패하지 않고 건너뛴다")
    void optionalPriceOperationsAreSkippedWhenAbsent() {
        assertThat(OpenApiCommonContracts.contracts().stream().filter(Contract::optionalPath))
                .extracting(Contract::id)
                .containsExactly(
                        "I-0", "I-1", "I-2", "I-3", "I-4", "S-1", "S-2", "S-3", "S-4", "S-5", "S-6", "S-7", "S-8",
                        "S-9");
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths());

        common.apply(openApi, priceContracts());
        common.apply(openApi, subscriptionContracts());

        assertThat(openApi.getPaths()).isEmpty();
    }

    @Test
    @DisplayName("구독이 켜져 문서에 있으면 시작은 201(Location 없음)·202 두 성공과 Bearer·결제 오류를, 요금제 안내는 공개 200·500만 붙인다")
    void subscriptionOperationsAreDocumentedWhenPresent() {
        Operation start = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        Operation plan = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        OpenAPI openApi = new OpenAPI()
                .components(new Components())
                .paths(new Paths()
                        .addPathItem("/api/v1/subscription", new PathItem().post(start))
                        .addPathItem("/api/v1/subscription/plan", new PathItem().get(plan)));

        common.apply(openApi, subscriptionContracts());

        assertThat(start.getResponses().keySet())
                .containsExactly("201", "202", "400", "401", "409", "415", "429", "500", "503");
        assertThat(start.getResponses().get("201").getHeaders()).isNull();
        assertThat(start.getResponses().get("429").getHeaders()).containsKey("Retry-After");
        assertThat(start.getSecurity()).containsExactly(new SecurityRequirement().addList(OpenApiConfig.BEARER_AUTH));
        assertThat(codes(start, "400"))
                .containsExactly(
                        "INVALID_INPUT", "SUBSCRIPTION_TERMS_VERSION_MISMATCH", "SUBSCRIPTION_PAYMENT_DECLINED");
        assertThat(codes(start, "503")).containsExactly("AUTH_STATE_UNAVAILABLE", "SUBSCRIPTION_PAYMENT_UNAVAILABLE");
        assertThat(start.getDescription()).contains("S-5", "SUBSCRIPTION_UNAVAILABLE");

        assertThat(plan.getResponses().keySet()).containsExactly("200", "500");
        assertThat(plan.getSecurity()).isNull();
    }

    @Test
    @DisplayName("가격 조회가 켜져 문서에 있으면 공개 연산으로 400·404·500을 붙이고 보안 요구는 붙이지 않는다")
    void priceOperationIsDocumentedWhenPresent() {
        Operation series = new Operation()
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK")));
        OpenAPI openApi = new OpenAPI()
                .components(new Components())
                .paths(new Paths().addPathItem("/api/v1/prices", new PathItem().get(series)));

        common.apply(openApi, priceContracts());

        assertThat(series.getResponses().keySet()).containsExactly("200", "400", "404", "500");
        assertThat(series.getSecurity()).isNull();
        assertThat(codes(series, "404"))
                .containsExactly("REGION_NOT_FOUND", "ITEM_NOT_FOUND", "ITEM_NOT_AVAILABLE_IN_REGION");
        assertThat(series.getDescription()).contains("I-3", "PRICE_API_UNAVAILABLE");
    }

    @Test
    @DisplayName("필수 연산이 문서에 없으면 조용히 건너뛰지 않고 문서 생성을 실패시킨다")
    void missingRequiredOperationFails() {
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths());

        assertThatThrownBy(() -> common.apply(openApi, List.of(contract("WG-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("/api/v1/watch-groups");
    }

    @Test
    @DisplayName(
            "공통 규칙: Bearer + JSON은 400·401·415·500·503(인증), 관리자는 403, multipart는 400 INVALID_IMAGE·413, 입력 없는 Bearer는 400·415가 없다")
    void commonRules() {
        assertThat(statuses(contract("M-2"))).containsExactlyInAnyOrder(400, 401, 409, 415, 500, 503);
        assertThat(statuses(contract("CH-4"))).contains(403);
        assertThat(OpenApiCommonContracts.problems(contract("P-3")))
                .extracting(p -> p.code().name())
                .contains("INVALID_IMAGE", "IMAGE_TOO_LARGE", "UNSUPPORTED_MEDIA_TYPE")
                .doesNotContain("INVALID_INPUT");
        assertThat(statuses(contract("N-4"))).containsExactlyInAnyOrder(401, 500, 503);
        // 선택 인증의 401 문구는 "보낸 헤더 거부"이고 헤더 없음은 비회원이다.
        assertThat(OpenApiCommonContracts.problems(contract("R-1")).stream()
                        .filter(p -> p.code().name().equals("AUTH_UNAUTHORIZED"))
                        .map(Problem::when))
                .singleElement()
                .asString()
                .contains("보낸 Authorization 헤더")
                .doesNotContain("헤더가 없거나");
    }

    private static List<Integer> statuses(Contract c) {
        return OpenApiCommonContracts.problems(c).stream()
                .map(p -> p.code().getStatus().value())
                .distinct()
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> codes(Operation op, String status) {
        Schema<Object> schema = op.getResponses()
                .get(status)
                .getContent()
                .get(OpenApiOperationContracts.PROBLEM_JSON)
                .getSchema();
        Schema<Object> narrowed = schema.getAllOf().get(1);
        return narrowed.getProperties().get("code").getEnum();
    }
}
