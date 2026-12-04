package com.agrihungry.member.repository;

import com.agrihungry.member.domain.MemberStatus;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 비밀번호 변경(M-5)·재설정(A-12)과 탈퇴(M-6) 재인증 확인 SQL. 엔티티 변경 감지 대신 필요한 컬럼만 즉시 갱신해, 함께 커밋된 프로필 수정·탈퇴를 낡은 값으로 덮어쓰지 않는다.
 * {@code password_hash}를 쓰는 문장은 반드시 같은 문장에서 {@code auth_version}을 올린다.
 */
@Repository
@RequiredArgsConstructor
public class MemberPasswordJdbcRepository {

    private final JdbcTemplate jdbc;

    public record Credential(String passwordHash, int authVersion) {

        @Override
        public String toString() {
            return "Credential[authVersion=" + authVersion + "]";
        }
    }

    /** 활성 회원의 현재 해시·버전. 비활성·없는 회원은 비어 있다. */
    public Optional<Credential> findActive(long memberId) {
        return jdbc
                .query(
                        "SELECT password_hash, auth_version FROM member WHERE id = ? AND status = ?",
                        (rs, i) -> new Credential(rs.getString("password_hash"), rs.getInt("auth_version")),
                        memberId,
                        MemberStatus.ACTIVE.name())
                .stream()
                .findFirst();
    }

    /** 회원 행을 배타 잠금으로 읽은 현재 {@code auth_version}. 커밋까지 비밀번호 변경·재설정이 끼어들 수 없다. 있는 회원에만 부른다. */
    public int lockAuthVersion(long memberId) {
        return jdbc.queryForObject("SELECT auth_version FROM member WHERE id = ? FOR UPDATE", Integer.class, memberId);
    }

    public record ResetTarget(long memberId, int authVersion) {}

    /** A-10 대상: 정규화한 이메일의 활성 회원 중 비밀번호가 있는 계정. 비밀번호 없는(소셜 전용) 계정 제외는 잠정 결정이다. */
    public Optional<ResetTarget> findResetTarget(String normalizedEmail) {
        return jdbc
                .query(
                        "SELECT id, auth_version FROM member"
                                + " WHERE active_email = ? AND status = ? AND password_hash IS NOT NULL",
                        (rs, i) -> new ResetTarget(rs.getLong("id"), rs.getInt("auth_version")),
                        normalizedEmail,
                        MemberStatus.ACTIVE.name())
                .stream()
                .findFirst();
    }

    /** 활성 회원의 버전이 {@code expectedAuthVersion}일 때만 해시를 바꾸고 버전을 1 올린다. 반환은 갱신한 행 수(0 또는 1). */
    public int replacePassword(long memberId, int expectedAuthVersion, String newHash, LocalDateTime now) {
        return jdbc.update(
                "UPDATE member SET password_hash = ?, auth_version = auth_version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = ? AND auth_version = ?",
                newHash,
                now,
                memberId,
                MemberStatus.ACTIVE.name(),
                expectedAuthVersion);
    }

    /** A-12. {@link #replacePassword}와 같은 조건에 더해, 비밀번호가 있는 계정만 바꾼다(재설정으로 최초 비밀번호를 만들지 않는다). */
    public int resetPassword(long memberId, int expectedAuthVersion, String newHash, LocalDateTime now) {
        return jdbc.update(
                "UPDATE member SET password_hash = ?, auth_version = auth_version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = ? AND auth_version = ? AND password_hash IS NOT NULL",
                newHash,
                now,
                memberId,
                MemberStatus.ACTIVE.name(),
                expectedAuthVersion);
    }
}
