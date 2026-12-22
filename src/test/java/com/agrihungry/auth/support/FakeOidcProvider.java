package com.agrihungry.auth.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import tools.jackson.databind.ObjectMapper;

/** loopback에서만 듣는 가짜 제공자(token·JWKS·userinfo). 실제 제공자에는 접속하지 않는다. */
public final class FakeOidcProvider implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final RSAKey key;
    private final RSAKey otherKey;

    public final List<Map<String, String>> tokenRequests = new CopyOnWriteArrayList<>();
    public final List<String> userInfoAuthorizations = new CopyOnWriteArrayList<>();

    private volatile int tokenStatus;
    private volatile Map<String, Object> tokenBody;
    private volatile Map<String, Object> userInfoBody;

    public FakeOidcProvider() {
        try {
            key = new RSAKeyGenerator(2048).keyID("test-key").generate();
            otherKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/token", this::token);
        server.createContext("/jwks", exchange -> respond(exchange, 200, new JWKSet(key.toPublicJWK()).toJSONObject()));
        server.createContext("/userinfo", exchange -> {
            userInfoAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, userInfoBody);
        });
        server.start();
    }

    public URI uri(String path) {
        String host = server.getAddress().getAddress().getHostAddress();
        if (host.contains(":")) {
            host = "[" + host + "]";
        }
        return URI.create("http://" + host + ":" + server.getAddress().getPort() + path);
    }

    public void reset() {
        tokenRequests.clear();
        userInfoAuthorizations.clear();
        tokenStatus = 200;
        tokenBody = Map.of();
        userInfoBody = Map.of();
    }

    public void respondToken(int status, Map<String, Object> body) {
        tokenStatus = status;
        tokenBody = body;
    }

    public void respondIdToken(String idToken) {
        respondIdToken(idToken, "fake-access-token");
    }

    /** 이번 교환이 돌려줄 access token을 정한다(폐기 캡처 테스트가 고유 값을 추적한다). */
    public void respondIdToken(String idToken, String accessToken) {
        respondToken(200, Map.of("access_token", accessToken, "token_type", "bearer", "id_token", idToken));
    }

    public void respondUserInfo(Map<String, Object> body) {
        userInfoBody = body;
    }

    public String sign(JWTClaimsSet claims) {
        return sign(claims, key);
    }

    /** 같은 kid지만 JWKS에 없는 키의 서명. */
    public String signWithUnknownKey(JWTClaimsSet claims) {
        return sign(claims, otherKey);
    }

    private static String sign(JWTClaimsSet claims, RSAKey signingKey) {
        try {
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(signingKey.getKeyID())
                            .build(),
                    claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private void token(HttpExchange exchange) throws IOException {
        String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> parameters = new HashMap<>();
        for (String pair : new ArrayList<>(List.of(form.split("&")))) {
            String[] parts = pair.split("=", 2);
            parameters.put(decode(parts[0]), parts.length > 1 ? decode(parts[1]) : "");
        }
        tokenRequests.add(parameters);
        if (tokenStatus == 302) {
            exchange.getResponseHeaders().add("Location", uri("/userinfo").toString());
        }
        respond(exchange, tokenStatus, tokenBody);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, Map<String, Object> body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
