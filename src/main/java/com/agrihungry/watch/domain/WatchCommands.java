package com.agrihungry.watch.domain;

import java.time.LocalDate;
import java.util.List;

/** 검증을 마친 관찰 그룹·항목 입력({@code WatchRequestParser}가 만든다). */
public final class WatchCommands {

    private WatchCommands() {}

    /**
     * 항목 하나. 지역·품목의 카탈로그 검증은 아직 하지 않은 상태다(서비스가 한다).
     *
     * @param label 앞뒤 공백을 제거한 메모. 비었으면 {@code null}
     */
    public record ItemDraft(String regionCode, long itemId, LocalDate shipDate, String label) {}

    /** WG-2. @param name 앞뒤 공백을 제거한 이름 */
    public record GroupCreate(String name, List<ItemDraft> items) {
        public GroupCreate {
            items = List.copyOf(items);
        }
    }

    /**
     * WG-7. 보낸 필드만 바꾼다.
     *
     * @param shipDate {@code null}이면 그대로
     * @param labelPresent {@code label} 필드를 보냈는지. 보냈고 {@code label}이 {@code null}이면 메모 지우기
     */
    public record ItemPatch(LocalDate shipDate, boolean labelPresent, String label) {}
}
