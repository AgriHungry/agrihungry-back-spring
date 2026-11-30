package com.agrihungry.post.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.PostPatchCommand;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PostRequestParserTest {

    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    @Test
    @DisplayName("CR·CRLF는 LF로 바꾸고 앞뒤 공백은 보존하며 길이는 코드포인트로 센다")
    void create_normalizesBeforeValidating() {
        String title = "😀".repeat(100);
        PostCreateCommand command = PostRequestParser.create(
                body("category", "CROP", "title", title, "content", " a\r\nb\rc ", "itemId", 5, "imageIds", List.of()));

        assertThat(command.category()).isEqualTo(PostCategory.CROP);
        assertThat(command.title()).isEqualTo(title);
        assertThat(command.content()).isEqualTo(" a\nb\nc ");
        assertThat(command.itemId()).isEqualTo(5L);
        assertThat(command.imageIds()).isEmpty();
    }

    @Test
    @DisplayName("CRLF 두 글자가 한 글자로 줄어든 뒤 길이를 검사한다(5000자 경계)")
    void create_lengthCountedAfterNewlineNormalization() {
        String content = "a\r\n".repeat(2500); // 원문 7500자, 정규화 후 5000자
        assertThat(PostRequestParser.create(body("category", "FREE", "title", "t", "content", content))
                        .content())
                .hasSize(5000);
        assertThatThrownBy(() ->
                        PostRequestParser.create(body("category", "FREE", "title", "t", "content", content + "a")))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("PATCH는 생략과 null을 구분한다")
    void patch_presence() {
        PostPatchCommand omitted = PostRequestParser.patch(body());
        assertThat(omitted.itemIdPresent()).isFalse();
        assertThat(omitted.imageIds()).isNull();
        assertThat(omitted.title()).isNull();

        PostPatchCommand cleared = PostRequestParser.patch(body("itemId", null, "imageIds", List.of()));
        assertThat(cleared.itemIdPresent()).isTrue();
        assertThat(cleared.itemId()).isNull();
        assertThat(cleared.imageIds()).isEmpty();

        for (String field : List.of("title", "content", "category", "imageIds")) {
            assertThatThrownBy(() -> PostRequestParser.patch(body(field, null)))
                    .as(field)
                    .isInstanceOf(InvalidRequestException.class);
        }
    }

    @Test
    @DisplayName("ID는 양의 JSON 정수만 받고 imageIds는 최대 5개·중복 불가다")
    void ids() {
        for (Object bad : List.of(0, -1, "1", 1.5, true, List.of(1), Map.of())) {
            assertThatThrownBy(() -> PostRequestParser.patch(body("itemId", bad)))
                    .as(String.valueOf(bad))
                    .isInstanceOf(InvalidRequestException.class);
        }
        assertThat(PostRequestParser.patch(body("imageIds", List.of(3L, 1, 2, 5, 4)))
                        .imageIds())
                .containsExactly(3L, 1L, 2L, 5L, 4L);
        for (List<?> bad : List.of(List.of(1, 1), List.of(1, 2, 3, 4, 5, 6), List.of(0), List.of("1"))) {
            assertThatThrownBy(() -> PostRequestParser.patch(body("imageIds", bad)))
                    .isInstanceOf(InvalidRequestException.class);
        }
    }

    @Test
    @DisplayName("검색어는 정규화·trim하고 비면 필터 없음이며 길이 상한은 없다")
    void keyword() {
        assertThat(PostRequestParser.keyword(null)).isNull();
        assertThat(PostRequestParser.keyword("  \r\n ")).isNull();
        assertThat(PostRequestParser.keyword(" a\r\nb ")).isEqualTo("a\nb");
        assertThat(PostRequestParser.keyword("😀".repeat(150))).hasSize(300);
    }
}
