package com.agrihungry.price.domain;

import java.util.Locale;

/**
 * 가격 DB에 들어 있는 자료의 출처 <b>선언</b>. I-2·I-3 {@code source}에 그대로 나간다. 가격 스키마에는 원천 컬럼이 없어(docs/db/price.md §3.2) 행에서 읽을 수
 * 없으므로, 조회 API를 켜는 쪽이 자기가 적재한 자료가 무엇인지 반드시 밝힌다. 선언일 뿐 검증이나 수집 증거가 아니다.
 */
public enum PriceDataOrigin {
    /** 적재한 자료가 KAMIS 소매가에서 온 것을 적재한 쪽이 확인했다. */
    KAMIS("kamis", "KAMIS"),
    /** 지어낸 시험 자료. 실제 가격이 아니다. API v2의 값이 아니며 개발·테스트 응답에만 나온다. */
    SYNTHETIC("synthetic", "SYNTHETIC");

    private final String configValue;
    private final String source;

    PriceDataOrigin(String configValue, String source) {
        this.configValue = configValue;
        this.source = source;
    }

    /** 설정에 적는 값. */
    public String configValue() {
        return configValue;
    }

    /** 응답 {@code source} 값. */
    public String source() {
        return source;
    }

    /**
     * 설정 값({@code kamis}·{@code synthetic}, 대소문자 무시)을 해석한다. 없거나 다른 값이면(공백이 붙은 경우까지) 기본값으로 대신하지 않고 실패한다.
     *
     * @param property 오류 문구에 넣을 설정 키
     */
    public static PriceDataOrigin fromConfig(String property, String raw) {
        if (raw != null) {
            String value = raw.toLowerCase(Locale.ROOT);
            for (PriceDataOrigin origin : values()) {
                if (origin.configValue.equals(value)) {
                    return origin;
                }
            }
        }
        throw new IllegalStateException(property + "는 가격 조회 API를 켤 때 필수이며 kamis 또는 synthetic이어야 합니다: "
                + (raw == null ? "값 없음" : "'" + raw + "'"));
    }
}
