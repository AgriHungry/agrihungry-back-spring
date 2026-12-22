package com.agrihungry.auth.oauth;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * OIDC authorization code 흐름의 공통부: PKCE(S256) 인가 URL, {@code client_secret_post} 코드 교환, ID 토큰 검증.
 *
 * <p>ID 토큰은 제공자 JWKS의 RS256 서명, {@code iss}, {@code aud}(여럿이면 {@code azp}까지), {@code exp}(필수, 시계 오차 60초), 이번 시도의 {@code nonce},
 * {@code sub}를 확인한다. 외부 호출은 redirect를 따라가지 않고 시간 제한이 있다. 토큰·응답 본문은 로그와 예외에 남기지 않는다.
 */
abstract class OidcProviderClient implements OAuthProviderClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(60);
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT =
            new ParameterizedTypeReference<>() {};

    private final ProviderEndpoints endpoints;
    private final OAuthProperties.Client credentials;
    private final String scope;
    private final RestClient http;
    private final JwtDecoder decoder;

    OidcProviderClient(ProviderEndpoints endpoints, OAuthProperties.Client credentials, String scope, Clock clock) {
        this.endpoints = endpoints;
        this.credentials = credentials;
        this.scope = scope;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(READ_TIMEOUT);
        this.http = RestClient.builder().requestFactory(factory).build();
        this.decoder = decoder(endpoints, credentials.clientId(), new RestTemplate(factory), clock);
    }

    @Override
    public URI authorizationUri(String redirectUri, String state, String nonce, String codeChallenge) {
        return authorizationUri(redirectUri, state, nonce, codeChallenge, Map.of());
    }

    @Override
    public URI reauthenticationUri(String redirectUri, String state, String nonce, String codeChallenge) {
        return authorizationUri(redirectUri, state, nonce, codeChallenge, reauthenticationParameters());
    }

    /** 제공자가 재인증을 요청받는 고정 매개변수. 요청 값으로 만들지 않는다. */
    abstract Map<String, String> reauthenticationParameters();

    private URI authorizationUri(
            String redirectUri, String state, String nonce, String codeChallenge, Map<String, String> extra) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("response_type", "code");
        parameters.put("client_id", credentials.clientId());
        parameters.put("redirect_uri", redirectUri);
        parameters.put("scope", scope);
        parameters.put("state", state);
        parameters.put("nonce", nonce);
        parameters.put("code_challenge", codeChallenge);
        parameters.put("code_challenge_method", "S256");
        parameters.putAll(extra);
        UriComponentsBuilder uri = UriComponentsBuilder.fromUri(endpoints.authorization());
        parameters.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
        return uri.encode().buildAndExpand(parameters).toUri();
    }

    @Override
    public boolean acceptsResponseIssuer(String issuer) {
        return endpoints.issuers().contains(issuer);
    }

    /**
     * 코드를 교환하고 검증한 ID 토큰과 access token을 돌려준다. 이 클래스는 둘 다 저장하지 않는다. 탈퇴 재인증(M-16)만 access token을 결과에 실어 보내며, 호출자가 연결
     * 일치를 확인한 뒤 암호화해 보관한다(SCRUM-27 폐기).
     */
    Exchange exchange(String code, String redirectUri, String codeVerifier, String nonce) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        form.add("client_id", credentials.clientId());
        form.add("client_secret", credentials.clientSecret());
        form.add("code_verifier", codeVerifier);
        Map<String, Object> response = call(
                "token request failed",
                () -> http.post()
                        .uri(endpoints.token())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(form)
                        .retrieve());
        // 오류를 200 본문으로 알리는 제공자도 있다.
        if (response.containsKey("error")) {
            throw new OAuthProviderException("token request rejected");
        }
        Jwt idToken = decode(text(response, "id_token"));
        if (!nonce.equals(idToken.getClaims().get("nonce"))) {
            throw new OAuthProviderException("id token nonce mismatch");
        }
        return new Exchange(idToken, text(response, "access_token"));
    }

    /** Bearer access token으로 제공자의 고정 사용자 정보 주소를 읽는다. */
    Map<String, Object> userInfo(String accessToken) {
        return call(
                "userinfo request failed",
                () -> http.get()
                        .uri(endpoints.userInfo())
                        .headers(headers -> headers.setBearerAuth(accessToken))
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve());
    }

    /** 문자열이고 비어 있지 않은 필드. */
    static String text(Map<?, ?> source, String field) {
        if (source.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new OAuthProviderException("provider response missing field: " + field);
    }

    private static Map<String, Object> call(String failure, Supplier<RestClient.ResponseSpec> request) {
        Map<String, Object> body;
        try {
            body = request.get()
                    .onStatus(status -> !status.is2xxSuccessful(), (sent, response) -> {
                        throw new OAuthProviderException(failure);
                    })
                    .body(JSON_OBJECT);
        } catch (RuntimeException e) {
            throw new OAuthProviderException(failure);
        }
        if (body == null) {
            throw new OAuthProviderException(failure);
        }
        return body;
    }

    private Jwt decode(String idToken) {
        try {
            return decoder.decode(idToken);
        } catch (RuntimeException e) {
            throw new OAuthProviderException("id token rejected");
        }
    }

    private static JwtDecoder decoder(ProviderEndpoints endpoints, String clientId, RestTemplate rest, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(
                        endpoints.jwkSet().toString())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(rest)
                .build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);
        OAuth2TokenValidator<Jwt> claims = jwt -> validClaims(jwt, endpoints, clientId)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps, claims));
        return decoder;
    }

    private static boolean validClaims(Jwt jwt, ProviderEndpoints endpoints, String clientId) {
        List<String> audience = jwt.getAudience();
        String authorizedParty = jwt.getClaimAsString("azp");
        String issuer = jwt.getClaimAsString("iss");
        String subject = jwt.getSubject();
        return jwt.getExpiresAt() != null
                && issuer != null
                && endpoints.issuers().contains(issuer)
                && audience != null
                && audience.contains(clientId)
                && (audience.size() == 1 || authorizedParty != null)
                && (authorizedParty == null || authorizedParty.equals(clientId))
                && subject != null
                && !subject.isBlank();
    }

    record Exchange(Jwt idToken, String accessToken) {

        @Override
        public String toString() {
            return "Exchange[]";
        }
    }
}
