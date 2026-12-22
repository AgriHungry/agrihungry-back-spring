package com.agrihungry.comment.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.comment.mapper.CommentMapper;
import com.agrihungry.comment.mapper.CommentMapper.RawCommentRow;
import com.agrihungry.comment.repository.CommentReader.CommentRow;
import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.post.config.CommunityProperties;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link CommentReader}의 원본 열 → 응답용 행 변환(DB 없음). 앱 전달을 켜서 key와 저장 URL 중 어느 쪽을 쓰는지 구별한다. */
class CommentReaderTest {

    private static final String API = "https://api.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final String KEY = "profile-images/7/" + FILE;
    private static final String APP_URL = API + "/api/v1/profile-images/7/" + FILE;
    private static final String STORED = "https://social.example.test/me.png";
    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 1, 9, 0, 0, 1_000);

    private final CommentMapper mapper = mock(CommentMapper.class);
    private final CommentReader reader = new CommentReader(
            mapper, new ProfileImageUrls(new ImageDeliveryProperties(API), new CommunityProperties(List.of(), null)));

    @Test
    @DisplayName("작성자 이미지: key만 있으면 앱 URL, URL만 있으면 저장 URL, 둘 다 없으면 null (목록·단건 동일)")
    void authorImage() {
        assertRow(KEY, null, APP_URL);
        assertRow(null, STORED, STORED);
        assertRow(null, null, null);
    }

    private void assertRow(String key, String stored, String expected) {
        RawCommentRow raw =
                new RawCommentRow(1, 7, "ACTIVE", "닉", stored, key, "본문", true, CREATED, CREATED.plusSeconds(1));
        when(mapper.selectPage(3, 20, 40)).thenReturn(List.of(raw));
        when(mapper.selectById(1)).thenReturn(Optional.of(raw));
        CommentRow row = new CommentRow(1, 7, "ACTIVE", "닉", expected, "본문", true, CREATED, CREATED.plusSeconds(1));

        assertThat(reader.page(3, 20, 40)).containsExactly(row);
        assertThat(reader.find(1)).contains(row);
    }

    @Test
    @DisplayName("행이 없으면 빈 목록·빈 값")
    void empty() {
        when(mapper.selectPage(3, 20, 0)).thenReturn(List.of());
        when(mapper.selectById(1)).thenReturn(Optional.empty());

        assertThat(reader.page(3, 20, 0)).isEmpty();
        assertThat(reader.find(1)).isEmpty();
    }
}
