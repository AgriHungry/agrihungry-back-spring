# 출하 전 시세 지켜보기 API 계약 (FE ↔ BE)

| 항목 | 값 |
| --- | --- |
| 문서 위치 | **저장소 사본, FE·BE 공통 계약의 기준**(`docs/watch/shipment-watch-contract.md`). 계약을 바꿀 때는 이 파일을 고친다 |
| Jira | 스토리 SCRUM-117 · BE SCRUM-118 · FE SCRUM-119 (상위 에픽 SCRUM-12) |
| 상태 | **v1.1 (2026-12-10)**. BE 구현(SCRUM-118)에서 정한 응답 규칙을 반영했다. 바뀌면 이 문서와 변경 이력을 먼저 고친다 |
| 기준 | 가격 API [`docs/price/price-read-api.md`](../price/price-read-api.md) (I-0~I-4), 가격 스키마 [`V202612011700__create_price.sql`](../../src/main/resources/db/migration/V202612011700__create_price.sql) |
| 과제 대응 | F1301~F1305(식단 CRUD 예시)를 이 도메인으로 대응 (2026-12-10 사용자 확인). 대응표는 [`docs/watch/watch-group-api.md` 6.1절](watch-group-api.md#61-과제-f1301f1305-대응표) |

## 1. 용어

| 용어 | 정의 |
| --- | --- |
| 관찰 그룹 (watch group) | 회원이 만드는 출하 관찰 묶음. 예: "12월 출하 예정". 회원 1명만 보고 고친다 |
| 관찰 항목 (watch item) | 기존 가격 카탈로그 품목(`itemId`) + 지역(`regionCode`) + 출하 예정일(`shipDate`). 선택 메모(`label`) |
| 시세 계열 | `(regionCode, itemId)`. `itemId` 하나가 품목·품종·등급·단위 조합이므로(D17), 같은 계열이면 같은 지역·품목·품종·등급·단위다. 비교는 계열 안에서만 한다 |
| 실측가 | `price_daily_actual`의 `status=TRADED` 행 가격(KAMIS **소매** 가격, 원/단위). 표시는 기존 규칙 `KRW_INT_HALF_UP_V1`로 원 단위 정수 |
| 관측일 | 실측 행의 `price_date`(원천 조사일, KST). 수집 시각(`collectedAt`)이 아니다 |
| 기준가 | 항목을 **등록할 때** 서버가 정한 그 계열의 최신 실측가와 관측일. 클라이언트가 보내지 않는다 |

## 2. 공통

- 경로 접두사 `/api/v1`. 요청·응답 JSON, 날짜는 `YYYY-MM-DD`(KST), 시각은 ISO-8601 오프셋 포함.
- **모든 경로가 회원 전용**(`isAuthenticated()`). 비로그인은 401 `AUTH_UNAUTHORIZED`.
- **소유권은 서버가 검증한다.** 다른 회원의 그룹·항목은 존재 여부를 숨기고 **404**로 답한다(`WATCH_GROUP_NOT_FOUND` / `WATCH_ITEM_NOT_FOUND`). 항목은 경로의 `groupId`에 속해야 하며, 아니면 404.
- 응답에는 `Cache-Control: private, no-store`, `Vary: Authorization`(기존 챌린지 API와 같다).
- 오류는 기존 ProblemDetail + `code` 형식.
- 개수 제한: 회원당 그룹 20개, 그룹당 항목 30개.
- 오류 검사 순서: 400 → 그룹·항목 404 → 503 → 카탈로그 404 → 409 개수 제한 → 409 중복. 그래서 다른 회원 그룹에 항목을 넣으려 하면 가격 기능 상태와 상관없이 404다.

## 3. 경로

| ID | 메서드·경로 | 설명 | 성공 |
| --- | --- | --- | --- |
| WG-1 | `GET /api/v1/watch-groups` | 내 그룹 목록(요약 포함) | 200 `WatchGroupList` |
| WG-2 | `POST /api/v1/watch-groups` | 그룹 생성. 첫 항목들을 함께 넣을 수 있음(한 트랜잭션) | 201 `WatchGroupDetail`, `Location` |
| WG-3 | `GET /api/v1/watch-groups/{groupId}` | 그룹 상세(항목·시세·예측) | 200 `WatchGroupDetail` |
| WG-4 | `PATCH /api/v1/watch-groups/{groupId}` | 그룹 이름 변경 | 200 `WatchGroupDetail` |
| WG-5 | `DELETE /api/v1/watch-groups/{groupId}` | 그룹과 그 안의 항목 모두 삭제(한 트랜잭션). 다른 그룹은 영향 없음 | 204 |
| WG-6 | `POST /api/v1/watch-groups/{groupId}/items` | 항목 추가 | 201 `WatchItem`, `Location` |
| WG-7 | `PATCH /api/v1/watch-groups/{groupId}/items/{watchItemId}` | 출하 예정일·메모 수정. **기준가 유지** | 200 `WatchItem` |
| WG-8 | `DELETE /api/v1/watch-groups/{groupId}/items/{watchItemId}` | 항목 제거 | 204 |

품목·지역 변경 경로는 두지 않는다. 바꾸려면 항목을 제거하고 다시 추가한다(새 기준가가 그 시점에 정해진다).

## 4. 요청

`name`·`regionCode`·`label`에 NUL이나 짝 없는 서로게이트가 있으면 400 `INVALID_INPUT`이다.

### WG-2 그룹 생성
```json
{
  "name": "12월 출하 예정",
  "items": [
    { "regionCode": "1101", "itemId": 101, "shipDate": "2026-12-24", "label": "1차" }
  ]
}
```
- `name`: 필수. 앞뒤 공백 제거 후 1~30자. 같은 회원 안에서 중복 불가(대소문자 구분, 공백 제거 후 비교).
- `items`: 선택, 0~30개. 빈 그룹 허용. 하나라도 검증에 실패하면 **그룹도 만들지 않는다**.

### WG-4 그룹 이름 변경
`{ "name": "1월 출하 예정" }`. 규칙은 WG-2와 같다. 지금과 같은 이름으로 바꾸면 200(변경 없음)이다. 이름 비교는 대소문자·악센트를 구분한다.

### WG-6 항목 추가
`{ "regionCode": "1101", "itemId": 101, "shipDate": "2026-12-24", "label": "1차" }`
- `regionCode`·`itemId`: 활성 지역·품목이면서 **그 지역에서 제공하는 조합**이어야 한다(I-1 규칙과 같다).
- `shipDate`: 필수. 오늘(KST) ~ 오늘+365일.
- `label`: 선택, 앞뒤 공백 제거 후 0~20자. 빈 문자열은 `null`로 저장한다.
- 같은 그룹에 `(regionCode, itemId, shipDate)`가 같은 항목이 있으면 409 `WATCH_ITEM_DUPLICATED`. 같은 품목·지역의 여러 출하 건은 **출하일**로 구분하고, `label`로 보조 구분한다.

### WG-7 항목 수정
`{ "shipDate": "2026-12-31", "label": null }`. 보낸 필드만 바꾼다(둘 다 없으면 400). `label: null`은 메모 지우기.
`shipDate` 범위는 WG-6과 같다(이미 지난 날짜로는 바꿀 수 없다). **기준가·기준 관측일은 바뀌지 않는다.**

## 5. 응답

### WatchGroupList (WG-1)
```json
{
  "groups": [
    {
      "groupId": 7,
      "name": "12월 출하 예정",
      "itemCount": 2,
      "nextShipDate": "2026-12-24",
      "summary": { "up": 1, "down": 0, "unchanged": 0, "noNewObservation": 1, "noBaseline": 0, "noPrice": 0 },
      "createdAt": "2026-12-10T10:00:00+09:00",
      "updatedAt": "2026-12-10T10:05:00+09:00"
    }
  ]
}
```
- 정렬: `updatedAt` 내림차순, 같으면 `groupId` 내림차순. 페이지 없음(최대 20).
- 그룹 `updatedAt`은 이름 변경과 항목 추가·수정·제거 때 모두 갱신된다.
- `nextShipDate`: 오늘 이후 가장 가까운 출하 예정일. 없으면 `null`.
- `summary`: 항목별 `actual.status` 개수(6장). 가격 조회를 쓸 수 없으면 `summary`가 `null`이다.

### WatchGroupDetail (WG-2·3·4)
```json
{
  "groupId": 7,
  "name": "12월 출하 예정",
  "createdAt": "...",
  "updatedAt": "...",
  "priceType": "RETAIL",
  "currency": "KRW",
  "items": [ /* WatchItem, shipDate 오름차순 → watchItemId 오름차순 */ ]
}
```

### WatchItem
```json
{
  "watchItemId": 31,
  "item": { "itemId": 101, "name": "양파", "kind": "...", "grade": "상품", "unit": "1kg" },
  "region": { "regionCode": "1101", "name": "서울" },
  "shipDate": "2026-12-24",
  "shipDatePassed": false,
  "label": "1차",
  "offered": true,
  "createdAt": "...",
  "updatedAt": "...",
  "actual": {
    "status": "UP",
    "base":   { "date": "2026-12-09", "price": 2100 },
    "latest": { "date": "2026-12-11", "price": 2310 },
    "changeAmount": 210,
    "changeRate": 10.0
  },
  "prediction": {
    "status": "DISABLED",
    "baseDate": null,
    "targetDate": null,
    "price": null,
    "modelVersion": null
  }
}
```
- `item`·`region` 필드 이름은 I-1·I-0과 같다. `item.unit`이 조사 단위다(화면에 "소매 시세 · 원/1kg"처럼 표시).
- `offered`: 지금도 그 지역 제공 조합인지(`true`/`false`). 카탈로그에서 빠져도 항목은 남고 `false`가 된다(조회·수정·삭제 가능). **가격 기능이 꺼져 판단할 수 없으면 `null`**(`actual.status=UNAVAILABLE`과 함께).
- `shipDatePassed`: `shipDate` < 오늘(KST).

## 6. 실측 비교 (`actual`)

서버가 계열 `(region, item)`의 `TRADED` 실측만 본다. `MISSING`·`COLLECTION_FAILED` 행은 비교에 쓰지 않는다. 기준가와 최신가 모두 `price_date <= 오늘(KST)`인 행만 쓴다.

| `status` | 조건 | `base` | `latest` | 변화량·변화율 | 화면 문구(제안) |
| --- | --- | --- | --- | --- | --- |
| `NO_PRICE` | 오늘까지의 실측이 하나도 없음(기준가가 저장돼 있어도 최신 실측이 없으면 이 상태, `base`도 `null`) | `null` | `null` | `null` | 가격 정보 없음 |
| `NO_BASELINE` | 등록 당시 실측이 없어 기준가가 없음(이후 실측이 생겨도 그대로) | `null` | 있으면 값 | `null` | 비교 기준 없음 |
| `NO_NEW_OBSERVATION` | `latest.date <= base.date`(정정 등으로 앞설 때 포함) | 값 | 값 | `null` | 등록 후 새 관측 없음 |
| `UNCHANGED` | `latest.date > base.date`이고 표시가가 같음 | 값 | 값 | `0`, `0.0` | 변동 없음 |
| `UP` / `DOWN` | `latest.date > base.date`이고 표시가가 오름/내림 | 값 | 값 | 부호 있음 | ▲ / ▼ |
| `UNAVAILABLE` | 서버에서 가격 조회 기능이 꺼짐(`app.price.read-api.enabled` 아님) | `null` | `null` | `null` | 시세를 지금 볼 수 없음 |

- 기준가 결정(등록 시): 그 계열의 `price_date <= 오늘(KST)`인 가장 최근 `TRADED` 행. 없으면 기준가 없이 저장(`NO_BASELINE`). 가격 기능이 꺼져 있어도 DB에 실측이 있으면 기준가는 기록한다.
- 변화량·변화율은 기존 `PriceDisplay.compare`와 같은 규칙: 원 단위 정수로 반올림한 뒤 뺀다. 변화율은 소수 첫째 자리 HALF_UP, 기준 표시가가 0이면 `changeRate: null`.
- 출하일·메모만 바꾸면 `base`는 그대로다.
- 이 변화율은 "등록 대비 시세 변화" 분석 지표다. F1305(분석) 충족 여부는 [`docs/watch/watch-group-api.md` 6.1절 대응표](watch-group-api.md#61-과제-f1301f1305-대응표)에서 따로 판단한다.

## 7. 예측 (`prediction`)

기존 I-4 데이터(`price_prediction_batch`·`_result`)와 켜기 설정을 **읽기만** 한다. 예측 상태가 어떻든 WG-1~WG-8은 실패하지 않는다.

| `status` | 조건 | 값 필드 |
| --- | --- | --- |
| `DISABLED` | I-4가 꺼짐(`prediction-interval` 미지정. 운영은 `D1_D7_D14_D28`을 지정하기 전까지 이 상태, SCRUM-122) | 모두 `null` |
| `NOT_SUPPORTED` | 켜져 있지만 이 계열에 대한 표시 가능한 정상 배치 결과가 없음. **예측 조회 중 오류가 나도 이 상태로 답한다**(서버 WARN 로그) | 모두 `null` |
| `OUT_OF_RANGE` | 최신 정상 배치는 있으나 `shipDate`가 그 배치의 대상일 범위 밖 | `baseDate`만 |
| `NO_DATA` | 범위 안이지만 `shipDate` 당일 결과가 없음(보간하지 않음) | `baseDate`만 |
| `AVAILABLE` | `shipDate` 당일 결과가 있음 | `baseDate`, `targetDate`(=shipDate), `price`, `modelVersion` |

- 출하일 가격을 다른 날짜에서 계산(보간·외삽)하지 않는다.
- 배치 선택 규칙은 I-4와 같다([`docs/db/price.md`](../db/price.md) §6.3). 기준일이 7일보다 오래된 배치는 쓰지 않는다(I-4 표시 기한과 같음). 화면은 실측과 구분해 "예측가 (기준일 …)"로 표시한다.
- 운영은 I-4 간격 `D1_D7_D14_D28`을 사용한다. 출하일이 오늘 이후(오늘 포함)이고 서버 상태가 `NO_DATA`·`OUT_OF_RANGE`이면 FE는 I-4에서 같은 지역·품목의 가까운 예측일을 찾아 날짜와 가격을 참고값으로 표시한다. 거리가 같으면 앞 날짜, 마지막 예측일을 넘으면 마지막 값, 첫 예측일보다 앞이면 기존 안내를 사용한다. WG 응답의 상태와 출하일 가격은 바뀌지 않는다. [FE 선택 규칙](https://github.com/AgriHungry/agrihungry-front/blob/3dbea28/src/features/watch/watchNearest.js)

## 8. 오류

| HTTP | `code` | 경우 |
| --- | --- | --- |
| 400 | `INVALID_INPUT` | 이름·메모 길이, 이름·지역 코드·메모의 허용되지 않는 문자(NUL·짝 없는 서로게이트), 날짜 형식·범위, 필드 누락, `items` 31개 이상, WG-7 빈 본문 |
| 401 | `AUTH_UNAUTHORIZED` | 비로그인 |
| 404 | `WATCH_GROUP_NOT_FOUND` | 없는 그룹 또는 **다른 회원의 그룹** |
| 404 | `WATCH_ITEM_NOT_FOUND` | 없는 항목, 다른 회원 항목, 경로 그룹에 속하지 않은 항목 |
| 404 | `REGION_NOT_FOUND` / `ITEM_NOT_FOUND` / `ITEM_NOT_AVAILABLE_IN_REGION` | 항목 추가(WG-2 `items`, WG-6) 시 카탈로그 검증 실패. 기존 코드 재사용 |
| 409 | `WATCH_GROUP_NAME_DUPLICATED` | 같은 회원 안에 같은 이름의 그룹 |
| 409 | `WATCH_ITEM_DUPLICATED` | 같은 그룹 안에 같은 (지역, 품목, 출하일) |
| 409 | `WATCH_GROUP_LIMIT_EXCEEDED` / `WATCH_ITEM_LIMIT_EXCEEDED` | 그룹 20개, 항목 30개 초과 |
| 503 | `PRICE_API_UNAVAILABLE` | 가격 기능이 꺼져 카탈로그 검증을 할 수 없을 때 **항목 추가만**. 그룹 생성(항목 없음)·조회·이름 변경·출하일 수정·삭제는 계속 동작 |

## 9. 저장 (BE 참고, FE 계약 아님)

- `watch_group(id, member_id, name, created_at, updated_at)`, `UNIQUE(member_id, name)`.
- `watch_item(id, group_id, region_id, item_id, ship_date, label, base_price DECIMAL(14,4) NULL, base_price_date DATE NULL, created_at, updated_at)`, `UNIQUE(group_id, region_id, item_id, ship_date)`. `base_price`와 `base_price_date`는 둘 다 NULL이거나 둘 다 값이 있다(CHECK).
- 그룹 삭제는 같은 트랜잭션에서 항목을 먼저 지운 뒤 그룹을 지운다(또는 FK `ON DELETE CASCADE`). 마이그레이션은 기존 `V{yyyyMMddHHmm}__*.sql` 규칙을 따른다.
- 회원 탈퇴 시 관찰 데이터는 탈퇴 트랜잭션이 지우지 않고, 탈퇴한 지 30일이 지난 뒤 탈퇴 회원 개인정보 정리 작업(SCRUM-143, 2026-12-15에 켬)이 그룹·항목을 삭제한다([규칙](../db/member-withdrawal-purge.md)). 운영 QA(10-9)에서 탈퇴한 회원의 관찰 그룹 요청은 401이었다.

## 10. FE 진입 (참고)

- 가격 상세 `/prices?region={regionCode}&item={itemId}`의 "지켜보기" → 기존 그룹 선택(WG-6) 또는 새 그룹 만들기(WG-2 + `items` 1개) → 출하 예정일 입력.
- 그룹 목록 `/watch`, 그룹 상세 `/watch/{groupId}`. 기능 플래그 `VITE_SHIPMENT_WATCH`(기존 `VITE_CHALLENGE` 관례).

## 변경 이력

| 날짜 | 버전 | 내용 | Jira |
| --- | --- | --- | --- |
| 2026-12-10 | v1 초안 | 최초 작성 | SCRUM-117 |
| 2026-12-10 | v1.1 | BE 구현에서 정한 빈칸 반영: 캐시 헤더, 오류 검사 순서, 최신가 날짜 상한, `NO_PRICE`·`NO_NEW_OBSERVATION` 경계, 예측 조회 오류·7일 기한, 그룹 `updatedAt` 갱신 범위. `offered`를 가격 조회 불가 시 `null`로 변경 | SCRUM-118 |
| 2026-12-10 | v1.1 (내용 변경 없음) | 저장소 `docs/watch/`로 옮김. 다른 문서를 가리키는 경로만 저장소 기준으로 바꿈 | SCRUM-118 |
