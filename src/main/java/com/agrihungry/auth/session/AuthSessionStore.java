package com.agrihungry.auth.session;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis 인증 세션 allowlist(docs/db/member-auth.md §2). 모든 상태 변경은 Lua 스크립트 하나로 원자 실행한다.
 *
 * <ul>
 *   <li>{@code auth:session:<sid>} HASH: memberId, refreshHash, authVersion, createdAt, rotatedAt, refreshExpiresAt
 *   <li>{@code auth:session:<sid>:used} SET: 회전으로 소비된 refresh 해시(세션 키와 같은 만료)
 *   <li>{@code auth:member:<memberId>:sessions} SET: 회원의 sid 목록(만료는 줄이지 않고 늘리기만 한다)
 * </ul>
 *
 * <p>실패 처리: 조회·로그인 저장·로그아웃 실패는 {@code AUTH_STATE_UNAVAILABLE}, 재발급 회전 명령을 보낸 뒤의 실패는 결과를 알 수 없으므로
 * {@code AUTH_REFRESH_OUTCOME_UNKNOWN}이다. 로그·예외에 토큰·해시를 남기지 않는다.
 */
@Slf4j
@Component
public class AuthSessionStore {

    static final String SESSION_PREFIX = "auth:session:";
    static final String MEMBER_PREFIX = "auth:member:";

    /** {@code KEYS[1]=session}. 없으면 빈 목록, 있으면 memberId, authVersion, refreshHash. */
    private static final String FIND = """
            if redis.call('EXISTS', KEYS[1]) == 0 then return {} end
            return redis.call('HMGET', KEYS[1], 'memberId', 'authVersion', 'refreshHash')
            """;

    /**
     * KEYS: session, used, memberSessions. ARGV: memberId, authVersion, refreshHash, nowMillis, expiresAtMillis, ttlSeconds, sid.
     * 세션 키와 :used는 같은 TTL, 회원 인덱스는 더 길어질 때만 늘린다.
     */
    private static final String CREATE = """
            redis.call('DEL', KEYS[1], KEYS[2])
            redis.call('HSET', KEYS[1], 'memberId', ARGV[1], 'authVersion', ARGV[2], 'refreshHash', ARGV[3],
              'createdAt', ARGV[4], 'rotatedAt', ARGV[4], 'refreshExpiresAt', ARGV[5])
            redis.call('EXPIRE', KEYS[1], ARGV[6])
            redis.call('SADD', KEYS[3], ARGV[7])
            local ttl = redis.call('TTL', KEYS[3])
            if ttl < tonumber(ARGV[6]) then redis.call('EXPIRE', KEYS[3], ARGV[6]) end
            return 1
            """;

    /**
     * KEYS: session, used, memberSessions. ARGV: memberId, presentedHash, newHash, expectedAuthVersion, nowMillis, expiresAtMillis,
     * ttlSeconds, sid. 반환: 1 회전, -1 재사용(세션 삭제), 0 거부(변경 없음). 유예시간 0.
     *
     * <p>현재 해시가 이미 newHash면 이 호출이 앞서 적용된 것이므로 1이다. 응답 전에 연결이 끊기면 Lettuce가 재연결 뒤 같은 명령을 다시 보내는데, 이 분기가 없으면
     * 자기 회전을 재사용으로 판정해 세션을 지운다. newHash는 호출마다 새 난수라 클라이언트의 이전 토큰 재제시는 여기에 걸리지 않는다.
     */
    private static final String ROTATE = """
            local current = redis.call('HGET', KEYS[1], 'refreshHash')
            if not current then return 0 end
            if redis.call('HGET', KEYS[1], 'memberId') ~= ARGV[1] then return 0 end
            if current == ARGV[3] then return 1 end
            if current == ARGV[2] then
              if redis.call('HGET', KEYS[1], 'authVersion') ~= ARGV[4] then return 0 end
              redis.call('SADD', KEYS[2], current)
              redis.call('HSET', KEYS[1], 'refreshHash', ARGV[3], 'rotatedAt', ARGV[5], 'refreshExpiresAt', ARGV[6])
              redis.call('EXPIRE', KEYS[1], ARGV[7])
              redis.call('EXPIRE', KEYS[2], ARGV[7])
              redis.call('SADD', KEYS[3], ARGV[8])
              local ttl = redis.call('TTL', KEYS[3])
              if ttl < tonumber(ARGV[7]) then redis.call('EXPIRE', KEYS[3], ARGV[7]) end
              return 1
            end
            if redis.call('SISMEMBER', KEYS[2], ARGV[2]) == 1 then
              redis.call('DEL', KEYS[1], KEYS[2])
              redis.call('SREM', KEYS[3], ARGV[8])
              return -1
            end
            return 0
            """;

    /**
     * KEYS: session, used, memberSessions. ARGV: memberId, expectedHash(없으면 빈 문자열), expectedAuthVersion(없으면 빈 문자열), sid.
     * 기대값이 모두 맞을 때만 삭제한다. 반환 1 삭제, 0 세션 없음 또는 기대값 불일치.
     */
    private static final String REVOKE = """
            local current = redis.call('HGET', KEYS[1], 'refreshHash')
            if not current then return 0 end
            if redis.call('HGET', KEYS[1], 'memberId') ~= ARGV[1] then return 0 end
            if ARGV[2] ~= '' and current ~= ARGV[2] then return 0 end
            if ARGV[3] ~= '' and redis.call('HGET', KEYS[1], 'authVersion') ~= ARGV[3] then return 0 end
            redis.call('DEL', KEYS[1], KEYS[2])
            redis.call('SREM', KEYS[3], ARGV[4])
            return 1
            """;

    /**
     * KEYS: session, used, memberSessions. ARGV: memberId, expectedAuthVersion, newAuthVersion, newHash, nowMillis, expiresAtMillis,
     * ttlSeconds, sid. 세션이 <b>이미 있고</b> 회원·버전이 맞을 때만 버전과 refresh 해시를 바꾼다. 없는 세션은 만들지 않는다. 이전 해시는 회전처럼 :used에 넣는다.
     * refresh 해시는 조건이 아니다(검증 뒤 회전해도 같은 세션). 반환 1 승격, 0 거부(변경 없음).
     */
    private static final String PROMOTE = """
            local current = redis.call('HGET', KEYS[1], 'refreshHash')
            if not current then return 0 end
            if redis.call('HGET', KEYS[1], 'memberId') ~= ARGV[1] then return 0 end
            if redis.call('HGET', KEYS[1], 'authVersion') ~= ARGV[2] then return 0 end
            redis.call('SADD', KEYS[2], current)
            redis.call('HSET', KEYS[1], 'authVersion', ARGV[3], 'refreshHash', ARGV[4], 'rotatedAt', ARGV[5],
              'refreshExpiresAt', ARGV[6])
            redis.call('EXPIRE', KEYS[1], ARGV[7])
            redis.call('EXPIRE', KEYS[2], ARGV[7])
            redis.call('SADD', KEYS[3], ARGV[8])
            local ttl = redis.call('TTL', KEYS[3])
            if ttl < tonumber(ARGV[7]) then redis.call('EXPIRE', KEYS[3], ARGV[7]) end
            return 1
            """;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> FIND_SCRIPT = new DefaultRedisScript<>(FIND, List.class);

    private static final RedisScript<Long> CREATE_SCRIPT = new DefaultRedisScript<>(CREATE, Long.class);
    private static final RedisScript<Long> ROTATE_SCRIPT = new DefaultRedisScript<>(ROTATE, Long.class);
    private static final RedisScript<Long> REVOKE_SCRIPT = new DefaultRedisScript<>(REVOKE, Long.class);

    private static final RedisScript<Long> PROMOTE_SCRIPT = new DefaultRedisScript<>(PROMOTE, Long.class);

    private final StringRedisTemplate redis;

    public AuthSessionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 세션 조회. 없으면 비어 있다. Redis 오류는 503 {@code AUTH_STATE_UNAVAILABLE}. */
    public Optional<SessionState> find(String sessionId) {
        List<?> row;
        try {
            row = redis.execute(FIND_SCRIPT, List.of(sessionKey(sessionId)));
        } catch (DataAccessException e) {
            throw unavailable("find", e);
        }
        if (row == null || row.size() < 3 || row.get(0) == null || row.get(1) == null || row.get(2) == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new SessionState(
                    Long.parseLong(row.get(0).toString()),
                    Integer.parseInt(row.get(1).toString()),
                    row.get(2).toString()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 로그인 세션 생성. 실패하면 토큰을 발급하지 않는다(503). */
    public void create(
            String sessionId, long memberId, int authVersion, String refreshHash, Instant now, Duration ttl) {
        Long created;
        try {
            created = redis.execute(
                    CREATE_SCRIPT,
                    List.of(sessionKey(sessionId), usedKey(sessionId), memberKey(memberId)),
                    Long.toString(memberId),
                    Integer.toString(authVersion),
                    refreshHash,
                    Long.toString(now.toEpochMilli()),
                    Long.toString(now.plus(ttl).toEpochMilli()),
                    Long.toString(ttl.toSeconds()),
                    sessionId);
        } catch (DataAccessException e) {
            throw unavailable("create", e);
        }
        if (created == null || created != 1L) {
            log.error("auth session create returned no confirmation");
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    /**
     * refresh 회전. 제시 해시가 현재 값이고 authVersion이 같으면 새 해시로 바꾼다. 이미 소비된 해시면 해당 세션만 삭제한다. 명령을 보낸 뒤의 실패는
     * {@code AUTH_REFRESH_OUTCOME_UNKNOWN}이다.
     */
    public RotateResult rotate(
            String sessionId,
            long memberId,
            String presentedHash,
            String newHash,
            int expectedAuthVersion,
            Instant now,
            Duration ttl) {
        Long code;
        try {
            code = redis.execute(
                    ROTATE_SCRIPT,
                    List.of(sessionKey(sessionId), usedKey(sessionId), memberKey(memberId)),
                    Long.toString(memberId),
                    presentedHash,
                    newHash,
                    Integer.toString(expectedAuthVersion),
                    Long.toString(now.toEpochMilli()),
                    Long.toString(now.plus(ttl).toEpochMilli()),
                    Long.toString(ttl.toSeconds()),
                    sessionId);
        } catch (DataAccessException e) {
            log.error("refresh rotation outcome unknown. cause={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_REFRESH_OUTCOME_UNKNOWN);
        }
        if (code == null) {
            log.error("refresh rotation returned no result");
            throw new BusinessException(ErrorCode.AUTH_REFRESH_OUTCOME_UNKNOWN);
        }
        return code == 1L ? RotateResult.ROTATED : code == -1L ? RotateResult.REUSED : RotateResult.REJECTED;
    }

    /**
     * 세션 삭제. {@code expectedHash}·{@code expectedAuthVersion}은 있는 것만 원자적으로 대조한다. 삭제했으면 true, 이미 없거나 기대값이 달라졌으면 false.
     * Redis 오류는 503.
     */
    public boolean revoke(String sessionId, long memberId, String expectedHash, Integer expectedAuthVersion) {
        Long deleted;
        try {
            deleted = redis.execute(
                    REVOKE_SCRIPT,
                    List.of(sessionKey(sessionId), usedKey(sessionId), memberKey(memberId)),
                    Long.toString(memberId),
                    expectedHash == null ? "" : expectedHash,
                    expectedAuthVersion == null ? "" : Integer.toString(expectedAuthVersion),
                    sessionId);
        } catch (DataAccessException e) {
            throw unavailable("revoke", e);
        }
        if (deleted == null) {
            log.error("auth session revoke returned no result");
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return deleted == 1L;
    }

    /**
     * 비밀번호 변경 뒤 현재 세션 승격(M-5). 기존 세션이 {@code expectedAuthVersion} 그대로일 때만 {@code newAuthVersion}과 새 refresh 해시로 바꾼다. 그 사이
     * 폐기·승격된 세션이면 false이며 아무것도 만들지 않는다. Redis 오류·결과 없음은 503이고 이때 적용 여부는 알 수 없다.
     */
    public boolean promote(
            String sessionId,
            long memberId,
            int expectedAuthVersion,
            int newAuthVersion,
            String newHash,
            Instant now,
            Duration ttl) {
        Long promoted;
        try {
            promoted = redis.execute(
                    PROMOTE_SCRIPT,
                    List.of(sessionKey(sessionId), usedKey(sessionId), memberKey(memberId)),
                    Long.toString(memberId),
                    Integer.toString(expectedAuthVersion),
                    Integer.toString(newAuthVersion),
                    newHash,
                    Long.toString(now.toEpochMilli()),
                    Long.toString(now.plus(ttl).toEpochMilli()),
                    Long.toString(ttl.toSeconds()),
                    sessionId);
        } catch (DataAccessException e) {
            throw unavailable("promote", e);
        }
        if (promoted == null) {
            log.error("auth session promotion returned no result");
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return promoted == 1L;
    }

    /**
     * 정리 목적의 삭제. 낡았다고 판정한 {@code observedAuthVersion} 그대로인 세션만 지워, 그 사이 승격된 세션은 남긴다. 실패해도 호출 흐름을 막지 않는다(차단은
     * MySQL 상태가 이미 보장한다).
     */
    public void revokeQuietly(String sessionId, long memberId, int observedAuthVersion) {
        try {
            revoke(sessionId, memberId, null, observedAuthVersion);
        } catch (BusinessException ignored) {
            // 이미 로그가 남았고, 세션은 TTL로 사라지며 MySQL 확인이 계속 차단한다.
        }
    }

    private static BusinessException unavailable(String operation, DataAccessException e) {
        log.error(
                "auth session store unavailable. op={} cause={}",
                operation,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
    }

    static String sessionKey(String sessionId) {
        return SESSION_PREFIX + sessionId;
    }

    static String usedKey(String sessionId) {
        return SESSION_PREFIX + sessionId + ":used";
    }

    static String memberKey(long memberId) {
        return MEMBER_PREFIX + memberId + ":sessions";
    }

    public enum RotateResult {
        ROTATED,
        REUSED,
        REJECTED
    }

    /** 세션에서 읽은 상태. */
    public record SessionState(long memberId, int authVersion, String refreshHash) {

        @Override
        public String toString() {
            return "SessionState[memberId=" + memberId + "]";
        }
    }
}
