# 가격 데이터 계약 스키마 (SCRUM-65, 상위 SCRUM-40)

> 운영 가격 카탈로그는 지역 14곳·품목 12종의 166조합이다. ML이 수집·예측 산출물을 만들고 BE 일회성 적재기가 실측·예측을 저장한다. 조회와 예측 제공 조건은 [가격 조회 API](../price/price-read-api.md)에 있다.
> - 최신 결정(2026-12-03 전달, 이 갱신에서 Notion을 직접 읽지 않음): 공통 `price_item` ID, BE가 버전 관리하는 초기 제공 목록과 ML 읽기, 실제 매핑·목록 선정은 SCRUM-44/69,
>   수집 manifest는 ML 발급, 정정 근거 검토 이영후(SCRUM-71), 정정 승인 고경민(SCRUM-45).
> - 2026-12-05(SCRUM-41): 1단계 카탈로그 초기 데이터(§3.3)와 BE 버전 관리 제공 목록을 더했다. 목록은 2026-12-05 BE 담당(고경민)이 승인했다.
> - 2026-12-07(SCRUM-41): 서비스 지역 9곳(수원·성남·고양·용인·천안·순천·안동·창원·제주)을 `V202612071000`과 목록 `service-actual-v2`로 더했다(§3.3). 기존 5곳은 그대로다. 운영 반영(마이그레이션 실행, 새 지역 과거 가격 적재)은 이 변경의 범위 밖이다.
> - 2026-12-11(SCRUM-124): 서비스 품목 10종을 `V202612111000`과 목록 `service-actual-v3`(12품목·166조합)로 더했다(§3.3). 운영 반영(배포, 새 품목 과거 가격 적재, ML 이미지 교체)은 이 변경의 범위 밖이다.
> - 2026-12-07: 운영 DB에 KAMIS 실측이 적재돼 있고 가격 읽기 API가 운영에서 켜져 있다(마스터 확인). 실제 표본의 격리 적재·대조는 `docs/verification/SCRUM-94-real-sample-load-evidence.md`, 적재 경로는 `docs/verification/SCRUM-72-be-batch-load.md`.
> - 미완료: 승인된 정정 경로(§5.5), `collectedAt` 근거 저장.
> - 작성 시점 근거(이력): Notion 가격 결정 DB 22행은 모두 "결정완료(변경 가능)"였고 원문은 "팀 전체 합의 또는 구현 완료를 뜻하지 않는다"였다. 2026-12-01 사용자가 Notion 권장안 적용을
>   승인해 §0의 항목을 **작업 결정**(팀 교차 확인 전, 바뀔 수 있음)으로 채택했다. 위 최신 결정이 다루지 않은 항목은 §8 미결 그대로다.
> 테이블·컬럼·인덱스 이름과 상태 코드 문자열은 BE 제안이다(Notion에서 이름을 정한 적 없음. ML과의 공동 검토 완료는 이 문서에서 확인하지 않았다).
> API·적재기(writer)·스케줄러·계정·GRANT 생성은 이 스키마 작업(SCRUM-65)의 범위 밖이다(읽기 API I-0~I-3은 SCRUM-41에서 추가됐고 기본 꺼짐). 아래 쓰기 규칙은 산출물과 BE 적재기의 계약이다.

- 근거: Notion 15 설계 착수 전 결정 사항(DB 구성 "확정 기준": MySQL · BE Flyway 소유 · ML 쓰기/BE 읽기), 가격 결정 DB(D17·D18·D19·D21·D22, SCRUM-40 행),
  35 API 명세 v2 §5 I-3·I-4. Notion을 직접 읽지 않고, ML 저장소의 git 추적 문서를 근거로 삼았다:
  `agrihungry-ml/docs/price-data-contract.md`(2026-11-30 Notion 대조), `kamis-source-contract.md`(원천 코드·단위 관측), `local-db-integration.md`(연동 순서·차단 요소 B1·B3).
  ML의 적재 매핑 제안 `agrihungry-ml/docs/price-db-adapter-mapping.md`의 작성 중 판에서 보인 불일치·미결(M3·M4·M8, A3~A5·A9)을 반영했다.
  **정정(2026-12-02, SCRUM-66, ML PR #17 검토 F2):** 병합된 매핑 문서(ML `dev` `d05ca24`, blob `55f19b07…`, PR #16 커밋 `d3bb416`)는
  머리말에서 BE 문서를 "특정 리비전에 고정하지 않습니다"라고 적는다. 이전 판에 있던 "해시로 고정해 작성됨"은 병합본과 맞지 않아 지웠다.
  병합본에서 M4·M8·A3·A4·A5·A9는 §9.1 "해소한 항목" 열에 "이전 …"으로만 남고(§0 W1·W2~W4·W5에 대응), M3은 병합본에 없다.
  병합본의 현재 식별자는 §9.1 W1~W4, §9.2 M1·M2·M5, §9.3 A1·A2·A6~A8·A10·A11·M6·M7이다. ML 저장소 로컬 git 이력에서 매핑 문서의 병합 전 판은 확인되지 않았다(이 파일을 바꾼 커밋은 `d3bb416` 하나).
- 스키마: `src/main/resources/db/migration/V202612011700__create_price.sql`, 초기 데이터: `V202612051000__seed_service_price_catalog.sql`·`V202612071000__add_service_price_regions.sql`·`V202612111000__add_service_price_items.sql`(§3.3)
- 검증: `src/test/java/com/agrihungry/price/PriceSchemaTest.java` (Testcontainers MySQL 8.4 + Flyway)

## 0. 작업 결정 (2026-12-01 사용자 승인, 팀 교차 확인 전)

| # | 주제 | 작업 결정 | 강제 위치 | 상세 |
| --- | --- | --- | --- | --- |
| W1 | 단위 변경 | 단위가 바뀐 조합은 **BE 카탈로그 관리자가 승인해 새 `itemId`(새 `price_item` 행)로 등록**한다. ML은 단위 불일치 행을 격리(집계·적재하지 않음)하고 카탈로그는 SELECT만 한다 | 유일 키 + 권한(문서) | §3.2 |
| W2 | 실측 재실행 | 같은 값 재실행은 **변경 0행**(멱등). `COLLECTION_FAILED` → `TRADED`/`MISSING` 갱신 허용. 나중의 실패는 기존 `TRADED`/`MISSING`을 **절대 덮지 않는다** | 적재기 | §5.4 |
| W3 | 실측 정정 | 기존 `TRADED`/`MISSING`의 값·상태·규칙 버전·사용 시장 집합 변경은 **승인된 정정**으로만 한다. 정정 전후 값·규칙 개정·시장 집합·근거를 **기존 수집 감사 산출물**에 지속 보관(새 외부 저장소 없음), 실측 행과 시장 링크는 **한 트랜잭션에서 원자적으로 교체** | 적재기 + 감사 산출물 | §5.5 |
| W4 | 링크 교체 권한 | ML 계정에 DELETE는 `price_daily_actual_market`에만 준다(문서만, GRANT 미생성) | 권한(문서) | §7 |
| W5 | 예측 금액 변환 | 예측값과 null이 아닌 각 구간 값: 유한 수를 십진 표현으로 변환 → 원값 양수·구간 순서 검증 → HALF_UP 소수 넷째 자리 → 반올림 후 0 이하·`DECIMAL(14,4)` 초과·순서 위반이면 거부. 구간은 검증 전까지 NULL. **반올림은 적재기가 하며 DB 암묵 반올림에 기대지 않는다.** 제공된 값이 하나라도 거부되면 결과 쓰기 트랜잭션 전체를 중단하고 그 배치는 `SUCCEEDED`가 되지 않는다. 정상적인 예측 없음은 행 없음(거부 아님) | 적재기 + CHECK(양수·순서) | §6.2 |
| W6 | 저장 금액 양수 | 저장되는 모든 금액(실측 `price`, 예측값, 구간)은 양수. 0원 유효 가격은 지원하지 않는다 | CHECK | §5.2, §6.2 |
| W7 | 최신 정상 배치 | item·지역·간격이 맞는 결과가 있는 `SUCCEEDED` 배치 중 `base_date DESC, generated_at DESC, id DESC` 첫 건 | 조회 기준(쿼리) | §6.3 |

## 1. ERD

```mermaid
erDiagram
    price_region ||--o{ price_source_market : "region"
    price_region ||--o{ price_daily_actual : "region"
    price_item ||--o{ price_daily_actual : "item"
    price_daily_actual ||--o{ price_daily_actual_market : "used markets"
    price_source_market ||--o{ price_daily_actual_market : "used in"
    price_prediction_batch ||--o{ price_prediction_result : "results"
    price_item ||--o{ price_prediction_result : "item"
    price_region ||--o{ price_prediction_result : "region"
```

## 2. 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| 날짜 | `DATE` = KST 달력 날짜(`price_date`, `base_date`, `target_date`) |
| 시각 | `DATETIME(6)` = KST 벽시계 시각. DEFAULT 없음, **쓰는 쪽(ML)이 채운다**(BE W06과 같은 규칙) |
| 금액 | 원(KRW) / `price_item.unit`, `DECIMAL(14,4)`, **모두 양수**(W6, CHECK). 실측 중앙값은 반올림하지 않은 정확한 값(정수 가격의 중앙값은 소수 첫째 자리 이하라 손실 없음, 넘치면 쓰지 않고 멈춤). 예측값·구간은 W5 규칙으로 적재기가 반올림한 값. MySQL은 넘치는 소수 자릿수를 INSERT 오류 없이 반올림하므로 **그 동작에 기대지 않는다** — 스키마는 정확성을 강제하지 못하고 적재기 검증이 책임진다. 정수 원 표시(HALF_UP, 소수 첫째 자리)는 API 계층 몫이며 이 스키마에 표시 값은 없다 |
| 코드·상태·버전·원천 이름 | `utf8mb4_0900_as_cs`. 대소문자·악센트·끝 공백(NO PAD)이 다르면 다른 값이다. 상태는 대문자만 허용 |
| CHECK | nullable 컬럼은 `IS NULL`/`IS NOT NULL`을 명시해 MySQL CHECK의 UNKNOWN 통과를 막는다 |

## 3. 카탈로그 (설정 가능한 지역·품목)

데이터 행을 추가하거나 `active`를 바꾸는 방식으로 설정하며 스키마를 고치지 않는다. 스키마 마이그레이션은 데이터를 넣지 않고, 1단계 초기 행은 별도 마이그레이션이 넣는다(§3.3).
제공 조합은 카탈로그 행이 아니라 BE 버전 관리 목록이 정한다(`docs/price/price-read-api.md` 6.4). 예측 간격은 미정이다.
카탈로그 행의 등록·변경은 **BE 카탈로그 관리자**가 한다(W1). 등록 수단(수동 SQL·관리 기능 등)은 정하지 않았다.

### 3.1 `price_region`

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `id` | BIGINT PK | N | API `regionId` 후보 |
| `source_region_code` | VARCHAR(10) as_cs | N | KAMIS 지역코드(`p_countrycode`), 예 `3311`. **유일** |
| `name` | VARCHAR(50) | N | 표시 지역명, 예 `청주` |
| `active` | BOOLEAN | N | 서비스 지원 여부 |
| `created_at`, `updated_at` | DATETIME(6) | N | |

### 3.2 `price_item` — 행 하나 = `itemId` 하나 (D17)

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `id` | BIGINT PK | N | API `itemId` 후보 |
| `category_code` / `product_code` / `variety_code` / `grade_code` | VARCHAR(10) as_cs | N | KAMIS 부류 / 품목 / 품종 / 등급 코드, 예 `200`/`211`/`03`/`04` |
| `unit` | VARCHAR(20) as_cs | N | 원천 정보조사 단위 문자열(응답 `kindname` 괄호 + 공식 산물 단위), 예 `1포기`, `10개`, `1kg` |
| `product_name` / `variety_name` / `grade_name` | VARCHAR(50) | N | 예 `배추` / `가을` / `상품` |
| `active` | BOOLEAN | N | 서비스 지원 여부 |

- 유일 키: `(category_code, product_code, variety_code, grade_code, unit)`. 같은 코드라도 **단위가 바뀌면 다른 item**이며 기존 행의 단위를 고치지 않는다.
- 단위 변경 흐름(W1): ML은 카탈로그 단위와 다른 원천 행을 **격리**하고(집계·적재하지 않음, 격리 사실은 수집 감사 산출물에 남김) 카탈로그를 SELECT만 한다. BE 카탈로그 관리자가 새 단위를 승인하면 새 `price_item` 행(새 `itemId`)으로 등록하고, 그 뒤의 적재는 새 item으로 간다. 기존 item의 과거 실측·예측은 그대로 둔다.
- 원천 요청은 `p_convert_kg_yn=N`(정보조사 단위)을 전제로 한다. kg 환산 계열은 단위 문자열이 달라 다른 item이 된다.
- 작물 단위 묶음(화면 그룹)은 이 테이블에 없다(D17 "화면에서 별도 표현").

### 3.3 1단계 초기 데이터와 ID 규칙 (`V202612051000`, 목록 2026-12-05 BE 승인)

근거: ML `docs/scrum69-actual-catalog-handoff.md` 2장(권고). 모두 `active=true`.

| `price_region.id` | `source_region_code` | `name` |
| --- | --- | --- |
| 101 | `3211` | 춘천 |
| 102 | `3214` | 강릉 |
| 103 | `3311` | 청주 |
| 104 | `3511` | 전주 |
| 105 | `3711` | 포항 |

2026-12-07 추가(`V202612071000__add_service_price_regions.sql`, 기존 5행은 고치지 않음). 모두 `active=true`. I-0 순서는 지역 ID 오름차순이라(§[price-read-api P8](../price/price-read-api.md)) 이 9곳은 기존 5곳 뒤에 추가된 순서로 붙고 기본 지역은 춘천으로 유지된다. 근거: KAMIS 공식 API 문서 "소매가격 선택가능 지역"에 있고, 2026-12-07 KAMIS 조회(양파 `200/245/00/04` 1kg·사과 `400/411/05/04` 10개, 2026-11-07 ~ 2026-12-06, 요청 22건)에서 9곳 모두 두 품목의 시장 가격 행이 평일 19일씩 확인됐다.

| `price_region.id` | `source_region_code` | `name` |
| --- | --- | --- |
| 106 | `3111` | 수원 |
| 107 | `3112` | 성남 |
| 108 | `3138` | 고양 |
| 109 | `3145` | 용인 |
| 110 | `3411` | 천안 |
| 111 | `3613` | 순천 |
| 112 | `3714` | 안동 |
| 113 | `3814` | 창원 |
| 114 | `3911` | 제주 |

넣지 않은 2곳: 의정부 `3113`·김해 `3818`. 같은 조회에서 값이 없었다. 값이 확인되면 새 ID(115~)와 새 목록 버전으로 더한다. 예측(I-4)은 이 추가에 포함되지 않는다(예측 지역·간격은 별도 결정).

| `price_item.id` | `category/product/variety/grade` | `unit` | `product_name` / `variety_name` / `grade_name` | 참조 이름 |
| --- | --- | --- | --- | --- |
| 101 | `200/245/00/04` | `1kg` | 양파 / 양파 / 상품 | onion |
| 102 | `400/411/05/04` | `10개` | 사과 / 후지 / 상품 | apple |

2026-12-11 추가(`V202612111000__add_service_price_items.sql`, SCRUM-124, 기존 2행은 고치지 않음). 모두 `active=true`. 원천 코드·단위의 근거는 ML `docs/scrum121-item-expansion.md` 9장과 `config/kamis_service_catalog.json`(`scrum121-service-items-v1`)이다. **이름 열은 화면 표시용**이라 원천 응답의 이름과 다를 수 있다(파 / 대파→대파 / 대파, 풋고추 / 청양고추→청양고추 / 청양고추 등). 적재는 코드·단위로만 대조한다. **품종 이름은 화면 표시용이며 KAMIS 품종 명칭(밤, 적, 수입, 국산, 무세척)과 다르게 뒀다.** AI 도우미와 사진 코칭의 이름 해석은 품종 이름만으로도 품목을 찾는다. 그 명칭을 그대로 두면 "밤" 시세 질문이나 밤으로 인식한 사진이 고구마로 이어지는 것처럼, 흔한 낱말이 엉뚱한 품목에 연결된다. 그래서 고구마는 `밤고구마`, 상추는 `적상추`, 바나나·깐마늘·당근은 품목 이름과 같게 했다(2026-12-11 결정).

| `price_item.id` | `category/product/variety/grade` | `unit` | `product_name` / `variety_name` / `grade_name` | 참조 이름 |
| --- | --- | --- | --- | --- |
| 105 | `400/418/02/04` | `100g` | 바나나 / 바나나 / 상품 | banana |
| 106 | `200/258/01/04` | `1kg` | 깐마늘 / 깐마늘 / 상품 | garlic |
| 107 | `200/232/01/04` | `1kg` | 당근 / 당근 / 상품 | carrot |
| 108 | `200/225/00/04` | `1kg` | 토마토 / 토마토 / 상품 | tomato |
| 109 | `100/151/00/04` | `1kg` | 고구마 / 밤고구마 / 상품 | sweetpotato |
| 110 | `200/246/00/04` | `1kg` | 대파 / 대파 / 상품 | greenonion |
| 111 | `200/213/00/04` | `100g` | 시금치 / 시금치 / 상품 | spinach |
| 112 | `200/242/03/04` | `100g` | 청양고추 / 청양고추 / 상품 | cheongyang |
| 113 | `200/214/01/04` | `100g` | 상추 / 적상추 / 상품 | lettuce |
| 114 | `300/316/00/04` | `150g` | 팽이버섯 / 팽이버섯 / 상품 | enoki |

ID 규칙:

- 서비스 카탈로그 ID는 마이그레이션에 **명시**한다. 자동 증가에 맡기지 않는다(환경마다 같아야 한다).
- 품목은 101부터(일회용 검증 DB의 1~4와 구분), **103·104는 2단계(배추·무) 예약**이며 행을 넣지 않았다. 2026-12-11의 품목은 105~114를 명시했고 115~999는 앞으로 명시 ID로 더할 자리다. 지역도 101~105로 명시했고 2026-12-07에 106~114를 같은 방식으로 이었다(내부 값, 외부 식별자는 `source_region_code`). 지역 ID 115~999는 앞으로 명시 ID로 더할 자리다.
- 마이그레이션은 마지막에 `price_item`·`price_region`의 `AUTO_INCREMENT`를 **1000**으로 올린다. 올리지 않으면 ID 없이 INSERT한 행이 다음 값(품목 103, 지역 106)을 받아 예약 범위를 차지한다. `V202612071000`은 이 값을 다시 올리지 않는다: 이미 1000이고, 명시 ID(106~114) INSERT는 `AUTO_INCREMENT`를 바꾸지 않는다(마이그레이션 테스트가 1000 유지를 확인한다). 이 마이그레이션에는 `ALTER`가 없어 충돌하면 9행이 통째로 되돌려진다. 1000은 BE 선택이며, 명시 ID로 관리하는 서비스 카탈로그(100번대)와 자동 증가 행을 나누고 단계가 늘 여유를 남긴 값이다. 이미 1000 이상의 행이 있는 DB는 그 다음 값부터 받는다.
- 이 설정은 ID를 생략한 INSERT만 막는다. 예약 ID를 **명시**한 INSERT는 막지 않으므로 수동으로 행을 더할 때 예약 ID를 쓰지 않는다.
- MySQL의 `ALTER TABLE`은 암묵 커밋을 일으키므로 두 문장은 두 INSERT 뒤 파일 맨 끝에 둔다.
- 한 번 쓴 ID의 뜻(원천 값·단위)을 바꾸지 않는다. 단위가 바뀌면 새 ID다(W1).
- 시각은 `UTC_TIMESTAMP(6) + INTERVAL 9 HOUR`(KST 벽시계, 세션 시간대와 무관).

**충돌 처리:** `INSERT IGNORE`·`ON DUPLICATE KEY UPDATE`를 쓰지 않는다. 같은 ID, 같은 `source_region_code`, 같은 품목 코드·단위의 행이 이미 있으면 **마이그레이션이 실패해 앱이 기동하지 않고**, 기존 행은 바뀌지 않으며 이 마이그레이션이 넣던 행은 모두 되돌려진다(INSERT 실패의 경우. 두 INSERT 뒤의 `ALTER TABLE`이 실패하면 초기 행은 이미 커밋돼 남으므로, 다시 적용하기 전에 사람이 그 7행을 확인·삭제해야 한다). 값이 완전히 같은 행이어도 실패한다. 이유: 덮어쓰면 다른 ID를 참조하는 실측·예측·게시글의 뜻이 바뀌고, 건너뛰면 환경마다 `itemId`가 달라진다. 운영 DB의 두 테이블은 비어 있는 것으로 전달받았다(이 작업에서 확인하지 않음).

배포 전 점검(읽기 전용, 두 결과 모두 0이어야 한다):

```sql
SELECT COUNT(*) FROM price_region
 WHERE id BETWEEN 101 AND 105 OR source_region_code IN ('3211','3214','3311','3511','3711');
SELECT COUNT(*) FROM price_item
 WHERE id IN (101, 102)
    OR (category_code, product_code, variety_code, grade_code, unit)
       IN (('200','245','00','04','1kg'), ('400','411','05','04','10개'));
```

`V202612071000`(9곳 추가) 배포 전 점검(읽기 전용, 이미 `V202612051000`이 적용된 DB에서. 0이어야 한다):

```sql
SELECT COUNT(*) FROM price_region
 WHERE id BETWEEN 106 AND 114
    OR source_region_code IN ('3111','3112','3138','3145','3411','3613','3714','3814','3911');
```

`V202612111000`(품목 10종) 배포 전 점검(읽기 전용, 이미 `V202612071000`이 적용된 DB에서. 0이어야 한다):

```sql
SELECT COUNT(*) FROM price_item
 WHERE id BETWEEN 105 AND 114
    OR (category_code, product_code, variety_code, grade_code, unit)
       IN (('400','418','02','04','100g'), ('200','258','01','04','1kg'), ('200','232','01','04','1kg'),
           ('200','225','00','04','1kg'), ('100','151','00','04','1kg'), ('200','246','00','04','1kg'),
           ('200','213','00','04','100g'), ('200','242','03','04','100g'), ('200','214','01','04','100g'),
           ('300','316','00','04','150g'));
```

충돌하면 `INSERT` 한 문장이 통째로 되돌려지고(`ALTER` 없음) 앱이 기동하지 않는다.

**품목 10종의 운영 반영 순서(SCRUM-124):**

1. **이 변경을 BE에 먼저 배포한다.** 새 `app`이 기동하면서 마이그레이션(품목 12행)과 목록 `service-actual-v3`가 함께 켜진다. 일회성·일일 적재 컨테이너도 이 변경이 든 이미지여야 한다(Flyway는 검증만 하고, 목록 범위는 이미지 안의 파일이 정한다).
2. **새 품목의 과거 실측을 적재한다.** 그전까지 새 품목은 I-1·게시글 품목 태그(`price-catalog`일 때)·AI 도우미의 지원 목록에 보이지만 가격이 없다(I-2는 그 품목을 빼고, I-3은 `latest:null, prices:[]`).
3. **그 뒤에 ML 이미지를 교체한다**(일일 수집·`service-forecast`가 166조합). 순서가 바뀌면 BE 카탈로그에 없는 시리즈가 예측 산출물에 있어 **예측 배치 전체가 실패한다**(`docs/verification/SCRUM-122-service-forecast-load.md` 2.1).

BE를 이 변경 앞의 이미지로 되돌려도 `price_item` 10행은 남는다(그 이미지의 목록에 없어 제공하지 않는다. 이미 적용된 새 마이그레이션 버전을 옛 이미지의 Flyway가 어떻게 다루는지는 이 작업에서 확인하지 않았다).

**9곳 추가의 운영 반영 순서(2026-12-07 코드로 확인한 사실):** 서비스 `app`은 기동할 때 Flyway를 적용하고(`spring.flyway.locations`만 있고 끄지 않음), 그 뒤 제공 목록을 DB와 대조한다. 그래서 새 이미지가 뜨는 순간 **마이그레이션(지역 14행)과 목록 `service-actual-v2`가 함께** 켜진다. 일회성·일일 적재 컨테이너(`compose.price-load-once.yaml`)는 Flyway를 검증만 하므로(SCRUM-72 9장) **앱이 먼저 새 이미지로 떠서 마이그레이션한 뒤에** 돌려야 한다. 새 지역의 과거 가격은 그다음에 적재한다. 마이그레이션 직후부터 과거 가격 적재 전까지 새 지역 9곳은 I-0에 보이고 I-1은 101·102를 내려주지만 가격이 없다: I-2 `baseDate:null, items:[]`, I-3 `latest:null, prices:[]`(200, 오류 아님. 통합 테스트로 확인). 그 사이 새 지역을 고르는 요청은 가격 없는 정상 응답을 받는다. 수집 결과에 새 지역이 없어도 적재는 실패하지 않고 "목록의 활성 조합이 표본에 없습니다" WARN과 기록(`listSeriesNotInSample`, `missingListSeries`)만 남긴다.

**적재 경로가 새 지역에 필요로 하는 것(코드 확인):** `price_region` 행과 제공 목록 조합뿐이다. 시장(`price_source_market`)은 시드가 없고 적재가 수집 행의 시장명·시장코드로 **그 지역 아래에 자동 등록**한다(`ActualLoadService.Markets`). 따라서 시장 시드·ML 시장 코드 목록이 이 변경에 필요하지 않다. 시장이 1곳뿐인 지역(성남·용인·천안·안동 등)의 지역 대표값은 정의돼 있다: 중앙값 계산은 유효 시장 수가 홀수면 가운데 값이므로 1곳이면 그 시장의 값 그대로다(`ActualSnapshotReader.day`, `valid_market_count`는 CHECK로 1 이상이면 된다. 2곳이면 두 값의 평균, 하한 규칙 없음).

실패했다면 충돌 행을 사람이 확인·정리한 뒤 다시 적용한다. MySQL에서는 Flyway 이력에 실패 기록이 남을 수 있어 `repair`가 필요하다(`ServiceCatalogMigrationTest`가 정리 → `repair` → 재적용을 확인). 이미 수동 카탈로그를 넣은 개발·검증 DB도 같은 이유로 실패하므로 일회용 DB는 새로 만든다.

## 4. 원천 시장 `price_source_market` (D17)

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `id` | BIGINT PK | N | |
| `region_id` | FK `price_region` | N | 원천 응답의 지역 소속. 다른 지역으로 옮기지 않는다 |
| `market_code` | VARCHAR(10) as_cs | Y | 공식 코드표에서 **지역코드 + 시장명**으로 확인한 시장코드. `UNKNOWN`이면 NULL |
| `market_code_status` | VARCHAR(10) as_cs | N | `CONFIRMED` \| `UNKNOWN` |
| `source_market_name` | VARCHAR(100) as_cs | N | 응답 `marketname` **원문**(트림·정규화 없음, 빈 문자열 금지) |
| `unknown_market_name` | 생성 컬럼(STORED) | Y | `UNKNOWN`일 때만 `source_market_name`. 쓰지 않는다 |

관측일 컬럼은 두지 않는다. 시장을 처음·마지막으로 관측한 날짜가 필요해지면 저장하지 않고 원본 행(`price_daily_actual_market`이 가리키는 `price_daily_actual.price_date`)에서 계산한다. `first_observed_date`·`last_observed_date`는 채우는 코드도 읽는 코드도 없어 `V202612231000`에서 지웠다(SCRUM-175, 운영 절차: [SCRUM-175 관측일 컬럼 삭제](../deployment/SCRUM-175-drop-observed-dates.md)).

식별과 병합 금지:

- `CONFIRMED` = `(region_id, market_code)` 유일. `UNKNOWN` = `(region_id, source_market_name)` 유일(생성 컬럼 키). 지역이 다르면 같은 이름도 다른 시장이다(춘천·강릉 `중앙`, 춘천·포항 `E-유통`).
- **병합 컬럼이 없다.** 같은 지역에 같은 이름의 `UNKNOWN` 행과 `CONFIRMED` 행이 함께 있을 수 있고, 대소문자·끝 공백만 다른 이름도 별개 행이다. 예: 강릉 `C-유통`(UNKNOWN)은 강릉 A-유통이나 전주 C-유통(`0350401`)과 합치지 않는다.
- 나중에 UNKNOWN 시장의 공식 코드가 확인되거나 시장 이름이 바뀌어도 **기존 행을 고치거나 합치지 않는다.** 확인된 코드는 새 `CONFIRMED` 행으로 넣고, 둘의 관계는 검토 기록으로 남긴다(검토 기록 절차·테이블은 미정, 이 스키마에 없음).
- 강릉 `C-유통`처럼 공식 코드가 없는 `UNKNOWN` 시장의 유효 가격도 지역 대표값(§5.1 중앙값)과 `valid_market_count`·사용 시장에 포함한다. 표시는 "코드 미확인"(`UNKNOWN`, `market_code` NULL)으로 둔다(2026-12-05 고경민 승인).
- 스키마가 강제하는 것은 "병합·식별 컬럼 변경 없음"까지다(7장에서 이 테이블에 UPDATE 권한을 주지 않는 것과 함께). 현재 ML은 시장코드를 **지역 + 이름 정확 일치**로만 얻으므로 이름이 바뀐 응답은 기존 `CONFIRMED` 행으로 가지 않고 새 `UNKNOWN` 행이 된다(병합 금지와는 맞음). 이 사실을 남길 검토 기록이 없다는 점이 미결 #7이다.
- UNKNOWN 시장의 `market_code`는 빈 문자열이 아닌 `NULL`로 써야 한다(CHECK). ML 산출물의 `code=""`·`OFFICIAL_TABLE` 어휘는 적재 때 `NULL`·`CONFIRMED`로 바꿔야 한다.

## 5. 지역 대표 실측 (D18·D19)

### 5.1 `price_daily_actual` — 행 하나 = 지역·item·날짜의 대표값

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `region_id` / `item_id` | FK | N | |
| `price_date` | DATE | N | 원천 조사일(KST) |
| `status` | VARCHAR(20) as_cs | N | `TRADED` \| `MISSING` \| `COLLECTION_FAILED` |
| `price` | DECIMAL(14,4) | Y | 그날 유효 시장 가격의 **정확한 중앙값**(짝수 개면 가운데 두 값의 평균, 반올림 없음). `TRADED`만 값 있음, 양수 |
| `valid_market_count` | SMALLINT UNSIGNED | N | 중앙값에 쓴 유효 시장 수 |
| `missing_market_count` | SMALLINT UNSIGNED | N | 그날 원천 가격이 `-`인 시장 수 |
| `calc_rule_version` | VARCHAR(40) as_cs | N | 대표값 산출 규칙 버전(ML 발급). 표시 규칙 버전과 별개. 서비스 이름은 `REGION_MEDIAN_V1`(2026-12-05 사용자 결정, 적재 때 실행 설정으로 주며 코드 기본값 없음). ML 실험의 `REGION_MEDIAN_V1_PROVISIONAL`은 실험용 이름 |
| `collection_ref` | VARCHAR(128) as_cs | Y | 근거 수집 실행·시도 식별자. 발급 주체·형식은 미결(#5·#20). `COLLECTION_FAILED`는 필수, 다른 상태는 선택 |

- 유일 키: `(region_id, item_id, price_date)`. I-3 기간 조회와 D33 "직전 유효 거래가" 조회가 이 키의 범위 스캔이다.
- I-2(최신가)와 지켜보기 최신 실측은 품목·계열마다 이 키를 뒤에서부터 읽는 `LATERAL` 조인이다(SCRUM-175). I-2는 지역·품목·기준일·행(직전 유효 거래가 포함)의 4쿼리로 품목 수와 무관하다. `LATERAL` 안에서는 `ORDER BY`에 키의 세 열을 모두 적고 `FORCE INDEX FOR JOIN`으로 이 키를 지정한다(빠지면 계열 이력이나 인덱스 전체를 읽는다). 측정: [SCRUM-175 최신 거래가 조회](../verification/SCRUM-175-latest-price-query.md).
- 시장 단위 `-`와 지역 대표값 `MISSING`은 다르다. 그날 일부 시장만 `-`면 나머지 유효 시장의 중앙값으로 `TRADED`이고 `-` 수만 기록한다.

### 5.2 결측 · 없음 · 수집 실패 (CHECK `ck_price_daily_actual_status`)

| 상황 | 저장 | `price` | `valid_market_count` | `missing_market_count` | `collection_ref` | I-3 반환 |
| --- | --- | --- | --- | --- | --- | --- |
| 유효 가격 시장 1곳 이상 | `TRADED` | > 0 (NOT NULL) | ≥ 1 | ≥ 0 | 선택 | `price`(표시 반올림), `TRADED` |
| 그날 원천 행이 있는 시장이 모두 `-` | `MISSING` | NULL | 0 | ≥ 1 | 선택 | `price:null`, `MISSING` |
| 수집 실패(실행 근거 있음) | `COLLECTION_FAILED` | NULL | 0 | 0 | **필수** | `COLLECTION_FAILED` |
| 그 날짜에 원천 행 없음(주말·비수기 등) | **행 없음** | — | — | — | — | 반환하지 않음(`MISSING`·휴장으로 채우지 않음) |
| 휴장·미거래 | 만들지 않음 | — | — | — | — | `CLOSED`·`NO_TRADE`는 CHECK로 거부 |

- 0원으로 바꾸지 않고 0원 유효 가격도 저장하지 않는다(W6, `TRADED`는 `price > 0`). 현재 ML 코드로 0원·소수 가격이 `TRADED`로 가지 않는 결과는 성립하지만,
  걸러지는 위치는 정규화가 아니라 집계다(2026-12-02 정정, ML PR #17 검토 F3, ML `dev` `d05ca24` 코드로 확인):
  - 정규화 `kamis_quality.parse_price`(`kamis_quality.py:81-96`)는 숫자(천 단위 쉼표 허용)와 선택적 소수부를 받는 정규식이라 `"0"`·`"1,234.5"`·`"1234.0"`을 **VALID**로 분류한다.
    음수 기호 등 형식 밖 문자열은 `INVALID`(격리 `QUARANTINE_INVALID_PRICE`), `-`는 `DASH`, 빈값은 `EMPTY`이며 0으로 바꾸지 않는다(`kamis-source-contract.md` §4.2).
    0·소수 VALID 행은 격리되지 않고 `market_rows.csv`에 `price_krw` = `"0"`·`"1234.5"`처럼 남는다.
  - 지역 집계 `region_daily.aggregate`(`region_daily.py:163-169`)는 VALID 행의 `price_krw`가 숫자로만 된 문자열이 아니면 `VALID_WITHOUT_INTEGER_PRICE`, 정수가 0 이하이면
    `NONPOSITIVE_PRICE`로 `AggregationError`를 내 **집계 실행 전체를 중단**한다(해당 시장만 빼는 격리가 아님). 그래서 0원 시장 하나가 있으면 그 입력 전체에서 실측 행이 나오지 않는다.
  - 매핑 문서 §3.1의 "VALID는 양의 정수만 통과"도 같은 축약 표현이며 이 문서가 고치지 않는다(ML 문서).
  - 원천 0원을 다른 상태로 표현할지, 실행 전체 중단을 유지할지는 정하지 않았다(팀 교차 확인 대상, 이 정정은 정책을 바꾸지 않는다).
- 자료가 하나도 없는 유효 조합은 I-3에서 `latest:null, prices:[]`이다(행 0건).
- `calc_rule_version`은 `COLLECTION_FAILED`에도 NOT NULL이다. 산출이 없는 행에 무엇을 적을지는 미결 #4에 포함한다.

### 5.3 `price_daily_actual_market` — 사용 시장 이력 (D18)

PK `(daily_actual_id, source_market_id)`, `region_id`를 함께 저장해 복합 FK `(daily_actual_id, region_id)`·`(region_id, source_market_id)`로
**같은 지역의 실측·시장만** 연결된다. 행 수 = `valid_market_count` 일치는 CHECK로 표현할 수 없으므로 적재기가 실측 행과 같은 트랜잭션에서 보장한다.
`MISSING`·`COLLECTION_FAILED` 행은 링크 0건이다. 공개 API에는 노출하지 않는다("조사 시장 N곳 기준" 화면 표기는 검토 중, D18).

### 5.4 재실행 규칙 (W2, 같은 키 `(region_id, item_id, price_date)`)

내용 비교 값 = `status`, `price`, `valid_market_count`, `missing_market_count`, `calc_rule_version`, 사용 시장 집합(링크의 `source_market_id` 집합).
`collection_ref`는 근거 식별자이며, **기존 `TRADED`/`MISSING` 행의 내용 비교 값에는 넣지 않는다**(2026-12-02 SCRUM-40: Notion `SCRUM-40 · collection_ref 발급과 실측 정정 경계`에서 경민님이 채택한 방향 — `collection_ref`만 다르고 가격·상태·사용 시장·산출 규칙이 같으면 실측 행을 유지하고 수집 이력만 기록한다. 같은 Notion 행이 `논의 중`이고 BE·ML 공동 확인 전이라 팀 합의가 아니다).
이 "변경 0행" 규칙은 **기존 `TRADED`/`MISSING` 행에만** 적용한다. 기존 `COLLECTION_FAILED` 행에 다른 실패 근거가 다시 오는 경우는 이 규칙으로 읽지 않고 미결 #18로 분리한다(실패 행은 가격 NULL·시장 수 0·0·링크 0이라 `collection_ref` 말고는 비교 값이 달라질 일이 거의 없어, 이 규칙을 확장하면 #18이 사실상 결정된다).

| 기존 → 새 입력 | 동작 |
| --- | --- |
| 없음 → 무엇이든 | 실측 INSERT + 링크 INSERT (한 트랜잭션) |
| 기존 `TRADED`/`MISSING`과 내용 비교 값이 모두 같음(`collection_ref`가 같든 다르든·NULL이든) | **변경 0행** — `updated_at`도 바꾸지 않는다(단순 `ON DUPLICATE KEY UPDATE updated_at=…` 금지). 값 비교 후 같으면 쓰지 않는다. 기존 `collection_ref`(NULL 포함)를 그대로 두고, 새 `collection_ref`는 수집 감사 산출물(§5.5 보관 위치)에 수집 이력으로만 남긴다 |
| `COLLECTION_FAILED` → `TRADED`/`MISSING` | 허용. 실측 UPDATE + 새 링크 INSERT (한 트랜잭션). 정정 승인 불필요. 이때 행의 `collection_ref`에 저장할 값(실패 때 값 유지·새 식별자·NULL 중 무엇인지)은 **미결** — `collection_ref` 형식·근거를 BE·ML이 공동 확인하기 전까지 정하지 않는다(#5·#20) |
| `COLLECTION_FAILED` → `COLLECTION_FAILED`(다른 실패 근거가 다시 옴) | **정하지 않음**(#18). 위 `TRADED`/`MISSING`의 "변경 0행" 행을 확장하지 않는다. `collection_ref` 갱신 여부·`updated_at` 처리는 미결 |
| `TRADED`/`MISSING` → `COLLECTION_FAILED` | **쓰지 않는다.** 나중 실패는 기존 값을 덮지 않으며, 실패 사실은 수집 감사 산출물에만 남는다 |
| `TRADED`/`MISSING`의 내용 비교 값이 다른 새 값 | 자동 적용하지 않는다. **승인된 정정(§5.5)**으로만 적용하고, 승인 전에는 쓰지 않고 보고한다 |
| 기존 행이 이번 입력에 없음 | 손대지 않는다(실측 DELETE 권한 없음) |

### 5.5 승인된 정정 (W3) — 감사 기록 계약

정정 = 기존 `TRADED`/`MISSING` 행의 내용 비교 값(§5.4)을 바꾸는 것(재수집 결과 차이, 산출 규칙 개정, 사용 시장 집합 변경 포함). `collection_ref`만 바꾸는 재수집은 정정이 아니다.

**보관 위치:** 새 DB 테이블이나 새 외부 저장소를 만들지 않는다. 기존 수집 감사 산출물(ML의 원천 보존 경로: 인증값 제거 원본 + manifest + 체크섬,
git 제외·접근 제한, 배타 생성으로 쓰고 덮어쓰거나 지우지 않음)에 정정 기록 파일을 같은 규칙으로 추가한다. 통합 단계의 접근 제한 저장소·외부 백업은
원천 보존과 같은 결정(D19·D23)을 따르며 이 계약이 새로 프로비저닝하지 않는다.

**정정 기록 한 건 = 실측 키 하나의 정정 한 번.** 필수 필드:

| 필드 | 내용 |
| --- | --- |
| `correction_id` | 적재기가 발급하는 고유 식별자. 파일 이름에도 포함 |
| `key` | `source_region_code`, `category_code`/`product_code`/`variety_code`/`grade_code`/`unit`, `price_date`, 그리고 적용 시점의 `region_id`·`item_id`·`price_daily_actual.id` |
| `before` | 적용 직전 DB 값: 비교 값 전체(가격은 정확한 십진 문자열) + 사용 시장 집합(시장마다 `source_market_id`, `market_code_status`, `market_code`, `source_market_name` 원문) + 행의 `collection_ref`(감사 항목, 아래 주). 기존 값이 `NULL`이면 `NULL`로 그대로 적는다 |
| `after` | 적용할 값: `before`와 같은 형식. `collection_ref`도 포함하며, 승인 후 행에 실제로 저장할 값(기존 값 유지·새 식별자·`NULL` 중 무엇인지)은 **미결**(#5·#20)이라 이 계약이 정하지 않는다 |
| `rule_revision` | `calc_rule_version` 이전 값 → 새 값(같으면 같은 값을 둘 다 적음)과 개정 사유 |
| `evidence` | 새 값의 근거: `collection_ref`(들)와 근거 원본·manifest의 SHA-256 |
| `approval` | 승인자 식별, 승인 시각(KST), 사유. 정정 근거 검토는 이영후(SCRUM-71), 정정 승인은 고경민(SCRUM-45) |
| `recorded_at` | 기록 시각(KST) |
| `record_sha256` | 기록 본문의 체크섬(manifest와 같은 방식) |

`before`/`after`의 `collection_ref`는 정정 전후를 감사로 복원하기 위한 항목이다. §5.4가 `collection_ref`를 기존 행의 내용 비교 값에서 제외하는 것과 별개이며, §5.4의 비교 값 정의를 바꾸지 않는다. 비교 값에서 제외했더라도 정정 기록의 `before`/`after`에서 `collection_ref`를 빼지 않는다.

**적용 순서:**

1. 정정 기록을 배타 생성으로 쓰고 체크섬을 남긴다(쓰기 실패면 DB를 건드리지 않는다).
2. 한 트랜잭션에서: 실측 행을 `SELECT … FOR UPDATE`로 잠그고 현재 값·시장 집합이 `before`와 **같은지 확인**(다르면 롤백 후 중단·보고 — 그 사이 다른 쓰기가 있었다는 뜻) → 실측 행 UPDATE(`after`) → 그 실측의 링크 전체 DELETE → `after` 시장 집합 링크 INSERT → 커밋. 실측과 링크가 따로 바뀐 상태는 커밋되지 않는다.
3. 적용 여부는 DB 값과 `after`의 비교로 판정한다. 같은 정정을 다시 실행하면 DB가 이미 `after`와 같으므로 변경 0행(§5.4)이다. 2단계가 실패해 `before` 그대로면 기록은 미적용 의도로 남고 재시도할 수 있다.

## 6. 예측 (D18·D21, I-4)

### 6.1 `price_prediction_batch` — 행 하나 = 예측 실행 한 번

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `id` | BIGINT PK | N | |
| `batch_key` | VARCHAR(64) as_cs | N | ML이 발급하는 **고유 배치 식별자**. 유일. 재시도 때 같은 배치를 두 번 만들지 않기 위함 |
| `base_date` | DATE | N | 예측 기준일(KST) = API `baseDate` |
| `model_version` | VARCHAR(64) as_cs | N | API `modelVersion` |
| `status` | VARCHAR(20) as_cs | N | `RUNNING` \| `SUCCEEDED` \| `FAILED` |
| `generated_at` | DATETIME(6) | Y | 결과 생성 완료 시각(KST) = API `generatedAt`. `SUCCEEDED`면 필수 |

- 상태 의미: `RUNNING` = 결과 적재 중(API 비노출), `SUCCEEDED` = 정상 배치(API 선택 대상), `FAILED` = 실패(내부 상태, 공개 실패 사유 코드 없음). 정상 배치에 특정 item·지역·간격 결과가 없으면 그 조합은 "미생성"이며 API는 `available:false`, `predictions:[]`.
- **재생성·과거 기준일 재실행은 새 배치 행이다.** 같은 `base_date`·`model_version`의 배치가 여러 개 있을 수 있고 이전 배치·결과는 지우거나 덮어쓰지 않는다.
- 쓰기 순서(BE 제안, ML 확인 필요): `RUNNING`으로 배치 INSERT → 결과 INSERT → `SUCCEEDED` + `generated_at`(또는 `FAILED`)으로 UPDATE. 결과 INSERT와 `SUCCEEDED` 전환을 한 트랜잭션에 두면 결과가 일부만 있는 정상 배치가 생기지 않는다. `SUCCEEDED`에서 되돌리지 않는 것, 같은 `batch_key` 재시도·오래된 `RUNNING` 처리는 스키마가 강제하지 않으며 미결이다(8장 #16).
- 결과는 배치 FK(기본 동작 = 거부)로 묶여 있어 결과가 있는 배치는 지울 수 없다.

### 6.2 `price_prediction_result` — 행 하나 = 배치·item·지역·대상일·간격

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `batch_id` / `item_id` / `region_id` | FK | N | |
| `target_date` | DATE | N | 예측 대상일(KST) = API `predictions[].date` |
| `prediction_interval` | VARCHAR(20) as_cs | N | API `interval`(`INTERVAL`은 MySQL 예약어라 컬럼명을 바꿈). 운영의 값은 ML v2 머리의 `D1_D7_D14_D28`(SCRUM-122). 스키마는 값을 제한하지 않으며 주별은 미제공 |
| `predicted_price` | DECIMAL(14,4) | N | 원/단위. W5 규칙으로 변환한 값, 양수 |
| `lower_bound`, `upper_bound` | DECIMAL(14,4) | Y | 운영 참고용 산출물의 10~90% 구간(SCRUM-122, 보정되지 않음). 그 밖은 NULL. 둘 다 있거나 둘 다 NULL(적재기 규칙, DB CHECK 아님). 값이 있으면 W5 규칙으로 변환한 양수이고 `lower ≤ predicted ≤ upper` |
| `created_at` | DATETIME(6) | N | 적재 후 수정하지 않으므로 `updated_at` 없음 |

- 유일 키: `(batch_id, item_id, region_id, target_date, prediction_interval)`.
- CHECK: `ck_price_prediction_result_amounts_positive`(예측값 > 0, null이 아닌 구간 > 0), `ck_price_prediction_result_bounds`(순서).

**금액 변환 규칙 (W5, 적재기 책임)** — 예측값과 null이 아닌 각 구간 값에 같은 규칙을 적용한다:

1. 입력은 유한 수여야 한다. NaN·±Infinity는 거부.
2. **십진 표현으로 변환**한다: 이진 부동소수의 정확한 전개가 아니라 그 수의 최단 십진 표현 문자열을 쓴다(예: Python `Decimal(repr(x))`, Java `BigDecimal.valueOf(double)`). 이미 십진 수(Decimal 등)면 그대로 쓴다.
3. 원값을 검증한다: 각 값 **> 0**, 구간이 있으면 `lower ≤ predicted ≤ upper`.
4. **HALF_UP**으로 소수 넷째 자리에 맞춘다.
5. 반올림 후 다시 검증한다: 0 이하가 되면 거부, `DECIMAL(14,4)` 범위(정수부 10자리, 최대 `9999999999.9999`)를 넘으면 거부, 순서가 깨지면 거부.
6. 통과한 값을 정확히 소수 넷째 자리 십진 값으로 드라이버에 넘긴다(float 아님). DB가 다시 반올림할 일이 없어야 한다.

**거부 시 처리(작업 결정, ML 어댑터 `price-db-adapter-mapping.md` §6.2와 일치):** 제공된 예측값·구간 중 하나라도 위 규칙에서 거부되면
그 배치의 **결과 쓰기 트랜잭션 전체를 중단(롤백)**한다. 해당 행만 빼고 나머지를 쓰지 않는다. 결과 INSERT와 `SUCCEEDED` 전환은 같은 트랜잭션이므로
그 배치는 결과 0건인 채 **절대 `SUCCEEDED`가 되지 않는다**(최신 정상 배치 선택 대상이 아님). 이후 `FAILED`로 표시하는 것은 기존 흐름(별도 트랜잭션,
가능할 때)을 따르고, 표시하지 못해 남은 `RUNNING` 정리는 미결 #16이다.

**예측 없음은 오류가 아니다:** 모델이 어떤 item·지역·대상일·간격에 정상적으로 예측을 내지 않으면(예: ML `predict`가 `None`) 그 조합은 **행을 만들지 않는다**.
이것은 잘못된 숫자가 아니므로 위 거부·중단 대상이 아니며, 배치는 나머지 결과로 `SUCCEEDED`가 될 수 있다. 그 조합은 API에서 "미생성"(`available:false`, `predictions:[]`)이다.
반면 NaN·±Infinity·0 이하처럼 **값으로 제공됐지만 유효하지 않은 숫자**는 예측 없음으로 바꾸지 않고 거부한다.

구간(`lower_bound`·`upper_bound`): 운영 참고용 산출물(`SERVICE_REFERENCE`)의 값만 저장하며 점마다 둘 다 있거나 둘 다 NULL이다(NULL 구간은 거부 대상이 아님). 실험용 산출물에 구간 값이 있으면 거부한다. 참고용 구간이며 보정·검증된 예측구간이 아니다.

**운영 참고용 배치(SCRUM-122):** `batch_key`·`model_version`·`generated_at`은 ML v2 머리의 값이다. `batch_key`는 모델·기준일마다 하나이므로 같은 날 새로 만든 산출물은 `generated_at`이 달라 거부되고, `FAILED`가 된 키는 다시 쓸 수 없다(8장 #16). 6.1의 "재생성은 새 배치 행"은 키가 다를 때의 이야기다. 받는 산출물·거부 코드·설정은 `../verification/SCRUM-122-service-forecast-load.md`.

### 6.3 최신 정상 배치 선택 (W7)

```sql
SELECT b.id FROM price_prediction_batch b
WHERE b.status = 'SUCCEEDED'
  AND EXISTS (SELECT 1 FROM price_prediction_result r
              WHERE r.batch_id = b.id AND r.item_id = ? AND r.region_id = ? AND r.prediction_interval = ?)
ORDER BY b.base_date DESC, b.generated_at DESC, b.id DESC
LIMIT 1;
```

`base_date` 우선인 이유: `generated_at`만으로 고르면 과거 기준일 재실행(백필)이 늦게 생성됐다는 이유로 오늘 기준일 배치를 이긴다.
같은 기준일 안에서는 나중에 생성된 재생성이 이기고, 생성 시각까지 같으면 `id`가 큰 쪽이다. 배치가 없으면 I-4 메타 필드는 `null`.
I-4는 이렇게 고른 배치의 `base_date`가 서비스 날짜(KST 오늘)보다 8일 이상 지났으면 배치가 없는 것과 같이 답한다(7일 전까지 표시, `docs/price/price-read-api.md` 8.2). 조회 쪽 표시 규칙이며 오래된 배치·결과는 이력에 남긴다.
이 스키마 작업에서 API 구현은 범위 밖이었고, 이후 I-4 조회(SCRUM-46, 기본 꺼짐. 운영 참고용 SCRUM-122)가 이 쿼리를 따른다(`docs/price/price-read-api.md` 8장).

## 7. 계정·권한 요구 (문서만, GRANT·계정 생성은 범위 밖)

Notion 방향(결정완료(변경 가능)): ML 전용 계정은 필요한 가격·수집·예측 테이블에만 조회·쓰기, **DDL 없음**. BE 계정은 읽기 중심. 계정 이름은 미정(초안의 `ah_ml_writer`는 결정된 적 없음).
아래 표는 그 방향을 이 스키마에 맞춘 최소 권한이다. DELETE 범위(W4)·카탈로그 SELECT만(W1)은 작업 결정이고, 나머지 세부는 BE 제안이다(미결 #1).

| 테이블 | ML 계정 최소 권한 | 이유 |
| --- | --- | --- |
| `price_region`, `price_item` | SELECT | 카탈로그는 BE 카탈로그 관리자가 등록(W1). ML은 코드 → ID 조회만 |
| `price_source_market` | SELECT, INSERT — **UPDATE 없음** | 새 시장(UNKNOWN 포함) 등록. 등록한 행은 고치지 않는다(식별 컬럼(지역·코드·상태·원문 이름)의 병합·이름 덮어쓰기를 권한으로 막는다) |
| `price_daily_actual` | SELECT, INSERT, UPDATE | `COLLECTION_FAILED` → 유효 갱신(§5.4), 승인된 정정(§5.5) |
| `price_daily_actual_market` | SELECT, INSERT, **DELETE** | 정정 시 링크 원자 교체(§5.5). **ML의 DELETE는 이 테이블에만**(W4) |
| `price_prediction_batch` | SELECT, INSERT, UPDATE(`status`, `generated_at`, `updated_at`) | 상태 전이 |
| `price_prediction_result` | SELECT, INSERT | 이력 보존 — UPDATE·DELETE 없음 |
| `flyway_schema_history` | SELECT | 적재기 시작 시 스키마 버전 가드(`local-db-integration.md` 4-4). 기대 버전 = 이 마이그레이션 `202612011700` 이상 |
| 그 밖의 모든 테이블(회원·커뮤니티·알림 등) | 없음 | |
| 전역 | DDL(CREATE/ALTER/DROP/INDEX/REFERENCES)·GRANT OPTION·FILE 없음 | Flyway만 스키마 변경 |

BE 앱 계정은 가격 테이블에 SELECT면 충분하다(이 이슈 범위에서 쓰지 않음). 현재 로컬은 compose 계정 하나가 Flyway·앱을 겸하며 권한 분리는 강제되지 않는다(ML 문서 B3·V-5와 같은 한계).

## 8. 미결 (정하지 않음 — 확정 아님)

번호는 이전 판과 같게 유지한다. §0으로 옮긴 항목은 "→ W"로 표시했다(작업 결정, 팀 교차 확인 전).

| # | 항목 | 이 스키마의 처리 | 결정 주체 |
| --- | --- | --- | --- |
| 1 | 테이블·컬럼·인덱스·상태 문자열·계정 이름, 7장 권한 세부 | BE 제안 | BE·ML 공동 검토 |
| 2 | 지원 지역·품목·간격(카탈로그 데이터), 카탈로그 등록 수단. (서비스 지역 14(5 + 2026-12-07의 9)·품목 12(2 + 2026-12-11의 10)는 §3.3 초기 데이터, 목록은 2026-12-05·12-07·12-11 BE 승인. 2단계·간격은 미정) | 1단계 초기 행, `active` 플래그 | BE·ML |
| 3 | `prediction_interval` 허용 값, 주별 날짜 기준 | 문자열, 값 CHECK 없음 | D21·D22 |
| 4 | `COLLECTION_FAILED` 행의 `calc_rule_version` 값, 표시(HALF_UP) 규칙 버전 저장 위치. (서비스 산출 규칙 이름은 2026-12-05 `REGION_MEDIAN_V1`로 결정, §5.1) | 산출 규칙 버전만 저장. 표시 규칙은 API 계층 | D18 |
| 5 | 수집 실행 기록 테이블(재시도·실패·원본 연결), `collection_ref`·`correction_id` 형식. (수집 manifest ML 발급은 결정) | 문자열 참조만. 실행 테이블 없음, 정정 기록은 감사 산출물(§5.5) | D19·D23 |
| 6 | ~~"최신 정상 배치"의 정렬~~ | → W7 | — |
| 7 | 시장 이름 변경·재등장 검토 기록 절차·테이블 | 없음(병합 금지만 강제) | D17 |
| 8 | 시장 단위 원천 관측(L1) 저장 여부 | 없음 | BE·ML |
| 9 | 정보 마감 시점·마지막 유효 관측일 저장(D18·D20) | 없음(실험 가정만 존재) | D18·D20 |
| 10 | `target_date`와 `base_date` 관계(같은 날 허용 여부). (음수·0 예측값은 → W5·W6) | CHECK 없음 | ML·팀 |
| 11 | ~~`price_daily_actual_market` DELETE 권한~~ | → W4 | — |
| 12 | 원천 자동 삭제 기간, 운영 수집 시각·재시도 횟수, 모델 저장소(D24), EC2 사양·백업 | 범위 밖 | 15·결정 DB |
| 13 | ~~예측값 저장 정밀도·양자화~~ | → W5 | — |
| 14 | ~~새 `price_item` 행을 누가 넣는가~~ | → W1 | — |
| 15 | ~~0원 유효 가격·저장 금액 부호~~ (원천 0원을 다른 상태로 표현할지는 교차 확인 대상, §5.2) | → W6 | — |
| 16 | 같은 `batch_key` 재시도 시 `RUNNING`/`FAILED` 처리, 오래된 `RUNNING` 정리, `SUCCEEDED` 되돌림 금지. (W5 거부 시 처리는 → W5: 결과 쓰기 트랜잭션 전체 중단, 배치는 `SUCCEEDED` 불가, §6.2) | 스키마 강제 없음 | BE·ML |
| 17 | `active=false` 지역·품목에 실측·예측을 써도 되는가. (시장 관측일 저장은 컬럼 삭제로 해당 없음, §4) | 강제 없음 | BE·ML (D17) |
| 18 | 기존 `COLLECTION_FAILED` 행에 다른 실패 근거가 다시 기록될 때 `collection_ref` 갱신 여부·`updated_at` 처리 | 정하지 않음(W2는 유효 → 실패 덮기만 금지). §5.4의 `TRADED`/`MISSING` "변경 0행" 규칙은 이 경우에 적용하지 않는다 | BE·ML |
| 19 | ~~정정 승인자 역할(누가 승인하는가)~~ → 근거 검토 이영후(SCRUM-71), 승인 고경민(SCRUM-45). 적재기는 SCRUM-72에서 구현됐고(`docs/verification/SCRUM-72-be-batch-load.md`) 정정 경로(§5.5)만 미구현 | 기록 필드만 정함(§5.5) | — |
| 20 | (2026-12-02 추가, ML PR #17 검토 F8; 같은 날 SCRUM-40 방향 반영) 이전에는 §5.4 비교 값에 `collection_ref`가 들어 있어, 값·상태·시장 집합이 같은 재수집이 실행마다 다른 `collection_ref`를 채우면 "다른 값"이 되어 §5.5 승인된 정정을 요구했다. **방향(경민님 채택, Notion `논의 중`, 공동 확인 전):** 기존 `TRADED`/`MISSING` 행에서 `collection_ref`만 다르면 실측 행을 유지하고 수집 이력만 기록한다(§5.4). 기존 `COLLECTION_FAILED` 행의 반복 실패에는 확장하지 않는다(#18). **여전히 미결:** `collection_ref` 형식·발급 담당, `COLLECTION_FAILED` → `TRADED`/`MISSING` 때 행에 저장할 `collection_ref` 값, 기존 `NULL` 행에 첫 `collection_ref`를 채울지(지금은 채우지 않음), 수집 이력을 감사 산출물 어디에 어떤 키로 남길지, `collectedAt`의 출처(DB에 근거 컬럼 없음) | 기존 `TRADED`/`MISSING`의 내용 비교 값에서 `collection_ref` 제외(§5.4) | BE·ML (#5·#18, 매핑 A10·A11과 함께) |

## 9. 검증

`PriceSchemaTest`(Testcontainers MySQL 8.4, Flyway 적용, 테스트 전용 합성 카탈로그):

- Flyway 이력에 `202612011700 create price` 성공 기록.
- 카탈로그: 단위만 다른 item은 별개 행, 지역코드·item 조합 유일, 빈 코드 거부.
- 시장: UNKNOWN 지역 + 원문 이름 유일, 다른 지역·대소문자·끝 공백·같은 이름 CONFIRMED는 별개 행(병합 없음), 공식 코드 지역 내 유일, 상태·코드 조합 CHECK, CONFIRMED 행의 UNKNOWN 키는 NULL.
- 실측: 중앙값 `2985.5` 정확 저장, 상태별 가격(0원 거부)·시장 수·`collection_ref` CHECK, `CLOSED`·`NO_TRADE`·소문자 상태 거부, 날짜 키 유일, 사용 시장 이력의 지역 일치(복합 FK).
- 예측: 배치 키 유일, `SUCCEEDED` 생성 시각 필수, 같은 기준일 재생성 허용, 결과 유일 키, 결과 있는 배치 삭제 거부, 구간 순서 CHECK, 양수 CHECK(`0.0000`·음수 예측값·0 구간 거부, `0.0001` 허용), 6.3 선택 쿼리(재생성 우선·백필 무시·FAILED/RUNNING·조건 불일치 배치 제외).

2026-12-02 문서 정정(SCRUM-66)의 근거 확인: ML 로컬 저장소 `d05ca24`(PR #17 병합, fetch 없음)를 `git show`로 읽고, 그 커밋의 `src`를 저장소 밖에 풀어
`parse_price`·`aggregate`를 직접 호출해 §5.2 서술을 확인했다(`parse_price("0")`·`("1,234.5")` = VALID, 집계 `NONPOSITIVE_PRICE`·`VALID_WITHOUT_INTEGER_PRICE`, 10건 통과).
이 정정은 문서만 바꾸며 마이그레이션·테스트·코드·실제 DB 상태와 무관하고, 팀 전체 승인을 뜻하지 않는다.

스키마 테스트가 다루지 않는 것: §5.4 재실행·§5.5 정정·W5 변환과 거부 시 트랜잭션 중단은 적재기 규칙이라 적재기 구현 때 그 테스트로 검증한다(적재기는 이 이슈 범위 밖).
Docker가 없으면 이 테스트는 건너뛰어진다(`disabledWithoutDocker`).

아래 2026-12-02 두 문단은 그 시점의 정정 이력이다. 이후 결정은 문서 머리말(2026-12-03 전달)을 본다.

2026-12-02 문서 정정(SCRUM-40): §5.4·§8 #18·#20과 `collection_ref` 컬럼 설명만 바꿨다. 근거는 Notion `SCRUM-40 · collection_ref 발급과 실측 정정 경계`(경민님 채택, `논의 중`)와 ML 매핑 문서 개정의 검토(ML `a877dfc`: §5.3 "같은 내용 무변경" 행은 `TRADED`/`MISSING`에만 적용, 반복 실패는 #18)이며, 마이그레이션·테스트·코드·실제 DB와 무관하고 팀 전체 승인을 뜻하지 않는다. 이 변경으로 운영 매핑·목록·`collection_ref` 발급 형식·정정 승인자·적재 구현은 확정되지 않는다.
그 정정 시점의 구현은 가격 스키마 마이그레이션과 `PriceSchemaTest`뿐이었다. 이후 읽기 API(SCRUM-41, 기본 꺼짐)가 추가됐지만 서비스 적재기는 없다(SCRUM-72에서 local·test 전용 검증용 적재 경로만 추가, `docs/verification/SCRUM-72-be-batch-load.md`. §5.5 정정은 구현하지 않음). 2026-12-07 갱신: SCRUM-72의 `prod` 실측 적재 경로는 운영에서 실행되고 있다(마스터 확인, `docs/verification/SCRUM-94-real-sample-load-evidence.md` 10장). 2026-12-23 기준: §5.4(재실행 멱등·실패가 기존 값을 덮지 않음·값이 다르면 `UNAPPROVED_ACTUAL_CHANGE` 거부)는 SCRUM-72 적재기가 구현해 통합 테스트로 검증했다(`docs/verification/SCRUM-72-be-batch-load.md` 4.2). §5.5 승인된 정정은 구현하지 않았고 계약 방향으로만 남아 있다. §5.5 정정 기록의 `before`/`after` 값(`collection_ref` 포함)은 이 정정으로 바뀌지 않았다.
