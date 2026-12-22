package com.agrihungry.auth.token;

import com.agrihungry.auth.config.AuthProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * access token(HS256 JWT) 발급·검증. 클레임: {@code sub}(회원 id), {@code sid}, {@code auth_version}, {@code iss}, {@code iat},
 * {@code exp}, {@code jti}.
 *
 * <p>{@link #verify}는 서명(알고리즘 HS256 고정)과 신뢰 클레임을 확인한 뒤 만료 여부를 값으로 돌려준다. 만료 토큰도 서명이 맞으면 반환하는 이유는 ‘만료’(401
 * AUTH_TOKEN_EXPIRED)와 ‘무효’(401 AUTH_UNAUTHORIZED)를 세션 상태와 함께 판단하기 위해서다. 만료 토큰만으로는 어떤 동작도 인가하지 않는다.
 */
@Component
public class AccessTokenService {

    public static final String CLAIM_SID = "sid";
    public static final String CLAIM_AUTH_VERSION = "auth_version";
    private static final Pattern SID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final byte[] secret;
    private final String issuer;
    private final java.time.Duration ttl;
    private final Clock clock;

    public AccessTokenService(AuthProperties properties, Clock clock) {
        this.secret = properties.jwt().secretBytes();
        this.issuer = properties.jwt().issuer();
        this.ttl = properties.jwt().accessTtl();
        this.clock = clock;
    }

    public IssuedAccessToken issue(long memberId, String sessionId, int authVersion) {
        // JWT의 iat·exp는 초 단위이므로 발급 시각을 초로 맞춰 응답·검증 값이 어긋나지 않게 한다.
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = now.plus(ttl);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(Long.toString(memberId))
                .claim(CLAIM_SID, sessionId)
                .claim(CLAIM_AUTH_VERSION, authVersion)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt))
                .jwtID(UUID.randomUUID().toString())
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256)
                        .type(JOSEObjectType.JWT)
                        .build(),
                claims);
        try {
            jwt.sign(new MACSigner(secret));
        } catch (JOSEException e) {
            throw new IllegalStateException("access token 서명에 실패했습니다.");
        }
        return new IssuedAccessToken(jwt.serialize(), expiresAt, ttl.toSeconds());
    }

    /** 서명·헤더·신뢰 클레임이 모두 올바르면 값을 돌려준다. 하나라도 어긋나면 비어 있다. */
    public Optional<VerifiedAccessToken> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            JWSHeader header = jwt.getHeader();
            if (!JWSAlgorithm.HS256.equals(header.getAlgorithm())
                    || header.getCriticalParams() != null
                            && !header.getCriticalParams().isEmpty()) {
                return Optional.empty();
            }
            if (!jwt.verify(new MACVerifier(secret))) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            String sid = claims.getStringClaim(CLAIM_SID);
            Long version = claims.getLongClaim(CLAIM_AUTH_VERSION);
            Date exp = claims.getExpirationTime();
            if (!issuer.equals(claims.getIssuer())
                    || claims.getSubject() == null
                    || sid == null
                    || !SID.matcher(sid).matches()
                    || version == null
                    || version < 0
                    || version > Integer.MAX_VALUE
                    || exp == null
                    || claims.getIssueTime() == null) {
                return Optional.empty();
            }
            long memberId = Long.parseLong(claims.getSubject());
            if (memberId <= 0) {
                return Optional.empty();
            }
            Instant expiresAt = exp.toInstant();
            boolean expired = !clock.instant().isBefore(expiresAt);
            return Optional.of(new VerifiedAccessToken(memberId, sid, version.intValue(), expiresAt, expired));
        } catch (ParseException | JOSEException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 발급된 access token. */
    public record IssuedAccessToken(String value, Instant expiresAt, long expiresInSeconds) {

        @Override
        public String toString() {
            return "IssuedAccessToken[expiresAt=" + expiresAt + "]";
        }
    }

    /** 서명·클레임 검증을 통과한 access token. {@code expired}이면 인증 수단으로 쓸 수 없다. */
    public record VerifiedAccessToken(
            long memberId, String sessionId, int authVersion, Instant expiresAt, boolean expired) {}
}
