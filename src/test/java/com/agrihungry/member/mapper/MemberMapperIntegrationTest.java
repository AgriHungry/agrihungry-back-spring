package com.agrihungry.member.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.mapper.FollowMapper.Direction;
import com.agrihungry.member.mapper.FollowMapper.RawMemberRow;
import com.agrihungry.member.mapper.MemberPasswordMapper.Credential;
import com.agrihungry.member.mapper.MemberPasswordMapper.ResetTarget;
import com.agrihungry.member.mapper.MemberSearchMapper.RawMemberMatch;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper.Entry;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.member.mapper.ProfileMapper.ProfileImageLock;
import com.agrihungry.member.mapper.ProfileMapper.RawProfileRow;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 회원·팔로우·프로필·검색·프로필 이미지 삭제 대기열 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며
 * 끝나면 되돌린다. 잠금 절만 트랜잭션 두 개가 필요해 커밋하고 직접 지운다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class MemberMapperIntegrationTest {

    private static final long UNKNOWN = 999_999;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);

    @Autowired
    private FollowMapper follows;

    @Autowired
    private MemberPasswordMapper passwords;

    @Autowired
    private MemberSearchMapper search;

    @Autowired
    private ProfileMapper profiles;

    @Autowired
    private ProfileImageCleanupMapper cleanups;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private long alice;
    private long bob;

    @BeforeEach
    void setUp() {
        clean();
        alice = member("alice");
        bob = member("bob");
    }

    private void clean() {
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
                "member",
                "profile_image_cleanup")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        for (Class<?> mapper : List.of(
                FollowMapper.class,
                MemberPasswordMapper.class,
                MemberSearchMapper.class,
                ProfileMapper.class,
                ProfileImageCleanupMapper.class)) {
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
    @DisplayName("결과 없음: Optional은 빈 값, 목록은 빈 목록, 존재 확인은 false, 영향 행 수 0. lockAuthVersion만 예외다")
    void noResult() {
        assertThat(follows.isActive(UNKNOWN)).isFalse();
        assertThat(follows.lockMemberStatus(UNKNOWN)).isEmpty();
        assertThat(follows.delete(UNKNOWN, UNKNOWN)).isZero();
        assertThat(follows.countActiveFollowers(UNKNOWN)).isZero();
        assertThat(follows.selectPage(Direction.FOLLOWERS, UNKNOWN, null, null, null, 10))
                .isEmpty();
        follows.deleteAllByFollower(UNKNOWN);
        follows.deleteAllByFollowing(UNKNOWN);
        assertThat(passwords.findActive(UNKNOWN)).isEmpty();
        assertThat(passwords.findResetTarget("none@example.com")).isEmpty();
        assertThat(passwords.replacePassword(UNKNOWN, 0, "h", AT)).isZero();
        assertThat(passwords.resetPassword(UNKNOWN, 0, "h", AT)).isZero();
        // JdbcTemplate.queryForObject가 던지던 타입을 그대로 둔다(탈퇴 재인증 경로가 DataAccessException을 503으로 바꾼다).
        assertThatThrownBy(() -> passwords.lockAuthVersion(UNKNOWN)).isInstanceOf(EmptyResultDataAccessException.class);
        assertThat(search.selectActiveByNicknamePrefix("zzz", 10)).isEmpty();
        assertThat(profiles.selectProfile(UNKNOWN, null)).isEmpty();
        assertThat(profiles.linkedProviders(UNKNOWN)).isEmpty();
        assertThat(profiles.isActive(UNKNOWN)).isFalse();
        assertThat(profiles.lockForUpdate(UNKNOWN)).isEmpty();
        assertThat(profiles.lockProfileImage(UNKNOWN)).isEmpty();
        assertThat(profiles.activeProfileImageKey(UNKNOWN)).isEmpty();
        assertThat(profiles.nicknameTakenByOther("nobody", alice)).isFalse();
        assertThat(profiles.countPosts(UNKNOWN)).isZero();
        assertThat(profiles.postIds(UNKNOWN, 10, 0)).isEmpty();
        assertThat(profiles.countLikedPosts(UNKNOWN)).isZero();
        assertThat(profiles.likedPostIds(UNKNOWN, 10, 0)).isEmpty();
        assertThat(cleanups.lockDue("none", AT)).isEmpty();
        assertThat(cleanups.lockNextDue(AT)).isEmpty();
        assertThat(cleanups.isReferenced(alice, "none")).isFalse();
    }

    @Test
    @DisplayName("팔로우 쓰기: 생성 키, 마이크로초, 삭제 영향 행 수 1→0, 방향별 전체 삭제, 활성 팔로워 수")
    void followWrites() {
        long carol = member("carol");
        long gone = withdrawn("gone");
        long first = follows.insert(alice, bob, AT);
        long second = follows.insert(carol, bob, AT);
        follows.insert(gone, bob, AT);
        follows.insert(bob, alice, AT);

        assertThat(second).isGreaterThan(first);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM follow WHERE id = ? AND follower_id = ? AND following_id = ?"
                                + " AND created_at = ? AND updated_at = ?",
                        Long.class,
                        first,
                        alice,
                        bob,
                        AT,
                        AT))
                .isEqualTo(1);
        assertThat(follows.countActiveFollowers(bob)).isEqualTo(2);
        assertThat(follows.delete(alice, bob)).isEqualTo(1);
        assertThat(follows.delete(alice, bob)).isZero();
        follows.deleteAllByFollower(bob);
        assertThat(relations()).isEqualTo(2);
        follows.deleteAllByFollowing(bob);
        assertThat(relations()).isZero();
    }

    @Test
    @DisplayName("중복 키: 팔로우·닉네임 위반은 DuplicateKeyException이고 DuplicateKeys가 인덱스 이름을 읽는다")
    void duplicateKeys() {
        follows.insert(alice, bob, AT);

        assertThatThrownBy(() -> follows.insert(alice, bob, AT))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .satisfies(e -> assertThat(violatedKey(e)).contains("uk_follow_follower_id_following_id"));
        assertThatThrownBy(() -> profiles.updateNickname(alice, "BOB", AT))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .satisfies(e -> assertThat(violatedKey(e)).contains("uk_member_active_nickname"));
    }

    @Test
    @DisplayName("팔로우 목록: 두 방향, 최신순과 동률의 id DESC, 커서 경계(자신 제외·동률·1µs), 비활성 상대 제외, nullable 열, viewer 분기, LIMIT")
    void followPage() {
        long carol = member("carol");
        long dave = member("dave");
        long gone = withdrawn("gone");
        jdbc.update(
                "UPDATE member SET bio = 'hi', profile_image_url = 'u', profile_image_key = 'k' WHERE id = ?", carol);
        long old = follows.insert(bob, alice, AT.minusNanos(1_000));
        long tieLow = follows.insert(carol, alice, AT);
        long tieHigh = follows.insert(dave, alice, AT);
        follows.insert(gone, alice, AT.plusSeconds(1));
        follows.insert(bob, carol, AT);

        RawMemberRow bobRow = new RawMemberRow(old, AT.minusNanos(1_000), bob, "bob", null, null, null, false);
        RawMemberRow carolRow = new RawMemberRow(tieLow, AT, carol, "carol", "hi", "u", "k", true);
        RawMemberRow daveRow = new RawMemberRow(tieHigh, AT, dave, "dave", null, null, null, false);
        assertThat(page(Direction.FOLLOWERS, alice, bob, null, null, 10)).containsExactly(daveRow, carolRow, bobRow);
        assertThat(page(Direction.FOLLOWERS, alice, null, null, null, 10))
                .extracting(RawMemberRow::viewerFollows)
                .containsOnly(false);
        assertThat(page(Direction.FOLLOWERS, alice, bob, null, null, 2)).containsExactly(daveRow, carolRow);
        assertThat(page(Direction.FOLLOWERS, alice, bob, AT, tieHigh, 10)).containsExactly(carolRow, bobRow);
        assertThat(page(Direction.FOLLOWERS, alice, bob, AT, tieLow, 10)).containsExactly(bobRow);
        assertThat(page(Direction.FOLLOWERS, alice, bob, AT.minusNanos(1_000), old, 10))
                .isEmpty();
        assertThat(page(Direction.FOLLOWINGS, bob, null, null, null, 10))
                .extracting(RawMemberRow::memberId)
                .containsExactly(carol, alice);
        assertThat(page(Direction.FOLLOWINGS, bob, null, AT.minusNanos(1_000), Long.MAX_VALUE, 10))
                .extracting(RawMemberRow::memberId)
                .containsExactly(alice);
    }

    @Test
    @DisplayName("비밀번호: 활성 회원만, NULL 해시, 재설정 대상 조건, 버전 조건부 갱신의 영향 행 수와 원자적 증가")
    void password() {
        long social = member("social");
        jdbc.update("UPDATE member SET password_hash = NULL WHERE id = ?", social);
        long gone = withdrawn("gone");

        assertThat(passwords.findActive(alice)).contains(new Credential("synthetic", 0));
        assertThat(passwords.findActive(social)).contains(new Credential(null, 0));
        assertThat(passwords.findActive(gone)).isEmpty();
        assertThat(passwords.findResetTarget("ALICE@example.com")).contains(new ResetTarget(alice, 0));
        assertThat(passwords.findResetTarget("social@example.com")).isEmpty();
        assertThat(passwords.findResetTarget("gone@example.com")).isEmpty();

        assertThat(passwords.replacePassword(alice, 1, "x", AT)).isZero();
        assertThat(passwords.replacePassword(gone, 0, "x", AT)).isZero();
        assertThat(passwords.replacePassword(alice, 0, "second", AT)).isEqualTo(1);
        assertThat(passwords.replacePassword(alice, 0, "third", AT)).isZero();
        assertThat(passwords.findActive(alice)).contains(new Credential("second", 1));
        assertThat(passwords.lockAuthVersion(alice)).isEqualTo(1);
        assertThat(passwords.resetPassword(social, 0, "x", AT)).isZero();
        assertThat(passwords.resetPassword(alice, 0, "x", AT)).isZero();
        assertThat(passwords.resetPassword(alice, 1, "reset", AT)).isEqualTo(1);
        assertThat(passwords.findActive(alice)).contains(new Credential("reset", 2));
        assertThat(passwords.replacePassword(social, 0, "first", AT)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT updated_at FROM member WHERE id = ?", LocalDateTime.class, alice))
                .isEqualTo(AT);
    }

    @Test
    @DisplayName("닉네임 검색: %·_·!·따옴표·백슬래시는 문자 그대로, 대소문자 무시, 닉네임 오름차순, LIMIT, 탈퇴 제외, nullable 열")
    void nicknameSearch() {
        long percent = member("q%a");
        long underscore = member("q_a");
        long bang = member("q!a");
        long quote = member("q'a\"");
        long slash = member("q\\a");
        long plain = member("qxa");
        withdrawn("qgone");
        jdbc.update("UPDATE member SET profile_image_url = 'u', profile_image_key = 'k' WHERE id = ?", plain);

        assertThat(matches("q%")).containsExactly(percent);
        assertThat(matches("q_")).containsExactly(underscore);
        assertThat(matches("q!")).containsExactly(bang);
        assertThat(matches("q'")).containsExactly(quote);
        assertThat(matches("q'a\"")).containsExactly(quote);
        assertThat(matches("q\\")).containsExactly(slash);
        assertThat(matches("' OR '1'='1")).isEmpty();
        assertThat(matches("%")).isEmpty();
        assertThat(matches("Q"))
                .containsExactlyElementsOf(jdbc.queryForList(
                        "SELECT id FROM member WHERE active_nickname LIKE 'q%' ORDER BY active_nickname, id",
                        Long.class))
                .containsExactlyInAnyOrder(percent, underscore, bang, quote, slash, plain);
        assertThat(search.selectActiveByNicknamePrefix("q", 2)).hasSize(2);
        assertThat(search.selectActiveByNicknamePrefix("qx", 10))
                .containsExactly(new RawMemberMatch(plain, "qxa", "u", "k"));
        assertThat(search.selectActiveByNicknamePrefix("ali", 10))
                .containsExactly(new RawMemberMatch(alice, "alice", null, null));
    }

    @Test
    @DisplayName("프로필: 통계 정의(삭제 글·비활성 상대 제외), nullable 열, 비밀번호 유무, viewer 분기, 비활성 회원도 행이 있다")
    void profile() {
        long gone = withdrawn("gone");
        long kept = post(alice, AT, null);
        long deleted = post(alice, AT, AT);
        like(kept, bob);
        like(kept, gone);
        like(deleted, bob);
        follows.insert(alice, bob, AT);
        follows.insert(alice, gone, AT);
        follows.insert(bob, alice, AT);
        follows.insert(gone, alice, AT);

        RawProfileRow expected = new RawProfileRow(
                alice, "alice@example.com", "alice", null, null, null, "USER", "ACTIVE", true, AT, 1, 2, 1, 1, true);
        assertThat(profiles.selectProfile(alice, bob)).contains(expected);
        assertThat(profiles.selectProfile(alice, null))
                .hasValueSatisfying(row -> assertThat(row.viewerFollows()).isFalse());
        jdbc.update(
                "UPDATE member SET password_hash = NULL, bio = 'b', profile_image_url = 'u', profile_image_key = 'k'"
                        + " WHERE id = ?",
                alice);
        assertThat(profiles.selectProfile(alice, null))
                .contains(new RawProfileRow(
                        alice,
                        "alice@example.com",
                        "alice",
                        "b",
                        "u",
                        "k",
                        "USER",
                        "ACTIVE",
                        false,
                        AT,
                        1,
                        2,
                        1,
                        1,
                        false));
        assertThat(profiles.selectProfile(gone, bob))
                .hasValueSatisfying(row -> assertThat(row.status()).isEqualTo("WITHDRAWN"));
    }

    @Test
    @DisplayName("프로필 수정: 활성 회원만 갱신, NULL 자기소개·이미지, 다른 활성 회원의 닉네임 확인(대소문자 무시)")
    void profileWrites() {
        long gone = withdrawn("gone");

        assertThat(profiles.isActive(alice)).isTrue();
        assertThat(profiles.isActive(gone)).isFalse();
        assertThat(profiles.nicknameTakenByOther("BOB", alice)).isTrue();
        assertThat(profiles.nicknameTakenByOther("ALICE", alice)).isFalse();
        assertThat(profiles.nicknameTakenByOther("gone", alice)).isFalse();
        assertThat(profiles.lockForUpdate(alice)).contains(new MemberLock("ACTIVE", "alice"));

        profiles.updateNickname(alice, "alice2", AT.plusSeconds(1));
        profiles.updateBio(alice, "소개 '\"#{x}", AT.plusSeconds(1));
        profiles.updateProfileImage(alice, "key", "url", AT.plusSeconds(1));
        assertThat(profiles.lockForUpdate(alice)).contains(new MemberLock("ACTIVE", "alice2"));
        assertThat(profiles.lockProfileImage(alice)).contains(new ProfileImageLock("ACTIVE", "key", "url"));
        assertThat(profiles.activeProfileImageKey(alice)).contains("key");
        assertThat(column("bio", alice)).isEqualTo("소개 '\"#{x}");

        profiles.updateBio(alice, null, AT.plusSeconds(2));
        profiles.updateProfileImage(alice, null, null, AT.plusSeconds(2));
        assertThat(column("bio", alice)).isNull();
        assertThat(profiles.lockProfileImage(alice)).contains(new ProfileImageLock("ACTIVE", null, null));
        assertThat(profiles.activeProfileImageKey(alice)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT updated_at FROM member WHERE id = ?", LocalDateTime.class, alice))
                .isEqualTo(AT.plusSeconds(2));

        profiles.updateNickname(gone, "changed", AT);
        profiles.updateBio(gone, "changed", AT);
        profiles.updateProfileImage(gone, "changed", "changed", AT);
        assertThat(column("nickname", gone)).isEqualTo("gone");
        assertThat(column("bio", gone)).isNull();
        assertThat(column("profile_image_key", gone)).isNull();
    }

    @Test
    @DisplayName("탈퇴: 활성 회원만 전환하고, 연결 해제는 아직 연결된 행만. 소셜 제공자는 알파벳순·중복 없음·해제 제외")
    void withdrawalWrites() {
        social(alice, "NAVER", "n1", null);
        social(alice, "GOOGLE", "g1", null);
        social(alice, "GOOGLE", "g2", null);
        social(alice, "NAVER", "n0", AT.minusDays(1));
        social(bob, "GOOGLE", "g3", null);
        assertThat(profiles.linkedProviders(alice)).containsExactly("GOOGLE", "NAVER");

        profiles.markWithdrawn(alice, AT);
        profiles.markWithdrawn(alice, AT.plusSeconds(9));
        profiles.unlinkSocialAccounts(alice, AT);
        profiles.unlinkSocialAccounts(alice, AT.plusSeconds(9));

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM member WHERE id = ? AND status = 'WITHDRAWN' AND withdrawn_at = ?"
                                + " AND updated_at = ? AND active_nickname IS NULL",
                        Long.class,
                        alice,
                        AT,
                        AT))
                .isEqualTo(1);
        assertThat(profiles.linkedProviders(alice)).isEmpty();
        assertThat(profiles.linkedProviders(bob)).containsExactly("GOOGLE");
        assertThat(jdbc.queryForList(
                        "SELECT unlinked_at FROM social_account WHERE member_id = ? ORDER BY unlinked_at",
                        LocalDateTime.class,
                        alice))
                .containsExactly(AT.minusDays(1), AT, AT, AT);
    }

    @Test
    @DisplayName("작성 글·좋아요한 글: 삭제 글 제외, 게시글 작성일 DESC → id DESC(좋아요 순서 아님), LIMIT·OFFSET 경계")
    void postIdPages() {
        long old = post(alice, AT.minusNanos(1_000), null);
        long tieLow = post(alice, AT, null);
        long tieHigh = post(alice, AT, null);
        long deleted = post(alice, AT.plusDays(1), AT.plusDays(2));
        for (long post : List.of(tieHigh, old, deleted, tieLow)) {
            like(post, bob);
        }

        assertThat(profiles.countPosts(alice)).isEqualTo(3);
        assertThat(profiles.countLikedPosts(bob)).isEqualTo(3);
        assertThat(profiles.postIds(alice, 10, 0)).containsExactly(tieHigh, tieLow, old);
        assertThat(profiles.likedPostIds(bob, 10, 0)).containsExactly(tieHigh, tieLow, old);
        assertThat(profiles.postIds(alice, 1, 1)).containsExactly(tieLow);
        assertThat(profiles.likedPostIds(bob, 1, 1)).containsExactly(tieLow);
        assertThat(profiles.postIds(alice, 2, 3)).isEmpty();
        assertThat(profiles.likedPostIds(bob, 2, 3)).isEmpty();
    }

    @Test
    @DisplayName("이미지 삭제 대기열: 중복 키는 더 이른 시각 유지, 처리 시각 경계와 순서, 임대, 실패 기록 255자 절단, 참조 확인, 삭제")
    void imageCleanupQueue() {
        cleanups.enqueue(alice, "k1", AT);
        cleanups.enqueue(alice, "k1", AT.plusHours(1));
        assertThat(dueAt("k1")).isEqualTo(AT);
        cleanups.enqueue(alice, "k1", AT.minusHours(1));
        assertThat(dueAt("k1")).isEqualTo(AT.minusHours(1));
        cleanups.enqueue(bob, "k2", AT.minusHours(2));
        cleanups.enqueue(bob, "k3", AT.minusHours(2));
        cleanups.enqueue(bob, "k4", AT.plusNanos(1_000));

        assertThat(cleanups.lockDue("k4", AT)).isEmpty();
        assertThat(cleanups.lockDue("k4", AT.plusNanos(1_000))).isPresent();
        Entry first = cleanups.lockNextDue(AT).orElseThrow();
        assertThat(first).isEqualTo(new Entry(first.id(), bob, "k2", 0));
        cleanups.claim(first.id(), AT.plusMinutes(5));
        assertThat(cleanups.lockNextDue(AT)).map(Entry::objectKey).contains("k3");
        assertThat(cleanups.lockDue("k2", AT)).isEmpty();
        assertThat(cleanups.lockDue("k2", AT.plusMinutes(5))).contains(new Entry(first.id(), bob, "k2", 1));

        cleanups.recordFailure(first.id(), "e".repeat(300), AT.plusHours(3));
        assertThat(jdbc.queryForObject(
                        "SELECT last_error FROM profile_image_cleanup WHERE id = ?", String.class, first.id()))
                .isEqualTo("e".repeat(255));
        assertThat(dueAt("k2")).isEqualTo(AT.plusHours(3));
        cleanups.recordFailure(first.id(), "short", AT.plusHours(4));
        assertThat(jdbc.queryForObject(
                        "SELECT last_error FROM profile_image_cleanup WHERE id = ?", String.class, first.id()))
                .isEqualTo("short");
        cleanups.delete(first.id());
        assertThat(cleanups.lockDue("k2", AT.plusDays(1))).isEmpty();

        jdbc.update("UPDATE member SET profile_image_key = 'k1' WHERE id = ?", alice);
        assertThat(cleanups.isReferenced(alice, "k1")).isTrue();
        assertThat(cleanups.isReferenced(bob, "k1")).isFalse();
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", AT, alice);
        assertThat(cleanups.isReferenced(alice, "k1")).isTrue();
    }

    @Test
    @DisplayName("트랜잭션: 같은 트랜잭션의 JdbcTemplate 쓰기를 보고, 반복 조회가 이전 결과를 재사용하지 않는다")
    void noStaleCache() {
        assertThat(follows.countActiveFollowers(bob)).isZero();
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                alice,
                bob,
                AT,
                AT);
        assertThat(follows.countActiveFollowers(bob)).isEqualTo(1);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("회원 잠금 절: FOR SHARE는 공유 잠금끼리 통과하고 갱신을 막으며, FOR UPDATE는 공유 잠금도 막는다. 대기 초과 타입")
    void memberLockClauses() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        try {
            tx.executeWithoutResult(status -> {
                assertThat(follows.lockMemberStatus(alice)).contains("ACTIVE");
                otherTransaction(
                        tx, () -> assertThat(follows.lockMemberStatus(alice)).contains("ACTIVE"));
                assertBlocked(tx, () -> profiles.updateBio(alice, "x", AT));
                assertBlocked(tx, () -> profiles.lockForUpdate(alice));
            });
            List<Runnable> exclusive = List.of(
                    () -> profiles.lockForUpdate(alice),
                    () -> profiles.lockProfileImage(alice),
                    () -> passwords.lockAuthVersion(alice));
            for (Runnable lock : exclusive) {
                tx.executeWithoutResult(status -> {
                    lock.run();
                    assertBlocked(tx, () -> follows.lockMemberStatus(alice));
                    // 잠금 없는 조회는 기다리지 않는다.
                    otherTransaction(
                            tx, () -> assertThat(follows.isActive(alice)).isTrue());
                });
            }
        } finally {
            clean();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("대기열 잠금 절: FOR UPDATE SKIP LOCKED는 다른 트랜잭션이 잡은 행을 기다리지 않고 건너뛴다")
    void cleanupSkipsLockedRows() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        try {
            cleanups.enqueue(alice, "k1", AT.minusSeconds(2));
            cleanups.enqueue(alice, "k2", AT.minusSeconds(1));
            tx.executeWithoutResult(status -> {
                assertThat(cleanups.lockNextDue(AT)).map(Entry::objectKey).contains("k1");
                otherTransaction(tx, () -> {
                    assertThat(cleanups.lockDue("k1", AT)).isEmpty();
                    assertThat(cleanups.lockNextDue(AT)).map(Entry::objectKey).contains("k2");
                });
            });
            tx.executeWithoutResult(status -> {
                assertThat(cleanups.lockDue("k2", AT)).isPresent();
                otherTransaction(
                        tx,
                        () -> assertThat(cleanups.lockNextDue(AT))
                                .map(Entry::objectKey)
                                .contains("k1"));
            });
        } finally {
            clean();
        }
    }

    // ------------------------------------------------------------------ 도우미

    /** 다른 커넥션의 트랜잭션에서 실행한다. 잠금을 기다리게 되면 1초 뒤 실패한다. */
    private void otherTransaction(TransactionTemplate tx, Runnable work) {
        CompletableFuture<Void> other = CompletableFuture.runAsync(() -> tx.executeWithoutResult(inner -> {
            Integer before = jdbc.queryForObject("SELECT @@innodb_lock_wait_timeout", Integer.class);
            jdbc.execute("SET SESSION innodb_lock_wait_timeout = 1");
            try {
                work.run();
            } finally {
                jdbc.execute("SET SESSION innodb_lock_wait_timeout = " + before);
            }
        }));
        try {
            other.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(e);
        } catch (InterruptedException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    private void assertBlocked(TransactionTemplate tx, Runnable work) {
        assertThatThrownBy(() -> otherTransaction(tx, work)).isInstanceOf(PessimisticLockingFailureException.class);
    }

    private static Optional<String> violatedKey(Throwable e) {
        try {
            return ReflectionTestUtils.invokeMethod(
                    Class.forName("com.agrihungry.member.service.DuplicateKeys"), "violatedKey", e);
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private List<RawMemberRow> page(
            Direction direction, long owner, Long viewer, LocalDateTime after, Long afterId, int limit) {
        return follows.selectPage(direction, owner, viewer, after, afterId, limit);
    }

    private List<Long> matches(String prefix) {
        return search.selectActiveByNicknamePrefix(prefix, 10).stream()
                .map(RawMemberMatch::memberId)
                .toList();
    }

    private long member(String nickname) {
        String email = nickname + "@example.com";
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at,"
                        + " updated_at) VALUES (?, 'synthetic', ?, 'USER', 'ACTIVE', 0, ?, ?)",
                email,
                nickname,
                AT,
                AT);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
    }

    private long withdrawn(String nickname) {
        long id = member(nickname);
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", AT, id);
        return id;
    }

    private long post(long writer, LocalDateTime createdAt, LocalDateTime deletedAt) {
        jdbc.update(
                "INSERT INTO post (member_id, category, title, content, deleted_at, created_at, updated_at)"
                        + " VALUES (?, 'FREE', 't', 'c', ?, ?, ?)",
                writer,
                deletedAt,
                createdAt,
                createdAt);
        return jdbc.queryForObject("SELECT MAX(id) FROM post", Long.class);
    }

    private void like(long post, long member) {
        jdbc.update("INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", post, member, AT);
    }

    private void social(long member, String provider, String subject, LocalDateTime unlinkedAt) {
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, unlinked_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                member,
                provider,
                subject,
                unlinkedAt,
                AT,
                AT);
    }

    private long relations() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM follow", Long.class);
    }

    private String column(String name, long member) {
        return jdbc.queryForObject("SELECT " + name + " FROM member WHERE id = ?", String.class, member);
    }

    private LocalDateTime dueAt(String key) {
        return jdbc.queryForObject(
                "SELECT next_attempt_at FROM profile_image_cleanup WHERE object_key = ?", LocalDateTime.class, key);
    }
}
