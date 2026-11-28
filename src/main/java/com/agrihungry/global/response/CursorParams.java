package com.agrihungry.global.response;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 커서 방식 요청 파라미터({@code ?cursor=&size=}). 알림·팔로워·팔로잉 목록에 쓴다. (35 API 명세 v2 §0)
 *
 * <p>첫 요청은 {@code cursor}를 생략하고, 다음 요청은 응답의 {@code nextCursor}를 그대로 보낸다. {@code size}는 생략 시 20, 1~100.
 */
public record CursorParams(
        String cursor,

        @Min(value = 1, message = "size는 1 이상이어야 합니다.")
        @Max(value = PageParams.MAX_SIZE, message = "size는 " + PageParams.MAX_SIZE + " 이하여야 합니다.")
        Integer size) {

    public CursorParams {
        cursor = cursor == null || cursor.isBlank() ? null : cursor;
        size = size == null ? PageParams.DEFAULT_SIZE : size;
    }

    public boolean isFirstPage() {
        return cursor == null;
    }
}
