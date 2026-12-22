package com.agrihungry.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.RawNotificationRow;
import com.agrihungry.notification.repository.NotificationReader.NotificationRow;
import com.agrihungry.post.config.CommunityProperties;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link NotificationReader}의 원본 열 → 계약 행 변환(DB 없음). 앱 전달을 켜서 key와 저장 URL 중 어느 쪽을 쓰는지 구별한다. */
class NotificationReaderTest {

    private static final String API = "https://api.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final String KEY = "profile-images/7/" + FILE;
    private static final String APP_URL = API + "/api/v1/profile-images/7/" + FILE;
    private static final String STORED = "https://social.example.test/me.png";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 9, 0, 0, 1_000);

    private final NotificationMapper mapper = mock(NotificationMapper.class);
    private final NotificationReader reader = new NotificationReader(
            mapper, new ProfileImageUrls(new ImageDeliveryProperties(API), new CommunityProperties(List.of(), null)));

    @Test
    @DisplayName("actor 이미지: key만 있으면 앱 URL, URL만 있으면 저장 URL, 둘 다 없으면 null (목록·단건 동일, 나머지 열은 그대로)")
    void actorImage() {
        assertRows(KEY, null, APP_URL);
        assertRows(null, STORED, STORED);
        assertRows(null, null, null);
    }

    @Test
    @DisplayName("행이 없으면 빈 목록·빈 값")
    void empty() {
        when(mapper.selectPage(3, null, null, 21)).thenReturn(List.of());
        when(mapper.selectOwned(3, 4)).thenReturn(Optional.empty());

        assertThat(reader.page(3, null, null, 21)).isEmpty();
        assertThat(reader.findOwned(3, 4)).isEmpty();
    }

    private void assertRows(String key, String storedUrl, String expectedUrl) {
        RawNotificationRow raw = new RawNotificationRow(
                1, "MENTION", 7, "ACTIVE", "초보농부", storedUrl, key, 10L, 20L, true, false, null, AT);
        NotificationRow expected = new NotificationRow(
                1, NotificationType.MENTION, 7, "ACTIVE", "초보농부", expectedUrl, 10L, 20L, true, false, null, AT);
        when(mapper.selectPage(3, AT, 9L, 21)).thenReturn(List.of(raw));
        when(mapper.selectOwned(3, 1)).thenReturn(Optional.of(raw));

        assertThat(reader.page(3, AT, 9L, 21)).containsExactly(expected);
        assertThat(reader.findOwned(3, 1)).contains(expected);
    }
}
