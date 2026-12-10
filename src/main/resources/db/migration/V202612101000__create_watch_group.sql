-- 출하 전 시세 지켜보기 (SCRUM-118, 계약 docs/watch/shipment-watch-contract.md v1 WG-1~WG-8, 과제 명세 F1301~F1305 대응, 41-6 DB 네이밍)
-- W06 member(V202611301000), 가격 지역·품목(V202612011700)에 의존한다.
--
-- 삭제·보관 정책:
--  * 모든 FK는 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE로 데이터가 조용히 사라지지 않는다.
--  * 그룹 삭제(WG-5)는 같은 트랜잭션에서 항목을 먼저 hard delete한 뒤 그룹을 hard delete한다. 다른 그룹은 건드리지 않는다.
--  * 회원 탈퇴 시 관찰 데이터 처리는 후속 결정이다(계약 9장). member 행은 soft delete라 FK는 그대로 남는다.
-- 시세 비교 상태(UP·DOWN 등)는 저장하지 않고 조회할 때 price_daily_actual의 TRADED 행으로 계산한다. 기준가만 등록 시점에 고정해 저장한다.
-- 시간 컬럼은 KST DATETIME(6), 날짜 컬럼은 KST 달력 날짜(DATE)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

-- 행 하나 = 회원 한 명의 관찰 그룹. 회원 1명만 보고 고친다(다른 회원 요청은 404).
CREATE TABLE watch_group (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    member_id  BIGINT      NOT NULL COMMENT '소유 회원',
    name       VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '앞뒤 공백을 제거한 이름, 유니코드 코드포인트 1~30자. 같은 회원 안에서 대소문자 구분 유일',
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL COMMENT '이름 변경과 항목 추가·수정·제거 때 갱신. WG-1 정렬 기준',
    PRIMARY KEY (id),
    CONSTRAINT fk_watch_group_member FOREIGN KEY (member_id) REFERENCES member (id),
    -- 같은 이름(WATCH_GROUP_NAME_DUPLICATED)의 최종 방어선. 동시 요청의 위반은 API가 409로 바꾼다.
    CONSTRAINT uk_watch_group_member_id_name UNIQUE (member_id, name),
    CONSTRAINT ck_watch_group_name_not_blank CHECK (name <> ''),
    -- WG-1 목록: 회원 기준, updated_at 내림차순 → id 내림차순.
    INDEX idx_watch_group_member_id_updated_at_id (member_id, updated_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = 그룹 안의 출하 건 하나. 시세 계열 (region_id, item_id)과 출하 예정일. 품목·지역은 바꾸지 않는다(제거 후 다시 추가).
CREATE TABLE watch_item (
    id              BIGINT         NOT NULL AUTO_INCREMENT,
    group_id        BIGINT         NOT NULL,
    region_id       BIGINT         NOT NULL,
    item_id         BIGINT         NOT NULL COMMENT 'price_item.id = API itemId(품목·품종·등급·단위 조합, D17)',
    ship_date       DATE           NOT NULL COMMENT '출하 예정일(KST). 입력 범위는 API가 오늘~오늘+365일로 검증',
    label           VARCHAR(20)    NULL COMMENT '선택 메모. 앞뒤 공백 제거 후 1~20자, 빈 값은 NULL로 저장',
    base_price      DECIMAL(14, 4) NULL
        COMMENT '등록 때 서버가 고른 기준가: price_date <= 등록일(KST)인 가장 최근 TRADED 행의 저장 가격. 없으면 NULL. 수정(WG-7)으로 바뀌지 않는다',
    base_price_date DATE           NULL COMMENT '기준가의 관측일(price_daily_actual.price_date). base_price와 함께 NULL 또는 값',
    created_at      DATETIME(6)    NOT NULL,
    updated_at      DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_watch_item_group FOREIGN KEY (group_id) REFERENCES watch_group (id),
    CONSTRAINT fk_watch_item_price_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT fk_watch_item_price_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    -- 같은 그룹의 같은 (지역, 품목, 출하일)(WATCH_ITEM_DUPLICATED)의 최종 방어선. 그룹 상세의 항목 조회도 이 인덱스의 group_id를 쓴다.
    CONSTRAINT uk_watch_item_group_id_region_id_item_id_ship_date UNIQUE (group_id, region_id, item_id, ship_date),
    CONSTRAINT ck_watch_item_base_price CHECK (
        (base_price IS NULL AND base_price_date IS NULL)
        OR (base_price IS NOT NULL AND base_price > 0 AND base_price_date IS NOT NULL)),
    CONSTRAINT ck_watch_item_label_not_blank CHECK (label IS NULL OR label <> ''),
    INDEX idx_watch_item_region_id_item_id (region_id, item_id),
    INDEX idx_watch_item_item_id (item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
