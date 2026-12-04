# 가격 조회 API (SCRUM-41 / W27 실측 I-0~I-3, SCRUM-46 / W32 예측 I-4)

> **상태: 검토용 부분 구현.** 이 문서는 Jira 완료·구현 전체의 교차 승인을 뜻하지 않는다. SCRUM-65(BE·ML 데이터 계약 하위 작업)는 Jira `완료`, 상위 SCRUM-40과
> SCRUM-41은 `해야 할 일`이었다(2026-12-02 확인 시점, 이후 다시 확인하지 않음). 공통 `price_item` ID, 제공 조합과 I-1 지역 미지정 합집합, BE가 버전 관리하는
> 초기 제공 목록 등 **일부 방향은 결정됐고**(0.2), **운영 목록·카탈로그 정합·적재·`collectedAt` 근거 저장·운영 프로필 활성화는 미완료**다. 가격 스키마
> (`V202612011700__create_price.sql`)의 이름·세부와 3.1장의 선택에는 BE 제안이 남아 있다. 이 문서는 구현이 따른 근거, 근거가 없어 고른 **임시 선택(BE 제안)**,
> 그리고 **막힌 동작**을 나눠 적는다. I-4 예측 조회는 SCRUM-46에서 추가했고 **8장**에 따로 적는다(1~7장의 부분 구현 설명은 I-0~I-3 기준이며, 꺼짐 동작은 I-4도 같다). 이 읽기 API 작업은 기존 가격 마이그레이션을 바꾸지 않았고 새 마이그레이션도 만들지 않았다.

- 근거(2026-12-02 읽음): Notion 35 API 명세 v2 §0·§5·§7, 가격 데이터·아키텍처 팀 검토 DB(D17·D18·D19·D33 관련 행, 모두 `결정완료(변경 가능)`), Jira SCRUM-41,
  `docs/db/price.md`(SCRUM-65), ML `docs/price-contract-reconciliation.md`(agrihungry-ml PR #14, merge `ad03d6f`), 이전 준비 문서(`cumulus308/scrum41-price-readiness` `72b0024`).
  2026-12-03 갱신: 0.2의 Notion 최신 결정은 작업 지시로 전달받은 내용이며 이 갱신에서 Notion·Jira를 직접 읽지 않았다. 코드·테스트 대조는 `401592f` 기준이다.
- 코드: `src/main/java/com/agrihungry/price/**`, 오류 코드 `REGION_NOT_FOUND`·`ITEM_NOT_AVAILABLE_IN_REGION`·`PRICE_API_UNAVAILABLE`(`ErrorCode`).

## 0. 기본 꺼짐 (개발·테스트 전용 opt-in)

I-0~I-4는 **기본으로 꺼져 있다**. 운영 조합 목록의 실제 매핑·선정과 그 목록을 읽는 운영 구현이 아직 없고, 이를 일반 공개 API로 내보내면 검증용 허용 목록이나 임시 선택을 계약처럼
주장하게 된다. 이 구현(SCRUM-41 승인 방향 반영)은 이전의 "활성 지역 = 모든 활성 품목" 가정(`ActiveCatalogAvailability`)을 **없애고**, 설정으로 주입하는
개발·테스트 전용 허용 목록 `ConfiguredRegionItemAvailability`로 바꿨다(6장).

| 상태 | 설정 | 동작 |
| --- | --- | --- |
| 꺼짐(기본) | `app.price.read-api.enabled` 없음 또는 `false`(`application.yml`에 `false`로 명시) | 다섯 경로(I-0~I-4) 모두 파라미터·DB를 보지 않고 **503 `PRICE_API_UNAVAILABLE`** ProblemDetail(`PriceReadApiDisabledController`, OpenAPI 문서에서 숨김). `PriceController`·`PriceQueryService`·`ConfiguredRegionItemAvailability` 빈은 **만들어지지 않는다** |
| 켜짐(개발·테스트만) | `app.price.read-api.enabled=true` + `local` 또는 `test` 프로필, `prod` 프로필 없음 + `app.price.read-api.data-origin`=`kamis`\|`synthetic`(0.3) | 아래 1~3장의 부분 구현이 그대로 동작한다. I-4는 `prediction-interval`도 있어야 동작하고, 없으면 I-4만 같은 503이다(**잠정, ML 확정 대기**, 8.1) |
| 기동 실패 | `true`인데 `prod` 프로필이 있거나 `local`·`test`가 없음, 또는 값이 `true`/`false`가 아님(`yes`·`on`·`1` 등), 또는 켜면서 `data-origin`이 없거나 `kamis`·`synthetic`이 아님 | `PriceReadApiGate`가 `IllegalStateException`으로 기동을 막는다(환경 변수 `APP_PRICE_READAPI_ENABLED`로 켜도 같음) |

- 503·`PRICE_API_UNAVAILABLE`은 기존 `AUTH_STATE_UNAVAILABLE`과 같은 "서비스 사용 불가" 관례(ProblemDetail + `code`)를 따랐다. API v2 §7 확정 코드가 아닌 BE 보호용이며,
  FE가 의존할 계약으로 제안하는 것이 아니다. `Retry-After`는 붙이지 않는다(언제 풀릴지 모름).
- 운영 설정(`application.yml`·`application-prod.yml`·`application-local.example.yml`)은 켜지 않으며, 이를 `PriceReadApiGateTest`가 확인한다.
- **켜도 계약은 풀리지 않는다.** 켜진 상태의 응답은 1~3장의 임시 선택(P1~P12)과 막힌 동작(B1~B5)을 그대로 가진다. 개발·테스트에서 부분 구현을 검토하기 위한
  것이지 지원 범위나 공개 계약을 주장하지 않는다. 지역·품목 데이터는 만들지 않았다(테스트는 합성 값).

### 0.1 운영 활성화 전제 조건 (모두 필요, 2026-12-03 현재 끝까지 충족된 항목 없음)

1. BE가 버전 관리하는 초기 제공 목록(ML은 읽기)의 실제 매핑·목록 선정(SCRUM-44/69, ML R8) → `ConfiguredRegionItemAvailability`를 그 목록을 읽는 구현으로 **교체**(6장). 이 구현의 허용 목록은 운영 목록이 아니다.
2. 공통 `price_item.id` 기준의 실제 카탈로그 정합·적재와 게시글 카탈로그(`app.community.items`) 이전(B2). ID 방향은 결정됐고 선택형 어댑터는 있지만(7장, 개발·테스트 전용) 정합·이전은 끝나지 않았다.
3. `collectedAt` 근거의 저장(B1)과 3.1장 선택(P1~P12)의 팀 확인 또는 수정.
4. 활성화 대상 커밋에서 Docker(Testcontainers MySQL·Redis)로 `PriceApiIntegrationTest`·`PriceApiDefaultOffIntegrationTest` 실행 통과(커밋별 상태는 4장), 실제 적재 데이터로 검증(B5).
5. 그 뒤 `PriceReadApiGate`의 프로필 제한을 풀거나 스위치를 제거하는 **별도 변경**과 리뷰. 운영 프로필 활성화는 하지 않았다.

### 0.2 최신 결정과 미완료 (2026-12-03 전달)

| 주제 | 결정 | 이 저장소의 상태 |
| --- | --- | --- |
| itemId | 공통 `price_item` ID | 가격 읽기 API는 `price_item.id`를 쓴다. 게시글은 설정으로 고를 때만 같은 ID를 쓴다(7장, 기본 아님). 실제 카탈로그 정합·적재와 게시글 태그 이전은 **미완료**(B2·B5) |
| 제공 조합 목록 | BE가 버전 관리하는 초기 제공 목록을 두고 ML이 읽는다 | 운영 목록과 그것을 읽는 구현은 **없음**. 있는 것은 개발·테스트용 설정 허용 목록(6장) |
| 실제 매핑·목록 선정 | SCRUM-44/69에서 한다 | **미완료** |
| 수집 manifest | ML이 발급한다 | 수집 실행 기록·`collectedAt` 근거를 BE가 읽을 저장은 **미완료**(B1). manifest 발급 결정만으로 `collection_ref` 형식·저장이 정해진 것으로 읽지 않는다 |
| 실측 정정 | 근거 검토 이영후(SCRUM-71), 승인 고경민(SCRUM-45) | 서비스 적재기·정정 경로 구현 **없음**(SCRUM-72 검증용 적재기는 정정 입력을 거부)(`docs/db/price.md` §5.5) |
| 운영 활성화 | — | 운영 프로필 활성화 **미완료**. 기본 꺼짐, `prod` 기동 금지 |

### 0.3 자료 출처 선언(`source`)과 시연 주의

가격 스키마에는 원천 컬럼이 없어 행에서 출처를 읽을 수 없다. 그래서 API를 켜는 쪽이 적재한 자료가 무엇인지 선언해야 하고(환경 변수 `APP_PRICE_READAPI_DATAORIGIN`), 기본값은 없다(SCRUM-77, BE 제안).

| 선언 | I-2·I-3 `source` | 뜻 |
| --- | --- | --- |
| `kamis` | `KAMIS` | 적재한 자료가 KAMIS 소매가에서 온 것을 적재한 쪽이 확인했다 |
| `synthetic` | `SYNTHETIC` | 지어낸 시험 자료. API v2에 없는 값이며 개발·테스트 응답에만 나온다 |

- **선언일 뿐 검증이 아니다.** 서버는 행의 내용을 확인하지 않으므로 합성 자료에 `kamis`를 선언하면 거짓 표시가 된다. `source`는 수집 증거가 아니다. 실제 표본을 해시로 묶어 `kamis`를 선언하는 경로는 테스트 코드의 시연 서버뿐이다(`docs/verification/SCRUM-77-frozen-retail-price-acceptance.md` 6장).
- `priceType=RETAIL`·`currency=KRW`는 여전히 `PriceResponses`의 고정 상수다. `source=SYNTHETIC`일 때의 `RETAIL`은 응답 모양일 뿐 실제 소매가가 아니다.
- 현재 FE live 모드(`agrihungry-front` `dev` `eb5ded5`, `priceContract.js`)는 `source=KAMIS`만 받는다. `synthetic` 서버의 I-2·I-3은 FE에서 "응답을 처리할 수 없습니다" 오류가 된다. 합성 자료로 FE 화면까지 보려면 FE가 `SYNTHETIC`을 합성 표시와 함께 받아야 하며, 그 변경은 FE 초안 PR #33(미병합, 개발 서버 전용)에 있다. 실행 설정은 `docs/verification/SCRUM-77-frozen-retail-price-acceptance.md` 6장.
- 이 저장소의 BE에는 KAMIS 호출 코드·서비스 적재기가 없고(local·test 전용 검증용 적재 경로만 있음) 마이그레이션은 데이터를 넣지 않는다. `collectedAt`은 항상 `null`이다. 기본 설정에서는 다섯 경로(I-0~I-4)가 503이다.

## 1. 경로

모두 공개(게스트 허용). 잘못된 Bearer가 와도 공개 경로라 200이다(기존 `BearerAuthenticationFilter` 동작). **아래 내용은 0장 스위치를 켠 개발·테스트
환경에서만 적용된다.** 기본(꺼짐)에서는 다섯 경로(I-0~I-4) 모두 503 `PRICE_API_UNAVAILABLE`이다.

| # | 경로 | 응답 |
| --- | --- | --- |
| I-0 | `GET /api/v1/price-regions` | `[{regionCode, name}]` — `active` 지역, 지역코드 오름차순 |
| I-1 | `GET /api/v1/items?region=` | `[{itemId, name, kind, grade, unit}]` — `region` 지정: 그 지역 제공 활성 품목, **생략: 활성 제공 지역들의 활성 품목 합집합**(중복 없이 itemId 오름차순). 6장 |
| I-2 | `GET /api/v1/prices/latest?region=` | `LatestPriceOverview` |
| I-3 | `GET /api/v1/prices?itemId=&region=&from=&to=` | `PriceSeries` |

필드 매핑: `regionCode`=`price_region.source_region_code`, `itemId`=`price_item.id`, `name`=`product_name`, `kind`=`variety_name`, `grade`=`grade_name`,
`unit`=`price_item.unit`. `priceType`·`currency`는 고정 `RETAIL`·`KRW`(스키마에 원천·가격 유형 컬럼이 없고 카탈로그가 KAMIS 소매만 전제), `source`는 자료 출처 선언(0.3).

## 2. 근거 있는 규칙 (그대로 구현)

| 규칙 | 근거 | 구현 |
| --- | --- | --- |
| 기간 양끝 포함, `from ≤ to`, 일별 목록 날짜 내림차순 | API v2 §5 | `BETWEEN`, `ORDER BY price_date DESC` |
| I-3 `latest`는 요청 기간과 무관한 최신 관측 | API v2 §5 | 기간 조건 없는 최신 행(상태 무관) |
| 원천 행이 없는 날짜는 반환하지 않음(MISSING·휴장으로 채우지 않음). `-`는 `MISSING`+`price:null`, 수집 실패는 근거 행이 있을 때만 `COLLECTION_FAILED` | D19 행 | 저장된 행만 반환. `CLOSED`·`NO_TRADE`는 저장소 CHECK가 거부하므로 나오지 않음 |
| 자료 없는 유효 조합은 `latest:null, prices:[]`; 이력 없는 지원 지역의 I-2는 `baseDate:null, collectedAt:null, items:[]` | API v2 §5, D19 행 | 그대로 |
| D33: 같은 지역·item(품목·품종·등급·단위)의 **직전 유효 거래가**와 비교, MISSING·실패·행 없음 건너뜀, 현재가·비교가 없으면 세 필드 모두 null | 15 D33, API v2 §5 | `status='TRADED' AND price_date < 현재일` 최신 1건. 단위가 다른 item과는 비교하지 않음 |
| 저장은 정확한 소수, 표시는 정수 원 HALF_UP(소수 첫째 자리) | D18 두 행 | `PriceDisplay.price` |
| 오류: 400 `INVALID_INPUT`+`errors[{field,message}]`, 404 `REGION_NOT_FOUND`·`ITEM_NOT_FOUND`·`ITEM_NOT_AVAILABLE_IN_REGION`, ProblemDetail | API v2 §0·§7 | `PriceRequestParser`가 필드별 오류를 모아 던짐 |
| nullable 필드는 생략하지 않고 `null` | API v2 §0 | record 필드 그대로 직렬화(테스트로 키 존재 확인) |

## 3. 계약 공백과 이 구현의 선택

### 3.1 임시 선택 (BE 제안, 근거 없음 — 바뀔 수 있음)

| # | 공백 | 이 구현의 선택 | 바꿀 곳 |
| --- | --- | --- | --- |
| P1 | 지역 × 품목 제공 여부(ML 대조 R8): 스키마에 조합 테이블이 없고 `active` 플래그만 있음. 운영 표현은 BE 버전 관리 초기 제공 목록으로 결정됐으나 미구현(0.2) | 그 전까지 **설정으로 주입한 허용 목록만 제공**(`ConfiguredRegionItemAvailability`, 개발·테스트 전용, 6장). 기본은 빈 목록이라 아무 조합도 제공하지 않는다. 활성 지역 × 활성 품목을 암묵 승인하지 않는다 | `RegionItemAvailability` 구현 교체 |
| P2 | 비활성 지역·품목 | 비활성 지역 = `REGION_NOT_FOUND`, 비활성 품목 = `ITEM_NOT_FOUND`(서비스 미지원과 같게 취급) | `PriceQueryService` |
| P3 | I-2 `baseDate` 정의(준비 문서 #4) | 그 지역 **제공 품목 행 중 가장 최근 `price_date`**(상태 무관, 수집 실패 행 포함). `items`는 **그날 행이 있는 품목만**. 그날 행이 없는 품목은 빼고 `MISSING`으로 채우지 않는다(D19). I-2 항목에는 날짜 필드가 없어 다른 날짜 행을 섞지 않는다 | `PriceQueryService.latest` |
| P4 | `changeAmount` 기준(#5) | **표시된 두 정수의 차이**(화면 숫자와 맞도록). 소수 차이를 반올림하는 방식과 x.5 경계에서 1원 다를 수 있다 | `PriceDisplay.compare` |
| P5 | `changeRate` 자릿수·반올림(#5) | `changeAmount / 표시 비교가 × 100`, 소수 첫째 자리 HALF_UP(0에서 먼 쪽). API v2 예시 `100/3700 → 2.7`과 일치. 표시 비교가가 0원(저장값 < 0.5)이면 증감률만 `null` | `PriceDisplay.compare` |
| P6 | 직전 유효가 탐색 한도(#6) | **한도 없음**(D33에 한도 없음). 시즌 품목은 수개월 전 값과 비교될 수 있다 | `PriceActualJdbcRepository.previousTraded` |
| P7 | "과거 보관 범위 4년 이내 기준안"(#7) | **요청 기간 길이 ≤ 4년**(`to ≤ from + 4년`)으로 해석. 시작일이 오늘 기준 4년 안이어야 한다는 해석은 적용하지 않음. 미래 날짜는 허용(행이 없으면 빈 목록) | `PriceRequestParser` |
| P8 | I-0 정렬(#2) | 지역코드 오름차순 | `PriceCatalogJdbcRepository.activeRegions` |
| P9 | I-1 정렬 | itemId 오름차순 | `PriceCatalogJdbcRepository.activeItems` |
| P10 | 지역·품목이 모두 잘못됨(R3-9) | `REGION_NOT_FOUND` 먼저 | `PriceQueryService.series` |
| P11 | `region` 값 정규화 | 다듬지 않고 정확 일치(컬럼 `as_cs`). 공백만 있으면 누락(400) | `PriceRequestParser` |
| P12 | 표시 규칙 버전 저장 위치(price.md §8 #4) | 코드 상수 `PriceDisplay.RULE_VERSION = KRW_INT_HALF_UP_V1`만. 응답·DB에 남기지 않음 | — |

### 3.2 막힌 동작 (결정 전에는 명세대로 구현하지 않음)

| # | 명세 동작 | 막힌 이유 | 현재 응답 | 풀리려면 |
| --- | --- | --- | --- | --- |
| B1 | I-2·I-3 `collectedAt` = 최신 수집 시각 | 수집 시각 근거를 저장하는 곳이 없다. 수집 manifest는 ML 발급으로 결정됐지만(0.2) 수집 실행 기록 테이블이 없고(price.md §8 #5, ML R3), 실측 행의 `created_at`·`updated_at`은 정정(W3) 때 바뀌는 행 시각이라 수집 시각이 아니다 | 항상 `collectedAt:null`(명세의 "최신 수집 시각이 없으면 null") | `collectedAt` 근거(수집 실행 기록 또는 행 단위 수집 시각)의 정의·저장·적재 |
| B2 | 합집합 itemId와 게시글 태그 정합 | 공통 `price_item` ID는 결정됐지만 게시글 태그(P-1·P-4)의 **기본** 출처는 `app.community.items`다. 선택형 어댑터(7장)는 개발·테스트에서만 켤 수 있고, 기존 게시글의 ID 이전은 하지 않았다 | 기본 설정: 게시글 태그와의 일치는 보장되지 않음. `app.community.item-source=price-catalog`(7장): I-1 합집합과 같은 품목(잠정) | 최종 공통 품목 ID·제공 목록(SCRUM-44/69), 기존 `post.item_id` 이전, 운영 활성화 |
| B3 | 운영 조합 목록 | BE 버전 관리 초기 제공 목록(ML 읽기)으로 결정됐지만 실제 매핑·목록 선정(SCRUM-44/69)과 목록·읽기 구현이 없다. 스키마에는 조합 저장소가 없다 | 기본 빈 목록 → 활성 지역·활성 품목의 지정 조합은 I-3에서 `ITEM_NOT_AVAILABLE_IN_REGION`, I-1 `[]`. 검증은 합성 허용 목록으로만 | 목록 선정 후 `RegionItemAvailability` 교체(6.3) |
| B4 | `CLOSED`·`NO_TRADE` 상태 | D19: 근거 없이 만들지 않음. 저장소 CHECK도 거부 | 나오지 않음 | 휴장·미거래 판정 근거가 생기고 스키마가 바뀌어야 함 |
| B5 | 실제 데이터로 검증 | 카탈로그·실측 데이터가 없다(마이그레이션은 데이터를 넣지 않음, 실제 목록 선정 SCRUM-44/69 미완료) | 서비스 데이터 없음. 고정 소매 표본의 일회용 DB 인수 재현만 별도로 있음(docs/verification/SCRUM-77-frozen-retail-price-acceptance.md) | 목록 선정·카탈로그 등록·적재기와 실제 적재 |

### 3.3 FE mock과의 알려진 차이 (준비 문서 #8·#9 그대로, 이 작업에서 FE를 고치지 않음)

준비 문서(`72b0024`, 당시 FE dev `4364db6` 대조)의 FE mock은 미지원 지역·품목을 400으로 응답하고 I-1의 `region` 생략도 400으로 처리한다. 이 구현은 API v2대로 404 도메인 코드를 쓰며,
**I-1의 `region` 생략은 200 합집합**이다(6.1장. 목록이 없으면 200 `[]`). I-1의 `region`이 빈 값·공백이면 400이고, I-2·I-3은 `region` 생략도 400이다(`PriceControllerWebMvcTest`).

## 4. 테스트

| 테스트 | Docker | 다루는 것 |
| --- | --- | --- |
| `price/domain/PriceDisplayTest` | 불필요 | HALF_UP 표시, D33 증감(증가·감소·0·x.5 경계·0원 비교가), 상태 매핑 |
| `price/controller/PriceRequestParserTest` | 불필요 | 필수·형식·`from>to`·4년 한도·필드별 오류 |
| `price/service/PriceQueryServiceTest` | 불필요 | 오류 우선순위, `ITEM_NOT_AVAILABLE_IN_REGION` 경로, 지원하지만 관측 없음 vs 미지원, I-1 합집합(중복 제거·정렬·빈 경우), latest MISSING이면 비교 없음, 이력 없는 I-2, `collectedAt` null |
| `price/service/ConfiguredRegionItemAvailabilityTest` | 불필요 | 기본 빈 목록 무제공, 지역별로 다른 목록, 미설정·비활성 지역·비활성 품목·카탈로그에 없는 itemId 무시, 중복 itemId, 설정 키 바인딩 |
| `price/config/PriceReadApiGateTest` | 불필요 | 기본·`false`면 조회 빈·`ConfiguredRegionItemAvailability` 없음, `local`·`test`+`true`만 등록, `prod`·프로필 없음·모호한 값은 기동 실패, 배포 설정이 켜지 않음 |
| `price/controller/PriceReadApiDisabledWebMvcTest` | 불필요 | 기본·명시적 `false`에서 다섯 경로(정상·누락·형식 오류 파라미터 모두) 503 `PRICE_API_UNAVAILABLE`, 서비스 호출 없음 |
| `price/controller/PriceControllerWebMvcTest` | 불필요 | (명시적 `true`) 경로·ProblemDetail·JSON 모양, `region` 생략 시 합집합 위임(문자열 regionCode, 정수 가격, null 키 존재), 꺼짐 컨트롤러 미등록 |
| `price/PriceApiDefaultOffIntegrationTest` | **필요** | 스위치 없는 전체 앱·보안 체인에서 다섯 경로 503, 지역 행이 있어도 노출 없음 |
| `price/PriceApiIntegrationTest` | **필요**(Testcontainers MySQL 8.4·Redis 7.4) | (명시적 `true`) 합성 카탈로그·실측·합성 허용 목록으로 I-0~I-3 끝까지: 활성 필터, 합집합·지역별 목록, 미지원 조합 404, D19 행 없음, D33 건너뛰기, 단위가 다른 item 비교 안 함, 양끝 포함, latest 기간 무관, 빈 조합, 오류 코드, 공개 경로 잘못된 Bearer |
| `price/acceptance/FrozenRetailSampleTest`·`PriceDemoServerDataTest` | 불필요 | 표본 검증의 거부 조건, 시연 서버의 자료 선택(합성은 `SYNTHETIC`만, 고정 해시와 다른 파일 거부) |
| `price/acceptance/SyntheticPriceAcceptanceIntegrationTest`·`PriceDemoServerIntegrationTest` | **필요** | 합성 표본의 적재 → I-0~I-3 대조, loopback 시연 서버의 HTTP 응답·컨테이너 정리 |
| `price/acceptance/RealSamplePriceAcceptanceIntegrationTest` | **필요** + 표본 경로 | 실제 고정 표본(opt-in). CI에서는 skipped |

Docker가 없으면 통합 테스트는 실패가 아니라 **skipped**다(`disabledWithoutDocker`).

### 4.1 커밋별 CI 상태 (GitHub Actions `ci` 결과·로그 읽기)

2026-12-04 확인: PR #16은 2026-12-03 `dev`에 병합됐다(merge `673a4c0`, head `d99c713`, PR run `47076107231` success). 그 뒤의 `dev` `58fdcb9`는 push run `47185965190` success이며 693건, 실패 0·skipped 0으로 `PriceApiIntegrationTest` 16건·`PriceApiDefaultOffIntegrationTest` 1건·`PriceSchemaTest` 8건이 포함된다(합성 데이터). SCRUM-77 변경(`data-origin`, `price/acceptance`)은 이 run에 없고, 이 브랜치의 로컬 실행은 중간에 중지돼 일부 테스트가 남았다(`docs/verification/SCRUM-77-frozen-retail-price-acceptance.md` 8장).

아래 표는 2026-12-03 병합 전의 이력이다.

| 커밋 | CI | 가격 통합 테스트 |
| --- | --- | --- |
| `b204710`(PR #16 head) | run `46828874964`(`pull_request`, 2026-12-02) **success**. 실제 checkout은 `b204710`을 base `424d449`에 합친 임시 merge `d964237`. 563건, 실패 0·skipped 0 | `PriceApiIntegrationTest` 16건·`PriceApiDefaultOffIntegrationTest` 1건·`PriceSchemaTest` 8건 실행 통과(Testcontainers, 합성 데이터) |
| `5db08f9`(dev, PR #33 병합) | run `47002003930`(`push`) **success**. 507건, 실패 0·skipped 0 | 이 커밋에는 가격 읽기 API가 없다. `PriceSchemaTest` 8건만 해당 |
| `401592f`(`5db08f9` + `b204710` 병합)와 그 뒤의 이 문서 갱신 | **CI 실행 없음**(`401592f`는 2026-12-03 조회 때 GitHub에 없는 커밋) | 병합 결과에서의 통합 테스트는 **아직 실행하지 않았다** |

위 두 success는 각 부모 쪽 코드의 결과이며 `401592f`의 통과를 뜻하지 않는다. 이 문서 갱신에서는 build·test를 실행하지 않았다. 실제 적재 데이터 검증은 어느 커밋에서도 하지 않았다(B5).

## 5. dev 병합 기록 (origin/dev `497c52e`, 2026-12-02) — 이력

> 이 절은 2026-12-02 그 병합 시점의 기록이다. 최신 결정은 0.2, 커밋별 검증 상태는 4.1을 본다. 이후의 `401592f` 병합(dev `5db08f9` + `b204710`)은 이 절의 범위가 아니다.

PR #16 브랜치(기준 `11ebe5c`)에 origin/dev `497c52e`(SCRUM-64·SCRUM-37 수정, PR #19 SCRUM-32 이미지 수명주기, SCRUM-36 검증)를 병합했다.

- 충돌은 `application.yml` 한 곳뿐이었다: `app.image`·`app.post-image`(dev)와 `app.price.read-api`(이 브랜치)가 같은 `app:` 아래 나란히 추가된 것. 두 블록을 모두
  그대로 두었고 `app.price.read-api.enabled: false`도 그대로다. 값·주석은 바꾸지 않았다.
- `ErrorCode`는 자동 병합됐다. dev의 `IMAGE_ALREADY_ATTACHED`·`INVALID_IMAGE`·`IMAGE_TOO_LARGE`·`IMAGE_STORAGE_UNAVAILABLE`과 이 브랜치의 `REGION_NOT_FOUND`·
  `ITEM_NOT_AVAILABLE_IN_REGION`·`PRICE_API_UNAVAILABLE`이 모두 있고 이름·상태가 겹치지 않는다.
- 확인한 통합 지점: `application-prod.yml`·`application-test.yml`(dev가 이미지 설정만 추가, 가격 스위치는 켜지 않음), `SecurityConfig`(dev는 CORS 노출 헤더에
  `Location`만 추가, 전체 `permitAll` 유지라 가격 경로 영향 없음), `GlobalExceptionHandler`(multipart 처리 추가, 가격 경로는 multipart를 받지 않음), 경로 충돌 없음
  (`/api/v1/price-regions`·`/items`·`/prices*`는 가격 컨트롤러에만 있음). 운영 활성화는 하지 않았다.
- 그 시점에는 병합 후에도 0.1장의 전제 조건이 하나도 충족되지 않았다. D17 공통 itemId는 Notion에서 `논의 중`이었고(2026-12-02 확인) 지역 × 품목 제공 여부(B3·P1),
  I-1 합집합(B2), `collectedAt`(B1)은 미해결이었다.
- 그 병합의 검증 결과는 이 문서가 아니라 커밋·작업 보고에 적었다. Docker가 필요한 통합 테스트는 그 작업 환경에서 skipped였고 CI 실행이 필요했다(이후 CI 결과는 4.1).

## 6. 지역 × 품목 제공 규칙 검증용 구현 (SCRUM-41, 개발·테스트 전용)

경민님이 Notion에서 승인한 방향: 공통 숫자 itemId/ML 매핑, 승인된 지역·품목 조합과 지역 미지정 합집합, 수집 시각 근거가 없으면 `null`, `collection_ref` 변경만으로 실측을 정정하지 않음.
이후 최신 결정(0.2)으로 운영 목록은 **BE가 버전 관리하는 초기 제공 목록을 ML이 읽는** 방식이 됐다. **실제 매핑·목록 선정(SCRUM-44/69)과 그 목록의 구현은 미완료다.**
아래는 그 전까지 `RegionItemAvailability` 계약을 검증하는 좁은 구현이다.

### 6.1 규칙 (`ConfiguredRegionItemAvailability`)

| 입력 | 결과 |
| --- | --- |
| 지정 지역 | 그 지역 목록에 있고 **활성**인 품목만, itemId 오름차순 |
| 지역 미지정(I-1) | 활성 지역들 각각의 제공 품목의 합집합, 중복 없이 itemId 오름차순. 아무 지역도 제공하지 않으면 `[]` |
| 지원 조합인데 실측 행 없음 | I-3 200 `latest:null, prices:[]`, I-2 `baseDate:null, items:[]`(기존 계약 그대로) |
| 미지원 조합(활성 지역·활성 품목이지만 목록에 없음) | 404 `ITEM_NOT_AVAILABLE_IN_REGION` |
| 미설정 지역, 비활성 지역·품목, 카탈로그에 없는 itemId | 제공하지 않음(비활성·미존재는 기존대로 `REGION_NOT_FOUND`·`ITEM_NOT_FOUND`가 먼저). 목록에 있어도 조용히 무시 |
| 설정 없음(기본) | **아무 조합도 제공하지 않는다.** 활성 지역 × 활성 품목을 암묵 승인하지 않는다 |

- 설정 키: `app.price.read-api.availability.regions.<regionCode>` = 쉼표로 구분한 `price_item.id`. 저장소의 어떤 설정 파일(`application*.yml`)도 목록을 넣지 않으며, 운영 목록을 만들지 않았다.
- 게이트: 기본 비활성, `local`·`test` 전용, `prod` 금지(0장). 이 빈은 게이트가 켜진 경우에만 등록된다.
- `collectedAt`은 확인된 수집 시각 출처가 없으므로 계속 `null`이다. `created_at`·`updated_at`·`collection_ref`로 대체하지 않는다.
- 팀이 보게 할 구성 예(**합성 값, 합성 테스트에서만 사용**, 운영 값 아님):

```yaml
# 테스트 전용 예. 지역·품목 id는 합성이다.
app.price.read-api.availability.regions:
  "9001": [1, 2]   # 지역 9001은 품목 1, 2만 제공
  "9003": [1]      # 지역 9003은 품목 1만 제공 → 지역 미지정 합집합은 [1, 2]
```

### 6.2 이 변경이 하지 않은 것

DB 스키마·마이그레이션, 쓰기 정책, 실측 정정 경로, 적재기, 게시글 카탈로그 이전, 운영 목록·ML 매핑 값, KAMIS 호출은 건드리지 않았다(게시글의 선택형 어댑터는 이후 7장에서 추가).

### 6.3 남은 결정·작업 (2026-12-03 기준, 결정된 것은 0.2)

1. BE 버전 관리 초기 제공 목록의 실제 매핑·선정(SCRUM-44/69). 목록의 구체 표현과 BE·ML이 읽는 구현, 변경 절차는 이 저장소에 없다.
2. 공통 `price_item` ID와 ML 품목 매핑의 구체 값, 실제 카탈로그 정합·적재, 게시글 `app.community.items`의 이전 시점(B2·B5).
3. 수집 시각(`collectedAt`) 근거의 정의·저장(B1). 근거가 생기기 전에는 `null`.
4. `collection_ref` 변경만으로 실측을 정정하지 않는다는 방향과 정정 검토·승인 담당(SCRUM-71·45)을 적재기 쓰기 정책·구현으로 옮기는 일(ML 쪽 계약).
5. 지원 범위(W30)와 `ITEM_NOT_AVAILABLE_IN_REGION`을 FE가 어떻게 처리할지.

## 7. 게시글 품목을 가격 카탈로그에 맞추는 선택 (SCRUM-41, **잠정**)

| `app.community.item-source` | 게시글 품목(P-1·P-2·P-4·P-5) |
| --- | --- |
| `config`(기본) | `app.community.items` 설정(`ConfigItemCatalog`). 이전과 같다 |
| `price-catalog` | `price_item`(`PriceItemCatalog`) |

- **품목 집합(잠정):** 문서에 게시글 품목 범위의 결정이 없어 가장 좁게 I-1(지역 미지정)이 노출하는 집합과 같게 뒀다. 활성 품목이며 활성 지역 하나 이상이 `RegionItemAvailability`로 제공하는 것이다. 비활성·목록 밖·비활성 지역에만 있는·없는 `itemId`는 쓰기에서 404 `ITEM_NOT_FOUND`다. 허용 목록이 비어 있으면 어떤 품목도 달 수 없다. 최종 공통 품목 ID·제공 목록은 SCRUM-44/69에서 **정해지지 않았다**.
- **이름:** `price_item.product_name`(I-1 `name`). 품종·등급·단위만 다른 품목은 게시글에서 같은 이름이다.
- **이미 저장된 글:** 집합에서 빠진 `item_id`는 `item: null`로 내려가고 저장 값과 `?itemId=` 필터는 그대로다. `itemId`를 다시 명시한 수정은 404다. 설정 품목 ID로 쓴 기존 글은 옮기지 않는다. 같은 숫자의 `price_item`이 있으면 **다른 품목 이름이 붙을 수 있으므로** 기존 글이 있는 DB에서 전환하려면 먼저 ID를 대조해야 한다.
- **조회:** 목록은 품목 `IN` 한 번과 활성 지역 조회 한 번. 캐시 없음.
- **켜는 조건:** `app.price.read-api.enabled=true`가 필요해 0장 게이트를 그대로 따른다(`local`·`test` 전용, `prod` 불가). 환경 변수는 `APP_COMMUNITY_ITEMSOURCE`.
- **기동 실패:** 알 수 없는 값(빈 값·대소문자 다름 포함), `price-catalog`와 `app.community.items`를 함께 지정, 가격 조회 API가 꺼진 `price-catalog`.
- **테스트(합성 값):** `post/catalog/ItemSourceSelectionTest`·`PriceItemCatalogTest`(Docker 불필요), `post/PostPriceCatalogIntegrationTest`(Testcontainers).

## 8. I-4 예측 시계열 조회 (SCRUM-46 / W32, **검토용 부분 구현, 잠정**)

`GET /api/v1/price-predictions?itemId=&region=&from=&to=` → 200 `PredictionSeries`. 공개(게스트 허용).

- 근거: Notion API v2의 I-4 사본(작업 지시로 전달받음. 이 작업에서 Notion·Jira를 직접 읽지 않음. 사본의 "가안"은 여기서도 가안이다), `docs/db/price.md` §6(W5·W6·W7),
  `V202612011700__create_price.sql`, `docs/verification/SCRUM-72-be-batch-load.md`. 새 마이그레이션은 없다.
- 코드: `PricePredictionController`, `PricePredictionDisabledController`·`PriceReadApiDisabledController`(503), `PriceQueryService.predictions`, `PricePredictionJdbcRepository`.

### 8.1 켜는 조건

| 설정 | I-4 | I-0~I-3 |
| --- | --- | --- |
| `app.price.read-api.enabled` 없음·`false`(기본) | **503 `PRICE_API_UNAVAILABLE`**(0장, 파라미터·DB 미조회) | 503 `PRICE_API_UNAVAILABLE` |
| `enabled=true`(0장 조건), `app.price.read-api.prediction-interval` 없음·`false` | **503 `PRICE_API_UNAVAILABLE`**(파라미터·DB 미조회, **잠정, ML 확정 대기**, Q1) | 동작 |
| `enabled=true` + `prediction-interval=<라벨>` | 동작 | 동작 |
| `enabled=true` + 라벨이 빈 값·앞뒤 공백·20자 초과·제어 문자 | 기동 실패 | 기동 실패 |
| `prod` 프로필에서 `enabled=true` | 기동 실패(0장 그대로) | 기동 실패 |

- 환경 변수는 `APP_PRICE_READAPI_PREDICTIONINTERVAL`. 기본값은 없고 저장소의 설정 파일은 지정하지 않는다.
- 라벨 미지정을 기동 실패로 하지 않은 이유: 이미 `enabled=true`로 I-0~I-3만 쓰는 개발·테스트·시연 구성이 있고, 라벨 값은 ML에서 정해지지 않았다. `available:false`로 답하지 않는 이유: 설정 누락이 "예측 미생성"으로 보이면 안 된다.

### 8.2 구현된 동작

| 항목 | 동작 | 근거 |
| --- | --- | --- |
| 파라미터 | `itemId`·`region` 필수(규칙은 I-3과 같음). `from`·`to`는 함께 지정하거나 함께 생략(빈 값은 생략과 같음). 한쪽만 있으면 없는 쪽 필드의 400 `INVALID_INPUT`. 형식 오류·`from > to`·4년 초과도 400 | I-4 사본, I-3 관례(P7) |
| 지역·품목 | I-3과 같은 순서·코드: `REGION_NOT_FOUND`(없음·비활성) → `ITEM_NOT_FOUND`(없음·비활성) → `ITEM_NOT_AVAILABLE_IN_REGION`. 같은 제공 목록(6장). I-3과 다른 점 없음 | P2·P10 |
| 배치 선택 | `status='SUCCEEDED'`이고 요청 item·지역·설정 라벨의 결과가 있는 배치 중 `base_date DESC, generated_at DESC, id DESC` 첫 건. `RUNNING`·`FAILED` 배치와 그 결과는 읽지 않는다 | price.md §6.3(W7, 작업 결정·팀 교차 확인 전) |
| 예측점 | 선택한 배치 **하나**의 그 item·지역·라벨 점. 대상일 오름차순(가안). 다른 배치·라벨과 병합하지 않는다. 유일 키상 같은 날짜가 두 번 나오지 않는다 | I-4 사본, 유일 키 |
| 기간 | 지정하면 대상일 양끝 포함. 생략하면 선택한 배치의 점 **전부**(기준일 기준으로 자르거나 1년으로 제한하지 않음). 기간은 배치 선택에 쓰지 않는다 | Q3·Q4 |
| `available` | 반환하는 점이 하나라도 있으면 `true` | I-4 사본 |
| 선택할 배치 없음 | 200 `available:false, predictions:[]`, `baseDate·generatedAt·modelVersion·interval`은 `null` | I-4 사본 |
| 배치는 있으나 기간에 점 없음 | 200 `available:false, predictions:[]`, 배치 필드 네 개는 **채움** | Q4 |
| `price` | I-2·I-3과 같은 정수 원 HALF_UP(`PriceDisplay`). 저장값 0.5원 미만은 `0`으로 표시될 수 있다 | D18 |
| `lowerBound`·`upperBound` | **항상 `null`**. 저장 열에 값이 있어도 읽지 않는다. 검증된 예측구간 산출 근거가 없다 | price.md §6.2, I-4 사본 |
| `generatedAt` | 배치의 KST 벽시계 시각에 `+09:00`. 소수 초는 저장값이 있으면 마이크로초까지 나온다 | price.md §2, 기존 시각 응답 |
| `source`·`priceType`·`currency`·`unit` | I-3과 같음(`source`는 0.3의 선언. 예측 배치에도 원천 열이 없다) | 0.3 |
| 일관성 | 배치 선택과 점 조회는 한 읽기 트랜잭션 | — |

응답 예(**합성 값**. `source`는 선언에 따라 `SYNTHETIC`, `DAY`·`v1`은 확정된 라벨·버전이 아니다):

```json
{
  "item": { "itemId": 1, "name": "합성배추" },
  "region": "9001",
  "unit": "1포기",
  "source": "SYNTHETIC",
  "priceType": "RETAIL",
  "currency": "KRW",
  "available": true,
  "baseDate": "2026-11-20",
  "generatedAt": "2026-11-20T09:30:00+09:00",
  "modelVersion": "v1",
  "interval": "DAY",
  "predictions": [
    { "date": "2026-11-21", "price": 3900, "lowerBound": null, "upperBound": null }
  ]
}
```

### 8.3 잠정 결정 (BE 제안, 바뀔 수 있음)

| # | 공백 | 이 구현의 선택 | FE·ML이 알아야 할 것 |
| --- | --- | --- | --- |
| Q1 | 간격 라벨 미지정일 때의 I-4(**잠정, ML 확정 대기**) | 게이트 꺼짐과 같은 503 `PRICE_API_UNAVAILABLE`. 새 오류 코드는 만들지 않는다 | FE는 I-0~I-4의 "사용 불가"를 한 가지(503 `PRICE_API_UNAVAILABLE`)로 다루면 된다. 응답만으로는 게이트 꺼짐과 라벨 미지정을 구분하지 않는다 |
| Q2 | `interval` 허용 값(price.md §8 #3), 라벨 여러 개의 대응 | 설정한 라벨 하나만 노출. 저장값과 대소문자까지 정확 일치. 응답 `interval`은 그 라벨 그대로. **ML 확정 대기** | ML이 적재할 때 쓰는 라벨(`app.price.load.predictions.intervals`)과 조회 설정이 같아야 보인다. horizon마다 다른 라벨을 쓰면 한 라벨의 점만 나온다. 계약 예시의 `DAY`는 확정값이 아니다 |
| Q3 | "일별·향후 1년"(가안)과 생략 시 범위 | 배치가 가진 점을 그대로. 날짜를 채우거나 보간하지 않고 1년으로 자르지 않는다 | 현재 ML 오프라인 산출물은 horizon 1·7·14·28일뿐이고 1년 예측은 `UNMET`이다. 점은 연속 일자가 아니다 |
| Q4 | 요청 기간과 배치 선택 | 기간과 무관하게 W7로 고른 뒤 자른다. 이전 배치에만 있는 날짜를 찾아가지 않는다 | `available:false`여도 `baseDate`가 있으면 "그 배치에 해당 기간 점이 없음"이다 |
| Q5 | 최신 배치에 이 조합의 결과가 없을 때 | W7대로 **결과가 있는 이전 `SUCCEEDED` 배치**를 낸다. price.md §6.1의 "정상 배치에 결과가 없으면 미생성"은 어떤 배치에도 결과가 없는 경우로 읽었다. ML 산출물의 `empty_result_meaning`도 이 점을 미결로 적는다 | 오래된 `baseDate`가 나올 수 있다. 신선도 한도는 없다. FE는 `baseDate`를 표시해야 한다. 최신 실행의 "예측 없음"을 그대로 보여야 한다면 선택 규칙을 바꿔야 한다 |
| Q6 | 지난 대상일 | 오늘 기준으로 거르지 않는다. `target_date`와 `base_date`의 관계도 검사하지 않는다(price.md §8 #10) | 오래된 배치는 과거 날짜의 점을 낸다 |

### 8.4 막힌 동작

| 명세 동작 | 막힌 이유 | 현재 |
| --- | --- | --- |
| 예측구간 `lowerBound`·`upperBound` | 검증된 구간 산출 없음 | `null` |
| 검증된 `interval` 값·주별 제공 | D21·D22 미정 | 설정 라벨(8.1) |
| 일별 향후 1년 | ML 검증 horizon 최대 28일 | 적재된 점만 |
| 운영 제공 | 0.1의 전제 조건, 서비스 적재기 없음(SCRUM-72는 local·test 검증용) | `prod`에서 켤 수 없음 |

### 8.5 인덱스

새 인덱스는 추가하지 않았다. 배치 선택은 `idx_price_prediction_batch_status_base_date_generated_at`과 결과 테이블의 기존 키로, 점 조회는 결과 테이블의 기존 키(유일 키 `(batch_id, item_id, region_id, target_date, prediction_interval)` 또는 `idx_price_prediction_result_item_region_interval_batch`)로 처리된다.
`PricePredictionApiIntegrationTest`가 합성 행(배치 60, 결과 3,600)에서 `EXPLAIN` 결과에 전체 스캔(`type=ALL`)·인덱스 없음이 없는지 확인한다. 실제 규모의 성능은 측정하지 않았다.

### 8.6 테스트

| 테스트 | Docker | 다루는 것 |
| --- | --- | --- |
| `price/controller/PriceRequestParserTest` | 불필요 | I-4 선택 기간(생략·빈 값·한쪽만·역전·형식·4년) |
| `price/service/PricePredictionQueryServiceTest` | 불필요 | 오류 순서, 배치 없음, 기간에 점 없음, 정수 표시·null 구간·KST 오프셋 |
| `price/controller/PricePredictionControllerWebMvcTest` | 불필요 | JSON 모양·null 키, 400, 스위치가 꺼졌거나 라벨이 없음·`false`일 때 503(정상·누락·형식 오류 파라미터), 서비스 호출 없음 |
| `price/config/PriceReadApiGateTest` | 불필요 | I-4 조회·503 컨트롤러 등록 조건, 잘못된 라벨 기동 실패, 배포 설정이 라벨을 지정하지 않음 |
| `price/PricePredictionApiIntegrationTest` | **필요** | 정상·기간·배치 없음·`RUNNING`/`FAILED` 비노출·W7 전환·오류 코드·`PredictionLoadService` 적재분 조회·`EXPLAIN` (합성 데이터) |
| `price/PriceApiDefaultOffIntegrationTest` | **필요** | 기본 구성의 전체 앱에서 I-4를 포함한 다섯 경로 503 |
