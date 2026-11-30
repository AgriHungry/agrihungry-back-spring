package com.agrihungry.auth.ratelimit;

import com.agrihungry.auth.config.AuthProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

/**
 * 요청 제한용 클라이언트 IP. 기본은 TCP 연결 상대({@code remoteAddr})이며, 설정한 신뢰 프록시에서 온 요청일 때만 {@code X-Forwarded-For}를 쓴다. 이때
 * 오른쪽 끝에서부터 신뢰 프록시를 건너뛴 첫 주소를 고르므로 클라이언트가 앞쪽에 붙인 값으로 한도를 피할 수 없다.
 *
 * <p>헤더 값은 {@link InetAddress#ofLiteral}로 IP 리터럴만 파싱한다(호스트 이름 조회·DNS 없음). 결과는 정규 표기({@code getHostAddress}, IPv4-mapped는
 * IPv4)라서 같은 주소의 다른 표기로 키를 나눌 수 없다. 가장 가까운 값이 잘못되었으면 신뢰 프록시의 직접 연결 주소로 되돌린다.
 */
@Component
public class ClientIpResolver {

    private static final String XFF = "X-Forwarded-For";
    private static final String UNKNOWN = "unknown";

    private final List<IpAddressMatcher> trusted = new ArrayList<>();

    public ClientIpResolver(AuthProperties properties) {
        for (String entry : properties.trustedProxies()) {
            for (String part : entry.split(",")) {
                if (!part.isBlank()) {
                    trusted.add(new IpAddressMatcher(part.trim()));
                }
            }
        }
    }

    public String resolve(HttpServletRequest request) {
        Optional<String> remote = canonical(request.getRemoteAddr());
        if (remote.isEmpty()) {
            return UNKNOWN;
        }
        if (trusted.isEmpty() || !isTrusted(remote.get())) {
            return remote.get();
        }
        String header = String.join(",", Collections.list(request.getHeaders(XFF)));
        if (header.isBlank()) {
            return remote.get();
        }
        String[] hops = Arrays.stream(header.split(",", -1)).map(String::trim).toArray(String[]::new);
        for (int i = hops.length - 1; i >= 0; i--) {
            Optional<String> hop = canonical(hops[i]);
            if (hop.isEmpty()) {
                return remote.get(); // 프록시가 붙였어야 할 위치에 IP 리터럴이 아닌 값이 있으면 믿지 않는다.
            }
            if (!isTrusted(hop.get())) {
                return hop.get();
            }
        }
        return remote.get();
    }

    /** IP 리터럴만 정규 표기로 바꾼다. 호스트 이름·스코프(%)·괄호·빈 값은 비어 있다. DNS 조회는 일어나지 않는다. */
    static Optional<String> canonical(String value) {
        if (value == null || value.isEmpty() || value.indexOf('%') >= 0 || value.indexOf('[') >= 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.ofLiteral(value).getHostAddress());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private boolean isTrusted(String canonicalAddress) {
        for (IpAddressMatcher matcher : trusted) {
            if (matcher.matches(canonicalAddress)) {
                return true;
            }
        }
        return false;
    }
}
