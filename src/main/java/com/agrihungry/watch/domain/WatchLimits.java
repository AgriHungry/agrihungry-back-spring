package com.agrihungry.watch.domain;

/** 계약(docs/watch/shipment-watch-contract.md 2·4장)의 길이·범위·개수 한도. */
public final class WatchLimits {

    /** 그룹 이름: 앞뒤 공백 제거 후 1~30 코드포인트(저장 컬럼 VARCHAR(30)). */
    public static final int NAME_MAX = 30;

    /** 메모: 앞뒤 공백 제거 후 0~20 코드포인트(저장 컬럼 VARCHAR(20)). */
    public static final int LABEL_MAX = 20;

    /** 출하 예정일: 오늘(KST) ~ 오늘 + 365일(양끝 포함). */
    public static final int SHIP_DATE_MAX_DAYS_AHEAD = 365;

    /** 회원당 그룹 수. */
    public static final int GROUPS_PER_MEMBER = 20;

    /** 그룹당 항목 수(WG-2의 {@code items} 개수 상한도 같다). */
    public static final int ITEMS_PER_GROUP = 30;

    private WatchLimits() {}
}
