# 출하 전 시세 지켜보기 API (SCRUM-118, 과제 명세 F1301~F1305 대응)

| 항목 | 값 |
| --- | --- |
| Jira | 스토리 SCRUM-117 · BE SCRUM-118 · FE SCRUM-119 (에픽 SCRUM-12) |
| 계약 | [`docs/watch/shipment-watch-contract.md`](shipment-watch-contract.md) **v1.1(2026-12-10)**. 이 문서는 그 요약과 BE 구현 선택이다. 어긋나면 계약이 맞다 |
| 상태 | BE·FE 구현 및 운영 제공. 그룹·항목 CRUD와 출하일 예측 표시를 12월 17~18일 운영에서 점검했다. [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) |
| 과제 대응 | 식단 CRUD(F1301~F1304)를 이 도메인으로 대응한다(2026-12-10 사용자 확인). F1305(분석)의 범위는 **확인 필요**: 등록 대비 시세 변화율·그룹 상태 요약만으로 충족했다고 보지 않는다. 대응표와 결정은 [6장](#6-과제-대응과-기획-결정) |
| 마이그레이션 | [`V202612101000__create_watch_group.sql`](../../src/main/resources/db/migration/V202612101000__create_watch_group.sql) (`watch_group`, `watch_item`) |
| 코드 | `com.agrihungry.watch` (컨트롤러 `WatchGroupController`, 서비스 `WatchGroupCommandService`·`WatchGroupQueryService`·`WatchPriceReader`·`WatchCatalog`, 매퍼 `WatchGroupMapper`·`WatchPriceMapper`) |

## 1. 경로 (모두 회원 전용)

| ID | 메서드·경로 | 성공 |
| --- | --- | --- |
| WG-1 | `GET /api/v1/watch-groups` | 200 `{groups: [...]}` (`updatedAt` 내림차순 → `groupId` 내림차순, 페이지 없음) |
| WG-2 | `POST /api/v1/watch-groups` `{name, items?}` | 201 그룹 상세 + `Location: /api/v1/watch-groups/{id}` |
| WG-3 | `GET /api/v1/watch-groups/{groupId}` | 200 그룹 상세(항목·실측·예측) |
| WG-4 | `PATCH /api/v1/watch-groups/{groupId}` `{name}` | 200 그룹 상세 |
| WG-5 | `DELETE /api/v1/watch-groups/{groupId}` | 204 |
| WG-6 | `POST /api/v1/watch-groups/{groupId}/items` `{regionCode, itemId, shipDate, label?}` | 201 항목 + `Location: .../items/{watchItemId}` |
| WG-7 | `PATCH /api/v1/watch-groups/{groupId}/items/{watchItemId}` `{shipDate?, label?}` | 200 항목 |
| WG-8 | `DELETE /api/v1/watch-groups/{groupId}/items/{watchItemId}` | 204 |

- 비로그인 401 `AUTH_UNAUTHORIZED`. 다른 회원의 그룹은 404 `WATCH_GROUP_NOT_FOUND`, 없는 항목·다른 회원 항목·경로 그룹에 속하지 않은 항목은 404 `WATCH_ITEM_NOT_FOUND`.
- 모든 응답(204 포함)에 `Cache-Control: private, no-store`, `Vary: Authorization`(챌린지 API와 같다).
- 오류는 ProblemDetail + `code`. 응답 모양·필드·상태 값은 계약 5~8장 그대로다.

## 2. 구현 선택 (계약에 정해지지 않은 부분)

| 주제 | 선택 | 이유 |
| --- | --- | --- |
| 본문 검증 | JSON 객체를 `Map`으로 직접 읽어 필드별 오류(`items[1].shipDate` 등)를 400 `errors`에 모은다. 알 수 없는 키는 무시. `itemId`는 JSON 정수만(`"101"`·`101.0` 거부), 날짜는 `uuuu-MM-dd` STRICT | WG-7의 생략·`null` 구분(M-2 프로필과 같은 방식) |
| 이름·메모 | `String.strip()`(유니코드 공백) 뒤 코드포인트로 센다. NUL과 짝 없는 서로게이트는 400(`regionCode`도 같다) | DB 컬럼 VARCHAR(30)·VARCHAR(20)과 같은 단위 |
| 이름 비교 | 컬럼 콜레이션 `utf8mb4_0900_as_cs`(대소문자·악센트 구분). 유일 키 `(member_id, name)`도 같은 콜레이션 | 계약 "대소문자 구분". 저장소의 대소문자 구분 문자열 관례 |
| 검사 순서 | 400 → 그룹 소유 404 → 가격 기능 503(항목 추가만) → 카탈로그 404 → 개수 409 → 중복 409 | 다른 회원 그룹 존재를 503으로 드러내지 않는다 |
| 동시성 | 그룹 생성은 회원 행 `FOR UPDATE`(그룹 20개 제한), 그룹 변경은 그룹 행 `FOR UPDATE`(항목 30개 제한, 삭제와 경합). 유일 키 위반(`DuplicateKeyException`)은 키 이름으로 `WATCH_GROUP_NAME_DUPLICATED`/`WATCH_ITEM_DUPLICATED`로 바꾼다 | 탈퇴와 같은 잠금 방향(회원 → 그룹 → 항목) |
| 트랜잭션 | WG-2(그룹 + 첫 항목들), WG-5(항목 → 그룹 삭제)는 한 트랜잭션. 응답은 커밋 뒤 새 읽기 트랜잭션에서 조립 | 계약 3장 |
| 그룹 `updatedAt` | 이름 변경과 항목 추가·수정·제거 때 갱신 | WG-1 정렬이 그룹 안의 변화도 반영하게 |
| 소유권 SQL | 그룹·항목의 모든 조회·수정·삭제 문장이 `watch_group.member_id` 조건을 갖는다(항목 문장은 `JOIN watch_group`) | 서비스 검사를 빠뜨려도 다른 회원 행에 닿지 않게 |
| 기준가 | 항목 저장 때 `PriceActualMapper.previousTraded(region, item, 오늘+1)` = `price_date <= 오늘(KST)`인 최신 `TRADED` 행. 없으면 NULL. WG-7은 기준가 열을 쓰지 않는다 | 계약 6장 |
| 최신가 범위 | 최신가도 `price_date <= 오늘(KST)`인 최신 `TRADED` 행이다(I-3 `latest`는 날짜 상한이 없다) | 기준가와 같은 범위여야 미래 날짜 행이 섞여도 비교가 어긋나지 않는다 |
| 기준 관측일 뒤 행이 지워진 경우 | 최신 관측일 < 기준 관측일이면 `NO_NEW_OBSERVATION`. 최신 실측이 아예 없으면 기준가가 저장돼 있어도 `NO_PRICE`(`base: null`) | 계약 표의 조건을 넓게 적용 |
| 가격 기능 판단 | `PriceReadApiGate.enabled()`와 제공 조합 빈(`RegionItemAvailability`)이 있을 때만 켜짐. `PriceQueryService`에 의존하지 않는다 | 꺼지면 그 빈들이 없다 |
| `offered` | 가격 기능이 켜져 있으면 `RegionItemAvailability.isAvailable`(I-1과 같은 규칙). **꺼져 있으면 판단할 수 없어 `null`**(키는 항상 있다, `actual.status=UNAVAILABLE`과 함께). 그 외는 `true`/`false` | 계약 v1.1 5장. 판단 불가를 '제공 안 함'과 구분한다 |
| 예측 배치 | I-4와 같은 선택(간격 라벨 = `prediction-interval`, `SUCCEEDED`, `base_date DESC, generated_at DESC, id DESC`)과 같은 표시 기한(기준일이 오늘보다 7일 넘게 지나면 없는 것과 같음, `PriceQueryService.PREDICTION_DISPLAY_MAX_AGE_DAYS`) | 계약 7장 "I-4와 같다" |
| 예측 실패 | 예측 묶음 조회가 실패하면 모든 항목, 한 항목 계산이 실패하면 그 항목만 `NOT_SUPPORTED`로 답하고 WARN 로그 | 계약 7장 "WG-1~8은 실패하지 않는다". 계약에 '조회 실패' 상태가 없어 가장 가까운 값을 썼다 |
| N+1 | 상세·목록은 항목 수와 무관하게 그룹 1 + 항목(카탈로그 JOIN) 1 + 실측 1 + 예측 최대 2회. 실측·예측은 계열 `(region_id, item_id)` 묶음으로 한 번에 읽는다(`WatchPriceMapper`). 실측은 계열마다 유일 키를 오늘부터 거꾸로 읽는 `LATERAL` 조인이라 이력 길이를 따라 늘지 않고, 예측 배치·예측점은 `IN ((..),(..))`다(배치 선택은 계열의 예측 이력을 읽는다) | |
| 회원 탈퇴 | 탈퇴 트랜잭션은 관찰 그룹·항목을 지우지 않는다(member는 soft delete라 FK는 남는다). 탈퇴한 지 30일이 지나면 탈퇴 회원 개인정보 정리 작업(SCRUM-143, 2026-12-15에 켬)이 그 회원의 그룹·항목을 삭제한다. 탈퇴한 회원의 요청은 인증에서 401이라 접근할 수 없다 | [탈퇴 회원 개인정보 정리](../db/member-withdrawal-purge.md) 2장, 계약 9장 |

## 3. 저장

| 테이블 | 핵심 |
| --- | --- |
| `watch_group` | `member_id` FK, `name VARCHAR(30) utf8mb4_0900_as_cs`, `UNIQUE (member_id, name)`, `CHECK (name <> '')`, `INDEX (member_id, updated_at, id)` |
| `watch_item` | `group_id`·`region_id`·`item_id` FK(ON DELETE 없음), `ship_date DATE`, `label VARCHAR(20) NULL`, `base_price DECIMAL(14,4) NULL`, `base_price_date DATE NULL`, `UNIQUE (group_id, region_id, item_id, ship_date)`, `CHECK`(기준가·관측일 동시 NULL, 기준가 양수), `CHECK (label IS NULL OR label <> '')` |

그룹 삭제는 같은 트랜잭션에서 항목을 먼저 hard delete한 뒤 그룹을 hard delete한다(CASCADE 없음, 저장소 관례). 시세 상태는 저장하지 않는다.

## 4. 설정과 로컬 확인

추가 설정은 없다. 시세·예측 표시는 가격 조회 API 설정([price-read-api.md](../price/price-read-api.md) 0·6·8장)을 그대로 따른다.

| 서버 설정 | WG-1~8 | `actual` | `prediction` |
| --- | --- | --- | --- |
| 저장소 기본값(가격 조회 꺼짐) | CRUD 동작, 항목 추가만 503 | `UNAVAILABLE`, 목록 `summary: null` | `DISABLED` |
| `APP_PRICE_READAPI_ENABLED=true` (+ `local`/`test`, `DATAORIGIN`, 제공 목록) | 모두 동작 | 6종 계산 | `DISABLED` |
| 위 + `APP_PRICE_READAPI_PREDICTIONINTERVAL=<라벨>` (로컬 예시) | 모두 동작 | 6종 계산 | 4종 계산 |

운영에서는 승인된 서비스 목록과 KAMIS 실측을 사용하며 예측 간격은 `D1_D7_D14_D28`이다. 출하일에 값이 없는 경우의 화면 표시는 [계약 7장](shipment-watch-contract.md#7-예측-prediction)에 있다.

local에서 FE와 붙여 볼 때(예):

```powershell
docker compose up -d
$env:APP_PRICE_READAPI_ENABLED = 'true'
$env:APP_PRICE_READAPI_DATAORIGIN = 'synthetic'
$env:APP_PRICE_READAPI_AVAILABILITY_SOURCE = 'service-list'   # 시드 카탈로그(품목 101·102 × 지역 14)
.\mvnw.cmd spring-boot:run
```

실측 행은 local DB에 직접 넣는다(합성 값, local 전용):

```sql
INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,
  missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)
VALUES (101, 101, '2026-12-09', 'TRADED', 2100.0000, 1, 0, 'LOCAL_TEST', NULL, NOW(6), NOW(6));
```

지역 101은 `3211`(춘천), 품목 101은 양파다. 항목을 등록한 뒤 더 늦은 날짜(오늘 이전)의 `TRADED` 행을 넣으면 `UP`·`DOWN`·`UNCHANGED`가 보인다.

## 5. 테스트

| 테스트 | Docker | 확인 |
| --- | --- | --- |
| `watch/WatchGroupApiIntegrationTest` | 필요 | 가격 조회·I-4 켜짐(synthetic, 설정 허용 목록). 비로그인 401, CRUD 전 경로, 다른 회원·다른 그룹 경로 404, WG-2 부분 실패 롤백(매퍼 대역이 두 번째 항목 저장에서 실패), WG-2 검증 실패 시 미저장, WG-5가 다른 그룹에 영향 없음, 기준가 선택(MISSING·미래 행 무시), `NO_PRICE`·`NO_BASELINE`·`NO_NEW_OBSERVATION`·`UNCHANGED`·`UP`·`DOWN`, 출하일 수정 뒤 기준가 유지, `offered=false`, 예측 `AVAILABLE`·`NO_DATA`·`OUT_OF_RANGE`·`NOT_SUPPORTED`·표시 기한, 400·409·제한 개수, 동시 이름 변경 409, 목록 정렬 |
| `watch/WatchGroupPriceOffIntegrationTest` | 필요 | 가격 조회 꺼짐(기본): 그룹 CRUD, 항목 추가 503(그룹 미생성), `UNAVAILABLE`·`summary: null`·`DISABLED`·`offered: null`(키 있음, 상세·WG-7 응답), 출하일 수정·제거 |
| `watch/domain/ActualComparisonTest` | 불필요 | 상태 판정·반올림·변화율·0 기준 |
| `watch/controller/WatchRequestParserTest` | 불필요 | 본문 검증 |
| `watch/service/WatchPriceReaderTest` | 불필요 | 켜짐·간격 미지정 `DISABLED`(간격 미설정 환경), 예측 조회 실패 격리 |
| `watch/service/WatchGroupCommandServiceTest` | 불필요 | 유일 키 위반 → 409 코드 |

## 6. 과제 대응과 기획 결정

SCRUM-117 기획 문서(2026-12-10, 저장소 밖 개인 작업 폴더)의 3·4장을 바탕으로 대응 관계를 정리했다. 구현 상태는 12월 운영 QA 기준이다.

### 6.1 과제 F1301~F1305 대응표

| 번호 | 명세 | 이 서비스 대응 | 상태 |
| --- | --- | --- | --- |
| F1301 | 식단 작성 | 관찰 그룹 생성(WG-2), 작물 항목 추가(WG-6) | 구현·운영 제공 |
| F1302 | 식단 조회 | 그룹 목록(WG-1), 그룹 상세(WG-3) | 구현·운영 제공 |
| F1303 | 식단 수정 | 그룹 이름(WG-4), 출하일·메모(WG-7), 항목 추가·제거 | 구현·운영 제공 |
| F1304 | 식단 삭제 | 그룹 삭제(WG-5), 항목 제거(WG-8) | 구현·운영 제공 |
| F1305 | 식단 분석 | 등록 대비 시세 변화율·그룹 상태 요약은 **별도 분석 지표**이며, 이것만으로 F1305를 충족했다고 보지 않는다 | **확인 필요**: 분석 범위(예: 출하일까지 남은 기간 대비 추세, 지역 간 비교, 예측 대비 비교) 팀 결정 필요 |

식단 → 출하 관찰 대응은 사용자 확인(2026-12-10)으로 승인됐다. 예시 기능의 도메인 치환이다.

### 6.2 결정한 세부 사항

| 질문 | 결정 | 이유 |
| --- | --- | --- |
| 그룹은 어디서 수정하나 | 그룹 상세의 관리 메뉴(시트): 이름 변경, 그룹 삭제 | 기존 게시글 `PostManageSheet` 패턴 |
| 항목은 어디서 수정하나 | 그룹 상세의 항목 카드 메뉴: 출하일·메모 수정, 제거 | 항목은 그룹 문맥에서만 의미가 있음 |
| 같은 품목·지역의 여러 출하 건 | 출하일로 구분하는 별도 항목. 메모(`label`, 20자)로 보조. 같은 그룹 같은 (지역, 품목, 출하일)은 중복 거부 | 출하 건의 실제 구분자는 날짜 |
| 품목·지역 변경 | 불가. 제거 후 다시 추가 | 기준가 규칙을 단순하게 유지 |
| 빈 그룹 | 허용. 상세 화면에서 '작물 추가' 안내 | 목록에서 그룹을 먼저 만들 수 있게 |
| 가격 데이터 없는 항목 | 저장 허용, `NO_PRICE`/`NO_BASELINE` 표시 | 등록을 막지 않음 |
| 등록 때 실측이 없다가 나중에 생기면 | 기준가는 비운 채 유지(`NO_BASELINE`), 최신가만 표시 | 기준은 등록 시점에 고정. 재설정은 후속 |
| 다른 회원 접근 | 404 | 자원 존재를 숨김 |
| 출하일 범위 | 오늘 ~ +365일. 지난 항목은 `shipDatePassed`로 표시하고 그대로 둠 | |
| 가격 기능이 꺼진 서버 | 항목 추가만 503, 나머지 CRUD 동작, 시세는 `UNAVAILABLE` | CRUD가 가격 기능에 묶이지 않게 |
