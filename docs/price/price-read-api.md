# 가격 조회 API (SCRUM-41 / W27 실측 I-0~I-3, SCRUM-46 / W32 예측 I-4)

> **상태: 검토용 부분 구현.** 이 문서는 Jira 완료·구현 전체의 교차 승인을 뜻하지 않는다. SCRUM-65(BE·ML 데이터 계약 하위 작업)는 Jira `완료`, 상위 SCRUM-40과
> SCRUM-41은 `해야 할 일`이었다(2026-12-02 확인 시점, 이후 다시 확인하지 않음). 2026-12-05 SCRUM-41 작업에서 **1단계 카탈로그 초기 데이터, 버전 관리 제공 목록과 그
> 구현, `prod` 프로필의 명시적 켜기 조건**을 더했다. **제공 목록은 2026-12-05 BE 담당(고경민)이 승인했다(`approval_status=approved`).** `collectedAt` 근거 저장은 **미완료**이며 저장소의 어떤
> 설정도 API를 켜지 않는다. 2026-12-07 기준 운영에는 KAMIS 실측이 적재돼 있고 조회 API가 켜져 있다(마스터 확인, `docs/verification/SCRUM-94-real-sample-load-evidence.md` 10장). 가격 스키마(`V202612011700__create_price.sql`)의 이름·세부와 3.1장의 선택에는 BE 제안이 남아 있다. 이 문서는 구현이 따른 근거, 근거가 없어 고른
> **임시 선택(BE 제안)**, 그리고 **막힌 동작**을 나눠 적는다. I-4 예측 조회는 SCRUM-46에서 추가했고 **8장**에 따로 적는다(1~7장은 I-0~I-3 기준이며, 꺼짐 동작은 I-4도 같다).

- 근거(2026-12-02 읽음): Notion 35 API 명세 v2 §0·§5·§7, 가격 데이터·아키텍처 팀 검토 DB(D17·D18·D19·D33 관련 행, 모두 `결정완료(변경 가능)`), Jira SCRUM-41,
  `docs/db/price.md`(SCRUM-65), ML `docs/price-contract-reconciliation.md`(agrihungry-ml PR #14, merge `ad03d6f`), 이전 준비 문서(`cumulus308/scrum41-price-readiness` `72b0024`).
  2026-12-05 갱신: D17·`SCRUM-40·41 · 지역별 품목 제공과 I-1 조회` 결정은 작업 지시로 전달받은 내용이고(Notion·Jira를 직접 읽지 않음), 원천 값은 ML
  `docs/scrum69-actual-catalog-handoff.md`(`origin/docs/SCRUM-69-actual-catalog` `39f99ff`, ML 권고·BE 승인 전)를 읽기 전용으로 대조했다.
  2026-12-03 갱신: 0.2의 Notion 최신 결정은 작업 지시로 전달받은 내용이며 이 갱신에서 Notion·Jira를 직접 읽지 않았다. 코드·테스트 대조는 `401592f` 기준이다.
- 코드: `src/main/java/com/agrihungry/price/**`, 오류 코드 `REGION_NOT_FOUND`·`ITEM_NOT_AVAILABLE_IN_REGION`·`PRICE_API_UNAVAILABLE`(`ErrorCode`).

## 0. 기본 꺼짐 (명시적 opt-in)

I-0~I-4는 **기본으로 꺼져 있다**. 켜는 곳은 두 가지뿐이다: `local`·`test` 프로필의 개발·테스트, 그리고 아래 조건을 모두 갖춘 `prod` 프로필. 저장소의 어떤 설정 파일도 켜지 않는다.

| 상태 | 설정 | 동작 |
| --- | --- | --- |
| 꺼짐(기본) | `app.price.read-api.enabled` 없음 또는 `false`(`application.yml`에 `false`로 명시) | 다섯 경로(I-0~I-4) 모두 파라미터·DB를 보지 않고 **503 `PRICE_API_UNAVAILABLE`** ProblemDetail(`PriceReadApiDisabledController`, OpenAPI 문서에서 숨김). `PriceController`·`PriceQueryService`·제공 목록 빈은 **만들어지지 않는다** |
| 켜짐(개발·테스트) | `enabled=true` + `local` 또는 `test` 프로필(`prod` 없음) + `data-origin`=`kamis`\|`synthetic`(0.3). `availability.source`는 `config`(기본) 또는 `service-list`(6장) | 1~3장의 부분 구현이 동작한다. I-4는 `prediction-interval`도 있어야 하고, 없으면 I-4만 같은 503(**잠정, ML 확정 대기**, 8.1) |
| 켜짐(운영) | `prod` 프로필 + `enabled=true` + `availability.source=service-list` + `data-origin=kamis` + `app.price.read-api.availability.regions.*` 키 없음 + `prediction-interval`이 없음·`false` 또는 `D1_D7_D14_D28` + 제공 목록의 `approval_status=approved`(6.4) | 저장소의 제공 목록으로 I-0~I-3이 동작한다. I-4는 라벨이 없으면 503, `D1_D7_D14_D28`이면 동작한다(SCRUM-122, 8장). 저장소의 목록은 `approved`다(2026-12-05 승인). 조건을 갖추는 것이 운영 활성화 승인은 아니다(0.1) |
| 기동 실패 | `true`인데 `prod`·`local`·`test`가 모두 없음 / `prod`에서 위 조건 중 하나라도 어긋남(출처 미지정·`config`, `synthetic`, 설정 주입 목록 키가 값이 비어 있어도 있음, `prediction-interval`이 `D1_D7_D14_D28`이 아닌 라벨, 목록이 `approved`가 아님) / `enabled`가 `true`·`false`가 아님 / 켜면서 `data-origin`이 없거나 `kamis`·`synthetic`이 아님 / `availability.source`가 `config`·`service-list`가 아님 / `service-list`인데 목록 형식 오류 또는 DB 카탈로그 불일치(6.4) | `IllegalStateException`으로 기동을 막는다(환경 변수에도 같다. 표기는 아래) |

- **환경 변수 표기(`PriceReadApiGateTest`가 확인):** `-`를 없앤 `APP_PRICE_READAPI_…`와 밑줄로 바꾼 `APP_PRICE_READ_API_…`(예: `APP_PRICE_READ_API_ENABLED`, `…_DATA_ORIGIN`, `…_PREDICTION_INTERVAL`) 둘 다 켜기·자료 출처·간격 라벨 설정으로 읽힌다. 설정 주입 목록의 지역 키는 다르다: `config` 목록은 `APP_PRICE_READAPI_AVAILABILITY_REGIONS_<코드>`로는 만들어지지만 `APP_PRICE_READ_API_AVAILABILITY_REGIONS_<코드>`만으로는 키가 생기지 않는다. `prod`의 "목록 키 없음" 검사는 **두 표기 모두 거부**한다. 새로 쓸 때는 `APP_PRICE_READAPI_…`를 쓴다.
- 503·`PRICE_API_UNAVAILABLE`은 기존 `AUTH_STATE_UNAVAILABLE`과 같은 "서비스 사용 불가" 관례(ProblemDetail + `code`)를 따랐다. API v2 §7 확정 코드가 아닌 BE 보호용이며,
  FE가 의존할 계약으로 제안하는 것이 아니다. `Retry-After`는 붙이지 않는다(언제 풀릴지 모름).
- 저장소의 설정(`application.yml`·`application-prod.yml`·`application-local.example.yml`)은 켜지 않고 `data-origin`·`prediction-interval`·`availability.source`도 지정하지 않으며, 이를 `PriceReadApiGateTest`가 확인한다.
- **켜도 계약은 풀리지 않는다.** 켜진 상태의 응답은 1~3장의 임시 선택(P1~P12)과 막힌 동작(B1~B5)을 그대로 가진다. 카탈로그 초기 데이터(6.4, `docs/db/price.md` §3.3)는 지역·품목 행만 넣으며 가격 행은 넣지 않는다.

### 0.1 운영 활성화에 남은 것 (2026-12-05 작성, 4·7번은 2026-12-07 갱신)

| # | 항목 | 상태 |
| --- | --- | --- |
| 1 | BE 버전 관리 제공 목록과 그 구현, 카탈로그 초기 데이터 | **구현됨**(6.4, `docs/db/price.md` §3.3). ML이 읽는 파일도 같다 |
| 2 | 목록(`service-actual-v3`, 지역 14 × 품목 12에서 2조합을 뺀 166조합, 적용일 2026-12-11)의 BE 승인 | **승인됨**(v1 2026-12-05, v2 2026-12-07 고경민, v3 2026-12-11 BE, 파일 `approval_status=approved`) |
| 3 | `prod` 프로필의 켜기 조건 | **구현됨**(0장 표). 어떤 설정 파일도 켜지 않음 |
| 4 | 서비스 적재 경로·쓰기 계정·지속 수집 | SCRUM-72 적재기는 `local`·`test` 검증용과 `prod`의 **실측 적재**(조건·절차 `docs/verification/SCRUM-72-be-batch-load.md` 5.1·9장)다. 운영은 일일 배치(ML `kamis-daily` → `compose.price-load-once.yaml`)와 소급 적재로 실측이 적재돼 있다(2026-12-07 마스터 확인, SCRUM-94 문서 10장). **적재 전용 쓰기 계정은 이 저장소 구성에 없다.** 적재하기 전의 DB에서는 I-2·I-3이 빈 응답이다 |
| 5 | `collectedAt` 근거의 저장(B1), 3.1장 선택(P1~P12)의 팀 확인 | **미완료** |
| 6 | KAMIS 이용·재배포·출처 표시 조건 확인(SCRUM-77 문서, ML 인계 8장) | **미확인** |
| 7 | 운영 설정(env 파일) 반영, 배포 전 카탈로그 충돌 점검(`docs/db/price.md` §3.3), 활성화 대상 커밋의 CI 통과, 실제 적재 자료로의 리허설(B5), FE의 `ITEM_NOT_AVAILABLE_IN_REGION` 처리 확인 | 운영 설정 반영은 됨(조회 API 운영 활성, 2026-12-07 마스터 확인). 실제 표본의 격리 적재·대조는 실행(SCRUM-94 문서). **카탈로그 충돌 점검·CI·FE 처리 확인은 이 갱신에서 확인하지 않음** |
| 8 | 게시글 태그(P-1·P-4)의 `price_item` 이전(B2) | **코드는 `prod`에서도 켤 수 있다(SCRUM-82). 운영 설정 반영은 미완료.** 운영 DB는 2026-12-07 대조 결과 바꿀 기존 글이 없다. 기존 글이 있는 다른 DB는 ID 대조가 먼저다(7장) |

### 0.2 결정과 이 저장소의 상태

| 주제 | 결정 | 이 저장소의 상태 |
| --- | --- | --- |
| itemId | D17 `BE·ML 공통 숫자형 itemId와 카탈로그`: BE `price_item`이 ID 원본, 원천 코드 조합은 유일 키 `(category_code, product_code, variety_code, grade_code, unit)`에 대조(2026-12-05 전달) | 품목 101·102와 105~114(SCRUM-124)를 마이그레이션이 넣는다. 게시글은 설정으로 고를 때만 같은 ID를 쓴다(7장, `local`·`test`만) |
| 제공 조합 목록 | `SCRUM-40·41 · 지역별 품목 제공과 I-1 조회`: 승인된 지역–품목 조합을 BE가 버전 관리하는 초기 데이터로 관리하고 ML이 같은 목록을 읽는다 | `src/main/resources/price/service-actual-list.json`과 읽는 구현(6.4). 목록은 **2026-12-05 BE 승인** |
| 실제 매핑·목록 선정 | ML 권고(2026-12-05): 1단계 양파·사과 후지 × 5지역 | 1단계 값만 반영. 2단계(배추·무)는 범위 밖이며 ID 103·104를 예약만 한다 |
| 수집 manifest | ML이 발급한다(2026-12-03 전달) | 수집 실행 기록·`collectedAt` 근거를 BE가 읽을 저장은 **미완료**(B1) |
| 실측 정정 | 근거 검토 이영후(SCRUM-71), 승인 고경민(SCRUM-45)(2026-12-03 전달) | 정정 경로 구현 **없음**(`docs/db/price.md` §5.5) |
| 운영 활성화 | — | 켜기 조건 구현. 2026-12-07 운영 활성(`service-list`·`kamis`, 마스터 확인, SCRUM-94 문서 10장). 저장소의 설정 파일은 켜지 않는다 |

### 0.3 자료 출처 선언(`source`)과 시연 주의

가격 스키마에는 원천 컬럼이 없어 행에서 출처를 읽을 수 없다. 그래서 API를 켜는 쪽이 적재한 자료가 무엇인지 선언해야 하고(환경 변수 `APP_PRICE_READAPI_DATAORIGIN`(0장의 두 표기)), 기본값은 없다(SCRUM-77, BE 제안).

| 선언 | I-2·I-3 `source` | 뜻 |
| --- | --- | --- |
| `kamis` | `KAMIS` | 적재한 자료가 KAMIS 소매가에서 온 것을 적재한 쪽이 확인했다 |
| `synthetic` | `SYNTHETIC` | 지어낸 시험 자료. API v2에 없는 값이며 개발·테스트 응답에만 나온다 |

- **선언일 뿐 검증이 아니다.** 서버는 행의 내용을 확인하지 않으므로 합성 자료에 `kamis`를 선언하면 거짓 표시가 된다. `source`는 수집 증거가 아니다. 실제 표본을 해시로 묶어 `kamis`를 선언하는 경로는 테스트 코드의 시연 서버뿐이다(`docs/verification/SCRUM-77-frozen-retail-price-acceptance.md` 6장).
- `priceType=RETAIL`·`currency=KRW`는 여전히 `PriceResponses`의 고정 상수다. `source=SYNTHETIC`일 때의 `RETAIL`은 응답 모양일 뿐 실제 소매가가 아니다.
- 현재 FE live 모드(`agrihungry-front` `dev` `eb5ded5`, `priceContract.js`)는 `source=KAMIS`만 받는다. `synthetic` 서버의 I-2·I-3은 FE에서 "응답을 처리할 수 없습니다" 오류가 된다. 합성 자료로 FE 화면까지 보려면 FE가 `SYNTHETIC`을 합성 표시와 함께 받아야 하며, 그 변경은 FE 초안 PR #33(미병합, 개발 서버 전용)에 있다. 실행 설정은 `docs/verification/SCRUM-77-frozen-retail-price-acceptance.md` 6장.
- 이 저장소의 BE에는 KAMIS 호출 코드가 없고(적재기는 ML이 만든 표본 파일을 읽는다, SCRUM-72) 마이그레이션은 가격 행을 넣지 않는다(지역·품목 카탈로그 행만). `collectedAt`은 항상 `null`이다. 기본 설정에서는 다섯 경로(I-0~I-4)가 503이다.

## 1. 경로

모두 공개(게스트 허용). 잘못된 Bearer가 와도 공개 경로라 200이다(기존 `BearerAuthenticationFilter` 동작). **아래 내용은 0장 스위치를 켠 환경에서만 적용된다.** 기본(꺼짐)에서는 다섯 경로(I-0~I-4) 모두 503 `PRICE_API_UNAVAILABLE`이다.

| # | 경로 | 응답 |
| --- | --- | --- |
| I-0 | `GET /api/v1/price-regions` | `[{regionCode, name}]` — `active` 지역, 지역 ID 오름차순(P8) |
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
| P1 | 지역 × 품목 제공 여부(ML 대조 R8): 스키마에 조합 테이블이 없고 `active` 플래그만 있음 | BE 버전 관리 목록 파일(`service-list`, 6.4) 또는 개발·테스트용 설정 허용 목록(`config`, 기본, 6.1). 어느 쪽이든 목록 밖 조합은 제공하지 않으며 활성 지역 × 활성 품목을 암묵 승인하지 않는다 | `RegionItemAvailability` 구현 |
| P2 | 비활성 지역·품목 | 비활성 지역 = `REGION_NOT_FOUND`, 비활성 품목 = `ITEM_NOT_FOUND`(서비스 미지원과 같게 취급) | `PriceQueryService` |
| P3 | I-2 `baseDate` 정의(준비 문서 #4) | 그 지역 **제공 품목 행 중 가장 최근 `price_date`**(상태 무관, 수집 실패 행 포함). `items`는 **그날 행이 있는 품목만**. 그날 행이 없는 품목은 빼고 `MISSING`으로 채우지 않는다(D19). I-2 항목에는 날짜 필드가 없어 다른 날짜 행을 섞지 않는다 | `PriceQueryService.latest` |
| P4 | `changeAmount` 기준(#5) | **표시된 두 정수의 차이**(화면 숫자와 맞도록). 소수 차이를 반올림하는 방식과 x.5 경계에서 1원 다를 수 있다 | `PriceDisplay.compare` |
| P5 | `changeRate` 자릿수·반올림(#5) | `changeAmount / 표시 비교가 × 100`, 소수 첫째 자리 HALF_UP(0에서 먼 쪽). API v2 예시 `100/3700 → 2.7`과 일치. 표시 비교가가 0원(저장값 < 0.5)이면 증감률만 `null` | `PriceDisplay.compare` |
| P6 | 직전 유효가 탐색 한도(#6) | **한도 없음**(D33에 한도 없음). 시즌 품목은 수개월 전 값과 비교될 수 있다 | `PriceActualMapper.previousTraded` |
| P7 | "과거 보관 범위 4년 이내 기준안"(#7) | **요청 기간 길이 ≤ 4년**(`to ≤ from + 4년`)으로 해석. 시작일이 오늘 기준 4년 안이어야 한다는 해석은 적용하지 않음. 미래 날짜는 허용(행이 없으면 빈 목록) | `PriceRequestParser` |
| P8 | I-0 정렬(#2) | 지역 ID 오름차순 (2026-12-07 결정. 이유: FE는 `initialRegion`이 없으면 목록의 첫 지역을 기본값으로 고르므로, 9곳을 추가해도 기본 지역이 춘천(101)으로 유지돼야 한다. 기존 5곳(춘천·강릉·청주·전주·포항, 101~105)이 앞에 오고, 새 지역(106~114: 수원·성남·고양·용인·천안·순천·안동·창원·제주)은 추가된 순서로 뒤에 붙는다. 이전의 지역코드 오름차순에서는 9곳 추가로 첫 지역이 수원 3111이 되고 춘천이 다섯 번째가 된다) | `PriceCatalogMapper.activeRegions` |
| P9 | I-1 정렬 | itemId 오름차순 | `PriceCatalogMapper.activeItems` |
| P10 | 지역·품목이 모두 잘못됨(R3-9) | `REGION_NOT_FOUND` 먼저 | `PriceQueryService.series` |
| P11 | `region` 값 정규화 | 다듬지 않고 정확 일치(컬럼 `as_cs`). 공백만 있으면 누락(400) | `PriceRequestParser` |
| P12 | 표시 규칙 버전 저장 위치(price.md §8 #4) | 코드 상수 `PriceDisplay.RULE_VERSION = KRW_INT_HALF_UP_V1`만. 응답·DB에 남기지 않음 | — |

### 3.2 막힌 동작 (결정 전에는 명세대로 구현하지 않음)

| # | 명세 동작 | 막힌 이유 | 현재 응답 | 풀리려면 |
| --- | --- | --- | --- | --- |
| B1 | I-2·I-3 `collectedAt` = 최신 수집 시각 | 수집 시각 근거를 저장하는 곳이 없다. 수집 manifest는 ML 발급으로 결정됐지만(0.2) 수집 실행 기록 테이블이 없고(price.md §8 #5, ML R3), 실측 행의 `created_at`·`updated_at`은 정정(W3) 때 바뀌는 행 시각이라 수집 시각이 아니다 | 항상 `collectedAt:null`(명세의 "최신 수집 시각이 없으면 null") | `collectedAt` 근거(수집 실행 기록 또는 행 단위 수집 시각)의 정의·저장·적재 |
| B2 | 합집합 itemId와 게시글 태그 정합 | 게시글 태그(P-1·P-4)의 **기본** 출처는 `app.community.items`다. 선택형 어댑터(7장)는 `prod`를 포함해 켤 수 있다(SCRUM-82, 조건은 7장). 기존 게시글의 ID 이전은 하지 않았다 | 기본 설정: 게시글 태그와의 일치는 보장되지 않음. `app.community.item-source=price-catalog`(7장): I-1 합집합과 같은 품목(잠정) | 기존 글이 있는 DB의 `post.item_id` 대조·이전, 운영 설정 반영(사용자 승인 뒤) |
| B3 | 운영 조합 목록 | **목록과 읽는 구현은 있다**(6.4, `service-actual-v3`, 166조합). 2026-12-11 BE 승인. 2단계(배추·무)는 없다 | `service-list`: 166조합(지역 14 × 품목 12 − 2). `config`(기본)에 목록을 주지 않으면 제공 조합 없음(I-3 `ITEM_NOT_AVAILABLE_IN_REGION`, I-1 `[]`) | 2단계는 ML 진입 조건 확인과 별도 승인 |
| B4 | `CLOSED`·`NO_TRADE` 상태 | D19: 근거 없이 만들지 않음. 저장소 CHECK도 거부 | 나오지 않음 | 휴장·미거래 판정 근거가 생기고 스키마가 바뀌어야 함 |
| B5 | 실제 데이터로 검증 | 마이그레이션은 카탈로그 행만 넣는다. 실측은 적재해야 있다 | 실제 KAMIS 표본의 서비스 적재 → I-0~I-3 대조를 격리 환경에서 실행(2026-12-07, `docs/verification/SCRUM-94-real-sample-load-evidence.md`). `MISSING`·x.5 반올림은 그 표본에 없었다. 운영에는 실측이 적재돼 있다(마스터 확인) | 그 표본에 없던 상태의 실제 자료 확인, 운영 DB 값의 대조 |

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
| `price/config/PriceReadApiGateTest` | 불필요 | 기본·`false`면 조회 빈·제공 목록 빈 없음, `local`·`test`의 두 출처, `prod`는 `service-list`+`kamis`+설정 주입 목록 없음+간격 라벨 없음+`approved` 목록(저장소 파일)만 허용(환경 변수 두 표기 포함), `prod`는 테스트용 `pending` 목록 거부, `local`·`test`는 `pending` 허용, 그 밖의 프로필·모호한 값·알 수 없는 출처는 기동 실패, 배포 설정이 켜지 않음 |
| `price/service/ServiceItemListTest`·`ServiceListRegionItemAvailabilityTest` | 불필요 | 목록 파일의 값·10조합·`approved` 고정, 중복·형식 오류(승인 상태 값 포함) 거부, DB 카탈로그 불일치 시 실패, 6장 제공 동작 |
| `price/ServiceCatalogMigrationTest` | **필요** | 같은 지역코드·품목 코드·ID가 이미 있으면 초기 데이터 마이그레이션이 실패하고 기존 행 불변, `repair` 뒤 재적용, ID 없이 넣은 행은 1000부터 |
| `price/PriceServiceListIntegrationTest` | **필요** | `prod`(+`test`) 프로필·`service-list`·저장소의 `approved` 목록 전체 앱: 초기 카탈로그의 정확한 값·ID, 합성 실측으로 I-0~I-3, 목록 밖 404, I-4 503, 게시글 품목은 설정 카탈로그 |
| `price/controller/PriceReadApiDisabledWebMvcTest` | 불필요 | 기본·명시적 `false`에서 다섯 경로(정상·누락·형식 오류 파라미터 모두) 503 `PRICE_API_UNAVAILABLE`, 서비스 호출 없음 |
| `price/controller/PriceControllerWebMvcTest` | 불필요 | (명시적 `true`) 경로·ProblemDetail·JSON 모양, `region` 생략 시 합집합 위임(문자열 regionCode, 정수 가격, null 키 존재), 꺼짐 컨트롤러 미등록 |
| `price/PriceApiDefaultOffIntegrationTest` | **필요** | 스위치 없는 전체 앱·보안 체인에서 다섯 경로 503, 지역 행이 있어도 노출 없음 |
| `price/PriceApiIntegrationTest` | **필요**(Testcontainers MySQL 8.4·Redis 7.4) | (명시적 `true`) 합성 카탈로그·실측·합성 허용 목록으로 I-0~I-3 끝까지: 활성 필터, 합집합·지역별 목록, 미지원 조합 404, D19 행 없음, D33 건너뛰기, 단위가 다른 item 비교 안 함, 양끝 포함, latest 기간 무관, 빈 조합, 오류 코드, 공개 경로 잘못된 Bearer |
| `price/acceptance/FrozenRetailSampleTest`·`PriceDemoServerDataTest` | 불필요 | 표본 검증의 거부 조건, 시연 서버의 자료 선택(합성은 `SYNTHETIC`만, 고정 해시와 다른 파일 거부) |
| `price/acceptance/SyntheticPriceAcceptanceIntegrationTest`·`InitialCatalogPriceAcceptanceIntegrationTest`·`PriceDemoServerIntegrationTest` | **필요** | 합성 표본의 적재 → I-0~I-3 대조(초기 카탈로그 지역·품목을 다시 쓰는 경로 포함), loopback 시연 서버의 HTTP 응답·컨테이너 정리 |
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

위 두 success는 각 부모 쪽 코드의 결과이며 `401592f`의 통과를 뜻하지 않는다. 이 문서 갱신에서는 build·test를 실행하지 않았다. 그 문서 갱신 시점까지 실제 적재 데이터 검증은 하지 않았다(이후 B5).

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

## 6. 지역 × 품목 제공 규칙 (SCRUM-41)

경민님이 Notion에서 승인한 방향: 공통 숫자 itemId/ML 매핑, 승인된 지역·품목 조합과 지역 미지정 합집합, 수집 시각 근거가 없으면 `null`, `collection_ref` 변경만으로 실측을 정정하지 않음.

출처는 `app.price.read-api.availability.source`로 고른다.

| 값 | 구현 | 쓰는 곳 |
| --- | --- | --- |
| `config`(**기본**, 없으면 이것) | `ConfiguredRegionItemAvailability`: 설정으로 주입한 허용 목록 | 개발·테스트. `prod`에서는 거부 |
| `service-list` | `ServiceListRegionItemAvailability`: 저장소의 버전 관리 목록(6.4) | 운영(0장 조건, 목록 `approved`), 개발·테스트에서도 선택 가능(`pending`도 허용) |

기본을 `config`로 둔 이유: 기존 `local`·`test` 구성·테스트·시연 서버가 설정 허용 목록을 쓰며 그대로 동작해야 하고, 운영은 `service-list`를 **명시**해야만 켜진다(출처를 빠뜨리면 기동 실패).

### 6.1 제공 규칙 (두 출처 공통)

| 입력 | 결과 |
| --- | --- |
| 지정 지역 | 그 지역 목록에 있고 **활성**인 품목만, itemId 오름차순 |
| 지역 미지정(I-1) | 활성 지역들 각각의 제공 품목의 합집합, 중복 없이 itemId 오름차순. 아무 지역도 제공하지 않으면 `[]` |
| 지원 조합인데 실측 행 없음 | I-3 200 `latest:null, prices:[]`, I-2 `baseDate:null, items:[]`(기존 계약 그대로) |
| 미지원 조합(활성 지역·활성 품목이지만 목록에 없음) | 404 `ITEM_NOT_AVAILABLE_IN_REGION` |
| 비활성·미존재 지역·품목 | 기존대로 `REGION_NOT_FOUND`·`ITEM_NOT_FOUND`가 먼저. 비활성 지역·품목은 목록에 있어도 제공하지 않는다 |
| `config`에 설정 없음(기본) | **아무 조합도 제공하지 않는다** |

- I-0은 제공 목록이 아니라 **활성 지역**을 반환한다.
- 강릉의 공식 코드가 없는 시장(`C-유통`, `UNKNOWN`) 값은 지역 대표값 산출에 포함되며 "코드 미확인"으로 둔다(2026-12-05 고경민 승인). 조회는 저장된 대표값을 그대로 읽는다(`docs/db/price.md` §4).
- `collectedAt`은 확인된 수집 시각 출처가 없으므로 계속 `null`이다. `created_at`·`updated_at`·`collection_ref`로 대체하지 않는다.
- 계절·공백기라는 이유로 `active`를 끄거나 목록에서 빼면 과거 실측까지 404가 된다(ML 인계 5장 권고: 그렇게 하지 않음).

설정 허용 목록(`config`)의 키는 `app.price.read-api.availability.regions.<regionCode>` = 쉼표로 구분한 `price_item.id`다. 목록에 있어도 카탈로그에 없는 itemId·미설정 지역은 조용히 제공하지 않는다(`config`만의 동작). 저장소의 설정 파일은 이 목록을 넣지 않는다. `service-list`를 고르면 이 키는 읽지 않는다(`prod`에서는 키가 있으면 기동 실패).

```yaml
# 테스트 전용 예. 지역·품목 id는 합성이다.
app.price.read-api.availability.regions:
  "9001": [1, 2]   # 지역 9001은 품목 1, 2만 제공
  "9003": [1]      # 지역 9003은 품목 1만 제공 → 지역 미지정 합집합은 [1, 2]
```

### 6.2 SCRUM-41이 바꾸지 않은 것

적재 경로(SCRUM-41 시점에는 `local`·`test` 전용. 이후 SCRUM-72가 `prod` 실측 일회성 적재를 더했다), 실측 정정 경로, I-4 규칙, 게시글 품목 출처의 운영 사용, `collectedAt`, 2단계 품목, 응답 모양·오류 코드, KAMIS 호출.

### 6.3 남은 결정·작업

1. ~~목록 `service-actual-v1`의 BE 승인~~ → 2026-12-05 승인(0.1). 운영 적재·운영 설정 반영은 2026-12-07 마스터 확인(SCRUM-94 문서 10장).
2. 2단계(배추·무) 진입 조건 확인과 별도 승인. ID 103·104는 예약만 했다.
3. 수집 시각(`collectedAt`) 근거의 정의·저장(B1).
4. 정정 경로(SCRUM-71·45). `calc_rule_version` 서비스 이름은 2026-12-05 `REGION_MEDIAN_V1`로 결정(실행 설정). 운영 실측 적재 경로는 SCRUM-72이며 운영에서 실행되고 있다(2026-12-07 마스터 확인).
5. 게시글 `app.community.items`의 이전 시점(B2)과 FE의 `ITEM_NOT_AVAILABLE_IN_REGION` 처리.

### 6.4 서비스 제공 목록 파일 (**2026-12-11 BE 승인**)

`src/main/resources/price/service-actual-list.json`. 앱은 클래스패스에서 읽고 ML은 저장소의 같은 파일을 읽는다. 경로는 설정으로 바꾸지 않는다(목록 변경 = 커밋 + 배포).

- **형식을 JSON으로 고른 이유:** ML(Python)은 표준 라이브러리로, BE는 이미 있는 Jackson으로 읽어 새 의존성이 없다. ML 저장소의 카탈로그 설정도 JSON이다. 필드 이름은 DB 열·ML 인계 문서와 같은 snake_case다. 주석을 못 쓰므로 근거·승인 상태를 필드로 둔다.

| 필드 | 뜻 |
| --- | --- |
| `list_version` | 목록 버전. 조합·값이 바뀌면 올린다 |
| `effective_date` | 적용일(KST). 기록 값이며 앱은 이 날짜로 켜고 끄지 않는다 |
| `approval_status` | `pending` 또는 `approved`(그 밖의 값·대소문자 다름은 형식 오류). `prod`는 `approved`만 켤 수 있고 아니면 목록 버전·상태를 알리며 기동 실패. `local`·`test`는 둘 다 읽는다. 지금 파일은 `approved`(2026-12-11 BE 승인, `evidence`에 기록) |
| `evidence` | 검증 근거(사람용) |
| `items[]` | `ref`(참조 이름, ID 아님), `item_id`(`price_item.id`), `category_code`, `product_code`, `variety_code`, `grade_code`, `unit` |
| `combinations[]` | `source_region_code`, `item_id`, `active`(`false`면 제공하지 않음) |

- **읽기 규칙:** 필드는 정확히 위 집합이어야 한다. 모르는·빠진·중복 키, 타입 불일치, 앞뒤 공백, 빈 목록, 중복 `item_id`·`ref`·원천 값, 중복 조합, `items`에 없는 `item_id`, 조합이 없는 품목, 정해지지 않은 `approval_status`는 모두 기동 실패다.
- **DB 대조(기동 시):** 각 `item_id`의 원천 다섯 값이 `price_item`과 정확히(대소문자·공백·앞자리 0 포함) 같아야 하고, 모든 `source_region_code`가 `price_region`에 있어야 한다. 아니면 기동 실패. 품목·지역 **이름**과 `active` 플래그는 대조하지 않는다(`active`는 요청마다 읽는다). 기동 뒤의 DB 변경은 다시 대조하지 않는다.

**ML 대응표 (`service-actual-v3`, 적용일 2026-12-11, 2026-12-11 BE 승인. v2의 28조합은 그대로이고 10품목 138조합을 더했다)**

| 참조 이름(ID 아님) | `itemId` | 원천 `category/product/variety/grade`, `unit` | 이름 | 버전 |
| --- | --- | --- | --- | --- |
| onion | **101** | `200/245/00/04`, `1kg` | 양파 / 양파 / 상품 | v1 |
| apple | **102** | `400/411/05/04`, `10개` | 사과 / 후지 / 상품 | v1 |
| cabbage | 103 (예약, 행 없음) | — | — | 2단계, 미승인 |
| radish | 104 (예약, 행 없음) | — | — | 2단계, 미승인 |
| banana | **105** | `400/418/02/04`, `100g` | 바나나 / 바나나 / 상품 | v3 |
| garlic | **106** | `200/258/01/04`, `1kg` | 깐마늘 / 깐마늘 / 상품 | v3 |
| carrot | **107** | `200/232/01/04`, `1kg` | 당근 / 당근 / 상품 | v3 |
| tomato | **108** | `200/225/00/04`, `1kg` | 토마토 / 토마토 / 상품 | v3 |
| sweetpotato | **109** | `100/151/00/04`, `1kg` | 고구마 / 밤고구마 / 상품 | v3 |
| greenonion | **110** | `200/246/00/04`, `1kg` | 대파 / 대파 / 상품 | v3 |
| spinach | **111** | `200/213/00/04`, `100g` | 시금치 / 시금치 / 상품 | v3 |
| cheongyang | **112** | `200/242/03/04`, `100g` | 청양고추 / 청양고추 / 상품 | v3 |
| lettuce | **113** | `200/214/01/04`, `100g` | 상추 / 적상추 / 상품 | v3 |
| enoki | **114** | `300/316/00/04`, `150g` | 팽이버섯 / 팽이버섯 / 상품 | v3 |

**품종 이름은 화면 표시용이며 KAMIS 품종 명칭(밤, 적, 수입, 국산, 무세척)과 다르게 뒀다.** AI 도우미와 사진 코칭의 이름 해석은 품종 이름만으로도 품목을 찾는다. 그 명칭을 그대로 두면 "밤" 시세 질문이나 밤으로 인식한 사진이 고구마로 이어지는 것처럼, 흔한 낱말이 엉뚱한 품목에 연결된다. 그래서 고구마는 `밤고구마`, 상추는 `적상추`, 바나나·깐마늘·당근은 품목 이름과 같게 했다(2026-12-11 결정).

| `source_region_code` | 이름 | 제공 `itemId` |
| --- | --- | --- |
| `3211` | 춘천 | 101, 102, 105~110, 112~114 (11, 111 시금치 제외) |
| `3214` | 강릉 | 101, 102, 105~114 (12) |
| `3311` | 청주 | 101, 102, 105~114 (12) |
| `3511` | 전주 | 101, 102, 105~114 (12) |
| `3711` | 포항 | 101, 102, 105~114 (12) |
| `3111` | 수원 | 101, 102, 105~114 (12) |
| `3112` | 성남 | 101, 102, 106~114 (11, 105 바나나 제외) |
| `3138` | 고양 | 101, 102, 105~114 (12) |
| `3145` | 용인 | 101, 102, 105~114 (12) |
| `3411` | 천안 | 101, 102, 105~114 (12) |
| `3613` | 순천 | 101, 102, 105~114 (12) |
| `3714` | 안동 | 101, 102, 105~114 (12) |
| `3814` | 창원 | 101, 102, 105~114 (12) |
| `3911` | 제주 | 101, 102, 105~114 (12) |

지역은 표의 위 5곳이 v1, 아래 9곳이 v2(2026-12-07)에서 더한 것이다. 지역 근거: KAMIS 공식 API 문서 "소매가격 선택가능 지역" + 2026-12-07 KAMIS 조회(양파 `200/245/00/04` 1kg·사과 `400/411/05/04` 10개, 2026-11-07 ~ 2026-12-06, 요청 22건, 9곳 모두 두 품목의 시장 가격 행이 평일 19일씩). 의정부 `3113`·김해 `3818`은 같은 조회에서 값이 없어 넣지 않았다. **예측은 이 목록에 포함되지 않는다**(I-4는 8장). 새 지역 가격의 운영 반영 순서와 적재 경로는 `docs/db/price.md` §3.3.

**v3 품목의 근거와 예외(2026-12-11):** ML `docs/scrum121-item-expansion.md`(KAMIS 14지역 조사, 기간 2025-12-01 ~ 2026-11-30). 조합의 "연중"은 관측일 수가 그 지역 양파 관측일의 80% 이상이고 최장 공백이 21일 이하인 것이며, 12개 이상 지역에서 연중인 품목을 연중 지역 수·평균 관측 비율 순으로 골랐다(과일 바나나 먼저, 코드표 단위와 응답 단위가 다른 품목 제외). 제외 조합은 성남 `3112` 바나나(조사 기간 관측 0일)와 춘천 `3211` 시금치(관측 비율 89%, 최장 공백 46일)다. 강릉 `3214`는 2026-07-20 ~ 11-30 창에 같은 기준을 적용했고(여러 품목이 4~6월부터 07-19까지 조사되지 않음, 원인 미확인), 양파·사과 후지는 14지역 모두 유지한다(사과 후지는 여름 공백이 있어 연중이 아님). 운영 반영 순서는 `docs/db/price.md` §3.3.

ID를 101부터 잡은 이유: 일회용 검증 DB가 쓰던 1~4와 구분한다(ML 인계 7장: 1~4를 운영에 쓰지 않음). 지역의 DB `id`(101~114)는 내부 값이며 API·ML은 `source_region_code`로 찾는다.

## 7. 게시글 품목을 가격 카탈로그에 맞추는 선택 (SCRUM-41, **잠정**)

| `app.community.item-source` | 게시글 품목(P-1·P-2·P-4·P-5) |
| --- | --- |
| `config`(기본) | `app.community.items` 설정(`ConfigItemCatalog`). 이전과 같다 |
| `price-catalog` | `price_item`(`PriceItemCatalog`) |

- **품목 집합(잠정):** 문서에 게시글 품목 범위의 결정이 없어 가장 좁게 I-1(지역 미지정)이 노출하는 집합과 같게 뒀다. 활성 품목이며 활성 지역 하나 이상이 `RegionItemAvailability`로 제공하는 것이다. 비활성·목록 밖·비활성 지역에만 있는·없는 `itemId`는 쓰기에서 404 `ITEM_NOT_FOUND`다. `config` 허용 목록이 비어 있으면 어떤 품목도 달 수 없다.
- **이름:** `price_item.product_name`(I-1 `name`). 품종·등급·단위만 다른 품목은 게시글에서 같은 이름이다.
- **이미 저장된 글:** 집합에서 빠진 `item_id`는 `item: null`로 내려가고 저장 값과 `?itemId=` 필터는 그대로다. `itemId`를 다시 명시한 수정은 404다. 설정 품목 ID로 쓴 기존 글은 옮기지 않는다. 같은 숫자의 `price_item`이 있으면 **다른 품목 이름이 붙을 수 있으므로** 기존 글이 있는 DB에서 전환하려면 먼저 ID를 대조해야 한다. **이 대조는 코드가 막아 주지 않는다**(`prod`의 기동 거부는 SCRUM-82에서 없앴다). `post.item_id`가 있는 행이 있으면 그 ID가 `price_item`의 어느 품목인지 확인한 뒤에 켠다.
  - **운영 DB 대조 결과(2026-12-07, 마스터의 읽기 전용 조회):** `post` 2행, `item_id`가 있는 행 0건. `price_item`은 id 101·102 두 행. 따라서 운영에서 전환해도 이름이 바뀌는 기존 글은 없다. 이 결과는 그 시점의 값이며, 켜기 직전에 같은 조회를 다시 한다(아래 "운영에서 켜는 절차").
- **조회:** 목록은 품목 `IN` 한 번과 활성 지역 조회 한 번. 캐시 없음.
- **켜는 조건:** 프로필과 관계없이 가격 조회 API가 켜져 있어야 한다(`app.price.read-api.enabled=true`). `prod`에서 조회 API가 켜지는 조건은 `PriceReadApiGate`의 규칙 그대로다(제공 목록 출처 `service-list`, 자료 출처 `kamis`, 설정 주입 허용 목록 없음, `prediction-interval`은 없거나 `D1_D7_D14_D28`). `CommunityConfig`는 더 이상 프로필을 보지 않는다. 환경 변수는 `APP_COMMUNITY_ITEMSOURCE`(`prod.env`의 한 줄이 `env_file`로 앱 컨테이너에 그대로 전달된다. 아래 절차). 설정을 주지 않으면 `config`다.
- **기동 실패:** 알 수 없는 값(빈 값·대소문자 다름 포함), `price-catalog`와 `app.community.items`를 함께 지정, 가격 조회 API가 꺼진 `price-catalog`(`prod` 포함, 메시지가 `app.price.read-api.enabled=true`를 안내한다). `prod`라는 이유만으로는 거부하지 않는다. `prod`에서 조회 API를 켜는 조건이 어긋나면 `PriceReadApiGate`가 기동을 막는다.
- **운영에서 켜는 절차:** `docs/deployment/SCRUM-76-ec2-https-deployment.md` 8장 "게시글 품목을 가격 카탈로그로 (SCRUM-82)". 켜기 전 확인, 넣을 키 한 줄, 되돌리는 방법(키를 지우고 재기동하면 `config`. 그동안 쓴 글의 `item_id`는 저장된 채 `item: null`)이 있다.
- **테스트(합성 값):** `post/catalog/ItemSourceSelectionTest`·`PriceItemCatalogTest`(Docker 불필요), `post/PostPriceCatalogIntegrationTest`(Testcontainers).

## 8. I-4 예측 시계열 조회 (SCRUM-46 / W32, 운영 참고용 SCRUM-122)

`GET /api/v1/price-predictions?itemId=&region=&from=&to=` → 200 `PredictionSeries`. 공개(게스트 허용).

운영에서는 **정확도를 보증하지 않는 참고값**을 10~90% 범위와 함께 낸다(2026-12-09·12-11 결정). 켜는 설정·적재·되돌리기: `../verification/SCRUM-122-service-forecast-load.md`.

- 근거: Notion API v2의 I-4 사본(작업 지시로 전달받음. 이 작업에서 Notion·Jira를 직접 읽지 않음. 사본의 "가안"은 여기서도 가안이다), `docs/db/price.md` §6(W5·W6·W7),
  `V202612011700__create_price.sql`, `docs/verification/SCRUM-72-be-batch-load.md`. 새 마이그레이션은 없다.
- 코드: `PricePredictionController`, `PricePredictionDisabledController`·`PriceReadApiDisabledController`(503), `PriceQueryService.predictions`, `PricePredictionMapper`.

### 8.1 켜는 조건

| 설정 | I-4 | I-0~I-3 |
| --- | --- | --- |
| `app.price.read-api.enabled` 없음·`false`(기본) | **503 `PRICE_API_UNAVAILABLE`**(0장, 파라미터·DB 미조회) | 503 `PRICE_API_UNAVAILABLE` |
| `enabled=true`(0장 조건), `app.price.read-api.prediction-interval` 없음·`false` | **503 `PRICE_API_UNAVAILABLE`**(파라미터·DB 미조회, **잠정, ML 확정 대기**, Q1) | 동작 |
| `enabled=true` + `prediction-interval=<라벨>` | 동작 | 동작 |
| `enabled=true` + 라벨이 빈 값·앞뒤 공백·20자 초과·제어 문자 | 기동 실패 | 기동 실패 |
| `prod` 프로필에서 `enabled=true` | 라벨이 없거나 `false`면 503, `D1_D7_D14_D28`이면 동작, 그 밖의 라벨은 기동 실패 | 0장 운영 조건에 따른다(그 밖의 라벨이면 앱 전체가 기동 실패) |

- 환경 변수는 `APP_PRICE_READAPI_PREDICTIONINTERVAL`(0장의 두 표기). 기본값은 없고 저장소의 설정 파일은 지정하지 않는다.
- 라벨 미지정을 기동 실패로 하지 않은 이유: 이미 `enabled=true`로 I-0~I-3만 쓰는 구성(운영 포함)이 있다. `available:false`로 답하지 않는 이유: 설정 누락이 "예측 미생성"으로 보이면 안 된다.
- 같은 라벨 설정이 출하 관찰(SCRUM-118)의 예측도 켠다(`docs/watch/shipment-watch-contract.md` 7장).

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
| 배치 기준일이 8일 이상 지남 | 위 "선택할 배치 없음"과 **같은 응답**. 서비스 날짜(KST 오늘) − 선택한 배치의 `base_date`가 7일 이하면 표시하고(7일 전 포함) 8일부터 표시하지 않는다. 선택(W7) 뒤에 판정하며 이전 배치로 내려가지 않는다. 요청 기간과 무관하다. 배치·결과 행은 지우지 않는다. `base_date`는 NOT NULL이다 | Notion 팀 결정 "D18·D21 · 예측 배치 이력과 최신 결과 선택" 2026-12-04 기록(작업 지시로 전달받음). 7은 향후 변경 가능한 작업상 권장값 |
| 배치는 있으나 기간에 점 없음 | 200 `available:false, predictions:[]`, 배치 필드 네 개는 **채움** | Q4 |
| `price` | I-2·I-3과 같은 정수 원 HALF_UP(`PriceDisplay`). 저장값 0.5원 미만은 `0`으로 표시될 수 있다 | D18 |
| `lowerBound`·`upperBound` | 저장값이 있으면 `price`와 같은 정수 원 HALF_UP, 없으면 `null`. 저장하는 것은 운영 참고용 산출물뿐이고(`0 < 하한 ≤ 예측 ≤ 상한`, 둘 다 있거나 둘 다 없음) 실험용 산출물의 점은 계속 `null`이다. 10~90% 분위수 모델의 값이며 보정되지 않았다(ML 계약 9장) | price.md §6.2, SCRUM-122 |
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
    { "date": "2026-11-21", "price": 3900, "lowerBound": 3600, "upperBound": 4300 }
  ]
}
```

### 8.3 잠정 결정 (BE 제안, 바뀔 수 있음)

| # | 공백 | 이 구현의 선택 | FE·ML이 알아야 할 것 |
| --- | --- | --- | --- |
| Q1 | 간격 라벨 미지정일 때의 I-4 | 게이트 꺼짐과 같은 503 `PRICE_API_UNAVAILABLE`. 새 오류 코드는 만들지 않는다 | FE는 I-0~I-4의 "사용 불가"를 한 가지(503 `PRICE_API_UNAVAILABLE`)로 다루면 된다. 응답만으로는 게이트 꺼짐과 라벨 미지정을 구분하지 않는다 |
| Q2 | `interval` 허용 값(price.md §8 #3), 라벨 여러 개의 대응 | 설정한 라벨 하나만 노출. 저장값과 대소문자까지 정확 일치. 응답 `interval`은 그 라벨 그대로. 운영은 `D1_D7_D14_D28`(ML v2 머리의 값, SCRUM-122) | v2 머리로 적재한 점은 모두 이 라벨이다. `local`·`test`의 v1 실행 설정 적재는 조회 설정과 라벨이 같아야 보인다 |
| Q3 | "일별·향후 1년"(가안)과 생략 시 범위 | 배치가 가진 점을 그대로. 날짜를 채우거나 보간하지 않고 1년으로 자르지 않는다 | ML 산출물은 horizon 1·7·14·28일뿐이다. 점은 연속 일자가 아니다 |
| Q4 | 요청 기간과 배치 선택 | 기간과 무관하게 W7로 고른 뒤 자른다. 이전 배치에만 있는 날짜를 찾아가지 않는다 | `available:false`여도 `baseDate`가 있으면 "그 배치에 해당 기간 점이 없음"이다 |
| Q5 | 최신 배치에 이 조합의 결과가 없을 때 | W7대로 **결과가 있는 이전 `SUCCEEDED` 배치**를 낸다. price.md §6.1의 "정상 배치에 결과가 없으면 미생성"은 어떤 배치에도 결과가 없는 경우로 읽었다. ML 산출물의 `empty_result_meaning`도 이 점을 미결로 적는다 | 이전 배치의 `baseDate`가 나올 수 있다. 그 기준일도 7일 표시 기한(8.2)을 넘으면 내지 않는다. FE는 `baseDate`를 표시해야 한다. 기한이 지난 경우는 `baseDate`까지 `null`이라 응답만으로 "배치 없음"과 구분되지 않는다. 최신 실행의 "예측 없음"을 그대로 보여야 한다면 선택 규칙을 바꿔야 한다 |
| Q6 | 지난 대상일 | 대상일은 오늘 기준으로 거르지 않는다(배치 기준일의 7일 표시 기한은 8.2). `target_date`와 `base_date`의 관계도 검사하지 않는다(price.md §8 #10) | 표시 기한 안의 배치도 지난 날짜의 점을 낼 수 있다. FE는 `date`가 오늘 이후라고 가정하지 않는다 |
| Q7 | 기준일이 오늘보다 미래인 배치(**미결**) | 계약에 정해진 바가 없어 거르지 않고 표시한다(표시 기한 도입 전과 같음) | 미래 `baseDate`가 나올 수 있다. 거부·숨김 규칙은 BE·ML 결정이 필요하다 |

### 8.4 막힌 동작

| 명세 동작 | 막힌 이유 | 현재 |
| --- | --- | --- |
| 정확도가 검증된 예측·보정된 구간 | 승인된 수용 기준이 없고 구간은 보정되지 않음(`calibrated=false`) | 참고용으로 제공 |
| 주별 제공 | D21·D22 미정 | horizon 1·7·14·28일의 점 |
| 일별 향후 1년 | ML 검증 horizon 최대 28일 | 적재된 점만 |

### 8.5 인덱스

새 인덱스는 추가하지 않았다. 배치 선택은 `idx_price_prediction_batch_status_base_date_generated_at`과 결과 테이블의 기존 키로, 점 조회는 결과 테이블의 기존 키(유일 키 `(batch_id, item_id, region_id, target_date, prediction_interval)` 또는 `idx_price_prediction_result_item_region_interval_batch`)로 처리된다.
`PricePredictionApiIntegrationTest`가 합성 행(배치 60, 결과 3,600)에서 `EXPLAIN` 결과에 전체 스캔(`type=ALL`)·인덱스 없음이 없는지 확인한다. 실제 규모의 성능은 측정하지 않았다.

### 8.6 테스트

| 테스트 | Docker | 다루는 것 |
| --- | --- | --- |
| `price/controller/PriceRequestParserTest` | 불필요 | I-4 선택 기간(생략·빈 값·한쪽만·역전·형식·4년) |
| `price/service/PricePredictionQueryServiceTest` | 불필요 | 오류 순서, 배치 없음, 기간에 점 없음, 가격·구간의 정수 표시·null 구간·KST 오프셋, 7일 표시 기한의 경계·KST 자정 |
| `price/controller/PricePredictionControllerWebMvcTest` | 불필요 | JSON 모양·null 키, 400, 스위치가 꺼졌거나 라벨이 없음·`false`일 때 503(정상·누락·형식 오류 파라미터), 서비스 호출 없음 |
| `price/config/PriceReadApiGateTest` | 불필요 | I-4 조회·503 컨트롤러 등록 조건, `prod`의 `D1_D7_D14_D28` 허용·다른 라벨 거부, 잘못된 라벨 기동 실패, 배포 설정이 라벨을 지정하지 않음 |
| `price/ServiceForecastProductionIntegrationTest` | **필요** | `prod`에서 예측만 적재 → I-4 구간 응답·점 없는 시리즈·7일 기한 |
| `price/PricePredictionApiIntegrationTest` | **필요** | 정상·기간·배치 없음·기준일 7일째/8일째·`RUNNING`/`FAILED` 비노출·W7 전환·오류 코드·`PredictionLoadService` 적재분 조회·`EXPLAIN` (합성 데이터) |
| `price/PriceApiDefaultOffIntegrationTest` | **필요** | 기본 구성의 전체 앱에서 I-4를 포함한 다섯 경로 503 |
