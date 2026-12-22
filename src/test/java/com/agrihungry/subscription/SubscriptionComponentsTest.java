package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.gateway.FakePaymentGateway.Scenario;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.gateway.PaymentGateway.IssuedBillingKey;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 가짜 결제사, 빌링키 암호화, 매퍼 XML(DB 없이 해석). */
class SubscriptionComponentsTest {

    private final FakePaymentGateway fake = new FakePaymentGateway(Clock.systemUTC());

    private GatewayResult<IssuedBillingKey> issue(Scenario scenario) {
        return fake.issueBillingKey(scenario.prefix() + "-abc", "customer");
    }

    private Charge charge(Scenario scenario, String orderId) {
        String billingKey = ((GatewayResult.Success<IssuedBillingKey>) issue(scenario))
                .value()
                .billingKey();
        return new Charge(billingKey, "customer", orderId, "n", 990, orderId);
    }

    @Test
    @DisplayName("가짜 결제사: authKey 접두어가 단계별 거절·결과 불명을 고른다")
    void fakeScenarios() {
        assertThat(issue(Scenario.ISSUE_DECLINE)).isInstanceOf(GatewayResult.Declined.class);
        assertThat(issue(Scenario.ISSUE_UNKNOWN)).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(fake.approve(charge(Scenario.PAY_DECLINE, "o1"))).isInstanceOf(GatewayResult.Declined.class);
        assertThat(fake.approve(charge(Scenario.PAY_UNKNOWN, "o2"))).isInstanceOf(GatewayResult.Unknown.class);

        for (Scenario scenario : new Scenario[] {Scenario.REFUND_DECLINE, Scenario.REFUND_UNKNOWN}) {
            var paid = (GatewayResult.Success<ApprovedPayment>) fake.approve(charge(scenario, scenario.name()));
            assertThat(fake.cancel(paid.value().paymentKey(), "r", "k"))
                    .isInstanceOf(
                            scenario == Scenario.REFUND_DECLINE
                                    ? GatewayResult.Declined.class
                                    : GatewayResult.Unknown.class);
        }
        String stuck = charge(Scenario.DELETE_FAIL, "o3").billingKey();
        assertThat(fake.deleteBillingKey(stuck)).isInstanceOf(GatewayResult.Unknown.class);
    }

    @Test
    @DisplayName("가짜 결제사: 그 밖의 authKey는 성공이고 같은 주문 번호는 같은 결제이며 취소가 조회에 보인다")
    void fakeSuccess() {
        Charge charge = charge(Scenario.SUCCESS, "order-1");
        var first = (GatewayResult.Success<ApprovedPayment>) fake.approve(charge);
        var again = (GatewayResult.Success<ApprovedPayment>) fake.approve(charge);
        assertThat(again).isEqualTo(first);
        assertThat(fake.issueBillingKey("anything", "customer")).isInstanceOf(GatewayResult.Success.class);
        assertThat(fake.cancel(first.value().paymentKey(), "r", "k")).isInstanceOf(GatewayResult.Success.class);
        assertThat(fake.findByOrderId("order-1"))
                .isInstanceOfSatisfying(
                        GatewayResult.Success.class,
                        found -> assertThat(found.value().toString()).contains("CANCELED"));
        assertThat(fake.deleteBillingKey(charge.billingKey())).isInstanceOf(GatewayResult.Success.class);
        assertThat(charge.toString()).doesNotContain(charge.billingKey()).doesNotContain("customer");
    }

    @Test
    @DisplayName("빌링키 암호문은 매번 다르고 같은 회원·같은 키로만 풀린다")
    void cipher() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 1);
        BillingKeyCipher cipher = new BillingKeyCipher(Map.of(1, key), 1, new byte[32]);

        String sealed = cipher.encrypt(7, "billing-key-value");

        assertThat(sealed).startsWith("v1:").doesNotContain("billing-key-value");
        assertThat(cipher.encrypt(7, "billing-key-value")).isNotEqualTo(sealed);
        assertThat(cipher.decrypt(7, sealed)).isEqualTo("billing-key-value");
        assertThatThrownBy(() -> cipher.decrypt(8, sealed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("billing-key-value");
        assertThatThrownBy(() -> new BillingKeyCipher(Map.of(1, new byte[16]), 1, new byte[32]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("매퍼 XML은 해석되고(resultMap 생성자 포함) 모든 추상 메서드에 문장이 있다")
    void mapperXml() throws IOException {
        Configuration configuration = new Configuration();
        String resource = "mapper/subscription/SubscriptionMapper.xml";
        try (InputStream xml = getClass().getClassLoader().getResourceAsStream(resource)) {
            new XMLMapperBuilder(xml, configuration, resource, configuration.getSqlFragments()).parse();
        }

        for (Method method : SubscriptionMapper.class.getDeclaredMethods()) {
            if (Modifier.isAbstract(method.getModifiers())) {
                assertThat(configuration.hasStatement(SubscriptionMapper.class.getName() + "." + method.getName()))
                        .as(method.getName())
                        .isTrue();
            }
        }
    }
}
