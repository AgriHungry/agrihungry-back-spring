package com.agrihungry.member.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.image.config.ImageDeliveryProperties;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.FollowMapper.Direction;
import com.agrihungry.member.mapper.FollowMapper.RawMemberRow;
import com.agrihungry.member.mapper.MemberSearchMapper;
import com.agrihungry.member.mapper.MemberSearchMapper.RawMemberMatch;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.RawProfileRow;
import com.agrihungry.member.repository.FollowReader.MemberRow;
import com.agrihungry.member.repository.MemberSearchReader.MemberMatch;
import com.agrihungry.member.repository.ProfileReader.ProfileRow;
import com.agrihungry.post.config.CommunityProperties;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 회원 도메인 {@code …Reader}의 원본 열 → 계약 행 변환(DB 없음). 앱 전달을 켜서 key와 저장 URL 중 어느 쪽을 쓰는지 구별한다. */
class MemberReaderTest {

    private static final String API = "https://api.example.test";
    private static final String FILE = "0f8fad5b-d9cb-469f-a165-70867728950e.png";
    private static final String KEY = "profile-images/7/" + FILE;
    private static final String APP_URL = API + "/api/v1/profile-images/7/" + FILE;
    private static final String STORED = "https://social.example.test/me.png";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 9, 0, 0, 1_000);

    private final ProfileImageUrls urls =
            new ProfileImageUrls(new ImageDeliveryProperties(API), new CommunityProperties(List.of(), null));
    private final FollowMapper follows = mock(FollowMapper.class);
    private final ProfileMapper profiles = mock(ProfileMapper.class);
    private final MemberSearchMapper search = mock(MemberSearchMapper.class);

    @Test
    @DisplayName("회원 이미지: key만 있으면 앱 URL, URL만 있으면 저장 URL, 둘 다 없으면 null (목록·프로필·검색 동일)")
    void memberImage() {
        assertRows(KEY, null, APP_URL);
        assertRows(null, STORED, STORED);
        assertRows(null, null, null);
    }

    @Test
    @DisplayName("행이 없으면 빈 목록·빈 값")
    void empty() {
        when(follows.selectPage(Direction.FOLLOWERS, 3, null, null, null, 21)).thenReturn(List.of());
        when(profiles.selectProfile(3, null)).thenReturn(Optional.empty());
        when(search.selectActiveByNicknamePrefix("a", 10)).thenReturn(List.of());

        assertThat(new FollowReader(follows, urls).page(Direction.FOLLOWERS, 3, null, null, null, 21))
                .isEmpty();
        assertThat(new ProfileReader(profiles, urls).profile(3, null)).isEmpty();
        assertThat(new MemberSearchReader(search, urls).searchActiveByNicknamePrefix("a", 10))
                .isEmpty();
    }

    private void assertRows(String key, String stored, String expected) {
        when(follows.selectPage(Direction.FOLLOWINGS, 3, 4L, AT, 9L, 21))
                .thenReturn(List.of(new RawMemberRow(1, AT, 7, "닉", "소개", stored, key, true)));
        when(profiles.selectProfile(7, 4L))
                .thenReturn(Optional.of(new RawProfileRow(
                        7, "a@example.com", "닉", "소개", stored, key, "USER", "ACTIVE", true, AT, 1, 2, 3, 4, true)));
        when(search.selectActiveByNicknamePrefix("닉", 10)).thenReturn(List.of(new RawMemberMatch(7, "닉", stored, key)));

        assertThat(new FollowReader(follows, urls).page(Direction.FOLLOWINGS, 3, 4L, AT, 9L, 21))
                .containsExactly(new MemberRow(1, AT, 7, "닉", "소개", expected, true));
        assertThat(new ProfileReader(profiles, urls).profile(7, 4L))
                .contains(new ProfileRow(
                        7, "a@example.com", "닉", "소개", expected, "USER", "ACTIVE", true, AT, 1, 2, 3, 4, true));
        assertThat(new MemberSearchReader(search, urls).searchActiveByNicknamePrefix("닉", 10))
                .containsExactly(new MemberMatch(7, "닉", expected));
    }
}
