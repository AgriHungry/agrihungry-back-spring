-- 가격 데이터 계약 스키마 (SCRUM-65, 상위 SCRUM-40, 41-6 DB 네이밍)
-- 근거: Notion 15 가격 결정 DB(22행 모두 "결정완료(변경 가능)", 팀 최종 합의 아님)·API v2 §5 I-3/I-4,
--       대조 사본 agrihungry-ml docs/price-data-contract.md. 상세 계약·미결 항목은 docs/db/price.md.
--
-- 소유: BE Flyway가 스키마를 소유한다(15 확정 기준). ML 배치가 쓰고 BE가 읽는다. 이 파일은 계정·GRANT를 만들지 않는다.
-- 테이블·컬럼·인덱스 이름은 BE 제안이며 ML 공동 검토 전이다(Notion에서 이름을 정한 적 없음).
--
-- 범위:
--  * price_region / price_item       : 설정 가능한 지역·품목 카탈로그(행으로 추가·비활성, 코드 변경 없음). 이 파일은 데이터를 넣지 않는다.
--  * price_source_market             : 원천 시장 식별(D17). 공식 코드 확인 = 지역 + 코드, 미확인 = UNKNOWN + 지역 + 원천 시장명.
--  * price_daily_actual(+_market)    : 지역 대표 실측(D18·D19). 유효 시장 중앙값·시장 수·산출 규칙 버전, MISSING/COLLECTION_FAILED, 행 없음.
--  * price_prediction_batch / _result: 예측 배치 이력과 결과(D18·D21, I-4). 재생성은 새 배치, 이전 이력 보존.
-- 범위 밖: 시장 단위 원천 관측(L1)·수집 실행 기록·시장 이름 변경 검토 기록·표시(HALF_UP) 규칙·API·스케줄러·계정.
--
-- 공통 규칙:
--  * 코드·상태·버전·원천 이름은 utf8mb4_0900_as_cs: 대소문자·악센트·끝 공백(NO PAD)이 다르면 다른 값이다. 추정 병합을 막는다.
--  * 날짜(DATE)는 KST 달력 날짜, 시각(DATETIME(6))은 KST 벽시계 시각이며 값은 쓰는 쪽이 채운다(DEFAULT 없음, W06과 동일).
--  * 금액은 원(KRW) 단위 DECIMAL(14,4)이며 저장 금액은 모두 양수(CHECK). 실측 중앙값은 반올림하지 않은 정확한 값,
--    예측값·구간은 쓰는 쪽이 HALF_UP 소수 넷째 자리로 반올림해 넣는다. MySQL은 넘치는 소수 자릿수를 오류 없이 반올림하므로
--    그 동작에 기대지 않는다. 정수 표시 반올림은 API 계층 몫(D18).
--  * 2026-12-01 사용자 승인으로 Notion 권장안을 작업 결정으로 채택(팀 교차 확인 전). 세부는 docs/db/price.md §0.
--  * MySQL CHECK는 결과가 UNKNOWN이면 통과하므로 nullable 컬럼 조건은 IS NULL / IS NOT NULL을 명시한다.

-- ---------------------------------------------------------------------------------------------
-- 카탈로그
-- ---------------------------------------------------------------------------------------------

CREATE TABLE price_region (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    source_region_code VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천(KAMIS) 지역코드, 예: 3311',
    name               VARCHAR(50) NOT NULL COMMENT '표시용 지역명, 예: 청주',
    active             BOOLEAN     NOT NULL COMMENT '서비스 지원 여부. 지원 범위는 W30 미정',
    created_at         DATETIME(6) NOT NULL,
    updated_at         DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_region_source_region_code UNIQUE (source_region_code),
    CONSTRAINT ck_price_region_code_not_blank CHECK (source_region_code <> '')
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = API itemId 하나 = 품목·품종·등급·단위 조합(D17). 단위가 바뀌면 다른 item이다(단위 변경 탐지는 ML).
CREATE TABLE price_item (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    category_code VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 부류코드, 예: 200',
    product_code  VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 품목코드, 예: 211',
    variety_code  VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 품종코드, 예: 03',
    grade_code    VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 등급코드, 예: 04',
    unit          VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천 정보조사 단위 문자열(kindname 괄호·공식 산물 단위), 예: 1포기, 10개, 1kg',
    product_name  VARCHAR(50) NOT NULL COMMENT '예: 배추',
    variety_name  VARCHAR(50) NOT NULL COMMENT '예: 가을',
    grade_name    VARCHAR(50) NOT NULL COMMENT '예: 상품',
    active        BOOLEAN     NOT NULL COMMENT '서비스 지원 여부. 지원 범위는 W30 미정',
    created_at    DATETIME(6) NOT NULL,
    updated_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_item_codes_unit UNIQUE (category_code, product_code, variety_code, grade_code, unit),
    CONSTRAINT ck_price_item_codes_not_blank CHECK (
        category_code <> '' AND product_code <> '' AND variety_code <> '' AND grade_code <> '' AND unit <> '')
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 원천 시장 (D17)
-- ---------------------------------------------------------------------------------------------

-- 식별: CONFIRMED = (region_id, market_code), UNKNOWN = (region_id, source_market_name).
-- 두 행을 하나로 합치는 컬럼(병합 대상·별칭)은 두지 않는다. UNKNOWN 시장이 나중에 공식 코드로 확인되거나 이름이 바뀌어도
-- 기존 행을 고치거나 합치지 않고, 새 행 + 검토 기록으로 처리한다(검토 기록 절차는 미정, 이 스키마에 없음).
-- 같은 지역에 같은 원천 이름의 UNKNOWN 행과 CONFIRMED 행이 함께 있을 수 있다(자동 병합 금지).
CREATE TABLE price_source_market (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    region_id           BIGINT       NOT NULL COMMENT '원천 응답의 지역 소속. 다른 지역으로 옮기지 않는다',
    market_code         VARCHAR(10)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NULL
        COMMENT '공식 코드표에서 지역코드 + 시장명으로 확인한 시장코드. UNKNOWN이면 NULL',
    market_code_status  VARCHAR(10)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'CONFIRMED, UNKNOWN',
    source_market_name  VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천 응답 marketname 원문(공백·대소문자 정규화 없음)',
    unknown_market_name VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs
        GENERATED ALWAYS AS (IF(market_code_status = 'UNKNOWN', source_market_name, NULL)) STORED
        COMMENT 'UNKNOWN 식별 키(파생). CONFIRMED는 NULL',
    first_observed_date DATE         NULL COMMENT '원천에서 처음 관측한 날짜(KST)',
    last_observed_date  DATE         NULL COMMENT '원천에서 마지막으로 관측한 날짜(KST)',
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_source_market_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    -- NULL은 유일 키에서 서로 다르므로 UNKNOWN(market_code NULL) 행은 아래 키로만 구분된다.
    CONSTRAINT uk_price_source_market_region_id_market_code UNIQUE (region_id, market_code),
    CONSTRAINT uk_price_source_market_region_id_unknown_market_name UNIQUE (region_id, unknown_market_name),
    -- 사용 시장 이력(price_daily_actual_market)이 같은 지역의 시장만 가리키도록 복합 FK 대상으로 쓴다.
    CONSTRAINT uk_price_source_market_region_id_id UNIQUE (region_id, id),
    CONSTRAINT ck_price_source_market_code_status CHECK (
        (market_code_status = 'CONFIRMED' AND market_code IS NOT NULL AND market_code <> '')
        OR (market_code_status = 'UNKNOWN' AND market_code IS NULL)),
    CONSTRAINT ck_price_source_market_name_not_blank CHECK (source_market_name <> ''),
    CONSTRAINT ck_price_source_market_observed CHECK (
        first_observed_date IS NULL OR last_observed_date IS NULL OR first_observed_date <= last_observed_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 지역 대표 실측 (D18·D19)
-- ---------------------------------------------------------------------------------------------

-- 행 하나 = 지역·item·날짜의 대표값 한 건. 원천 행이 없는 날짜(주말·비수기 등)는 행을 만들지 않는다(= 없음, I-3 미반환).
--  * TRADED            : 유효 시장 가격의 정확한 중앙값. valid_market_count >= 1
--  * MISSING           : 그날 원천 행이 있는 시장이 모두 '-'(유효 0곳). price NULL. 0원·휴장·미거래로 바꾸지 않는다
--  * COLLECTION_FAILED : 수집 실패 근거(collection_ref)가 있을 때만. price NULL, 시장 수 0
-- CLOSED·NO_TRADE 같은 상태는 근거 없이 만들지 않으므로 허용하지 않는다.
CREATE TABLE price_daily_actual (
    id                   BIGINT            NOT NULL AUTO_INCREMENT,
    region_id            BIGINT            NOT NULL,
    item_id              BIGINT            NOT NULL,
    price_date           DATE              NOT NULL COMMENT '원천 조사일(KST)',
    status               VARCHAR(20)       CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'TRADED, MISSING, COLLECTION_FAILED',
    price                DECIMAL(14, 4)    NULL COMMENT '원/단위(item.unit). 반올림하지 않은 정확한 중앙값. TRADED만',
    valid_market_count   SMALLINT UNSIGNED NOT NULL COMMENT '중앙값에 쓴 유효 가격 시장 수',
    missing_market_count SMALLINT UNSIGNED NOT NULL COMMENT '그날 원천 가격이 ''-''인 시장 수',
    calc_rule_version    VARCHAR(40)       CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '대표값 산출 규칙 버전(ML 발급). 표시 규칙 버전과 별개',
    collection_ref       VARCHAR(128)      CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NULL
        COMMENT '근거 수집 실행·시도 식별자(ML 발급). COLLECTION_FAILED는 필수',
    created_at           DATETIME(6)       NOT NULL,
    updated_at           DATETIME(6)       NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_daily_actual_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT fk_price_daily_actual_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    -- I-3 기간 조회·D33 직전 유효 거래가 조회의 키이기도 하다.
    CONSTRAINT uk_price_daily_actual_region_id_item_id_price_date UNIQUE (region_id, item_id, price_date),
    CONSTRAINT uk_price_daily_actual_id_region_id UNIQUE (id, region_id),
    CONSTRAINT ck_price_daily_actual_status CHECK (
        (status = 'TRADED' AND price IS NOT NULL AND price > 0 AND valid_market_count >= 1)
        OR (status = 'MISSING' AND price IS NULL AND valid_market_count = 0 AND missing_market_count >= 1)
        OR (status = 'COLLECTION_FAILED' AND price IS NULL AND valid_market_count = 0
            AND missing_market_count = 0 AND collection_ref IS NOT NULL AND collection_ref <> '')),
    CONSTRAINT ck_price_daily_actual_calc_rule_version_not_blank CHECK (calc_rule_version <> ''),
    INDEX idx_price_daily_actual_item_id (item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 대표값에 쓴 유효 시장 목록(D18 "사용 시장 이력 내부 기록"). 공개 API에는 노출하지 않는다.
-- 복합 FK로 같은 지역의 실측·시장만 연결된다. 행 수 = valid_market_count 일치는 CHECK로 표현할 수 없어 ML이 같은 트랜잭션에서 보장한다.
CREATE TABLE price_daily_actual_market (
    daily_actual_id  BIGINT      NOT NULL,
    source_market_id BIGINT      NOT NULL,
    region_id        BIGINT      NOT NULL COMMENT '복합 FK용. 실측·시장의 지역과 같다',
    created_at       DATETIME(6) NOT NULL,
    PRIMARY KEY (daily_actual_id, source_market_id),
    CONSTRAINT fk_price_daily_actual_market_actual FOREIGN KEY (daily_actual_id, region_id)
        REFERENCES price_daily_actual (id, region_id),
    CONSTRAINT fk_price_daily_actual_market_market FOREIGN KEY (region_id, source_market_id)
        REFERENCES price_source_market (region_id, id),
    INDEX idx_price_daily_actual_market_actual_region (daily_actual_id, region_id),
    INDEX idx_price_daily_actual_market_region_market (region_id, source_market_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 예측 (D18·D21, API v2 I-4)
-- ---------------------------------------------------------------------------------------------

-- 행 하나 = 예측 실행 한 번. 같은 기준일의 재생성·과거 기준일 재실행도 새 행이며 이전 배치는 지우거나 덮어쓰지 않는다.
--  * RUNNING   : 결과 적재 중. API에 노출하지 않는다
--  * SUCCEEDED : 정상 배치. generated_at 필수. API 선택 대상
--  * FAILED    : 실패(내부 상태). 공개 실패 사유 코드 없음
CREATE TABLE price_prediction_batch (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    batch_key     VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'ML이 발급하는 고유 배치 식별자(재시도 시 같은 배치를 다시 만들지 않기 위함)',
    base_date     DATE        NOT NULL COMMENT '예측 기준일(KST) = API baseDate',
    model_version VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'API modelVersion',
    status        VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'RUNNING, SUCCEEDED, FAILED',
    generated_at  DATETIME(6) NULL COMMENT '결과 생성 완료 시각(KST) = API generatedAt. SUCCEEDED는 필수',
    created_at    DATETIME(6) NOT NULL,
    updated_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_prediction_batch_batch_key UNIQUE (batch_key),
    CONSTRAINT ck_price_prediction_batch_status CHECK (
        (status = 'SUCCEEDED' AND generated_at IS NOT NULL) OR status IN ('RUNNING', 'FAILED')),
    CONSTRAINT ck_price_prediction_batch_not_blank CHECK (batch_key <> '' AND model_version <> ''),
    -- 최신 정상 배치 선택: status = SUCCEEDED, base_date DESC, generated_at DESC, id DESC (docs/db/price.md §6.3).
    INDEX idx_price_prediction_batch_status_base_date_generated_at (status, base_date, generated_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = 배치·item·지역·대상일·간격의 예측값 한 건. 적재 후 수정하지 않는다(이력 보존).
CREATE TABLE price_prediction_result (
    id                  BIGINT         NOT NULL AUTO_INCREMENT,
    batch_id            BIGINT         NOT NULL,
    item_id             BIGINT         NOT NULL,
    region_id           BIGINT         NOT NULL,
    target_date         DATE           NOT NULL COMMENT '예측 대상일(KST) = API predictions[].date',
    prediction_interval VARCHAR(20)    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'API interval. 허용 값은 검증된 간격만이며 미정(주별은 검증 전 미제공)',
    predicted_price     DECIMAL(14, 4) NOT NULL
        COMMENT '원/단위(item.unit). 쓰는 쪽이 HALF_UP 소수 넷째 자리로 반올림한 값(DB 암묵 반올림에 기대지 않음)',
    lower_bound         DECIMAL(14, 4) NULL COMMENT '검증 전 NULL. 값이 있으면 predicted_price와 같은 변환 규칙',
    upper_bound         DECIMAL(14, 4) NULL COMMENT '검증 전 NULL. 값이 있으면 predicted_price와 같은 변환 규칙',
    created_at          DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_prediction_result_batch FOREIGN KEY (batch_id) REFERENCES price_prediction_batch (id),
    CONSTRAINT fk_price_prediction_result_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    CONSTRAINT fk_price_prediction_result_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT uk_price_prediction_result_batch_item_region_target_interval
        UNIQUE (batch_id, item_id, region_id, target_date, prediction_interval),
    CONSTRAINT ck_price_prediction_result_interval_not_blank CHECK (prediction_interval <> ''),
    -- 저장 금액은 양수(반올림 후 0 이하가 되는 값은 쓰는 쪽이 거부하며, 이 CHECK가 최종 방어선).
    CONSTRAINT ck_price_prediction_result_amounts_positive CHECK (
        predicted_price > 0
        AND (lower_bound IS NULL OR lower_bound > 0)
        AND (upper_bound IS NULL OR upper_bound > 0)),
    CONSTRAINT ck_price_prediction_result_bounds CHECK (
        (lower_bound IS NULL OR lower_bound <= predicted_price)
        AND (upper_bound IS NULL OR upper_bound >= predicted_price)),
    -- 최신 정상 배치 선택 시 "조건(item·지역·간격)에 맞는 결과가 있는 배치" 확인용.
    INDEX idx_price_prediction_result_item_region_interval_batch (item_id, region_id, prediction_interval, batch_id),
    INDEX idx_price_prediction_result_region_id (region_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
