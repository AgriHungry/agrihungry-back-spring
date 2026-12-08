package com.agrihungry.coaching.token;

import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * AI-2 확인 단계의 일회용 토큰(Redis). 확인이 필요한 사진 한 건(하루 1회 사용)에 하나를 준다.
 *
 * <ul>
 *   <li>키에 회원 ID가 있어 다른 회원의 토큰은 찾지 못하며 소비되지도 않는다. 토큰 원문은 저장하지 않는다(SHA-256).
 *   <li>{@link #claim}은 확인과 삭제가 한 스크립트라 동시 요청 중 하나만 성공한다.
 *   <li>{@link #restore}는 일시 장애로 코칭을 만들지 못했을 때만 부른다. 남은 수명보다 길게 되살리지 않으며 같은 토큰은 {@value #MAX_RESTORES}번까지만 되살린다. 값은 되살린 횟수다.
 *   <li>Redis를 쓸 수 없으면 {@code AI_UNAVAILABLE}이다.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CropConfirmTokens {

    static final int MAX_RESTORES = 2;

    /** KEYS: 토큰. 있으면 지우고 {남은 수명(ms), 되살린 횟수}, 없으면 {-1, 0}. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CLAIM = new DefaultRedisScript<>("""
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl <= 0 then return {-1, 0} end
            local restores = tonumber(redis.call('GET', KEYS[1]))
            redis.call('DEL', KEYS[1])
            return {ttl, restores}
            """, List.class);

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate redis;
    private final CropCoachingProperties properties;

    /** 소비한 토큰. 되살릴 때 필요한 값만 담는다. */
    public record Claim(String key, Duration remaining, long claimedNanos, int restores) {

        @Override
        public String toString() {
            return "Claim[]";
        }
    }

    public String issue(long memberId) {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        try {
            redis.opsForValue().set(key(memberId, token), "0", properties.confirmTokenTtl());
        } catch (DataAccessException e) {
            throw unavailable("issue", e);
        }
        return token;
    }

    /** @throws BusinessException 없음·만료·사용됨·다른 회원은 모두 {@code AI_CONFIRM_TOKEN_INVALID} */
    public Claim claim(long memberId, String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new BusinessException(ErrorCode.AI_CONFIRM_TOKEN_INVALID);
        }
        String key = key(memberId, token);
        // 호출 전의 시각을 쓴다. 되살린 수명이 원래 만료보다 늦어지지 않는다.
        long before = System.nanoTime();
        List<?> claimed;
        try {
            claimed = redis.execute(CLAIM, List.of(key));
        } catch (DataAccessException e) {
            throw unavailable("claim", e);
        }
        long remaining = (Long) claimed.get(0);
        if (remaining <= 0) {
            throw new BusinessException(ErrorCode.AI_CONFIRM_TOKEN_INVALID);
        }
        return new Claim(key, Duration.ofMillis(remaining), before, Math.toIntExact((Long) claimed.get(1)));
    }

    /** 저장소 오류는 경고만 남긴다(호출자의 원래 오류를 바꾸지 않는다). */
    public void restore(Claim claim) {
        Duration left = claim.remaining().minusNanos(System.nanoTime() - claim.claimedNanos());
        if (claim.restores() >= MAX_RESTORES || left.toMillis() <= 0) {
            return;
        }
        try {
            redis.opsForValue()
                    .setIfAbsent(
                            claim.key(), Integer.toString(claim.restores() + 1), Duration.ofMillis(left.toMillis()));
        } catch (RuntimeException e) {
            log.warn("crop confirm token restore failed. cause={}", e.getClass().getSimpleName());
        }
    }

    private static String key(long memberId, String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return "ai:coaching:confirm:" + memberId + ":" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static BusinessException unavailable(String operation, DataAccessException e) {
        log.error(
                "crop confirm token store unavailable. op={} cause={}",
                operation,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AI_UNAVAILABLE);
    }
}
