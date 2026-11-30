package com.agrihungry.auth.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * refresh token 생성·파싱·해시. 쿠키 값은 {@code <sid>.<secret>}이다.
 *
 * <ul>
 *   <li>{@code sid}: 추측할 수 없는 난수 UUID. Redis 세션을 찾는 locator일 뿐 인증 수단이 아니다.
 *   <li>{@code secret}: 256비트 난수(Base64url). 서버에는 토큰 전체의 SHA-256(Base64url)만 저장한다.
 * </ul>
 */
@Component
public class RefreshTokenCodec {

    private static final Pattern FORMAT =
            Pattern.compile("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.([A-Za-z0-9_-]{43})");

    private final SecureRandom random = new SecureRandom();

    public String newSessionId() {
        return UUID.randomUUID().toString();
    }

    /** 새 refresh token 원문. 호출자는 쿠키로만 내보내고 저장·로그에 남기지 않는다. */
    public String newToken(String sessionId) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return sessionId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    /** 형식이 올바른 경우에만 sid와 제시한 토큰의 해시를 돌려준다. */
    public Optional<ParsedRefreshToken> parse(String token) {
        if (token == null) {
            return Optional.empty();
        }
        Matcher m = FORMAT.matcher(token);
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(new ParsedRefreshToken(m.group(1), hash(token)));
    }

    /** SHA-256(UTF-8) → Base64url(패딩 없음). */
    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    public record ParsedRefreshToken(String sessionId, String hash) {}
}
