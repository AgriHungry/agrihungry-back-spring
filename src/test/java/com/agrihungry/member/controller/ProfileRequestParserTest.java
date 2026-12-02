package com.agrihungry.member.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.member.service.ProfileService.ProfileUpdate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * SCRUM-36 인수 검토: M-2 본문 해석의 Docker 없는 단위 검증. 생략과 {@code null}의 구분(API v2 "생략한 값 유지")을 고정한다.
 *
 * <p>{@code bio}의 허용 문자·최대 길이는 15 D13 <b>세부 조건 미정</b>이다. 아래 255 코드포인트·NUL·짝 없는 서로게이트 판정은 현재 구현(저장 컬럼 상한 가안)을
 * 기록할 뿐 확정 정책이 아니며, D13이 정해지면 이 테스트를 함께 바꾼다.
 */
class ProfileRequestParserTest {

    @Test
    @DisplayName("빈 본문은 아무것도 바꾸지 않는다(닉네임 null, bio 미포함)")
    void emptyBody_changesNothing() {
        ProfileUpdate update = ProfileRequestParser.patch(Map.of());
        assertThat(update.nickname()).isNull();
        assertThat(update.bioPresent()).isFalse();
    }

    @Test
    @DisplayName("bio 생략과 bio:null을 구분한다. null은 지우기(가안)")
    void bioOmittedVersusNull() {
        Map<String, Object> clear = new HashMap<>();
        clear.put("bio", null);
        ProfileUpdate cleared = ProfileRequestParser.patch(clear);
        assertThat(cleared.bioPresent()).isTrue();
        assertThat(cleared.bio()).isNull();

        ProfileUpdate nicknameOnly = ProfileRequestParser.patch(Map.of("nickname", "새닉네임1"));
        assertThat(nicknameOnly.nickname()).isEqualTo("새닉네임1");
        assertThat(nicknameOnly.bioPresent()).isFalse();
    }

    @Test
    @DisplayName("nickname:null은 지우기가 아니라 400(닉네임은 필수 값)")
    void nicknameNull_rejected() {
        Map<String, Object> body = new HashMap<>();
        body.put("nickname", null);
        assertThatThrownBy(() -> ProfileRequestParser.patch(body)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("알 수 없는 키(email·role·memberId 등 본인 전용·권한 필드)는 무시되어 수정 대상이 될 수 없다")
    void unknownKeys_ignored() {
        ProfileUpdate update = ProfileRequestParser.patch(
                Map.of("email", "evil@example.com", "role", "ADMIN", "memberId", 1, "postCount", 999));
        assertThat(update.nickname()).isNull();
        assertThat(update.bioPresent()).isFalse();
    }

    @Test
    @DisplayName("bio 가안 상한: 255 코드포인트(4바이트 문자 포함)는 허용, 256은 400")
    void bioStorageLimit_provisional() {
        assertThat(ProfileRequestParser.patch(Map.of("bio", "🌱".repeat(255))).bio())
                .hasSize(510);
        assertThatThrownBy(() -> ProfileRequestParser.patch(Map.of("bio", "a".repeat(256))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("bio 가안: 짝 없는 서로게이트·NUL은 400, 빈 문자열·줄바꿈은 정규화 없이 그대로 둔다(D13 미정)")
    void bioUnstorableCharacters_provisional() {
        assertThatThrownBy(() -> ProfileRequestParser.patch(Map.of("bio", "a\uD800b")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> ProfileRequestParser.patch(Map.of("bio", "a\u0000b")))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(ProfileRequestParser.patch(Map.of("bio", "")).bio()).isEmpty();
        assertThat(ProfileRequestParser.patch(Map.of("bio", "a\r\nb")).bio()).isEqualTo("a\r\nb");
    }

    @Test
    @DisplayName("두 필드 모두 오류면 둘 다 보고한다")
    void bothInvalid_reportsBoth() {
        assertThatThrownBy(() -> ProfileRequestParser.patch(Map.of("nickname", "a", "bio", 42)))
                .isInstanceOfSatisfying(
                        InvalidRequestException.class,
                        e -> assertThat(e.getErrors())
                                .extracting("field")
                                .containsExactlyInAnyOrder("nickname", "bio"));
    }
}
