package com.agrihungry.auth.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.config.AuthProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private static ClientIpResolver resolver(String... trusted) {
        return new ClientIpResolver(new AuthProperties(
                new AuthProperties.Jwt("unused", "agrihungry", Duration.ofMinutes(30)),
                new AuthProperties.Refresh(Duration.ofDays(14)),
                new AuthProperties.Cookie("refresh_token", false),
                List.of(trusted)));
    }

    private static MockHttpServletRequest request(String remote, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String value : forwardedFor) {
            request.addHeader("X-Forwarded-For", value);
        }
        return request;
    }

    @Test
    @DisplayName("신뢰 프록시를 설정하지 않으면 X-Forwarded-For는 무시하고 연결 상대 IP를 쓴다")
    void noTrustedProxy_ignoresForwardedFor() {
        assertThat(resolver().resolve(request("203.0.113.9", "198.51.100.1"))).isEqualTo("203.0.113.9");
    }

    @Test
    @DisplayName("신뢰하지 않는 상대가 보낸 X-Forwarded-For는 설정이 있어도 무시한다")
    void untrustedPeer_ignoresForwardedFor() {
        assertThat(resolver("10.0.0.0/8").resolve(request("203.0.113.9", "198.51.100.1")))
                .isEqualTo("203.0.113.9");
    }

    @Test
    @DisplayName("신뢰 프록시가 보낸 경우 오른쪽부터 신뢰 프록시를 건너뛴 첫 주소를 쓴다(앞쪽 위조 값 무시)")
    void trustedPeer_usesRightmostUntrustedHop() {
        assertThat(resolver("10.0.0.0/8").resolve(request("10.0.0.5", "1.1.1.1, 198.51.100.7, 10.0.0.9")))
                .isEqualTo("198.51.100.7");
        assertThat(resolver("10.0.0.5").resolve(request("10.0.0.5", "garbage-value")))
                .isEqualTo("10.0.0.5");
        assertThat(resolver("10.0.0.5").resolve(request("10.0.0.5"))).isEqualTo("10.0.0.5");
    }

    @Test
    @DisplayName("배포 구성(deploy/compose.https.yaml)의 /32 신뢰: Caddy 주소만 믿고 같은 서브넷의 게이트웨이·다른 주소는 믿지 않는다")
    void httpsDeploymentTrust_onlyProxyAddress() {
        ClientIpResolver resolver = resolver("10.213.80.2/32");

        assertThat(resolver.resolve(request("10.213.80.2", "198.51.100.7"))).isEqualTo("198.51.100.7");
        for (String peer : new String[] {"10.213.80.1", "10.213.80.3", "10.213.80.4", "172.18.0.1"}) {
            assertThat(resolver.resolve(request(peer, "198.51.100.7")))
                    .as("peer %s", peer)
                    .isEqualTo(peer);
        }
    }

    @Test
    @DisplayName("잘못된 형식(호스트 이름·범위 초과·스코프·괄호·빈 값)은 IP로 보지 않고 직접 연결 주소로 되돌린다(DNS 조회 없음)")
    void malformedForwardedValues_fallBackToSocket() {
        ClientIpResolver resolver = resolver("10.0.0.0/8");
        for (String bad : new String[] {
            "example.com", "localhost", "999.1.1.1", "1.1.1.1%eth0", "[::1]", "1.1.1.1:80", "abc.def.1.1", ",", " "
        }) {
            assertThat(resolver.resolve(request("10.0.0.5", bad)))
                    .as("closest value %s", bad)
                    .isEqualTo("10.0.0.5");
            // 가장 가까운 값이 잘못되면 그보다 앞의 정상 값도 쓰지 않는다.
            assertThat(resolver.resolve(request("10.0.0.5", "198.51.100.7, " + bad)))
                    .as("after valid hop %s", bad)
                    .isEqualTo("10.0.0.5");
        }
        // 신뢰 프록시가 아닌 상대가 보낸 헤더는 형식과 무관하게 무시한다.
        assertThat(ClientIpResolver.canonical("example.com")).isEmpty();
    }

    @Test
    @DisplayName("같은 주소의 다른 표기(IPv6 대소문자·압축, IPv4-mapped)는 같은 정규 값이다")
    void canonicalForms_areEqual() {
        ClientIpResolver resolver = resolver("10.0.0.5");

        String a = resolver.resolve(request("10.0.0.5", "2001:DB8::1"));
        String b = resolver.resolve(request("10.0.0.5", "2001:db8:0:0:0:0:0:1"));
        assertThat(a).isEqualTo(b);
        assertThat(resolver.resolve(request("10.0.0.5", "::ffff:198.51.100.7"))).isEqualTo("198.51.100.7");
        assertThat(resolver("10.0.0.5").resolve(request("::ffff:10.0.0.5", "198.51.100.8")))
                .isEqualTo("198.51.100.8");
    }
}
