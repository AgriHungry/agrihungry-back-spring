package com.agrihungry.post.view;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.post.mapper.PostViewMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SCRUM-64 독립 교차 검증(Docker 불필요). {@link PostViewService}가 KST 날짜를 앱 시계로 계산하는지를 JVM·시계 시간대가 KST가 아닌 조건에서 확인한다.
 *
 * <p>통합 테스트의 {@code MutableClock}은 {@code withZone}을 무시하고 항상 KST를 돌려주므로, {@code clock.withZone(KST)} 변환이 빠지거나 바뀌어도 통합
 * 테스트로는 드러나지 않는다. 여기서는 UTC·LA 시계의 KST 자정 경계(UTC 15:00)를 마이크로초 단위로 직접 검사한다.
 */
class PostViewKstBoundaryTest {

    private static final long POST_ID = 7L;
    private static final long MEMBER_ID = 11L;

    /** 저장소 호출 인자를 기록하는 가짜. DB 없이 서비스의 날짜·식별자 계산만 본다. */
    private static final class RecordingRepository implements PostViewMapper {
        final List<Object[]> calls = new ArrayList<>();
        RuntimeException failure;

        @Override
        public void recordOncePerDay(
                long postId, LocalDate viewDate, Long memberId, byte[] guestHash, LocalDateTime now) {
            calls.add(new Object[] {postId, viewDate, memberId, guestHash, now});
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public Long lockLivePost(long postId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertView(long postId, LocalDate viewDate, Long memberId, byte[] guestHash, LocalDateTime now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void incrementViewCount(long postId) {
            throw new UnsupportedOperationException();
        }
    }

    private static PostViewService service(PostViewMapper repository, Clock clock) {
        return new PostViewService(repository, clock, new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private static Object[] memberViewAt(Instant instant, ZoneId clockZone) {
        RecordingRepository repository = new RecordingRepository();
        service(repository, Clock.fixed(instant, clockZone)).recordMemberView(POST_ID, MEMBER_ID);
        assertThat(repository.calls).hasSize(1);
        return repository.calls.get(0);
    }

    @Test
    @DisplayName("KST 자정 직전(UTC 14:59:59.999999)은 그날, 자정(UTC 15:00)은 다음 날로 기록한다")
    void memberView_kstMidnightBoundaryWithUtcClock_splitsDays() {
        Object[] before = memberViewAt(Instant.parse("2026-12-02T14:59:59.999999Z"), ZoneOffset.UTC);
        Object[] at = memberViewAt(Instant.parse("2026-12-02T15:00:00Z"), ZoneOffset.UTC);

        assertThat(before[1]).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(before[4]).isEqualTo(LocalDateTime.of(2026, 12, 2, 23, 59, 59, 999_999_000));
        assertThat(at[1]).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(at[4]).isEqualTo(LocalDateTime.of(2026, 12, 3, 0, 0));
    }

    @Test
    @DisplayName("UTC 날짜가 바뀌어도(UTC 00:00 = KST 09:00) KST 날짜는 그대로다")
    void memberView_utcMidnight_keepsKstDate() {
        Object[] beforeUtcMidnight = memberViewAt(Instant.parse("2026-12-02T23:59:59Z"), ZoneOffset.UTC);
        Object[] afterUtcMidnight = memberViewAt(Instant.parse("2026-12-03T00:00:01Z"), ZoneOffset.UTC);

        assertThat(beforeUtcMidnight[1]).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(afterUtcMidnight[1]).isEqualTo(LocalDate.of(2026, 12, 3));
    }

    @Test
    @DisplayName("시계 시간대와 무관하게 같은 순간은 같은 KST 날짜다")
    void memberView_clockZoneIndependent() {
        Instant instant = Instant.parse("2026-12-02T15:00:00Z");
        Object[] utc = memberViewAt(instant, ZoneOffset.UTC);
        Object[] la = memberViewAt(instant, ZoneId.of("America/Los_Angeles"));
        Object[] kst = memberViewAt(instant, ZoneId.of("Asia/Seoul"));

        assertThat(la[1]).isEqualTo(utc[1]).isEqualTo(kst[1]).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(la[4]).isEqualTo(utc[4]).isEqualTo(kst[4]);
    }

    @Test
    @DisplayName("나노초는 버림으로 잘라 자정 직전 조회가 다음 날로 넘어가지 않는다")
    void memberView_subMicroNanosTruncatedNotRounded() {
        Object[] call = memberViewAt(Instant.parse("2026-12-02T14:59:59.999999999Z"), ZoneOffset.UTC);

        assertThat(call[1]).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(call[4]).isEqualTo(LocalDateTime.of(2026, 12, 2, 23, 59, 59, 999_999_000));
    }

    @Test
    @DisplayName("회원 기록은 member_id만, 비회원 기록은 정규화 식별자의 SHA-256 32바이트만 넘긴다")
    void record_viewerColumnsAreMutuallyExclusive() throws Exception {
        RecordingRepository repository = new RecordingRepository();
        PostViewService service =
                service(repository, Clock.fixed(Instant.parse("2026-12-02T03:00:00Z"), ZoneOffset.UTC));
        String guestId = UUID.randomUUID().toString();

        service.recordMemberView(POST_ID, MEMBER_ID);
        service.recordGuestView(POST_ID, guestId);

        Object[] member = repository.calls.get(0);
        assertThat(member[2]).isEqualTo(MEMBER_ID);
        assertThat(member[3]).isNull();
        Object[] guest = repository.calls.get(1);
        assertThat(guest[2]).isNull();
        assertThat((byte[]) guest[3])
                .hasSize(32)
                .isEqualTo(MessageDigest.getInstance("SHA-256").digest(guestId.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("잠금 충돌(교착·잠금 대기 실패)은 기록만 건너뛰고, 그 밖의 DB 오류는 그대로 전파한다")
    void record_onlyLockingFailuresAreSwallowed() {
        RecordingRepository repository = new RecordingRepository();
        PostViewService service = service(repository, Clock.systemUTC());

        repository.failure = new PessimisticLockingFailureException("deadlock");
        service.recordMemberView(POST_ID, MEMBER_ID);
        repository.failure = new CannotAcquireLockException("lock wait timeout");
        service.recordGuestView(POST_ID, UUID.randomUUID().toString());

        repository.failure = new DataIntegrityViolationException("check constraint");
        assertThatThrownBy(() -> service.recordMemberView(POST_ID, MEMBER_ID))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------------------------------------------------------------- 비회원 쿠키 식별자

    private static GuestViewCookie cookie(boolean secure) {
        return new GuestViewCookie(
                new AuthProperties(null, null, new AuthProperties.Cookie("refresh_token", secure), List.of()));
    }

    @Test
    @DisplayName("비회원 쿠키: 대소문자만 다른 값은 같은 식별자(같은 해시)이고 여러 쿠키 중 첫 번째 유효 값을 쓴다")
    void guestCookie_normalizesAndPicksFirstValid() {
        String id = UUID.randomUUID().toString();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(
                new Cookie(GuestViewCookie.NAME, "not-a-uuid"),
                new Cookie(GuestViewCookie.NAME, id.toUpperCase()),
                new Cookie(GuestViewCookie.NAME, UUID.randomUUID().toString()));

        assertThat(cookie(false).read(request)).contains(id);
        assertThat(GuestViewCookie.hash(id)).isEqualTo(GuestViewCookie.hash(id.toLowerCase()));
    }

    @Test
    @DisplayName("비회원 쿠키: UUID v4가 아니면(v1·nil·공백 포함) 무시해 새 식별자를 받게 한다")
    void guestCookie_rejectsNonV4() {
        for (String bad : List.of(
                "6ba7b810-9dad-11d1-80b4-00c04fd430c8",
                "00000000-0000-0000-0000-000000000000",
                " " + UUID.randomUUID(),
                UUID.randomUUID() + "\n")) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setCookies(new Cookie(GuestViewCookie.NAME, bad));
            assertThat(cookie(false).read(request)).as(bad).isEmpty();
        }
    }

    @Test
    @DisplayName("비회원 쿠키: 수명 24시간·HttpOnly·SameSite=Lax·Path=/api/v1/posts이고 Secure는 refresh 쿠키 설정을 따른다")
    void guestCookie_attributes() {
        String id = cookie(false).newId();
        assertThat(UUID.fromString(id).version()).isEqualTo(4);
        String insecure = cookie(false).issue(id).toString();
        String secure = cookie(true).issue(id).toString();

        assertThat(insecure)
                .contains("Max-Age=86400", "Path=/api/v1/posts", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Secure");
        assertThat(secure).contains("Secure");
    }
}
