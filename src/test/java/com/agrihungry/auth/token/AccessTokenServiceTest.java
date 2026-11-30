package com.agrihungry.auth.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.token.AccessTokenService.IssuedAccessToken;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AccessTokenServiceTest {

    private static final byte[] KEY_BYTES = filled(64, 7);
    private static final String SECRET = Base64.getEncoder().encodeToString(KEY_BYTES);
    private static final String SID = "0b0e7d1a-6c5f-4a53-9a9e-2f6a1d3c4b5e";

    private MutableClock clock;
    private AccessTokenService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        service = serviceWith(SECRET, "agrihungry");
    }

    private AccessTokenService serviceWith(String secret, String issuer) {
        return new AccessTokenService(
                new AuthProperties(
                        new AuthProperties.Jwt(secret, issuer, Duration.ofMinutes(30)),
                        new AuthProperties.Refresh(Duration.ofDays(14)),
                        new AuthProperties.Cookie("refresh_token", false),
                        List.of()),
                clock);
    }

    @Test
    @DisplayName("발급한 토큰은 회원 id·sid·auth_version·만료(30분)를 담고 검증을 통과한다")
    void issueAndVerify_roundTrip() {
        IssuedAccessToken issued = service.issue(42L, SID, 3);

        assertThat(issued.expiresInSeconds()).isEqualTo(1800);
        assertThat(issued.expiresAt())
                .isEqualTo(clock.instant().truncatedTo(ChronoUnit.SECONDS).plus(Duration.ofMinutes(30)));
        assertThat(service.verify(issued.value()).orElseThrow().expiresAt()).isEqualTo(issued.expiresAt());
        VerifiedAccessToken verified = service.verify(issued.value()).orElseThrow();
        assertThat(verified.memberId()).isEqualTo(42L);
        assertThat(verified.sessionId()).isEqualTo(SID);
        assertThat(verified.authVersion()).isEqualTo(3);
        assertThat(verified.expired()).isFalse();
    }

    @Test
    @DisplayName("만료 시각이 되면 서명이 맞아도 expired=true로 돌려준다(경계 포함)")
    void verify_expired_flagged() {
        String token = service.issue(1L, SID, 0).value();

        clock.advance(Duration.ofMinutes(30).minusSeconds(1));
        assertThat(service.verify(token).orElseThrow().expired()).isFalse();
        clock.advance(Duration.ofSeconds(1));
        assertThat(service.verify(token).orElseThrow().expired()).isTrue();
    }

    @Test
    @DisplayName("서명·페이로드가 변조되었거나 다른 키로 서명한 토큰은 거부한다")
    void verify_tampered_rejected() {
        String token = service.issue(1L, SID, 0).value();
        String[] parts = token.split("\\.");

        String badSignature = parts[0] + "." + parts[1] + "." + flip(parts[2]);
        String badPayload = parts[0] + "." + flip(parts[1]) + "." + parts[2];
        String otherKey = sign(JWSAlgorithm.HS256, filled(64, 9), claims("agrihungry", SID, 0, 1800));

        assertThat(service.verify(badSignature)).isEmpty();
        assertThat(service.verify(badPayload)).isEmpty();
        assertThat(service.verify(otherKey)).isEmpty();
    }

    @Test
    @DisplayName("alg=none·다른 HMAC 알고리즘(HS512)은 같은 키여도 거부한다")
    void verify_algorithmPinned() {
        String header = b64("{\"alg\":\"none\"}");
        String payload = b64("{\"iss\":\"agrihungry\",\"sub\":\"1\",\"sid\":\"" + SID
                + "\",\"auth_version\":0,\"iat\":1,\"exp\":99999999999}");
        String hs512 = sign(JWSAlgorithm.HS512, KEY_BYTES, claims("agrihungry", SID, 0, 1800));

        assertThat(service.verify(header + "." + payload + ".")).isEmpty();
        assertThat(service.verify(hs512)).isEmpty();
    }

    @Test
    @DisplayName("발급자·sid·auth_version·exp·sub 클레임이 어긋나면 서명이 맞아도 거부한다")
    void verify_untrustedClaims_rejected() {
        assertThat(service.verify(sign(JWSAlgorithm.HS256, KEY_BYTES, claims("evil", SID, 0, 1800))))
                .isEmpty();
        assertThat(service.verify(sign(JWSAlgorithm.HS256, KEY_BYTES, claims("agrihungry", "not-a-uuid", 0, 1800))))
                .isEmpty();
        assertThat(service.verify(sign(
                        JWSAlgorithm.HS256,
                        KEY_BYTES,
                        new JWTClaimsSet.Builder()
                                .issuer("agrihungry")
                                .subject("1")
                                .claim("sid", SID)
                                .issueTime(new Date())
                                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                                .build())))
                .as("auth_version 없음")
                .isEmpty();
        assertThat(service.verify(sign(
                        JWSAlgorithm.HS256,
                        KEY_BYTES,
                        new JWTClaimsSet.Builder()
                                .issuer("agrihungry")
                                .subject("1")
                                .claim("sid", SID)
                                .claim("auth_version", 0)
                                .issueTime(new Date())
                                .build())))
                .as("exp 없음")
                .isEmpty();
        assertThat(service.verify(sign(
                        JWSAlgorithm.HS256,
                        KEY_BYTES,
                        new JWTClaimsSet.Builder()
                                .issuer("agrihungry")
                                .subject("abc")
                                .claim("sid", SID)
                                .claim("auth_version", 0)
                                .issueTime(new Date())
                                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                                .build())))
                .as("sub가 숫자가 아님")
                .isEmpty();
    }

    @Test
    @DisplayName("null·빈 문자열·형식이 아닌 값은 거부한다")
    void verify_garbage_rejected() {
        assertThat(service.verify(null)).isEmpty();
        assertThat(service.verify("")).isEmpty();
        assertThat(service.verify("   ")).isEmpty();
        assertThat(service.verify("a.b.c")).isEmpty();
        assertThat(service.verify("not a jwt")).isEmpty();
    }

    @Test
    @DisplayName("서명 키는 Base64 형식·32바이트 이상이어야 기동할 수 있다(오류에 값을 싣지 않는다)")
    void secret_weakOrMalformed_failsFast() {
        String shortSecret = Base64.getEncoder().encodeToString(filled(31, 1));

        assertThatThrownBy(() -> serviceWith(shortSecret, "agrihungry")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> serviceWith("change-me-base64-32bytes-or-more", "agrihungry"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("change-me");
        assertThat(serviceWith(Base64.getEncoder().encodeToString(filled(32, 1)), "agrihungry"))
                .isNotNull();
    }

    private static JWTClaimsSet claims(String issuer, String sid, int version, long ttlSeconds) {
        return new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("1")
                .claim("sid", sid)
                .claim("auth_version", version)
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(ttlSeconds)))
                .build();
    }

    private static String sign(JWSAlgorithm algorithm, byte[] key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(algorithm), claims);
            jwt.sign(new MACSigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String flip(String part) {
        char first = part.charAt(0);
        return (first == 'A' ? 'B' : 'A') + part.substring(1);
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
