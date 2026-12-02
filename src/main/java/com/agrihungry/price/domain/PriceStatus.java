package com.agrihungry.price.domain;

/**
 * 지역 대표 실측 상태 중 저장소({@code price_daily_actual.status}, CHECK {@code ck_price_daily_actual_status})가 허용하는 값.
 *
 * <p>API v2 §5의 {@code CLOSED}·{@code NO_TRADE}는 근거 없이 만들지 않으므로(D19) 저장소에 없고 이 API도 내보내지 않는다. 원천 행이 없는 날짜는 행
 * 자체가 없으며 어떤 상태로도 채우지 않는다.
 */
public enum PriceStatus {
    TRADED,
    MISSING,
    COLLECTION_FAILED;

    /** DB 문자열을 정확히(대소문자 구분) 매핑한다. 모르는 값은 조용히 넘기지 않고 실패시킨다(500). */
    public static PriceStatus fromDatabase(String value) {
        for (PriceStatus status : values()) {
            if (status.name().equals(value)) {
                return status;
            }
        }
        throw new IllegalStateException("unknown price_daily_actual.status");
    }
}
