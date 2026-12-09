package com.agrihungry.challenge.domain;

/**
 * CH-10 요청에서 검증·정규화를 마친 값.
 *
 * @param memoPresent 요청에 memo가 있었는지. 없으면 메모를 유지한다
 * @param memo 새 메모. 빈 값(공백만 포함)이면 {@code null}이며 메모를 지운다
 * @param removeImage 사진을 뺀다. 새 사진과 함께 올 수 없다
 */
public record CheckinPatchCommand(boolean memoPresent, String memo, boolean removeImage) {}
