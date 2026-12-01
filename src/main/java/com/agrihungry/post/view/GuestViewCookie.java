package com.agrihungry.post.view;

import com.agrihungry.auth.config.AuthProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * 비회원 일별 조회 식별 쿠키(가안 기준선). 값은 서버가 만든 무작위 UUID v4이고 DB에는 정규화(소문자)한 값의 SHA-256 32바이트만 {@code guest_hash}로 저장한다. 원본
 * 쿠키·IP는 저장하지 않는다.
 *
 * <ul>
 *   <li>속성: {@code HttpOnly; SameSite=Lax; Path=/api/v1/posts}, Secure는 refresh 쿠키와 같은 설정({@code app.auth.cookie.secure})을 따른다.
 *   <li>형식이 맞지 않는 값은 무시하고 새로 발급한다(클라이언트가 임의 값으로 해시를 고르지 못하게 하지는 않는다. 값은 어차피 클라이언트가 보관한다).
 *   <li>수명은 발급 후 {@link #MAX_AGE}(24시간)이다. 하루 한 번의 판정은 쿠키 수명이 아니라 DB의 KST {@code view_date} UNIQUE가 한다. 쿠키를 KST 자정에
 *       만료시킬지(cookie midnight)는 미결이라 정하지 않았다.
 * </ul>
 */
@Component
public class GuestViewCookie {

    public static final String NAME = "guest_view_id";
    public static final String PATH = "/api/v1/posts";
    static final Duration MAX_AGE = Duration.ofDays(1);

    private static final Pattern UUID_V4 =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private final boolean secure;

    public GuestViewCookie(AuthProperties properties) {
        this.secure = properties.cookie().secure();
    }

    /** 요청에 실린 첫 번째 유효한 식별자(정규화한 값). */
    public Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName()) && cookie.getValue() != null) {
                String normalized = cookie.getValue().toLowerCase(Locale.ROOT);
                if (UUID_V4.matcher(normalized).matches()) {
                    return Optional.of(normalized);
                }
            }
        }
        return Optional.empty();
    }

    public String newId() {
        return UUID.randomUUID().toString();
    }

    public ResponseCookie issue(String guestId) {
        return ResponseCookie.from(NAME, guestId)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path(PATH)
                .maxAge(MAX_AGE)
                .build();
    }

    /** {@code guest_hash}(32바이트). 정규화한 식별자의 UTF-8 SHA-256. */
    static byte[] hash(String normalizedGuestId) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(normalizedGuestId.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
