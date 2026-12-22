package com.agrihungry.global.response;

import java.time.Instant;

/**
 * 커서가 가리키는 마지막 항목의 위치. 정렬은 {@code createdAt DESC, id DESC}이므로 다음 페이지는 이 위치보다 앞선 항목이다.
 *
 * @param createdAt 마지막 항목의 생성 시각(관계·알림의 createdAt)
 * @param id 마지막 항목의 ID(동일 시각의 보조 정렬)
 */
public record Cursor(Instant createdAt, long id) {}
