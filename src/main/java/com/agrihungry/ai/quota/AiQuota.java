package com.agrihungry.ai.quota;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 회원당 하루 한도(Redis, 용도별). 하루는 Asia/Seoul 날짜이며 키에 날짜를 넣어 자정에 새로 센다. 확인과 증가는 한 스크립트라 동시 요청이 한도를 넘지 못한다.
 *
 * <p>Redis를 쓸 수 없으면 <b>막는다</b>({@code AI_UNAVAILABLE}): 한도 없이 호출하면 외부 비용이 상한 없이 나갈 수 있고, 기존 요청 제한(AuthRateLimiter)도 통과시키지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiQuota {

    /** KEYS: 카운터. ARGV: 한도, ttl(초). -1이면 초과(증가하지 않음), 아니면 증가한 값. */
    private static final RedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            if tonumber(redis.call('GET', KEYS[1]) or '0') >= tonumber(ARGV[1]) then return -1 end
            local c = redis.call('INCR', KEYS[1])
            if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
            return c
            """, Long.class);

    /** 날짜가 키에 있으므로 만료는 지난 키를 치우기 위한 값이다. 하루보다 길면 된다. */
    private static final Duration KEY_TTL = Duration.ofHours(48);

    private final StringRedisTemplate redis;
    private final AiProperties properties;
    private final Clock clock;

    /**
     * 질문 한 번을 쓴다.
     *
     * @throws BusinessException 한도를 넘으면 {@code AI_QUOTA_EXCEEDED}, 저장소 오류면 {@code AI_UNAVAILABLE}
     */
    public void consume(String profile, long memberId) {
        int limit = properties.profile(profile).dailyLimit();
        Long result;
        try {
            result = redis.execute(
                    CONSUME,
                    List.of(key(profile, memberId)),
                    Integer.toString(limit),
                    Long.toString(KEY_TTL.toSeconds()));
        } catch (DataAccessException e) {
            throw unavailable("consume", e);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
        }
        if (result < 0) {
            throw new BusinessException(ErrorCode.AI_QUOTA_EXCEEDED);
        }
    }

    /**
     * 오늘 남은 질문 수.
     *
     * @throws BusinessException 저장소 오류면 {@code AI_UNAVAILABLE}
     */
    public int remaining(String profile, long memberId) {
        int limit = properties.profile(profile).dailyLimit();
        String used;
        try {
            used = redis.opsForValue().get(key(profile, memberId));
        } catch (DataAccessException e) {
            throw unavailable("remaining", e);
        }
        return used == null ? limit : Math.max(0, limit - Integer.parseInt(used));
    }

    private String key(String profile, long memberId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ClockConfig.KST);
        return "ai:quota:" + profile + ":" + today + ":" + memberId;
    }

    private static BusinessException unavailable(String operation, DataAccessException e) {
        log.error(
                "ai quota store unavailable. op={} cause={}",
                operation,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AI_UNAVAILABLE);
    }
}
