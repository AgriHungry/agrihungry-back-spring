package com.agrihungry.member.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.member.domain.MemberSignupConsent;
import com.agrihungry.member.domain.MemberStatus;
import com.agrihungry.member.domain.SocialAccount;
import com.agrihungry.member.domain.SocialProvider;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 회원 가입 저장·인증 조회·소셜 계정·가입 동의 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며
 * 끝나면 되돌린다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class MemberAccountMapperIntegrationTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);

    @Autowired
    private MemberMapper members;

    @Autowired
    private SocialAccountMapper socialAccounts;

    @Autowired
    private MemberSignupConsentMapper consents;

    @Autowired
    private ProfileMapper profiles;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        for (String table : List.of(
                "notification",
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
                "post_image",
                "post",
                "follow",
                "member_signup_consent",
                "social_account",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        for (Class<?> mapper :
                List.of(MemberMapper.class, SocialAccountMapper.class, MemberSignupConsentMapper.class)) {
            assertThat(Arrays.stream(mapper.getDeclaredMethods())
                            .filter(method -> !method.isSynthetic() && Modifier.isAbstract(method.getModifiers())))
                    .extracting(Method::getName)
                    .isNotEmpty()
                    .allSatisfy(name -> assertThat(
                                    sqlSessionFactory.getConfiguration().hasStatement(mapper.getName() + "." + name))
                            .as(name)
                            .isTrue());
        }
    }

    @Test
    @DisplayName("결과 없음: Optional은 빈 값, 수는 0")
    void noResult() {
        assertThat(members.findById(999_999)).isEmpty();
        assertThat(members.findActiveByEmail("none@example.com")).isEmpty();
        assertThat(members.findByActiveSocialIdentity("GOOGLE", "none")).isEmpty();
        assertThat(members.countActiveByEmail("none@example.com")).isZero();
        assertThat(members.countActiveByNickname("none")).isZero();
    }

    @Test
    @DisplayName("회원 저장: 생성 ID와 시각을 객체에 채우고, nullable 열은 NULL, 도메인 기본값과 µs 시각을 그대로 저장·조회한다")
    void insertMemberWithNulls() {
        Member member = Member.builder().email("a@example.com").nickname("농부1").build();

        members.insert(member, AT);

        assertThat(member.getId()).isNotNull();
        assertThat(member.getCreatedAt()).isEqualTo(AT);
        assertThat(member.getUpdatedAt()).isEqualTo(AT);
        Member found = members.findById(member.getId()).orElseThrow();
        assertThat(found).usingRecursiveComparison().isEqualTo(member);
        assertThat(found.getRole()).isEqualTo(MemberRole.USER);
        assertThat(found.getStatus()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(found.getAuthVersion()).isZero();
        assertThat(found.getPasswordHash()).isNull();
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM member WHERE id = ?", member.getId());
        assertThat(row)
                .containsEntry("active_email", "a@example.com")
                .containsEntry("active_nickname", "농부1")
                .containsEntry("profile_image_key", null)
                .containsEntry("created_at", AT)
                .containsEntry("updated_at", AT);
    }

    @Test
    @DisplayName("회원 조회: 모든 열이 채워진 행을 세 조회가 같은 값으로 읽는다")
    void findsAllColumns() {
        long id = insert("a@example.com", "농부1").getId();
        socialAccounts.insert(account(id, "sub-1", null), AT);
        jdbc.update(
                "UPDATE member SET email_verified_at = ?, password_hash = '{bcrypt}h', bio = '소개', profile_image_url = 'u',"
                        + " role = 'ADMIN', auth_version = 3, updated_at = ? WHERE id = ?",
                AT.minusDays(1),
                AT.plusSeconds(1),
                id);

        Member byId = members.findById(id).orElseThrow();

        assertThat(byId.getId()).isEqualTo(id);
        assertThat(byId.getEmail()).isEqualTo("a@example.com");
        assertThat(byId.getEmailVerifiedAt()).isEqualTo(AT.minusDays(1));
        assertThat(byId.getPasswordHash()).isEqualTo("{bcrypt}h");
        assertThat(byId.getNickname()).isEqualTo("농부1");
        assertThat(byId.getBio()).isEqualTo("소개");
        assertThat(byId.getProfileImageUrl()).isEqualTo("u");
        assertThat(byId.getRole()).isEqualTo(MemberRole.ADMIN);
        assertThat(byId.getStatus()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(byId.getAuthVersion()).isEqualTo(3);
        assertThat(byId.getWithdrawnAt()).isNull();
        assertThat(byId.getCreatedAt()).isEqualTo(AT);
        assertThat(byId.getUpdatedAt()).isEqualTo(AT.plusSeconds(1));
        assertThat(members.findActiveByEmail("A@Example.com").orElseThrow())
                .usingRecursiveComparison()
                .isEqualTo(byId);
        assertThat(members.findByActiveSocialIdentity("GOOGLE", "sub-1").orElseThrow())
                .usingRecursiveComparison()
                .isEqualTo(byId);
        assertThat(members.findByActiveSocialIdentity("NAVER", "sub-1")).isEmpty();
        assertThat(members.findByActiveSocialIdentity("GOOGLE", "SUB-1")).isEmpty();
        assertThat(members.countActiveByEmail("A@Example.com")).isEqualTo(1);
        assertThat(members.countActiveByNickname("농부1")).isEqualTo(1);
    }

    @Test
    @DisplayName("소셜 계정 저장: 생성 ID, nullable provider_email, 활성 subject")
    void insertSocialAccount() {
        long id = insert("a@example.com", "농부1").getId();
        SocialAccount withEmail = account(id, "sub-1", "p@example.com");
        SocialAccount withoutEmail = account(id, "sub-2", null);

        socialAccounts.insert(withEmail, AT);
        socialAccounts.insert(withoutEmail, AT);

        assertThat(withEmail.getId()).isNotNull().isNotEqualTo(withoutEmail.getId());
        assertThat(jdbc.queryForMap("SELECT * FROM social_account WHERE id = ?", withEmail.getId()))
                .containsEntry("member_id", id)
                .containsEntry("provider", "GOOGLE")
                .containsEntry("subject", "sub-1")
                .containsEntry("active_subject", "sub-1")
                .containsEntry("provider_email", "p@example.com")
                .containsEntry("unlinked_at", null)
                .containsEntry("created_at", AT)
                .containsEntry("updated_at", AT);
        assertThat(jdbc.queryForMap("SELECT * FROM social_account WHERE id = ?", withoutEmail.getId()))
                .containsEntry("provider_email", null);
    }

    @Test
    @DisplayName("가입 동의 저장: 필수·선택 동의, nullable 문서 버전, 동의 시각과 생성 시각")
    void insertConsent() {
        Member first = insert("a@example.com", "농부1");
        Member second = insert("b@example.com", "농부2");

        consents.insert(MemberSignupConsent.accepted(first, true, "v1", AT.minusSeconds(1)), AT);
        consents.insert(MemberSignupConsent.accepted(second, false, null, AT), AT);

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_signup_consent WHERE member_id = ? AND terms_accepted = 1"
                                + " AND privacy_accepted = 1 AND marketing_accepted = 1 AND document_version = 'v1'"
                                + " AND accepted_at = ? AND created_at = ? AND updated_at = ?",
                        Long.class,
                        first.getId(),
                        AT.minusSeconds(1),
                        AT,
                        AT))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member_signup_consent WHERE member_id = ? AND marketing_accepted = 0"
                                + " AND document_version IS NULL",
                        Long.class,
                        second.getId()))
                .isEqualTo(1);
        assertThatThrownBy(() -> consents.insert(MemberSignupConsent.accepted(first, false, null, AT), AT))
                .isExactlyInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("중복 키: 활성 이메일·닉네임·소셜 식별자 위반은 DuplicateKeyException이고 DuplicateKeys가 인덱스 이름을 읽는다")
    void duplicateKeys() {
        long id = insert("a@example.com", "농부1").getId();
        socialAccounts.insert(account(id, "sub-1", null), AT);

        assertThatThrownBy(() -> insert("A@Example.com", "농부2"))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .satisfies(e -> assertThat(violatedKey(e)).contains("uk_member_active_email"));
        assertThatThrownBy(() -> insert("b@example.com", "농부1"))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .satisfies(e -> assertThat(violatedKey(e)).contains("uk_member_active_nickname"));
        assertThatThrownBy(() -> socialAccounts.insert(account(id, "sub-1", null), AT))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .satisfies(e -> assertThat(violatedKey(e)).contains("uk_social_account_provider_active_subject"));
    }

    @Test
    @DisplayName("탈퇴·연결 해제 뒤: 조회에서 빠지고 같은 이메일·닉네임·소셜 식별자를 새 ID로 다시 저장한다")
    void reuseAfterWithdrawal() {
        long oldId = insert("a@example.com", "농부1").getId();
        socialAccounts.insert(account(oldId, "sub-1", null), AT);

        profiles.markWithdrawn(oldId, AT.plusSeconds(1));
        profiles.unlinkSocialAccounts(oldId, AT.plusSeconds(1));

        assertThat(members.findActiveByEmail("a@example.com")).isEmpty();
        assertThat(members.findByActiveSocialIdentity("GOOGLE", "sub-1")).isEmpty();
        assertThat(members.countActiveByEmail("a@example.com")).isZero();
        assertThat(members.countActiveByNickname("농부1")).isZero();
        Member old = members.findById(oldId).orElseThrow();
        assertThat(old.isActive()).isFalse();
        assertThat(old.getWithdrawnAt()).isEqualTo(AT.plusSeconds(1));

        long newId = insert("a@example.com", "농부1").getId();
        socialAccounts.insert(account(newId, "sub-1", null), AT);

        assertThat(newId).isNotEqualTo(oldId);
        assertThat(members.findByActiveSocialIdentity("GOOGLE", "sub-1")
                        .orElseThrow()
                        .getId())
                .isEqualTo(newId);
    }

    private Member insert(String email, String nickname) {
        Member member = Member.builder().email(email).nickname(nickname).build();
        members.insert(member, AT);
        return member;
    }

    private SocialAccount account(long memberId, String subject, String providerEmail) {
        return SocialAccount.builder()
                .member(members.findById(memberId).orElseThrow())
                .provider(SocialProvider.GOOGLE)
                .subject(subject)
                .providerEmail(providerEmail)
                .build();
    }

    /** 이메일·소셜 가입이 도메인 오류로 바꿀 때 쓰는 판정({@code member.service.DuplicateKeys}, package-private). */
    private static Optional<String> violatedKey(Throwable e) {
        try {
            return ReflectionTestUtils.invokeMethod(
                    Class.forName("com.agrihungry.member.service.DuplicateKeys"), "violatedKey", e);
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
