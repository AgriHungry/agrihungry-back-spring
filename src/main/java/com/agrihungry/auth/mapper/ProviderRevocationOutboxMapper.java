package com.agrihungry.auth.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 제공자 연결 폐기 outbox SQL(V202612081000). 기록은 호출자(탈퇴) 트랜잭션에서, 작업자의 정리·가져가기·결과 기록은 각각 짧은 트랜잭션에서 부른다. 제공자 호출은 어느
 * 트랜잭션에도 넣지 않는다. SQL은 {@code mapper/auth/ProviderRevocationOutboxMapper.xml}.
 *
 * <p>상태 문자열은 {@link Status}·{@link Reason}의 {@code name()}이다(내장 핸들러가 쓴다). 읽을 때는 문자열로 받아 호출자가 바꾼다.
 */
@Mapper
public interface ProviderRevocationOutboxMapper {

    enum Status {
        /** 처리 대기. {@code next_attempt_at}부터 가져갈 수 있다. */
        PENDING,
        /** 작업자가 임대 중. {@code lease_until}이 지나면 다른 작업자가 회수한다. */
        IN_FLIGHT,
        /** 제공자가 HTTP 200으로 폐기 요청을 받아들였다(연결 해제를 따로 확인한 것은 아니다). */
        DONE,
        /** 재시도하지 않는 종결. 이유는 {@link Reason}. */
        TERMINAL,
        /** 같은 제공자·subject로 다른 활성 회원이 연결돼 있어 호출하지 않았다. 수동 검토. 암호문은 보관 상한에서 지운다. */
        HELD_REJOINED,
        /** token 없이 기록된 연결. 제공자를 부를 수 없다(진단용 종결). */
        NEEDS_REAUTH
    }

    /** {@code last_error}의 고정 분류값. 제공자 응답·예외 문자열은 넣지 않는다. */
    enum Reason {
        /** 시간 초과·연결 실패·429·5xx. 백오프 뒤 다시 시도한다. */
        RETRYABLE,
        REJOINED,
        /** Google 400 {@code invalid_token}. 폐기 증거가 아니다. */
        UNCONFIRMED,
        CONFIG,
        KEY_UNAVAILABLE,
        /** 재시도 상한까지 실패. 폐기 증거가 아니다. */
        RETRIES_EXHAUSTED,
        /** token 수령 뒤 보관 상한이 지났다. 폐기 증거가 아니다. */
        EXPIRED_UNCONFIRMED
    }

    /** 기록 비교용 저장 값. 암호문·subject는 {@code toString}에 넣지 않는다. */
    record Stored(long id, String subject, String status, String tokenCiphertext) {

        @Override
        public String toString() {
            return "Stored[id=" + id + ", status=" + status + "]";
        }
    }

    /** 가져갈 수 있는 행. {@code attempts}는 조회 시점 값이다. 암호문·subject는 {@code toString}에 넣지 않는다. */
    record Due(long id, long memberId, String provider, String subject, String tokenCiphertext, int attempts) {

        @Override
        public String toString() {
            return "Due[id=" + id + ", provider=" + provider + ", attempts=" + attempts + "]";
        }
    }

    /** 회원·제공자 행이 없으면 넣고, 있으면 아무것도 바꾸지 않는다. 결과는 {@link #selectByMemberAndProvider}로 본다. */
    void insertIfAbsent(
            @Param("memberId") long memberId,
            @Param("provider") String provider,
            @Param("subject") String subject,
            @Param("tokenCiphertext") String tokenCiphertext,
            @Param("keyVersion") Integer keyVersion,
            @Param("tokenIssuedAt") LocalDateTime tokenIssuedAt,
            @Param("status") Status status,
            @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
            @Param("now") LocalDateTime now);

    /** 잠금 읽기({@code FOR UPDATE}). 호출자 트랜잭션 안에서 {@link #insertIfAbsent} 직후에 부른다. */
    Optional<Stored> selectByMemberAndProvider(@Param("memberId") long memberId, @Param("provider") String provider);

    /**
     * 수령 시각이 {@code expiredAt} 이전(같은 시각 포함)이고 암호문이 남은 행을 id 순으로 최대 {@code limit}개 잠근다. 다른 트랜잭션이 잡은 행은 기다리지 않고 건너뛴다
     * (다음 정리에서 처리). 같은 트랜잭션에서 {@link #expire}에 넘긴다.
     */
    List<Long> lockExpired(@Param("expiredAt") LocalDateTime expiredAt, @Param("limit") int limit);

    /**
     * {@link #lockExpired}로 잠근 행의 암호문을 지운다. 대기·임대 중이면 {@code TERMINAL(EXPIRED_UNCONFIRMED)}, 수동 검토 행은 상태를 유지한다.
     *
     * @return 바꾼 행 수
     */
    default int expire(List<Long> ids, LocalDateTime now) {
        return ids.isEmpty() ? 0 : expireIds(ids, now);
    }

    /** {@link #expire} 전용(빈 목록은 SQL 오류). 직접 부르지 않는다. */
    int expireIds(@Param("ids") List<Long> ids, @Param("now") LocalDateTime now);

    /** 임대가 끝났는데 시도 횟수가 상한에 이른 행을 id 순으로 최대 {@code limit}개 잠근다. 잡힌 행은 건너뛴다. */
    List<Long> lockAbandoned(
            @Param("now") LocalDateTime now, @Param("maxAttempts") int maxAttempts, @Param("limit") int limit);

    /**
     * {@link #lockAbandoned}로 잠근 행을 {@code TERMINAL(RETRIES_EXHAUSTED)}로 닫고 암호문을 지운다.
     *
     * @return 바꾼 행 수
     */
    default int exhaustAbandoned(List<Long> ids, LocalDateTime now) {
        return ids.isEmpty() ? 0 : exhaustIds(ids, now);
    }

    /** {@link #exhaustAbandoned} 전용(빈 목록은 SQL 오류). 직접 부르지 않는다. */
    int exhaustIds(@Param("ids") List<Long> ids, @Param("now") LocalDateTime now);

    /**
     * 처리 시각이 된 대기 행 또는 임대가 끝난 행 중 가장 오래된 것 하나를 잠근다. 시도 상한·보관 상한을 넘은 행은 제외한다. 다른 작업자가 잡은 행은 건너뛴다.
     */
    Optional<Due> lockNextDue(
            @Param("now") LocalDateTime now,
            @Param("expiredAt") LocalDateTime expiredAt,
            @Param("maxAttempts") int maxAttempts);

    /** 잠근 행을 새 소유 토큰으로 임대하고 시도 횟수를 올린다. */
    void claim(
            @Param("id") long id,
            @Param("claimToken") byte[] claimToken,
            @Param("leaseUntil") LocalDateTime leaseUntil,
            @Param("now") LocalDateTime now);

    /**
     * 결과를 기록한다. 아직 같은 소유 토큰으로 임대 중일 때만 바뀐다. {@code keepCiphertext}가 아니면 암호문·키 버전을 지운다.
     *
     * @param nextAttemptAt {@link Status#PENDING}일 때만 값, 그 밖은 {@code null}
     * @return 1이면 반영, 0이면 임대를 잃었다(다른 작업자가 회수했거나 만료 처리됐다)
     */
    int finish(
            @Param("id") long id,
            @Param("claimToken") byte[] claimToken,
            @Param("status") Status status,
            @Param("reason") Reason reason,
            @Param("keepCiphertext") boolean keepCiphertext,
            @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
            @Param("now") LocalDateTime now);

    /** 아직 이 소유 토큰으로 {@code IN_FLIGHT}이고 임대가 남았으며({@code lease_until > now}) 보관 상한 전({@code token_issued_at > expiredAt})인지. */
    default boolean isStillOwned(long id, byte[] claimToken, LocalDateTime now, LocalDateTime expiredAt) {
        return selectStillOwned(id, claimToken, now, expiredAt) != null;
    }

    /** {@link #isStillOwned} 전용. 직접 부르지 않는다. */
    Integer selectStillOwned(
            @Param("id") long id,
            @Param("claimToken") byte[] claimToken,
            @Param("now") LocalDateTime now,
            @Param("expiredAt") LocalDateTime expiredAt);

    /** 같은 제공자·subject(바이트 단위)로 다른 회원의 활성 연결이 있는지. */
    default boolean hasOtherActiveLink(String provider, String subject, long memberId) {
        return selectOtherActiveLink(provider, subject, memberId) != null;
    }

    /** {@link #hasOtherActiveLink} 전용. 직접 부르지 않는다. */
    Integer selectOtherActiveLink(
            @Param("provider") String provider, @Param("subject") String subject, @Param("memberId") long memberId);
}
