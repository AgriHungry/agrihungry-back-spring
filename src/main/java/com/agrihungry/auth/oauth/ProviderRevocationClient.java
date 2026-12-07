package com.agrihungry.auth.oauth;

import com.agrihungry.member.domain.SocialProvider;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.StringJoiner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 제공자 access token 폐기 호출(SCRUM-27 §10.3). 아직 어디에도 연결하지 않은 독립 부품이며 빈이 아니다.
 *
 * <p>주소는 제공자별 고정값({@link Endpoints#FIXED})이고 환경 변수로 바꿀 수 없다. 테스트만 package-private 생성자로 loopback을 가리킨다. 요청은 form 본문의
 * POST뿐이며(query·GET에 자격 증명을 싣지 않는다) redirect를 따라가지 않고 연결 3초·읽기 5초 제한이 있다.
 *
 * <ul>
 *   <li>Google: {@code POST https://oauth2.googleapis.com/revoke}, form {@code token}.
 *   <li>네이버(OIDC): {@code POST https://nid.naver.com/oauth2/revoke}, form {@code client_id}·{@code client_secret}·{@code token}·
 *       {@code token_type_hint=access_token}. 비OIDC {@code /oauth2.0/} 경로는 쓰지 않는다.
 * </ul>
 *
 * 결과는 {@link ProviderRevocationOutcome}만 돌려준다(분류 계약은 그 Javadoc). 응답 본문은 최대 {@value #MAX_BODY_BYTES}바이트만 읽고 고정 분류
 * ({@link BodyKind})로만 남긴다. token·자격 증명·응답 본문·제공자 오류 문자열·원인 예외는 로그·반환값에 남기지 않는다(로그는 제공자·분류·HTTP 상태만).
 *
 * <p>생성자 요구 사항: {@code naver}는 기존 {@code app.oauth.naver} 자격 증명({@link OAuthProperties#naver()})이다. 비어 있으면 네이버 폐기는 호출 없이
 * {@link ProviderRevocationOutcome#TERMINAL_CONFIG}다. Google은 자격 증명이 필요 없다.
 */
@Slf4j
public final class ProviderRevocationClient {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    static final int MAX_BODY_BYTES = 4096;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 폐기 주소. 운영 값은 {@link #FIXED}뿐이다. */
    record Endpoints(URI google, URI naver) {

        static final Endpoints FIXED = new Endpoints(
                URI.create("https://oauth2.googleapis.com/revoke"), URI.create("https://nid.naver.com/oauth2/revoke"));
    }

    private final Endpoints endpoints;
    private final OAuthProperties.Client naver;
    private final RestClient http;

    public ProviderRevocationClient(OAuthProperties.Client naver) {
        this(naver, Endpoints.FIXED, READ_TIMEOUT);
    }

    /** 테스트 전용: loopback 가짜 제공자와 짧은 읽기 제한. */
    ProviderRevocationClient(OAuthProperties.Client naver, Endpoints endpoints, Duration readTimeout) {
        if (naver == null || endpoints == null || endpoints.google() == null || endpoints.naver() == null) {
            throw new IllegalArgumentException("revocation endpoints and naver credentials holder are required");
        }
        this.endpoints = endpoints;
        this.naver = naver;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(readTimeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    /**
     * token 하나를 폐기 요청한다. 같은 token을 다시 보내도 된다(at-least-once).
     *
     * @throws IllegalArgumentException 제공자·token이 비어 있음(호출하지 않는다)
     */
    public ProviderRevocationOutcome revoke(SocialProvider provider, String accessToken) {
        if (provider == null || accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("provider and access token are required");
        }
        return switch (provider) {
            case GOOGLE -> revokeGoogle(accessToken);
            case NAVER -> revokeNaver(accessToken);
        };
    }

    private ProviderRevocationOutcome revokeGoogle(String accessToken) {
        return post(SocialProvider.GOOGLE, endpoints.google(), form("token", accessToken));
    }

    private ProviderRevocationOutcome revokeNaver(String accessToken) {
        if (naver.clientId().isBlank() || naver.clientSecret().isBlank()) {
            log.error("provider revocation not configured: provider={}", SocialProvider.NAVER);
            return ProviderRevocationOutcome.TERMINAL_CONFIG;
        }
        byte[] form = form(
                "client_id",
                naver.clientId(),
                "client_secret",
                naver.clientSecret(),
                "token",
                accessToken,
                "token_type_hint",
                "access_token");
        return post(SocialProvider.NAVER, endpoints.naver(), form);
    }

    /**
     * {@code application/x-www-form-urlencoded} 본문을 직접 만든다. Map을 넘기면 RestClient DEBUG 로그가 본문 값(token·secret)을 찍을 수 있어 byte 배열로만 넘긴다.
     */
    private static byte[] form(String... pairs) {
        StringJoiner body = new StringJoiner("&");
        for (int i = 0; i < pairs.length; i += 2) {
            body.add(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8) + "="
                    + URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        return body.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private ProviderRevocationOutcome post(SocialProvider provider, URI uri, byte[] form) {
        Response response;
        try {
            response = http.post()
                    .uri(uri)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .exchange((request, raw) -> new Response(
                            raw.getStatusCode().value(), bodyKind(raw.getBody().readNBytes(MAX_BODY_BYTES + 1))));
        } catch (RestClientException | UncheckedIOException e) {
            // 원인 예외는 남기지 않는다(주소 외에 무엇이 담길지 보장할 수 없다).
            log.warn("provider revocation transport failure: provider={}", provider);
            return ProviderRevocationOutcome.RETRYABLE;
        }
        ProviderRevocationOutcome outcome = classify(provider, response);
        if (outcome == ProviderRevocationOutcome.TERMINAL_CONFIG) {
            log.error("provider revocation rejected: provider={}, status={}", provider, response.status());
        } else if (outcome != ProviderRevocationOutcome.REVOKED) {
            log.warn(
                    "provider revocation not completed: provider={}, status={}, outcome={}",
                    provider,
                    response.status(),
                    outcome);
        }
        return outcome;
    }

    static ProviderRevocationOutcome classify(SocialProvider provider, Response response) {
        int status = response.status();
        if (status == 429 || (status >= 500 && status <= 599)) {
            return ProviderRevocationOutcome.RETRYABLE;
        }
        BodyKind body = response.body();
        if (status == 200 && (body == BodyKind.EMPTY || body == BodyKind.OBJECT_WITHOUT_ERROR)) {
            return ProviderRevocationOutcome.REVOKED;
        }
        if (provider == SocialProvider.GOOGLE && status == 400 && body == BodyKind.INVALID_TOKEN) {
            return ProviderRevocationOutcome.TERMINAL_UNCONFIRMED;
        }
        return ProviderRevocationOutcome.TERMINAL_CONFIG;
    }

    /**
     * 본문을 고정 분류로만 바꾼다. 상한보다 길면(상한 + 1바이트를 읽어 판단) 내용과 상관없이 {@link BodyKind#UNREADABLE}이다. 본문·오류 문자열 자체는 보관하지 않는다.
     */
    static BodyKind bodyKind(byte[] body) {
        if (body.length > MAX_BODY_BYTES) {
            return BodyKind.UNREADABLE;
        }
        if (jsonWhitespaceOnly(body)) {
            return BodyKind.EMPTY;
        }
        JsonNode node;
        try (JsonParser parser = JSON.createParser(body)) {
            node = JSON.readTree(parser);
            if (parser.nextToken() != null) {
                // 값 뒤에 남는 내용(두 번째 값 등)
                return BodyKind.UNREADABLE;
            }
        } catch (RuntimeException e) {
            return BodyKind.UNREADABLE;
        }
        if (node == null || !node.isObject()) {
            return BodyKind.UNREADABLE;
        }
        if (!node.has("error")) {
            return BodyKind.OBJECT_WITHOUT_ERROR;
        }
        JsonNode error = node.get("error");
        boolean invalidToken = error.isString() && "invalid_token".equals(error.asString());
        return invalidToken ? BodyKind.INVALID_TOKEN : BodyKind.OTHER_ERROR;
    }

    /** 공백·탭·CR·LF만(JSON 공백 정의). */
    private static boolean jsonWhitespaceOnly(byte[] body) {
        for (byte b : body) {
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                return false;
            }
        }
        return true;
    }

    /** 응답 본문의 고정 분류. 제공자가 보낸 문자열은 담지 않는다. */
    enum BodyKind {
        /** 0바이트 또는 공백만. */
        EMPTY,
        /** 올바른 JSON 객체이고 {@code error} 키가 없다(Google {@code {}} 등). */
        OBJECT_WITHOUT_ERROR,
        /** JSON 객체의 {@code error}가 문자열 {@code invalid_token}. */
        INVALID_TOKEN,
        /** JSON 객체에 {@code error} 키가 있다(그 밖의 문자열·null·객체·배열 등). */
        OTHER_ERROR,
        /** 상한 초과·JSON 아님·뒤에 남는 내용·객체가 아닌 JSON. */
        UNREADABLE
    }

    /** 분류에 필요한 값만 남긴 응답. */
    record Response(int status, BodyKind body) {}

    @Override
    public String toString() {
        return "ProviderRevocationClient[]";
    }
}
