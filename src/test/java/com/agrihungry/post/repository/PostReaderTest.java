package com.agrihungry.post.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.post.config.CommunityProperties;
import com.agrihungry.post.mapper.PostMapper;
import com.agrihungry.post.mapper.PostMapper.RawDetailRow;
import com.agrihungry.post.mapper.PostMapper.RawSummaryRow;
import com.agrihungry.post.mapper.PostMapper.ThumbnailRow;
import com.agrihungry.post.repository.PostReader.AuthorRow;
import com.agrihungry.post.repository.PostReader.DetailRow;
import com.agrihungry.post.repository.PostReader.SummaryRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link PostReader}의 원본 열 → 응답용 행 변환(DB 없음). 앱 전달을 켜서 key와 저장 URL 중 어느 쪽을 쓰는지 구별한다. */
class PostReaderTest {

    private static final String API = "https://api.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final String KEY = "profile-images/7/" + FILE;
    private static final String APP_URL = API + "/api/v1/profile-images/7/" + FILE;
    private static final String STORED = "https://social.example.test/me.png";
    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 1, 9, 0, 0, 1_000);

    private final PostMapper mapper = mock(PostMapper.class);
    private final PostReader reader = new PostReader(
            mapper, new ProfileImageUrls(new ImageDeliveryProperties(API), new CommunityProperties(List.of(), null)));

    @Test
    @DisplayName("작성자 이미지: key만 있으면 앱 URL, URL만 있으면 저장 URL, 둘 다 없으면 null (요약·상세 동일)")
    void authorImage() {
        assertAuthorImage(KEY, null, APP_URL);
        assertAuthorImage(null, STORED, STORED);
        assertAuthorImage(null, null, null);
    }

    private void assertAuthorImage(String key, String stored, String expected) {
        when(mapper.selectSummaries(List.of(1L))).thenReturn(List.of(summary(key, stored, null)));
        when(mapper.selectDetail(1L, null)).thenReturn(Optional.of(detail(key, stored)));

        assertThat(reader.summaries(List.of(1L)))
                .extracting(row -> row.author().profileImageUrl())
                .containsExactly(expected);
        assertThat(reader.detail(1L, null).orElseThrow().author().profileImageUrl())
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("요약·상세의 모든 열이 제자리에 옮겨지고, 썸네일 ID가 없으면 썸네일은 null이다")
    void copiesColumns() {
        when(mapper.selectSummaries(List.of(1L))).thenReturn(List.of(summary(null, STORED, 30L)));
        when(mapper.selectDetail(1L, 9L)).thenReturn(Optional.of(detail(null, STORED)));
        AuthorRow author = new AuthorRow(7, "ACTIVE", "닉", STORED);

        assertThat(reader.summaries(List.of(1L)))
                .containsExactly(new SummaryRow(
                        1,
                        "FREE",
                        5L,
                        "제목",
                        "본문",
                        true,
                        CREATED,
                        author,
                        2,
                        3,
                        4,
                        new ThumbnailRow(30, "PRIVATE", "post-images/a.png")));
        assertThat(reader.detail(1L, 9L))
                .contains(new DetailRow(
                        1, "FREE", 5L, "제목", "본문", true, CREATED, CREATED.plusDays(1), author, 2, 3, 4, true, false));

        when(mapper.selectSummaries(List.of(1L))).thenReturn(List.of(summary(null, STORED, null)));
        assertThat(reader.summaries(List.of(1L)))
                .extracting(SummaryRow::thumbnail)
                .containsOnlyNulls();
    }

    @Test
    @DisplayName("ID가 없으면 쿼리하지 않고 빈 목록, 상세가 없으면 빈 값")
    void empty() {
        assertThat(reader.summaries(List.of())).isEmpty();
        verifyNoInteractions(mapper);
        when(mapper.selectDetail(1L, null)).thenReturn(Optional.empty());
        assertThat(reader.detail(1L, null)).isEmpty();
    }

    private static RawSummaryRow summary(String key, String stored, Long thumbnailId) {
        return new RawSummaryRow(
                1,
                "FREE",
                5L,
                "제목",
                "본문",
                true,
                CREATED,
                7,
                "ACTIVE",
                "닉",
                stored,
                key,
                2,
                3,
                4,
                thumbnailId,
                thumbnailId == null ? null : "PRIVATE",
                thumbnailId == null ? null : "post-images/a.png");
    }

    private static RawDetailRow detail(String key, String stored) {
        return new RawDetailRow(
                1,
                "FREE",
                5L,
                "제목",
                "본문",
                true,
                CREATED,
                CREATED.plusDays(1),
                7,
                "ACTIVE",
                "닉",
                stored,
                key,
                2,
                3,
                4,
                true,
                false);
    }
}
