package com.agrihungry.post.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostFilter;
import com.agrihungry.post.domain.PostSort;
import com.agrihungry.post.mapper.PostImageMapper.CleanupClaim;
import com.agrihungry.post.mapper.PostImageMapper.CleanupReason;
import com.agrihungry.post.mapper.PostImageMapper.ReadableImage;
import com.agrihungry.post.mapper.PostMapper.ImageRow;
import com.agrihungry.post.mapper.PostMapper.MemberLock;
import com.agrihungry.post.mapper.PostMapper.PostLink;
import com.agrihungry.post.mapper.PostMapper.PostRow;
import com.agrihungry.post.mapper.PostMapper.RawDetailRow;
import com.agrihungry.post.mapper.PostMapper.RawSummaryRow;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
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
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 게시글·이미지·좋아요·조회 기록 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며 끝나면 되돌린다. 잠금
 * 실패 예외 변환만 트랜잭션 두 개가 필요해 커밋하고 직접 지운다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class PostMapperIntegrationTest {

    private static final long UNKNOWN = 999_999;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);
    private static final PostFilter ALL = new PostFilter(null, null, null);

    @Autowired
    private PostMapper posts;

    @Autowired
    private PostImageMapper images;

    @Autowired
    private PostLikeMapper likes;

    @Autowired
    private PostViewMapper views;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private long writer;
    private long reader;

    @BeforeEach
    void setUp() {
        clean();
        writer = member("p-writer", "USER", "ACTIVE");
        reader = member("p-reader", "ADMIN", "ACTIVE");
    }

    private void clean() {
        for (String table : List.of(
                "notification",
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
                "post_image_cleanup",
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
                List.of(PostMapper.class, PostImageMapper.class, PostLikeMapper.class, PostViewMapper.class)) {
            assertThat(Arrays.stream(mapper.getDeclaredMethods())
                            .filter(method -> !method.isDefault()
                                    && !method.isSynthetic()
                                    && java.lang.reflect.Modifier.isAbstract(method.getModifiers())))
                    .extracting(Method::getName)
                    .isNotEmpty()
                    .allSatisfy(name -> assertThat(
                                    sqlSessionFactory.getConfiguration().hasStatement(mapper.getName() + "." + name))
                            .as(name)
                            .isTrue());
        }
    }

    @Test
    @DisplayName("결과 없음: Optional은 빈 값, 목록은 빈 목록, 회원 상태는 null, 빈 ID 목록은 쿼리 없이 처리")
    void noResult() {
        assertThat(posts.lockMember(UNKNOWN)).isEmpty();
        assertThat(posts.lockLivePost(UNKNOWN)).isEmpty();
        assertThat(posts.lockImages(UNKNOWN)).isEmpty();
        assertThat(posts.lockImagesById(List.of())).isEmpty();
        assertThat(posts.lockImagesById(List.of(UNKNOWN))).isEmpty();
        posts.deleteImages(List.of());
        posts.insertImages(UNKNOWN, List.of());
        assertThat(posts.count(ALL)).isZero();
        assertThat(posts.pageIds(ALL, PostSort.CREATED_AT, 10, 0)).isEmpty();
        assertThat(posts.selectSummaries(List.of(UNKNOWN))).isEmpty();
        assertThat(posts.selectDetail(UNKNOWN, null)).isEmpty();
        assertThat(posts.images(UNKNOWN)).isEmpty();
        assertThat(posts.previous(AT, UNKNOWN)).isEmpty();
        assertThat(posts.next(AT, UNKNOWN)).isEmpty();
        assertThat(images.lock(UNKNOWN)).isEmpty();
        assertThat(images.readable(UNKNOWN)).isEmpty();
        assertThat(images.lockExpiredTemporary(AT, 10)).isEmpty();
        assertThat(images.lockDueCleanup(AT, 10)).isEmpty();
        assertThat(images.isReferenced("none")).isFalse();
        assertThat(images.consumeUploadReservation("none")).isZero();
        assertThat(likes.lockMemberStatus(UNKNOWN)).isNull();
        assertThat(likes.lockLivePost(UNKNOWN)).isFalse();
        assertThat(likes.delete(UNKNOWN, UNKNOWN)).isZero();
        assertThat(likes.count(UNKNOWN)).isZero();
    }

    @Test
    @DisplayName("게시글 쓰기: 생성 키, NULL 품목, 마이크로초, 수정·삭제는 살아 있는 행만")
    void writePost() {
        assertThat(posts.lockMember(reader)).contains(new MemberLock("ADMIN", "ACTIVE"));
        long id = posts.insertPost(writer, "FREE", null, "제목'\"", "본문 #{x}", AT);
        long second = posts.insertPost(writer, "PEST", 5L, "t", "c", AT);

        assertThat(second).isGreaterThan(id);
        assertThat(posts.lockLivePost(id)).contains(new PostRow(id, writer, "FREE", null, "제목'\"", "본문 #{x}", AT));

        posts.updatePost(id, "CROP", 7L, "새 제목", "새 본문", AT.plusSeconds(1));
        assertThat(posts.lockLivePost(id)).contains(new PostRow(id, writer, "CROP", 7L, "새 제목", "새 본문", AT));
        posts.updatePost(id, "CROP", null, "새 제목", "새 본문", AT.plusSeconds(2));
        assertThat(posts.lockLivePost(id))
                .hasValueSatisfying(row -> assertThat(row.itemId()).isNull());

        posts.softDelete(id, AT.plusSeconds(3));
        assertThat(posts.lockLivePost(id)).isEmpty();
        assertThat(likes.lockLivePost(id)).isFalse();
        posts.softDelete(id, AT.plusSeconds(9));
        posts.updatePost(id, "FREE", null, "x", "x", AT.plusSeconds(9));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post WHERE id = ? AND deleted_at = ? AND title = '새 제목'",
                        Long.class,
                        id,
                        AT.plusSeconds(3)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("동적 조건: 카테고리·품목·검색어 각 분기와 조합(AND), 삭제 글 제외, count와 pageIds가 같은 조건")
    void filters() {
        long free = posts.insertPost(writer, "FREE", null, "사과", "본문", AT);
        long pest = posts.insertPost(writer, "PEST", 1L, "배", "사과 벌레", AT.plusSeconds(1));
        long crop = posts.insertPost(writer, "CROP", 2L, "감", "본문", AT.plusSeconds(2));
        long gone = posts.insertPost(writer, "PEST", 1L, "사과", "본문", AT.plusSeconds(3));
        posts.softDelete(gone, AT.plusDays(1));

        assertFiltered(ALL, crop, pest, free);
        assertFiltered(new PostFilter(PostCategory.PEST, null, null), pest);
        assertFiltered(new PostFilter(null, 2L, null), crop);
        assertFiltered(new PostFilter(null, null, "사과"), pest, free);
        assertFiltered(new PostFilter(PostCategory.PEST, 1L, "사과"), pest);
        assertFiltered(new PostFilter(PostCategory.CROP, 1L, null));
        assertFiltered(new PostFilter(null, null, "없는말"));
    }

    @Test
    @DisplayName("검색어의 %·_·!·따옴표·백슬래시는 문자 그대로 찾고 와일드카드나 SQL로 해석하지 않는다")
    void keywordSpecialCharacters() {
        long percent = posts.insertPost(writer, "FREE", null, "100% 유기농", "x", AT);
        long underscore = posts.insertPost(writer, "FREE", null, "a_b", "x", AT.plusSeconds(1));
        long bang = posts.insertPost(writer, "FREE", null, "와!", "x", AT.plusSeconds(2));
        long quote = posts.insertPost(writer, "FREE", null, "x", "it's \"ok\"", AT.plusSeconds(3));
        long slash = posts.insertPost(writer, "FREE", null, "c\\d", "x", AT.plusSeconds(4));
        posts.insertPost(writer, "FREE", null, "100 axb", "x", AT.plusSeconds(5));

        assertFiltered(new PostFilter(null, null, "%"), percent);
        assertFiltered(new PostFilter(null, null, "_"), underscore);
        assertFiltered(new PostFilter(null, null, "a_b"), underscore);
        assertFiltered(new PostFilter(null, null, "!"), bang);
        assertFiltered(new PostFilter(null, null, "it's"), quote);
        assertFiltered(new PostFilter(null, null, "\"ok\""), quote);
        assertFiltered(new PostFilter(null, null, "\\"), slash);
        assertFiltered(new PostFilter(null, null, "' OR '1'='1"));
    }

    private void assertFiltered(PostFilter filter, Long... ids) {
        assertThat(posts.pageIds(filter, PostSort.CREATED_AT, 50, 0)).containsExactly(ids);
        assertThat(posts.count(filter)).isEqualTo(ids.length);
    }

    @Test
    @DisplayName("정렬 3종: 개수 내림차순, 동률은 created_at DESC → id DESC. LIMIT·OFFSET 경계")
    void sortsAndPaging() {
        long old = posts.insertPost(writer, "FREE", null, "a", "x", AT.minusDays(1));
        long tieLow = posts.insertPost(writer, "FREE", null, "b", "x", AT);
        long tieHigh = posts.insertPost(writer, "FREE", null, "c", "x", AT);
        likes.insert(old, writer, AT);
        likes.insert(old, reader, AT);
        likes.insert(tieLow, writer, AT);
        views.recordOncePerDay(tieLow, AT.toLocalDate(), writer, null, AT);
        views.recordOncePerDay(tieLow, AT.toLocalDate(), reader, null, AT);
        views.recordOncePerDay(old, AT.toLocalDate(), writer, null, AT);

        assertThat(posts.pageIds(ALL, PostSort.CREATED_AT, 10, 0)).containsExactly(tieHigh, tieLow, old);
        assertThat(posts.pageIds(ALL, PostSort.LIKE_COUNT, 10, 0)).containsExactly(old, tieLow, tieHigh);
        assertThat(posts.pageIds(ALL, PostSort.VIEW_COUNT, 10, 0)).containsExactly(tieLow, old, tieHigh);
        jdbc.update("DELETE FROM post_like");
        jdbc.update("DELETE FROM post_daily_view");
        assertThat(posts.pageIds(ALL, PostSort.VIEW_COUNT, 10, 0))
                .as("조회 기록을 지워도 누적 조회수와 조회순은 그대로다")
                .containsExactly(tieLow, old, tieHigh);
        jdbc.update("UPDATE post SET view_count = 0");
        for (PostSort sort : PostSort.values()) {
            assertThat(posts.pageIds(ALL, sort, 10, 0)).as(sort.name()).containsExactly(tieHigh, tieLow, old);
            assertThat(posts.pageIds(ALL, sort, 1, 1)).as(sort.name()).containsExactly(tieLow);
            assertThat(posts.pageIds(ALL, sort, 2, 2)).as(sort.name()).containsExactly(old);
            assertThat(posts.pageIds(ALL, sort, 2, 3)).as(sort.name()).isEmpty();
        }
    }

    @Test
    @DisplayName("이전·다음: 같은 created_at은 id로 가르고, 자기 자신과 삭제 글은 건너뛴다")
    void previousAndNext() {
        long older = posts.insertPost(writer, "FREE", null, "older", "x", AT.minusNanos(1_000));
        long low = posts.insertPost(writer, "FREE", null, "low", "x", AT);
        long deleted = posts.insertPost(writer, "FREE", null, "deleted", "x", AT);
        long high = posts.insertPost(writer, "FREE", null, "high", "x", AT);
        posts.softDelete(deleted, AT.plusDays(1));

        assertThat(posts.previous(AT, high)).contains(new PostLink(low, "low"));
        assertThat(posts.previous(AT, low)).contains(new PostLink(older, "older"));
        assertThat(posts.previous(AT.minusNanos(1_000), older)).isEmpty();
        assertThat(posts.next(AT.minusNanos(1_000), older)).contains(new PostLink(low, "low"));
        assertThat(posts.next(AT, low)).contains(new PostLink(high, "high"));
        assertThat(posts.next(AT, high)).isEmpty();
    }

    @Test
    @DisplayName("요약·상세 원본 열: 개수 정의(삭제 댓글 제외), 최소 위치 썸네일, NULL 품목·이미지, viewer가 null이면 liked·following false")
    void summaryAndDetail() {
        long bare = posts.insertPost(writer, "FREE", null, "bare", "x", AT);
        long rich = posts.insertPost(writer, "PEST", 3L, "rich", "y", AT);
        posts.updatePost(rich, "PEST", 3L, "rich", "y", AT.plusSeconds(1));
        legacyImage(rich, 3, "third");
        long second = legacyImage(rich, 2, "second");
        likes.insert(rich, reader, AT);
        views.recordOncePerDay(rich, AT.toLocalDate(), reader, null, AT);
        comment(rich, null);
        comment(rich, null);
        comment(rich, AT);
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                reader,
                writer,
                AT,
                AT);
        jdbc.update("UPDATE member SET profile_image_url = 'u', profile_image_key = 'k' WHERE id = ?", writer);

        assertThat(posts.selectSummaries(List.of(bare, rich)))
                .containsExactlyInAnyOrder(
                        new RawSummaryRow(
                                bare,
                                "FREE",
                                null,
                                "bare",
                                "x",
                                false,
                                AT,
                                writer,
                                "ACTIVE",
                                "p-writer",
                                "u",
                                "k",
                                0,
                                0,
                                0,
                                null,
                                null,
                                null),
                        new RawSummaryRow(
                                rich,
                                "PEST",
                                3L,
                                "rich",
                                "y",
                                true,
                                AT,
                                writer,
                                "ACTIVE",
                                "p-writer",
                                "u",
                                "k",
                                1,
                                1,
                                2,
                                second,
                                "LEGACY_PUBLIC",
                                "second"));
        assertThat(posts.selectDetail(rich, reader))
                .contains(new RawDetailRow(
                        rich,
                        "PEST",
                        3L,
                        "rich",
                        "y",
                        true,
                        AT,
                        AT.plusSeconds(1),
                        writer,
                        "ACTIVE",
                        "p-writer",
                        "u",
                        "k",
                        1,
                        1,
                        2,
                        true,
                        true));
        assertThat(posts.selectDetail(rich, null)).hasValueSatisfying(row -> {
            assertThat(row.liked()).isFalse();
            assertThat(row.following()).isFalse();
        });
        posts.softDelete(rich, AT.plusDays(1));
        assertThat(posts.selectSummaries(List.of(rich))).isEmpty();
        assertThat(posts.selectDetail(rich, reader)).isEmpty();
    }

    @Test
    @DisplayName("이미지: 생성 키, nullable 열, 첨부 영향 행 수 1→0, 같은 id·값으로 다시 넣기, 위치 중복은 DuplicateKeyException")
    void imageLifecycle() {
        long post = posts.insertPost(writer, "FREE", null, "t", "c", AT);
        long temp = images.insertTemporary(writer, "post-images/a.png", "image/png", 10, AT.plusDays(1), AT);
        long other = images.insertTemporary(writer, "post-images/b.png", "image/png", 11, AT.plusDays(1), AT);
        ImageRow temporary = new ImageRow(
                temp, null, writer, "post-images/a.png", "PRIVATE", "image/png", 10, null, AT.plusDays(1), AT);

        assertThat(other).isGreaterThan(temp);
        assertThat(images.lock(temp)).contains(temporary);
        assertThat(images.readable(temp)).contains(new ReadableImage(temporary, false));
        assertThat(posts.lockImagesById(List.of(other, temp)))
                .extracting(ImageRow::id)
                .containsExactly(temp, other);

        assertThat(posts.attachImage(temp, post, 2)).isEqualTo(1);
        assertThat(posts.attachImage(temp, post, 3)).isZero();
        assertThat(posts.attachImage(UNKNOWN, post, 3)).isZero();
        long legacy = legacyImage(post, 1, "legacy");
        ImageRow attached =
                new ImageRow(temp, post, writer, "post-images/a.png", "PRIVATE", "image/png", 10, 2, null, AT);
        ImageRow legacyRow = new ImageRow(legacy, post, null, "legacy", "LEGACY_PUBLIC", null, null, 1, null, AT);
        assertThat(posts.images(post)).containsExactly(legacyRow, attached);
        assertThat(posts.lockImages(post)).containsExactly(legacyRow, attached);
        assertThat(images.readable(temp)).contains(new ReadableImage(attached, true));
        assertThat(images.readable(legacy)).contains(new ReadableImage(legacyRow, true));
        assertThat(images.isReferenced("post-images/a.png")).isTrue();

        posts.deleteImages(List.of(temp, legacy));
        assertThat(posts.images(post)).isEmpty();
        posts.insertImages(post, List.of(attached.withPosition(1), legacyRow.withPosition(2)));
        assertThat(posts.images(post)).containsExactly(attached.withPosition(1), legacyRow.withPosition(2));

        assertThatThrownBy(() -> posts.attachImage(other, post, 1)).isExactlyInstanceOf(DuplicateKeyException.class);
        posts.softDelete(post, AT.plusDays(1));
        assertThat(images.readable(temp))
                .hasValueSatisfying(row -> assertThat(row.postLive()).isFalse());
        images.deleteImage(other);
        assertThat(images.lock(other)).isEmpty();
    }

    @Test
    @DisplayName("만료 임시 업로드: 만료 시각이 지금과 같으면 포함, 만료 시각 → id 순, LIMIT")
    void expiredTemporary() {
        long exact = images.insertTemporary(writer, "k1", "image/png", 1, AT, AT);
        long tie = images.insertTemporary(writer, "k2", "image/png", 1, AT, AT);
        long earlier = images.insertTemporary(writer, "k3", "image/png", 1, AT.minusSeconds(1), AT);
        images.insertTemporary(writer, "k4", "image/png", 1, AT.plusNanos(1_000), AT);

        assertThat(images.lockExpiredTemporary(AT, 10)).extracting(ImageRow::id).containsExactly(earlier, exact, tie);
        assertThat(images.lockExpiredTemporary(AT, 2)).extracting(ImageRow::id).containsExactly(earlier, exact);
    }

    @Test
    @DisplayName("삭제 대기열: 중복 키는 더 이른 시각 유지, 예약 소비 영향 행 수, 가져가기·실패 기록(255자 절단)·삭제, 처리 순서")
    void cleanupQueue() {
        images.enqueueCleanup("k1", CleanupReason.UPLOAD_PENDING, AT.plusHours(1), AT);
        images.enqueueCleanup("k1", CleanupReason.DETACHED, AT.plusHours(2), AT);
        assertThat(dueAt("k1")).isEqualTo(AT.plusHours(1));
        images.enqueueCleanup("k1", CleanupReason.DETACHED, AT, AT);
        assertThat(dueAt("k1")).isEqualTo(AT);
        assertThat(jdbc.queryForObject("SELECT reason FROM post_image_cleanup WHERE object_key = 'k1'", String.class))
                .isEqualTo("UPLOAD_PENDING");

        images.enqueueCleanup("k2", CleanupReason.EXPIRED, AT.minusSeconds(1), AT);
        images.enqueueCleanup("k3", CleanupReason.CANCELLED, AT.plusNanos(1_000), AT);
        List<CleanupClaim> due = images.lockDueCleanup(AT, 10);
        assertThat(due).extracting(CleanupClaim::objectKey).containsExactly("k2", "k1");
        assertThat(images.lockDueCleanup(AT, 1))
                .extracting(CleanupClaim::objectKey)
                .containsExactly("k2");

        images.makeUploadReservationDue("k1", AT.minusDays(1));
        images.makeUploadReservationDue("k3", AT.minusDays(1));
        assertThat(dueAt("k1")).isEqualTo(AT.minusDays(1));
        assertThat(dueAt("k3")).isEqualTo(AT.plusNanos(1_000));

        long claimed = due.get(1).id();
        images.claimCleanup(claimed, AT.plusMinutes(5));
        images.makeUploadReservationDue("k1", AT);
        assertThat(dueAt("k1")).isEqualTo(AT.plusMinutes(5));
        assertThat(images.consumeUploadReservation("k1")).isZero();
        assertThat(images.consumeUploadReservation("k2")).isZero();
        images.recordCleanupFailure(claimed, "e".repeat(300), AT.plusHours(3));
        assertThat(jdbc.queryForObject("SELECT last_error FROM post_image_cleanup WHERE id = ?", String.class, claimed))
                .isEqualTo("e".repeat(255));
        assertThat(dueAt("k1")).isEqualTo(AT.plusHours(3));
        assertThat(images.lockDueCleanup(AT.plusHours(3), 10))
                .filteredOn(claim -> claim.id() == claimed)
                .containsExactly(new CleanupClaim(claimed, "k1", 1));
        images.deleteCleanup(claimed);

        images.enqueueCleanup("k4", CleanupReason.UPLOAD_PENDING, AT, AT);
        assertThat(images.consumeUploadReservation("k4")).isEqualTo(1);
    }

    @Test
    @DisplayName("좋아요: 중복은 DuplicateKeyException, 삭제 영향 행 수 1→0, 회원 단위 삭제, 회원 상태 문자열")
    void likes() {
        long post = posts.insertPost(writer, "FREE", null, "t", "c", AT);
        long second = posts.insertPost(writer, "FREE", null, "t", "c", AT);
        likes.insert(post, reader, AT);
        likes.insert(second, reader, AT);
        likes.insert(post, writer, AT);

        assertThat(likes.lockMemberStatus(reader)).isEqualTo("ACTIVE");
        assertThat(likes.lockLivePost(post)).isTrue();
        assertThatThrownBy(() -> likes.insert(post, reader, AT)).isExactlyInstanceOf(DuplicateKeyException.class);
        assertThat(likes.count(post)).isEqualTo(2);
        assertThat(likes.delete(post, writer)).isEqualTo(1);
        assertThat(likes.delete(post, writer)).isZero();
        likes.insert(post, writer, AT);
        likes.deleteAllByMember(reader);
        assertThat(likes.count(post)).isEqualTo(1);
        assertThat(likes.count(second)).isZero();
    }

    @Test
    @DisplayName("일별 조회: 같은 날 한 행(회원·비회원 각각), 다른 날은 새 행, 없는·삭제 글은 0행, 조회자 CHECK 위반은 무결성 예외")
    void dailyViews() {
        long post = posts.insertPost(writer, "FREE", null, "t", "c", AT);
        LocalDate day = AT.toLocalDate();
        byte[] guest = new byte[32];
        guest[0] = 1;
        guest[31] = -1;

        views.recordOncePerDay(post, day, reader, null, AT);
        views.recordOncePerDay(post, day, reader, null, AT.plusSeconds(1));
        views.recordOncePerDay(post, day, null, guest, AT);
        views.recordOncePerDay(post, day, null, guest, AT);
        views.recordOncePerDay(post, day.plusDays(1), reader, null, AT);
        views.recordOncePerDay(UNKNOWN, day, reader, null, AT);

        assertThat(viewRows()).isEqualTo(3);
        assertThat(viewCountColumn(post)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT guest_hash FROM post_daily_view WHERE member_id IS NULL", byte[].class))
                .isEqualTo(guest);
        assertThat(jdbc.queryForObject(
                        "SELECT created_at FROM post_daily_view WHERE member_id = ? AND view_date = ?",
                        LocalDateTime.class,
                        reader,
                        day))
                .isEqualTo(AT);
        // CHECK 위반(MySQL 3819)의 하위 타입은 계약이 아니다. 서비스가 잠금 실패만 삼키므로 무결성 계열인지와 잠금 계열이 아닌지만 본다.
        assertThatThrownBy(() -> views.recordOncePerDay(post, day, null, null, AT))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .isNotInstanceOf(PessimisticLockingFailureException.class);
        posts.softDelete(post, AT.plusDays(1));
        views.recordOncePerDay(post, day.plusDays(2), reader, null, AT);
        assertThat(viewRows()).isEqualTo(3);
        assertThat(viewCountColumn(post)).isEqualTo(3);
    }

    @Test
    @DisplayName("트랜잭션: 같은 트랜잭션의 커밋 전 쓰기를 보고, 반복 조회가 이전 결과를 재사용하지 않는다")
    void noStaleCache() {
        long post = posts.insertPost(writer, "FREE", null, "t", "c", AT);
        assertThat(likes.count(post)).isZero();
        jdbc.update("INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", post, reader, AT);
        assertThat(likes.count(post)).isEqualTo(1);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("잠금 대기 초과는 MyBatis를 거쳐도 PessimisticLockingFailureException이다(조회 기록이 삼키는 타입)")
    void lockFailureTranslation() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        try {
            long post = posts.insertPost(writer, "FREE", null, "t", "c", AT);
            tx.executeWithoutResult(status -> {
                assertThat(posts.lockLivePost(post)).isPresent();
                CompletableFuture<Void> blocked = CompletableFuture.runAsync(() -> tx.executeWithoutResult(inner -> {
                    Integer before = jdbc.queryForObject("SELECT @@innodb_lock_wait_timeout", Integer.class);
                    jdbc.execute("SET SESSION innodb_lock_wait_timeout = 1");
                    try {
                        views.recordOncePerDay(post, AT.toLocalDate(), reader, null, AT);
                    } finally {
                        jdbc.execute("SET SESSION innodb_lock_wait_timeout = " + before);
                    }
                }));
                assertThatThrownBy(() -> blocked.get(30, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(PessimisticLockingFailureException.class);
            });
        } finally {
            clean();
        }
    }

    private long viewCountColumn(long postId) {
        return jdbc.queryForObject("SELECT view_count FROM post WHERE id = ?", Long.class, postId);
    }

    private long viewRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view", Long.class);
    }

    private LocalDateTime dueAt(String key) {
        return jdbc.queryForObject(
                "SELECT next_attempt_at FROM post_image_cleanup WHERE object_key = ?", LocalDateTime.class, key);
    }

    private long member(String nickname, String role, String status) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at,"
                        + " updated_at) VALUES (?, 'synthetic', ?, ?, ?, 0, ?, ?)",
                nickname + "@example.com",
                nickname,
                role,
                status,
                AT,
                AT);
        return jdbc.queryForObject("SELECT id FROM member WHERE nickname = ?", Long.class, nickname);
    }

    private long legacyImage(long post, int position, String key) {
        jdbc.update(
                "INSERT INTO post_image (post_id, object_key, position, created_at) VALUES (?, ?, ?, ?)",
                post,
                key,
                position,
                AT);
        return jdbc.queryForObject("SELECT id FROM post_image WHERE object_key = ?", Long.class, key);
    }

    private void comment(long post, LocalDateTime deletedAt) {
        jdbc.update(
                "INSERT INTO comment (post_id, member_id, content, deleted_at, created_at, updated_at)"
                        + " VALUES (?, ?, 'c', ?, ?, ?)",
                post,
                writer,
                deletedAt,
                AT,
                AT);
    }
}
