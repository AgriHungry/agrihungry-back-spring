package com.agrihungry.global.response;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/**
 * 페이지 번호 방식 목록 응답. {@code page}는 1부터 시작한다. (35 API 명세 v2 §0)
 *
 * <p>Spring Data {@link Page}(0부터)를 그대로 직렬화하지 않고 API 경계에서 1부터로 변환한다. (41-5)
 */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(
                page.getContent(), page.getNumber() + 1, page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    public static <E, T> PageResponse<T> from(Page<E> page, Function<? super E, ? extends T> mapper) {
        return from(page.map(mapper::apply));
    }
}
