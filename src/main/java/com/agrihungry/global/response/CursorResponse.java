package com.agrihungry.global.response;

import java.util.List;
import java.util.function.Function;

/**
 * 커서 방식 목록 응답. 마지막 페이지는 {@code nextCursor: null}이다. (35 API 명세 v2 §0)
 *
 * <pre>{"content": [], "nextCursor": null}</pre>
 */
public record CursorResponse<T>(List<T> content, String nextCursor) {

    /**
     * 저장소에서 {@code size + 1}개를 조회한 결과로 응답을 만든다. 초과분이 있으면 다음 페이지가 있다고 보고 마지막 항목 위치로 커서를 만든다.
     *
     * @param fetched {@code createdAt DESC, id DESC}로 {@code size + 1}개까지 조회한 목록
     * @param size 요청한 페이지 크기
     * @param listType 목록 종류(예: {@code "followers"})
     * @param scope 조회 대상(예: 회원 ID). 없으면 {@code null}
     * @param cursorOf 항목에서 커서 위치를 꺼내는 함수
     */
    public static <T> CursorResponse<T> of(
            List<T> fetched, int size, String listType, String scope, Function<? super T, Cursor> cursorOf) {
        if (fetched.size() <= size) {
            return new CursorResponse<>(List.copyOf(fetched), null);
        }
        List<T> content = List.copyOf(fetched.subList(0, size));
        String next = CursorCodec.encode(listType, scope, cursorOf.apply(content.getLast()));
        return new CursorResponse<>(content, next);
    }

    public <R> CursorResponse<R> map(Function<? super T, ? extends R> mapper) {
        return new CursorResponse<>(content.stream().<R>map(mapper).toList(), nextCursor);
    }
}
