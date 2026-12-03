package com.agrihungry.global.response;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class PaginationTest {

    @Test
    @DisplayName("PageParams는 생략 값을 page=1, size=20으로 채우고 0부터 Pageable로 변환한다")
    void pageParams_defaults_toZeroBasedPageable() {
        PageParams params = new PageParams(null, null);

        Pageable pageable = params.toPageable(Sort.by("createdAt").descending());

        assertThat(params.page()).isEqualTo(1);
        assertThat(params.size()).isEqualTo(20);
        assertThat(pageable.getPageNumber()).isZero();
        assertThat(pageable.getPageSize()).isEqualTo(20);
        assertThat(pageable.getSort().getOrderFor("createdAt")).isNotNull();
    }

    @Test
    @DisplayName("PageResponse는 Spring Data 0부터 페이지를 1부터로 변환한다")
    void pageResponse_from_convertsToOneBased() {
        var page = new PageImpl<>(List.of("a", "b"), PageRequest.of(1, 2), 5);

        PageResponse<String> response = PageResponse.from(page, String::toUpperCase);

        assertThat(response.page()).isEqualTo(2);
        assertThat(response.size()).isEqualTo(2);
        assertThat(response.totalElements()).isEqualTo(5);
        assertThat(response.totalPages()).isEqualTo(3);
        assertThat(response.content()).containsExactly("A", "B");
    }

    @Test
    @DisplayName("커서는 인코딩 후 같은 목록·대상으로 디코딩하면 원래 위치를 돌려준다")
    void cursorCodec_roundTrip() {
        Cursor cursor = new Cursor(Instant.parse("2026-11-20T06:01:00.123456Z"), 900L);

        String token = CursorCodec.encode("followers", "12", cursor);

        assertThat(token).doesNotContain("followers", "|", "=");
        assertThat(CursorCodec.decode(token, "followers", "12")).isEqualTo(cursor);
    }

    @Test
    @DisplayName("빈 커서는 첫 페이지로 보고 null을 돌려준다")
    void cursorCodec_blank_isFirstPage() {
        assertThat(CursorCodec.decode(null, "followers", "12")).isNull();
        assertThat(CursorCodec.decode(" ", "followers", "12")).isNull();
        assertThat(new CursorParams("", null).isFirstPage()).isTrue();
    }

    @Test
    @DisplayName("다른 목록·다른 대상·잘못된 형식의 커서는 INVALID_CURSOR이다")
    void cursorCodec_mismatch_invalidCursor() {
        String token = CursorCodec.encode("followers", "12", new Cursor(Instant.EPOCH.plusSeconds(1), 1L));
        String garbage =
                Base64.getUrlEncoder().encodeToString("v1|followers|12|x|0|1".getBytes(StandardCharsets.UTF_8));

        for (Runnable decode : List.<Runnable>of(
                () -> CursorCodec.decode(token, "followings", "12"),
                () -> CursorCodec.decode(token, "followers", "13"),
                () -> CursorCodec.decode("%%%", "followers", "12"),
                () -> CursorCodec.decode(garbage, "followers", "12"))) {
            assertThatThrownBy(decode::run)
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_CURSOR);
        }
    }

    @Test
    @DisplayName("시각 덧셈이 넘치는 커서도 INVALID_CURSOR이다")
    void cursorCodec_instantOverflow_invalidCursor() {
        String raw = "v1|followers|12|" + Long.MAX_VALUE + "|1000000000|1";
        String token = Base64.getUrlEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> CursorCodec.decode(token, "followers", "12"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_CURSOR);
    }

    @Test
    @DisplayName("CursorResponse는 size+1개 조회 결과에서 초과분이 있을 때만 nextCursor를 만든다")
    void cursorResponse_of_detectsNextPage() {
        List<Long> fetched = List.of(10L, 9L, 8L);

        CursorResponse<Long> hasNext =
                CursorResponse.of(fetched, 2, "notifications", null, id -> new Cursor(Instant.ofEpochSecond(id), id));
        CursorResponse<Long> last =
                CursorResponse.of(fetched, 3, "notifications", null, id -> new Cursor(Instant.ofEpochSecond(id), id));

        assertThat(hasNext.content()).containsExactly(10L, 9L);
        assertThat(CursorCodec.decode(hasNext.nextCursor(), "notifications", null)
                        .id())
                .isEqualTo(9L);
        assertThat(last.content()).containsExactly(10L, 9L, 8L);
        assertThat(last.nextCursor()).isNull();
    }
}
