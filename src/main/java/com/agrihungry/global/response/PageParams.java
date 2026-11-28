package com.agrihungry.global.response;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * 페이지 번호 방식 요청 파라미터({@code ?page=&size=}). 컨트롤러에서 {@code @Valid PageParams params}로 받는다.
 *
 * <ul>
 *   <li>{@code page}: 1부터, 생략 시 1. 0·음수는 400 {@code INVALID_INPUT}
 *   <li>{@code size}: 생략 시 20, 1~100
 * </ul>
 *
 * 범위를 벗어난 유효한 페이지는 200과 빈 {@code content}로 응답한다. (35 API 명세 v2 §0)
 */
public record PageParams(
        @Min(value = 1, message = "page는 1 이상이어야 합니다.") Integer page,

        @Min(value = 1, message = "size는 1 이상이어야 합니다.")
        @Max(value = PageParams.MAX_SIZE, message = "size는 " + PageParams.MAX_SIZE + " 이하여야 합니다.")
        Integer size) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public PageParams {
        page = page == null ? DEFAULT_PAGE : page;
        size = size == null ? DEFAULT_SIZE : size;
    }

    /** 1부터인 API 페이지를 Spring Data의 0부터 인덱스로 변환한다. */
    public Pageable toPageable(Sort sort) {
        return PageRequest.of(page - 1, size, sort);
    }
}
