package com.agrihungry.member.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.mapper.MemberMapper;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.SocialAccountMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 회원·소셜 계정 스키마의 유일성·재가입·상태 제약을 실제 MySQL(Flyway 적용)로 검증한다. (W06) */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class MemberSchemaTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MemberMapper members;

    @Autowired
    private SocialAccountMapper socialAccounts;

    @Autowired
    private ProfileMapper profiles;

    @Autowired
    private TransactionTemplate tx;

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
    }

    @Test
    @DisplayName("활성 회원끼리는 같은 이메일을 쓸 수 없다")
    void activeEmail_duplicate_rejected() {
        insertMember("farmer@example.com", "농부1");

        assertThatThrownBy(() -> insertMember("farmer@example.com", "농부2"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_member_active_email");
    }

    @Test
    @DisplayName("이메일 중복은 대소문자를 구분하지 않는다")
    void activeEmail_caseInsensitive() {
        insertMember("farmer@example.com", "농부1");

        assertThatThrownBy(() -> insertMember("Farmer@Example.com", "농부2")).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("활성 회원끼리는 같은 닉네임을 쓸 수 없다")
    void activeNickname_duplicate_rejected() {
        insertMember("a@example.com", "영농새내기");

        assertThatThrownBy(() -> insertMember("b@example.com", "영농새내기"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_member_active_nickname");
    }

    @Test
    @DisplayName("탈퇴 직후 같은 이메일·닉네임으로 다시 가입하면 새 회원 ID가 발급된다")
    void withdrawnMember_immediateResignup_allowedWithNewId() {
        long oldId = insertMember("farmer@example.com", "영농새내기");
        withdraw(oldId);

        long newId = insertMember("farmer@example.com", "영농새내기");

        assertThat(newId).isNotEqualTo(oldId);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, oldId))
                .isEqualTo("WITHDRAWN");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member WHERE email = ? AND status = 'ACTIVE'",
                        Integer.class,
                        "farmer@example.com"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("같은 이메일의 탈퇴 회원은 여러 명 보관할 수 있다")
    void withdrawnMembers_sameEmail_retained() {
        withdraw(insertMember("farmer@example.com", "농부1"));
        withdraw(insertMember("farmer@example.com", "농부1"));

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member WHERE email = ?", Integer.class, "farmer@example.com"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("탈퇴 회원을 다시 활성화할 때 같은 이메일의 활성 회원이 있으면 거부된다")
    void reactivate_whenEmailTaken_rejected() {
        long oldId = insertMember("farmer@example.com", "농부1");
        withdraw(oldId);
        insertMember("farmer@example.com", "농부2");

        assertThatThrownBy(() ->
                        jdbc.update("UPDATE member SET status = 'ACTIVE', withdrawn_at = NULL WHERE id = ?", oldId))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("상태와 탈퇴 시각이 맞지 않으면 저장할 수 없다")
    void statusAndWithdrawnAt_mustMatch() {
        long id = insertMember("farmer@example.com", "농부1");

        // MySQL CHECK 위반(3819)은 Spring이 세부 예외로 변환하지 않으므로 DataAccessException과 제약 이름으로 확인한다.
        assertThatThrownBy(() -> jdbc.update("UPDATE member SET status = 'WITHDRAWN' WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_member_status");
        assertThatThrownBy(() -> jdbc.update("UPDATE member SET withdrawn_at = NOW(6) WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("활성 소셜 계정의 (provider, subject)는 중복될 수 없다")
    void socialAccount_activeProviderSubject_unique() {
        insertSocial(insertMember("a@example.com", "농부1"), "GOOGLE", "1234567890");

        long other = insertMember("b@example.com", "농부2");
        assertThatThrownBy(() -> insertSocial(other, "GOOGLE", "1234567890"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_social_account_provider_active_subject");
        // 제공자가 다르면 같은 subject 값도 허용한다.
        insertSocial(other, "NAVER", "1234567890");
    }

    @Test
    @DisplayName("소셜 subject는 대소문자를 구분한다")
    void socialAccount_subject_caseSensitive() {
        insertSocial(insertMember("a@example.com", "농부1"), "NAVER", "AbCdEf");

        insertSocial(insertMember("b@example.com", "농부2"), "NAVER", "abcdef");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM social_account", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("탈퇴로 소셜 연결을 해제하면 같은 소셜 계정으로 즉시 다시 가입할 수 있다")
    void socialAccount_afterUnlink_resignupAllowed() {
        long oldId = insertMember("a@example.com", "농부1");
        insertSocial(oldId, "GOOGLE", "1234567890");
        tx.executeWithoutResult(status -> {
            withdraw(oldId);
            unlinkSocial(oldId);
        });

        long newId = insertMember("a@example.com", "농부1");
        insertSocial(newId, "GOOGLE", "1234567890");

        assertThat(newId).isNotEqualTo(oldId);
        assertThat(jdbc.queryForObject(
                        "SELECT member_id FROM social_account WHERE provider = 'GOOGLE' AND active_subject = ?",
                        Long.class,
                        "1234567890"))
                .isEqualTo(newId);
        // 이전 계정과 연결은 새 회원에 이어지지 않고 해제된 상태로 분리되어 남는다.
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NOT NULL",
                        Integer.class,
                        oldId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL",
                        Integer.class,
                        oldId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM social_account WHERE member_id = ?", Integer.class, newId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("탈퇴·소셜 해제 트랜잭션이 롤백되면 활성 이메일과 provider+subject는 해제되지 않는다")
    void withdrawalRollback_doesNotReleaseActiveEmailOrSocialSubject() {
        long oldId = insertMember("farmer@example.com", "농부1");
        insertSocial(oldId, "GOOGLE", "1234567890");

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    withdraw(oldId);
                    unlinkSocial(oldId);
                    throw new IllegalStateException("withdrawal failed");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, oldId))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM social_account WHERE member_id = ? AND unlinked_at IS NULL",
                        Integer.class,
                        oldId))
                .isEqualTo(1);
        long other = insertMember("other@example.com", "농부2");
        assertThatThrownBy(() -> insertMember("farmer@example.com", "농부3"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_member_active_email");
        assertThatThrownBy(() -> insertSocial(other, "GOOGLE", "1234567890"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_social_account_provider_active_subject");
    }

    @Test
    @DisplayName("매퍼로 저장하면 도메인 기본값과 KST 생성 시각이 채워지고 탈퇴하면 활성 이메일이 풀린다")
    void mapperInsert_storesDefaultsAndKstTimestamps() {
        Long memberId = tx.execute(status -> {
            Member member = Member.builder()
                    .email("farmer@example.com")
                    .passwordHash("{bcrypt}hash")
                    .nickname("영농새내기")
                    .build();
            members.insert(member, LocalDateTime.now(KST));
            socialAccounts.insert(
                    SocialAccount.builder()
                            .member(member)
                            .provider(SocialProvider.GOOGLE)
                            .subject("sub-1")
                            .build(),
                    LocalDateTime.now(KST));
            return member.getId();
        });

        Map<String, Object> row =
                jdbc.queryForMap("SELECT role, status, auth_version, active_email FROM member WHERE id = ?", memberId);
        assertThat(row.get("role")).isEqualTo("USER");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(row.get("auth_version")).isEqualTo(0);
        assertThat(row.get("active_email")).isEqualTo("farmer@example.com");
        LocalDateTime createdAt =
                jdbc.queryForObject("SELECT created_at FROM member WHERE id = ?", LocalDateTime.class, memberId);
        assertThat(Duration.between(createdAt, LocalDateTime.now(KST)).abs()).isLessThan(Duration.ofMinutes(1));

        tx.executeWithoutResult(status -> profiles.markWithdrawn(memberId, LocalDateTime.now(KST)));
        assertThat(jdbc.queryForObject("SELECT active_email FROM member WHERE id = ?", String.class, memberId))
                .isNull();
    }

    private long insertMember(String email, String nickname) {
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', NOW(6), NOW(6))",
                email,
                nickname);
        return jdbc.queryForObject(
                "SELECT id FROM member WHERE email = ? AND nickname = ? ORDER BY id DESC LIMIT 1",
                Long.class,
                email,
                nickname);
    }

    private void withdraw(long memberId) {
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6) WHERE id = ?", memberId);
    }

    private void unlinkSocial(long memberId) {
        jdbc.update("UPDATE social_account SET unlinked_at = NOW(6) WHERE member_id = ?", memberId);
    }

    private void insertSocial(long memberId, String provider, String subject) {
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, NOW(6), NOW(6))",
                memberId,
                provider,
                subject);
    }
}
