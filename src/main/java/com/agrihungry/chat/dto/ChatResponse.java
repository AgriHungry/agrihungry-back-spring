package com.agrihungry.chat.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * AI-1 응답. {@code answer}만 모델이 쓴 글이다. {@code evidence}·{@code links}는 서버가 실행한 가격 도구의 결과로만 만든다. nullable 필드는 생략하지 않고 {@code null}로
 * 내린다. 규칙은 {@code docs/ai/chat-api.md}.
 */
public record ChatResponse(String answer, List<Evidence> evidence, List<Link> links) {

    /**
     * 답의 근거 한 건(품목 × 지역).
     *
     * @param basis 비교 기준 설명
     * @param source 가격 API의 자료 출처 선언({@code KAMIS}·{@code SYNTHETIC}). {@code SYNTHETIC}은 시험용 합성 자료라 실제 가격이 아니다
     * @param priceTypeLabel {@code source}를 반영한 사용자용 가격 종류 설명
     * @param observedAt 관측일. 관측이 없으면 {@code null}
     * @param price {@code observedAt}의 원 단위 정수 가격. 값 없음({@code MISSING} 등)·관측 없음이면 {@code null}
     * @param basePrice 변화 비교 대상의 가격. 변화 비교가 아니거나 대상이 없으면 {@code null}
     * @param change {@code price - basePrice}(원). 어느 한쪽이 없으면 {@code null}
     */
    public record Evidence(
            long itemId,
            String itemName,
            String regionCode,
            String regionName,
            String basis,
            LocalDate observedAt,
            String priceType,
            String source,
            String priceTypeLabel,
            Long price,
            String unit,
            Long basePrice,
            LocalDate baseObservedAt,
            Long change) {}

    /** @param route FE 가격 화면 경로({@code /prices?region=..&item=..}) */
    public record Link(String label, String route) {

        /** 근거의 품목·지역 가격 차트. */
        public static Link chart(Evidence evidence) {
            return new Link(
                    evidence.regionName() + " " + evidence.itemName() + " 가격 차트 보기",
                    "/prices?region=" + evidence.regionCode() + "&item=" + evidence.itemId());
        }
    }

    @Override
    public String toString() {
        return "ChatResponse[evidence=" + evidence.size() + ", links=" + links.size() + "]";
    }
}
