package com.agrihungry.member.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.EmptyResultDataAccessException;

/**
 * 비밀번호 변경(M-5)·재설정(A-12)과 탈퇴(M-6) 재인증 확인 SQL. 엔티티 변경 감지 대신 필요한 컬럼만 즉시 갱신해, 함께 커밋된 프로필 수정·탈퇴를 낡은 값으로 덮어쓰지 않는다.
 * {@code password_hash}를 쓰는 문장은 반드시 같은 문장에서 {@code auth_version}을 올린다. SQL은 {@code mapper/member/MemberPasswordMapper.xml}.
 */
@Mapper
public interface MemberPasswordMapper {

    record Credential(String passwordHash, int authVersion) {

        @Override
        public String toString() {
            return "Credential[authVersion=" + authVersion + "]";
        }
    }

    record ResetTarget(long memberId, int authVersion) {}

    /**
     * M-15~M-18 소셜 재인증 대상. 메일 대체 확인(M-18)은 서버 저장 {@code member.email}에만 보내며, {@code emailVerified}가 참이거나 이 확인 기록의 활성 연결
     * {@code provider_email}이 {@code member.email}과 같을 때만 보낸다.
     *
     * @param emailVerified {@code email_verified_at}이 있는지. 가입·제공자 이메일에서 추론하지 않는다
     */
    record ReauthTarget(int authVersion, String email, boolean emailVerified) {

        @Override
        public String toString() {
            return "ReauthTarget[authVersion=" + authVersion + ", emailVerified=" + emailVerified + "]";
        }
    }

    /** 활성 회원의 재인증 대상 정보. 비활성·없는 회원은 비어 있다. */
    Optional<ReauthTarget> findReauthTarget(@Param("memberId") long memberId);

    /**
     * SCRUM-27 재인증 전용. 이 회원의 활성(해제되지 않은) 연결 중 제공자가 같고 식별자가 <b>바이트 단위로 정확히</b> 같은 행 수(0 또는 1). 컬럼의
     * {@code utf8mb4_bin}은 PAD SPACE라 뒤 공백을 무시하므로 {@code BINARY}로 길이까지 비교한다. 로그인(A-8) 조회의 비교는 바꾸지 않는다. M-16 콜백과 M-6
     * 잠금 안 재확인이 같은 문장을 쓴다.
     */
    int countActiveSocialLink(
            @Param("memberId") long memberId, @Param("provider") String provider, @Param("subject") String subject);

    /**
     * M-18·M-17 수신 주소 판단용. 이 회원의 활성 연결 중 제공자가 같고 식별자가 {@link #countActiveSocialLink}와 같은 방식으로 정확히 같은 행의
     * {@code provider_email}. 연결이 없거나 해제됐거나 {@code provider_email}이 {@code NULL}이면 비어 있다. 이 값은 가입(A-8) 때 제공자가 검증해 준 주소만 담는다.
     */
    Optional<String> findActiveLinkProviderEmail(
            @Param("memberId") long memberId, @Param("provider") String provider, @Param("subject") String subject);

    /** 활성(해제되지 않은) 소셜 연결 하나. subject는 로그에 남기지 않는다. */
    record ActiveSocialLink(String provider, String subject) {

        @Override
        public String toString() {
            return "ActiveSocialLink[provider=" + provider + "]";
        }
    }

    /**
     * SCRUM-27 폐기 기록. 이 회원의 활성 소셜 연결 전체(제공자·id 순). 탈퇴 트랜잭션이 회원 행 잠금 뒤, 연결을 해제하기 <b>전에</b> 부른다(연결 행은 그 잠금 안에서만
     * 해제된다).
     */
    List<ActiveSocialLink> findActiveSocialLinks(@Param("memberId") long memberId);

    /** 이 회원에게 그 제공자의 활성 연결이 있는지 센다(M-15 시작 전 확인). */
    int countActiveProviderLinks(@Param("memberId") long memberId, @Param("provider") String provider);

    /** 활성 회원의 현재 해시·버전. 비활성·없는 회원은 비어 있다. */
    Optional<Credential> findActive(@Param("memberId") long memberId);

    /**
     * 회원 행을 배타 잠금으로 읽은 현재 {@code auth_version}. 커밋까지 비밀번호 변경·재설정이 끼어들 수 없다. 있는 회원에만 부른다.
     *
     * @throws EmptyResultDataAccessException 회원 행이 없을 때
     */
    default int lockAuthVersion(long memberId) {
        Integer authVersion = selectAuthVersionForUpdate(memberId);
        if (authVersion == null) {
            throw new EmptyResultDataAccessException(1);
        }
        return authVersion;
    }

    /** {@link #lockAuthVersion} 전용. 없으면 {@code null}. 직접 부르지 않는다. */
    Integer selectAuthVersionForUpdate(@Param("memberId") long memberId);

    /** A-10 대상: 정규화한 이메일의 활성 회원 중 비밀번호가 있는 계정. 비밀번호 없는(소셜 전용) 계정 제외는 잠정 결정이다. */
    Optional<ResetTarget> findResetTarget(@Param("email") String normalizedEmail);

    /** 활성 회원의 버전이 {@code expectedAuthVersion}일 때만 해시를 바꾸고 버전을 1 올린다. 반환은 갱신한 행 수(0 또는 1). */
    int replacePassword(
            @Param("memberId") long memberId,
            @Param("expectedAuthVersion") int expectedAuthVersion,
            @Param("newHash") String newHash,
            @Param("now") LocalDateTime now);

    /** A-12. {@link #replacePassword}와 같은 조건에 더해, 비밀번호가 있는 계정만 바꾼다(재설정으로 최초 비밀번호를 만들지 않는다). */
    int resetPassword(
            @Param("memberId") long memberId,
            @Param("expectedAuthVersion") int expectedAuthVersion,
            @Param("newHash") String newHash,
            @Param("now") LocalDateTime now);
}
