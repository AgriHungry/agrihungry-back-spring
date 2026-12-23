# AI 도우미 API: 시세 질문(AI-1)·남은 횟수(AI-3) (SCRUM-107)

> **상태: BE·FE 구현, 운영에서 켜짐**(2026-12-09 운영 확인: 전체·시세 질문 스위치 켜짐, 모델 `gpt-4o-mini`, 프롬프트 `price-chat.v3`. 가격 변화 질문 1회에서 사용량 기록의 프롬프트 버전이 `price-chat.v3`였고 답이 이전 가격 → 최근 가격 순서와 해요체로 나왔다. `/ai` 화면에서 남은 횟수가 질문 30/30 → 29/30으로 줄었다). 설정 기본값은 꺼짐(`app.ai.enabled`·`app.ai.profiles.price-chat.enabled`가 `false`, 키 없음)이며 운영은 환경 변수로 켠다. 이 저장소 `dev`의 기본 프롬프트는 v3이고 운영에도 반영됐다. 사진 출하 준비 코칭(AI-2)은 [사진 코칭 API](crop-coaching-api.md)에 있다. FE 화면은 `/ai`다(FE 저장소 SCRUM-109).

- 근거: Notion "18 AI 농사 도우미(챗봇) 기획" 4.1·5.2·6장, Jira SCRUM-107(작업 지시로 전달). 기획의 API 초안에 없던 것은 [5장](#5-기획-초안에-더한-것)에 적는다.
- 코드: `com.agrihungry.chat`. 호출·한도·기록은 [공통 AI 모듈](README.md)을 쓴다.
- 둘 다 **회원 전용**이다(비회원 401). 응답은 `Cache-Control: private, no-store`. 오류는 ProblemDetail + `code`.
- OpenAPI는 저장소 관례대로 Swagger가 컨트롤러에서 만든다.

## 1. AI-1 `POST /api/v1/ai/chat`

### 1.1 요청

```json
{"messages": [
  {"role": "user", "content": "춘천 양파 소매가 알려줘"},
  {"role": "assistant", "content": "…이전 답…"},
  {"role": "user", "content": "지난주보다 올랐어?"}
]}
```

대화는 서버에 두지 않는다. FE가 최근 대화를 함께 보낸다. 아래를 어기면 400 `INVALID_INPUT`이며 GMS를 부르지 않고 횟수를 쓰지 않는다(`errors[].field` 예: `messages[0].role`).

| 항목 | 규칙 |
| --- | --- |
| `messages` | 1~20개(10턴). 마지막은 `user` |
| `role` | `user` 또는 `assistant`만. `system`·`developer`·`tool` 거절 |
| `content` | 빈 값 불가. 문자열. `user` 500자, `assistant` 2,000자 이하(코드 포인트) |
| 전체 길이 | `content` 합 8,000자 이하. 넘으면 FE가 오래된 대화부터 뺀다 |

`assistant`의 상한이 큰 것은 서버의 답을 그대로 되돌려 보낼 수 있어야 하기 때문이다(`answer`도 2,000자에서 자른다). 이전 `assistant` 글은 클라이언트가 만든 값이므로 근거로 쓰지 않는다.

### 1.2 응답 200

예시의 가격·날짜는 지어낸 값이다.

```json
{
  "answer": "춘천 양파 1kg은 12월 7일에 2,300원이었어요. 11월 30일보다 300원 올랐어요. KAMIS 소매가 기준이에요.",
  "evidence": [
    {
      "itemId": 101, "itemName": "양파", "regionCode": "3211", "regionName": "춘천",
      "basis": "2026-12-07 관측과 2026-11-30 관측 비교(7일 전 이전의 가장 가까운 관측)",
      "observedAt": "2026-12-07", "priceType": "RETAIL", "source": "KAMIS", "priceTypeLabel": "KAMIS 소매가",
      "price": 2300, "unit": "1kg",
      "basePrice": 2000, "baseObservedAt": "2026-11-30", "change": 300
    }
  ],
  "links": [
    {"label": "춘천 양파 가격 차트 보기", "route": "/prices?region=3211&item=101"}
  ]
}
```

| 필드 | 뜻 |
| --- | --- |
| `answer` | 모델이 쓴 글(2,000자 이내). 모델이 답을 거절하거나 비우면 "답을 만들지 못했습니다. …" 고정 문구 |
| `evidence[].basis` | 비교 기준 설명 |
| `evidence[].observedAt` | 관측일. 관측이 없으면 `null` |
| `evidence[].price` | 원 단위 정수(표시 규칙은 가격 API와 같다). 값 없음(`MISSING` 등)·관측 없음이면 `null` |
| `evidence[].unit` | `1kg`, `10개` |
| `evidence[].priceType` | 가격 API와 같은 `RETAIL` |
| `evidence[].source` | 자료 출처. 가격 API의 `source` 선언과 같은 `KAMIS` 또는 `SYNTHETIC` |
| `evidence[].priceTypeLabel` | 사용자에게 보일 가격 종류: `KAMIS 소매가` 또는 `시험용 합성 자료(실제 가격 아님)` |
| `evidence[].basePrice`·`baseObservedAt` | 변화 조회의 비교 대상. 그 밖의 근거이거나 대상이 없으면 `null` |
| `evidence[].change` | `price − basePrice`(원, 부호 포함). 어느 한쪽이 `null`이면 `null` |

**FE는 `source`가 `SYNTHETIC`인 근거에 시험용 자료라는 표시를 해야 한다**(`priceTypeLabel`을 그대로 써도 된다). 실제 가격처럼 보여 주지 않는다. `answer`의 문장에 그 말이 있다고 가정하지 않는다.

nullable 필드는 생략하지 않는다. 가격과 무관한 질문처럼 도구를 쓰지 않은 답은 `evidence`·`links`가 빈 배열이다.

### 1.3 근거와 링크 규칙

- **`evidence`·`links`는 서버가 실행한 도구 결과로만 만든다.** 모델이 `answer`에 다른 숫자나 링크를 적어도 반영하지 않는다.
- 실패한 실행과 오류 결과(미지원 품목·지역, 가격 API 꺼짐 등)는 근거가 되지 않는다. 같은 근거는 한 번만 담는다.
- `compare_regions`의 근거는 **비교한 지역 전부**(최대 14, 비싼 순, 가격 없는 지역은 뒤)다.
- 링크는 **지역을 지정한 도구**(`get_latest_price`·`get_price_change`)가 쓴 품목·지역마다 하나(중복 제거)다. 그런 근거가 하나도 없이 `compare_regions`만 쓴 답은 품목마다 **최고가·최저가 지역 두 곳**이다(가격 있는 지역이 하나면 하나, 없으면 링크 없음).
- 링크 이름은 `"<지역> <품목> 가격 차트 보기"`, 경로는 FE 가격 화면의 `/prices?region=<regionCode>&item=<itemId>`다.
- `answer`의 문장은 검증하지 않는다. 숫자를 크게 보여 줄 때는 `evidence`의 값을 쓴다.

### 1.4 오류

| 코드 | HTTP | 경우 |
| --- | --- | --- |
| `INVALID_INPUT` | 400 | 1.1의 규칙 위반, 읽을 수 없는 본문 |
| `AUTH_*` | 401·503 | 기존 인증 규칙 |
| `AI_QUOTA_EXCEEDED` | 429 | 하루 한도(무료 30, 플러스 100, Asia/Seoul 날짜) 초과. 무료 한도를 넘는 호출을 유료분으로 시작하지 못한 경우도 같다([공통 모듈 §6](README.md#6-하루-한도)) |
| `AI_UNAVAILABLE` | 503 | 꺼짐·키 없음, 제공처 장애, 도구 반복 초과, 한도 저장소 장애 |
| `AI_TIMEOUT` | 504 | 응답 시간 초과, 질문당 시간 예산 초과 |

횟수를 돌려주는 조건은 [공통 모듈 §6](README.md#6-하루-한도)과 같다. 도구 반복이 있어 응답에 수 초 이상 걸릴 수 있다(스트리밍 없음). 시간 제한은 **호출당 20초, 질문당 최대 45초**다([공통 모듈의 시간 제한](README.md#시간-제한)). FE의 요청 제한은 45초보다 길게 둔다.

## 2. AI-3 `GET /api/v1/ai/usage`

```json
{"profiles": {
  "crop-coaching": {"available": false, "dailyLimit": 10, "remaining": 10},
  "price-chat": {"available": true, "dailyLimit": 30, "remaining": 29}
}}
```

- 설정한 용도 전부를 담는다. `remaining`은 로그인한 회원의 오늘 남은 횟수다. `dailyLimit`은 **회원 등급을 따른다**(무료 `price-chat` 30·`crop-coaching` 10, 플러스 100·30. 예시는 무료 회원). 구독이 끝나 한도가 줄었는데 이미 무료 한도를 넘게 쓴 날의 `remaining`은 0이다([구독 계약 1장](../subscription/subscription-contract.md#1-요금제와-혜택)).
- `available`은 전체 스위치·용도 스위치·키가 모두 있을 때 `true`다. 제공처가 지금 응답하는지는 확인하지 않는다.
- 한도 저장소(Redis)를 읽지 못하면 503 `AI_UNAVAILABLE`이다(인증도 Redis를 쓰므로 Redis 전체 장애면 인증의 503이 먼저다).
- `crop-coaching`의 `remaining`은 남은 사진 수다. [AI-2](crop-coaching-api.md)의 확인 단계는 횟수를 쓰지 않으며 0이어도 이미 받은 토큰으로 할 수 있다.

## 3. 도구

프롬프트 [`price-chat.v3.md`](../../src/main/resources/ai/prompts/price-chat.v3.md)와 함께 모델에 알려 준다. 가격은 I-0~I-3의 서비스(`PriceQueryService`)에서 읽으며 HTTP로 자신을 부르지 않는다. 회원 데이터는 쓰지 않는다. 도구 하나의 가격 조회는 한 읽기 트랜잭션(한 시점)이며(`get_price_change`·`compare_regions`는 서비스의 묶음 조회) 모델을 부르는 동안에는 트랜잭션이 없다. 품목·지역 이름을 해석하는 조회는 그 앞의 별도 트랜잭션이다.

프롬프트에는 지원 품목·지역 목록이 없다. 지원 여부는 도구 결과로만 정해진다. `price-chat.v1.md`·`price-chat.v2.md`는 이전 사용량 기록이 가리키는 내용으로 남긴다. v3는 가격 변화를 "이전 날짜·가격 → 최근 날짜·가격" 순서와 해요체로 말하게 한다([확인 기록](../verification/SCRUM-111-price-chat-prompt-v3-check.md)). 이것도 프롬프트 지시이며 서버는 `answer`를 검사하지 않는다(1.3).

| 도구 | 인자 | 결과 |
| --- | --- | --- |
| `get_latest_price` | `item`, `region` | 최신 관측의 상태·관측일·가격·단위 |
| `get_price_change` | `item`, `region`, `days`(1~30, 기본 7) | 최신 관측, 비교 대상, 증감액·증감률 |
| `compare_regions` | `item` | 지역별 최신 관측·순위·평균과의 차이, 평균, 최고·최저 지역, 관측일이 모두 같은지 |

**인자 해석:** 품목은 itemId, 품목명, 품종명, "품목명 품종명"(순서 무관: `양파`, `101`, `사과`, `후지`, `사과 후지`). 지역은 지역코드, 지역명, 지역명+"시"(`3211`, `춘천`, `춘천시`). 공백은 무시하고 그 밖의 별칭(예: "부사", "제주도")·부분 일치는 하지 않는다.

**상태:** `TRADED`, `MISSING`, `COLLECTION_FAILED`(저장된 값 그대로), `NO_OBSERVATION`(행 없음). 값이 없으면 다른 날짜의 값으로 채우지 않는다.

**변화의 비교 기준:** 최신 관측과, 그 **관측일에서 `days`일 전 날짜(포함) 이전의 가장 가까운 `TRADED` 관측**. 오늘이 아니라 최신 관측일에서 센다. 최신 관측에 값이 없으면 비교하지 않는다. 비교 대상은 기간을 읽지 않고 한 행만 조회하며, 4년보다 오래되면 쓰지 않는다. 수집이 끊긴 구간이 있으면 비교 대상이 `days`보다 훨씬 오래될 수 있으며 두 날짜를 모두 알려 준다. 증감 계산은 가격 API와 같다(표시 정수의 차이, 증감률 소수 첫째 자리).

**지역 비교의 계산:** 가격이 있는 지역만으로 평균(표시 정수의 산술 평균, HALF_UP)·순위(비싼 순, 같은 값은 같은 순위)·최고·최저를 낸다. 관측일이 다른 지역도 함께 계산하며 날짜를 각각 준다.

**오류 결과**(`{"error", "message", …}`, 모델이 설명한다):

| `error` | 경우 | 추가 필드 |
| --- | --- | --- |
| `UNSUPPORTED_ITEM`·`AMBIGUOUS_ITEM` | 지원하지 않거나 여러 품목에 맞음 | `supportedItems` |
| `UNSUPPORTED_REGION`·`AMBIGUOUS_REGION` | 지원하지 않거나 여러 지역에 맞음 | `supportedRegions` |
| `ITEM_NOT_AVAILABLE_IN_REGION` | 제공 목록에 없는 조합. `compare_regions`는 제공하는 지역이 하나도 없을 때 | |
| `INVALID_DAYS` | `days`가 1~30의 정수가 아님 | |
| `PRICE_API_UNAVAILABLE` | `app.price.read-api.enabled`가 꺼짐 | |

가격 조회 API가 꺼져 있어도 앱은 뜨고 도구는 등록된다. 가격 자료의 출처 선언이 `synthetic`이면 도구 결과와 `evidence`가 "KAMIS 소매가" 대신 "시험용 합성 자료"라고 알린다. 출처는 읽은 행이 아니라 가격 API의 설정 선언이다.

## 4. 한계

- 모델의 문장이 도구 결과와 다를 수 있다. 서버는 `answer`를 검사하지 않는다.
- 예측·판매 권유 금지는 프롬프트 지시이며 서버가 강제하지 않는다.
- 실제 모델이 프롬프트와 세 도구로 한국어 질문에 답하는 것은 지어낸 가격으로 한 [v2·v3 비교](../verification/SCRUM-111-price-chat-prompt-v3-check.md)(질문마다 표본 2개)와 운영 확인으로만 확인했다. 운영 확인은 2026-12-09 오전 1회(`get_latest_price`, 답의 가격·관측일이 홈 화면 값과 일치, 그때 프롬프트는 `price-chat.v2`)와 오후 가격 변화 질문 1회(`price-chat.v3`)다. 자동 테스트는 가짜 GMS를 쓴다.
- `compare_regions` 한 번에 지역마다 조회를 반복한다(14곳). 지역·품목이 크게 늘면 묶음 조회가 필요하다.

## 5. 기획 초안에 더한 것

2026-12-08 작업 중 조정자가 정한 것:

- `evidence`에 `price`·`unit`과 변화 조회의 `basePrice`·`baseObservedAt`·`change`를 더했다. 시안의 가격 박스를 FE가 모델 문장에서 읽지 않게 하기 위함이다. `regionCode`·`regionName`·`itemName`은 초안의 `region`을 나눠 적은 것이다(작업 지시).
- 링크 개수 규칙(1.3)과, 서로 구분되는 링크 이름.

AI-3의 응답은 초안의 `{remaining:{…}}`가 아니라 2장의 `{profiles:{…}}`다(작업 지시).
