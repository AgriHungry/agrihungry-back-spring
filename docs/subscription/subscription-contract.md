# 유료 구독(agrimate 플러스) API 계약 — SCRUM-129

> **상태:** 설정 기본값은 **꺼짐**이다. 실제 결제 계약이 없어 토스페이먼츠 **테스트 키(`test_`)만 받으며** 실제로 청구되지 않는다. 운영(`prod` 프로필)에서 켤 때는 `gateway=toss`만 허용한다(가짜 결제사는 거부). 토스 서버 쪽 왕복은 2026-12-11에 테스트 키로 직접 호출해 확인했고([6장](#6-토스-응답과-분류)), 구현과 토스 테스트 환경의 통합 확인은 2026-12-14에 했다([6.3](#63-통합-확인), 그 뒤의 변경은 포함하지 않는다). 자동 테스트는 토스를 호출하지 않는다(로컬 가짜 HTTP 서버). 결제 실패 안내 메일은 실제 메일 공급자로 보내 보지 않았다(로컬 TLS 수신기 테스트만).

운영 테스트 키로 구독 시작·해지 예약·해지 취소·환불·재구독·카드 변경·구독 중 탈퇴를 확인했다. 갱신 거절·유예·재시도·만료는 로컬 가짜 결제사로 검증했다. 운영 월 갱신과 실제 메일 수신은 미확인이다. [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)

- 코드: `com.agrihungry.subscription`. AI 한도는 [공통 AI 모듈](../ai/README.md)의 `AiDailyLimits`를 구독 쪽이 구현한다.
- 요금제 안내(`/plan`)만 공개이고 나머지는 회원 전용이다(비회원 401 `AUTH_UNAUTHORIZED`). 회원 전용 응답은 `Cache-Control: private, no-store`다. 오류는 ProblemDetail + `code`.
- 시각은 오프셋을 붙인 ISO-8601(`+09:00`)이다. 값이 없는 필드는 생략하지 않고 `null`이다.

## 1. 요금제와 혜택

| 항목 | 무료 | agrimate 플러스 |
| --- | --- | --- |
| 월 요금 | 0원 | 990원 |
| 시세 질문(`price-chat`) 하루 | 30 | 100 |
| 사진 코칭(`crop-coaching`) 하루 | 10 | 30 |

- 무료 한도는 `app.ai.profiles.<용도>.daily-limit`, 플러스 한도는 `app.subscription.plan.daily-limits`다.
- **PLUS 판정:** 상태가 `ACTIVE`·`PAST_DUE`이고 지금이 `benefitUntil` 전일 때만이다. 그 밖은 FREE다.
- 하루 중간에 구독해도 이미 쓴 횟수는 그대로다. 구독이 끝나면 한도가 무료로 돌아가며, 이미 무료 한도를 넘게 쓴 날의 `remaining`은 0이다(음수 아님).
- AI 사용량 `GET /api/v1/ai/usage`의 모양은 그대로이고 `dailyLimit`·`remaining`이 회원 등급을 따른다.
- 내 정보 `GET /api/v1/members/me`(과 수정 응답)에 `"tier": "FREE" | "PLUS"`가 더해졌다. 공개 프로필에는 없다.

## 2. API

| 메서드·경로 | 인증 | 본문 | 성공 |
| --- | --- | --- | --- |
| `GET /api/v1/subscription/plan` | 없음 | | 200 요금제 |
| `GET /api/v1/subscription` | 회원 | | 200 내 구독 |
| `POST /api/v1/subscription/billing-auth` | 회원 | 없음 | 200 `customerKey` |
| `POST /api/v1/subscription` | 회원 | 시작 요청 | 201 `ACTIVE`, 202 `PENDING` |
| `POST /api/v1/subscription/cancel` | 회원 | 없음 | 200 내 구독 |
| `POST /api/v1/subscription/resume` | 회원 | 없음 | 200 내 구독 |
| `POST /api/v1/subscription/refund` | 회원 | 없음 | 200 `EXPIRED`, 202 `REFUNDING` |
| `PUT /api/v1/subscription/payment-method` | 회원 | `{"authKey": "…"}` | 200 내 구독 |
| `GET /api/v1/subscription/payments` | 회원 | | 200 결제 내역 |

**요청 제한:** 시작(`POST /api/v1/subscription`)과 카드 변경(`PUT /payment-method`)은 **회원별로 합쳐 10분에 10번**까지다. 넘으면 결제사를 부르거나 무엇을 저장하기 전에 429 `TOO_MANY_REQUESTS`(`Retry-After` 초)다. 결과와 관계없이 서비스에 닿은 요청을 모두 센다(약관 불일치·409·404 포함, 입력 검증 400 제외). 10분 단위의 고정 창이며 `Retry-After`는 지금 창이 끝날 때까지다. 제한 저장소(Redis)를 쓸 수 없으면 인증의 요청 제한과 같이 통과시키지 않고 503 `AUTH_STATE_UNAVAILABLE`이다.

경로 끝에 `/`를 붙이지 않는다. 구독이 꺼져 있으면 위 경로는 인증·본문과 무관하게 모두 503 `SUBSCRIPTION_UNAVAILABLE`이다. 예상된 응답이므로 ERROR 로그를 남기지 않는다.

### 2.1 요금제

```json
{
  "code": "plus-monthly",
  "name": "agrimate 플러스",
  "amount": 990,
  "currency": "KRW",
  "interval": "P1M",
  "freeDailyLimits": {"crop-coaching": 10, "price-chat": 30},
  "plusDailyLimits": {"crop-coaching": 30, "price-chat": 100},
  "refundWindow": "P7D",
  "termsVersion": "plus-2026-12-11",
  "testPayment": true
}
```

`testPayment`가 `true`면 FE는 실제로 청구되지 않는 시험 결제라고 보여 준다. 이 구현에서는 항상 `true`다. 약관 본문은 이 API에 없다. `amount`는 설정 가격(`plan.amount`)이며 새 구독의 첫 결제에 쓴다. 기존 구독의 갱신 금액은 다를 수 있다([4.1](#41-상태-전이)).

### 2.2 카드 등록과 시작

1. `POST /billing-auth` → `{"customerKey": "agm_3f0c…"}`. 회원마다 하나이며 다시 불러도 같다.
2. FE가 이 `customerKey`로 토스 카드 등록창(자동결제)을 연다. 성공 주소로 `authKey`가 돌아온다. 가짜 결제사에서는 등록창 없이 [5장](#5-가짜-결제사)의 값을 `authKey`로 쓴다.
3. `POST /api/v1/subscription`

```json
{"authKey": "…", "termsVersion": "plus-2026-12-11"}
```

`termsVersion`은 회원이 동의한 `plan.termsVersion`이다. 시작 요청 한 번이 동의 기록 한 건이다. 서버는 동의 → 빌링키 발급 → 첫 결제 순서로 처리한다. 최악의 경우 카드 등록(15초)과 첫 결제(65초)를 차례로 기다리므로 FE의 요청 제한 시간을 100초로 둔다.

| 결과 | 응답 |
| --- | --- |
| 결제 성공 | 201, `status=ACTIVE`. 기간은 승인 시각부터 한 달 |
| 카드 등록 거절, 결제 거절 | 400 `SUBSCRIPTION_PAYMENT_DECLINED`. 구독은 생기지 않고 빌링키는 삭제 필요 표시(주기 처리가 지운다) |
| 결제사 설정 문제(키·계약·요청 형식)나 모르는 거절 코드 | 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE`. 청구되지 않았다 |
| 카드 등록 결과를 받지 못함 | 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE`. 청구되지 않았다. 카드 등록부터 다시 한다 |
| 결제 결과를 받지 못함 | 202, `status=PENDING`, `tier=FREE`. **다시 결제를 시도하게 하지 않는다**("결제를 확인하고 있습니다") |
| 살아 있는 구독이나 `PENDING`이 있음 | 409 `SUBSCRIPTION_ALREADY_EXISTS`. 단 해지 예약한 기간이 이미 지난 구독은 그 자리에서 끝내고 새로 시작한다 |
| 10분 안에 시작·카드 변경이 10번을 넘음 | 429 `TOO_MANY_REQUESTS`([2장](#2-api)). 아무것도 남기지 않는다 |

실패 응답을 받은 뒤 `authKey`는 다시 쓸 수 없다(일회성). 카드 등록부터 다시 한다.

### 2.3 내 구독

```json
{
  "tier": "PLUS",
  "status": "ACTIVE",
  "cancelScheduled": false,
  "currentPeriodStart": "2026-12-11T10:00:00+09:00",
  "currentPeriodEnd": "2027-01-11T10:00:00+09:00",
  "benefitUntil": "2027-01-11T10:00:00+09:00",
  "nextBillingAt": "2027-01-11T10:00:00+09:00",
  "nextBillingAmount": 990,
  "card": {"issuerCode": "11", "last4": "789*"},
  "refund": {"available": true, "deadline": "2026-12-18T10:00:00+09:00", "reason": null}
}
```

구독한 적이 없으면(첫 결제에 실패한 시도만 있어도):

```json
{
  "tier": "FREE", "status": "NONE", "cancelScheduled": false,
  "currentPeriodStart": null, "currentPeriodEnd": null, "benefitUntil": null, "nextBillingAt": null, "nextBillingAmount": null,
  "card": null,
  "refund": {"available": false, "deadline": null, "reason": "NO_PAYMENT"}
}
```

| 필드 | 뜻 |
| --- | --- |
| `status` | `NONE`, `PENDING`, `ACTIVE`, `PAST_DUE`, `REFUNDING`, `EXPIRED` |
| `nextBillingAmount` | 다음 결제에 청구할 금액(원, 정수). 그 구독에서 마지막으로 승인된 금액([4.1](#41-상태-전이))이며 `/plan`의 `amount`와 다를 수 있다. `nextBillingAt`이 `null`이면(해지 예약·`PENDING`·`EXPIRED`·`NONE`) `null` |
| `card.issuerCode` | 토스 카드 발급사 코드(두 자리 문자열). FE가 이름으로 바꾼다 |
| `card.last4` | 토스가 가려 보낸 번호의 끝 4글자 그대로. 끝자리도 가려진다(예 `789*`) |
| `card` | `EXPIRED`·`NONE`이면 `null` |
| `card.issuerCode`·`card.last4` | `card`가 객체여도 각각 `null`일 수 있다(결제사 응답에 카드 정보가 없으면 `null`로 저장한다) |
| `refund.reason` | 불가 사유: `NO_PAYMENT`, `PERIOD_EXPIRED`, `PAID_USAGE`, `NOT_ACTIVE`. 가능하면 `null` |
| `refund.deadline` | 환불 기한(이 시각 포함). `ACTIVE`가 아니면 `null` |

하루 한도는 이 응답에 없다. `/plan`이나 `/api/v1/ai/usage`를 쓴다.

`PAST_DUE`면 `benefitUntil`은 유예 끝, `nextBillingAt`은 다음 재시도 시각이고 `currentPeriodEnd`는 내지 못한 기간의 시작 그대로다. FE는 이 상태로 결제 실패를 안내하고, 서버는 결제 실패 안내 메일을 보낸다([4.1.2](#412-결제-실패-안내-메일)). 앱 내 알림은 보내지 않는다.

**주의:** 상태는 주기 처리(기본 1분 간격)가 바꾸므로 기간이 지난 직후에는 `ACTIVE`로 보일 수 있다. 혜택 여부는 `tier`(또는 `benefitUntil`)로 판단한다. 기간 끝과 갱신 결제 사이에는 잠깐 `FREE`다.

### 2.4 해지와 해지 취소

- `cancel`: `ACTIVE`를 해지 예약한다(`cancelScheduled=true`, `nextBillingAt=null`). 낸 기간 끝까지 PLUS다. 이미 예약이면 그대로 200. 기간이 끝나면 `EXPIRED`다.
- `cancel`(`PAST_DUE`): 재시도를 멈추고 즉시 `EXPIRED`(유예 혜택도 끝난다). `resume`은 409다.
- `resume`: 기간 끝 전에 예약을 되돌린다. 예약이 없으면 그대로 200. 기간이 지났으면 409 `SUBSCRIPTION_STATE_CONFLICT`.
- 살아 있는 구독이 없으면 404 `SUBSCRIPTION_NOT_FOUND`, `PENDING`·`REFUNDING`이면 409 `SUBSCRIPTION_STATE_CONFLICT`.
- **갱신 결제가 진행 중(결과 확인 전)일 때 해지하면** 그 결제가 나중에 승인으로 확정돼도 연장하지 않는다. 전액 취소(자동 환불)해 돌려주고 구독은 원래 기간 끝 기준으로 `EXPIRED(CANCELED)`가 된다.

### 2.5 카드 변경

`PUT /payment-method` `{"authKey": "…"}`. `billing-auth`의 `customerKey`로 연 카드 등록창의 `authKey`를 보낸다. 새 빌링키를 발급해 결제 수단을 바꾸고 옛 빌링키에 삭제 필요 표시를 한다. **그 자리에서 결제하지 않는다.** `PAST_DUE`면 예정된 다음 재시도 때 새 카드로 결제한다.

| 결과 | 응답 |
| --- | --- |
| 성공(`ACTIVE`·`PAST_DUE`) | 200 내 구독 |
| 살아 있는 구독 없음(`EXPIRED`만 있는 회원 포함) | 404 `SUBSCRIPTION_NOT_FOUND` |
| `PENDING`·`REFUNDING` | 409 `SUBSCRIPTION_STATE_CONFLICT` |
| 발급 거절 | 400 `SUBSCRIPTION_PAYMENT_DECLINED`(기존 카드 유지) |
| 발급 결과 불명·설정 문제 | 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE`(기존 카드 유지) |
| 10분 안에 시작·카드 변경이 10번을 넘음 | 429 `TOO_MANY_REQUESTS`([2장](#2-api), 기존 카드 유지) |

### 2.6 결제 내역

`GET /payments` — 회원의 모든 구독의 결제를 최신순(요청 시각)으로 최대 24건.

```json
{"payments": [{"sequence": 2, "amount": 990, "status": "SUCCEEDED",
  "requestedAt": "2027-01-11T10:00:00+09:00", "approvedAt": "2027-01-11T10:00:01+09:00", "refundedAt": null}]}
```

- `sequence`는 그 구독의 회차(첫 결제 1)다. 재시도는 같은 회차로 여러 줄이 나오고, 다시 구독하면 1부터다.
- `status`: `SUCCEEDED`, `FAILED`, `REFUNDED`, `PROCESSING`(결과 확인 중).
- 결제 키·주문 번호·실패 코드는 주지 않는다.
- 회원 탓이 아닌 실패 시도(가맹점 쪽 문제·모르는 코드·원인 모름, [4.1.1](#411-주기-처리))는 내지 않는다. 청구된 적이 없다.

## 3. 환불 규칙

가장 최근 성공 결제를 **전액** 환불한다. 조건:

1. 승인 시각부터 **168시간 이내**(그 시각 포함).
2. **유료분을 쓰지 않았다.** 그날 사용 횟수가 무료 한도를 넘는 AI 호출(질문 31번째부터, 사진 11번째부터)이 횟수를 돌려받지 않고 끝나면 그때의 가장 최근 성공 결제에 "유료분을 마지막으로 쓴 시각"이 남는다. 모델 일시 장애로 횟수를 돌려받은 호출과 횟수를 쓰지 않는 확인 단계는 세지 않는다.
   - **갱신 승인 때 옮겨 적기:** 유예 중의 사용은 직전 회차의 결제에 남는다. 갱신이 승인되면 새 기간의 시작 시각 이후에 쓴 기록이 직전 결제에 있을 때 새 결제로 옮긴다. 직전 결제에 진행 중 표시가 아직 남아 있으면(드문 경합) 새 결제를 사용한 것으로 적는다. 승인 시각부터 다시 잡힌 기간([4.1](#41-상태-전이)의 늦은 승인)에는 그 전의 사용을 옮기지 않는다.

**진행 중인 유료분 호출:** 무료 한도를 넘는 호출은 실행 전에 "진행 중" 표시를 남긴다(대화 전체 시간 예산 + 2분, 기본 2분 45초). 표시가 남아 있는 동안은 `PAID_USAGE`로 거절한다. 그 호출이 일시 장애로 끝나도 **약 3분 동안은 환불이 거절**되고, 그 뒤에 다시 요청하면 된다. 환불이 먼저 시작됐다면 그 호출은 실행하지 않고 429 `AI_QUOTA_EXCEEDED`다.

처리: `REFUNDING`(혜택 없음) → 결제사 전액 취소 →

| 결과 | 상태 | 응답 |
| --- | --- | --- |
| 성공 | 결제 `REFUNDED`, 구독 `EXPIRED`, 빌링키 삭제 필요 표시 | 200 내 구독 |
| 확정 거절 | `ACTIVE`로 되돌림 | 409 `SUBSCRIPTION_REFUND_DECLINED` |
| 결과 불명 | `REFUNDING` 유지(주기 처리가 확인) | 202 내 구독 |
| 설정 문제 | `ACTIVE`로 되돌림 | 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |

갱신 결제도 승인 뒤 168시간 이내면 같은 규칙으로 환불한다(환불하면 구독이 끝난다).

## 4. 상태와 오류

### 4.1 상태 전이

```
(없음) ─시작─▶ PENDING ─결제 성공─▶ ACTIVE ─환불 요청─▶ REFUNDING ─성공─▶ EXPIRED(REFUNDED)
                  │                  │  ▲                   │
                  │                  │  └──거절·미적용──────┘
                  └─거절·발급 실패·중단─▶ FAILED

ACTIVE ─갱신 성공─▶ ACTIVE(다음 기간)
ACTIVE ─갱신 거절─▶ PAST_DUE ─재시도 성공─▶ ACTIVE
                       │  └─재시도 거절(마지막 아님)─▶ PAST_DUE
                       ├─마지막 재시도 거절─▶ EXPIRED(PAYMENT_FAILED)
                       └─해지─▶ EXPIRED(CANCELED)
ACTIVE(해지 예약) ─기간 끝─▶ EXPIRED(CANCELED)
PENDING·ACTIVE·PAST_DUE·REFUNDING ─회원 탈퇴─▶ EXPIRED(WITHDRAWN)
```

- 해지 예약은 상태가 아니라 `ACTIVE`의 `cancelScheduled`다.
- 살아 있는 구독(`PENDING`·`ACTIVE`·`PAST_DUE`·`REFUNDING`)은 회원당 하나다(DB 제약). `FAILED`·`EXPIRED` 뒤에는 다시 구독할 수 있다.
- 결제 상태: `REQUESTED` → `SUCCEEDED` | `FAILED` | `UNKNOWN`, `SUCCEEDED` → `REFUNDED`. 원인 모름으로 닫은 `FAILED`는 뒤늦게 결제사에 결과가 있으면 `UNKNOWN`으로 다시 연다.
- **기간:** n번째 기간의 끝은 첫 기간 시작의 n개월 뒤(없는 날은 말일)다. 1월 31일 시작은 2월 28일, 3월 31일로 이어진다. 갱신의 새 기간은 직전 기간 끝에서 시작한다(아래의 늦은 승인 제외).
- **늦은 승인:** 쓰지 못한 날은 청구하지 않는다. 아래 둘 중 하나면 새 기간을 **승인 시각부터 한 달**로 잡고 기준일이 그날로 바뀌며, 이후 갱신은 그 기준을 따른다. (1) **혜택이 끊긴 시간**(직전 기간 끝부터 혜택이 다시 이어진 시각까지. `PAST_DUE`면 처음 거절된 시각 `past_due_since`, `ACTIVE`면 결제사의 승인 시각 `approvedAt`)이 **1시간(`renewal.late-start-after`)을 넘는다**. (2) 승인 시각이 혜택이 끝난 시각(`benefitUntil`: `ACTIVE`는 기간 끝, `PAST_DUE`는 유예 끝)보다 1시간 넘게 늦다. 회원 탓이 아닌 실패·결과 불명으로 결제가 밀렸거나 주기 처리가 멈춘 경우가 여기에 든다. 주기 처리가 오래 멈춘 뒤 처음 거절돼 `PAST_DUE`가 된 구독도 유예 혜택은 새로 주되(카드를 고칠 시간) 재시도가 승인되면 승인 시각부터 잡는다. 정확히 1시간까지와, 기간 끝에 거절된 뒤 유예 안의 재시도 승인은 직전 기간 끝에서 시작한다. 회차(`sequence`)는 건너뛰지 않고 1씩 늘어난다. 한 구독은 한 실행에서 한 번만 승인한다.
- **갱신 실패(카드 거절):** 첫 실패 시각 + 3일까지 혜택을 유지하고, 첫 실패 + 1일과 + 3일에 다시 결제한다. 두 번째 재시도도 거절되면 끝난다.
- **갱신 금액:** 갱신·재시도 결제의 금액은 그 구독에서 마지막으로 승인돼 남아 있는 결제(`SUCCEEDED`)의 금액이다. 설정 가격(`plan.amount`)을 바꿔도 다시 동의하지 않은 기존 구독에는 적용하지 않는다. 승인된 결제가 없으면 설정값이다.
- **회원 탓이 아닌 실패**(키·계약·요청 형식, 모르는 코드)로 갱신하지 못하면 상태·유예·재시도 횟수를 바꾸지 않는다. 그 회차에서 처음 실패한 뒤 24시간 동안은 1시간 간격, 그 뒤는 하루 간격으로 시도하며 매번 ERROR를 남긴다. 횟수 상한은 없다.
- 회원 탈퇴는 구독과 혜택을 즉시 끝낸다. 빌링키는 삭제 필요 표시만 남기고 주기 처리가 지운다. 이미 승인된 결제는 **자동 환불하지 않는다.** 다만 결과를 모르던 결제가 끝난 구독에 승인된 것으로 확인되면 전액 취소한다.

### 4.1.1 주기 처리

구독이 켜진 서비스 인스턴스에서 한 번 실행할 때 차례로 처리한다. 행마다 `FOR UPDATE SKIP LOCKED`로 잠가 임대(`lease_until`)를 적고 커밋한 뒤, 트랜잭션 밖에서 결제사를 부르고 결과를 적는다. 임대 동안에는 다시 가져가지 않는다.

| 대상 | 처리 |
| --- | --- |
| 해지 예약이고 기간 끝이 지난 `ACTIVE`(결과를 모르는 결제가 없을 때) | `EXPIRED(CANCELED)` |
| 결제 행이 없는 5분 지난 `PENDING` | `FAILED`, 저장된 빌링키 삭제 필요 표시 |
| 5분 지난 `REQUESTED`·`UNKNOWN` 결제 | 주문 번호 조회(아래 표) |
| 환불을 요청한 지 5분 지난 `SUCCEEDED` 결제(회원의 환불) | 조회. `CANCELED`: 환불 완료 · `DONE`: 환불 요청을 지우고 `REFUNDING`이면 `ACTIVE`로 · 그 밖: 다음에 |
| `next_billing_at`이 지난 `ACTIVE`·`PAST_DUE`(결과를 모르는 결제가 없을 때) | 원인 모름으로 닫은 이전 시도를 다시 조회한 뒤 새 주문 번호로 승인 |
| 삭제 필요 표시가 있는 빌링키 | 삭제(아래) |
| 보낼 때가 된 결제 실패 안내(마지막 단계, 결제사 장애와 무관) | 메일 발송([4.1.2](#412-결제-실패-안내-메일)) |

결과를 모르는 결제의 조회 결과:

| 조회 | 처리 |
| --- | --- |
| `DONE` | 승인 반영. 끝났거나 해지 예약한 구독이면 전액 취소(자동 환불). **구독이 `REFUNDING`이면 반영하지 않고 기다린다**(앞 결제의 환불 결과가 정해진 뒤 다시 본다. 하루가 지나면 ERROR) |
| `CANCELED` | 환불 완료 |
| `ABORTED`·`EXPIRED` | `failure.code`를 [6장](#6-토스-응답과-분류)의 갈래로 나눈다. 카드 거절·못 쓰는 결제 수단은 거절 처리, 그 밖은 회원 탓이 아닌 실패, 코드가 없거나 결과 불명 코드면 원인 모름. `paymentKey`가 있어도 결과 불명으로 두지 않는다 |
| 404 `NOT_FOUND_PAYMENT` | 원인 모름 |
| 그 밖의 상태, 조회 실패 | 그대로 두고 다음에 |

- **원인 모름**(청구 안 됨): 카드 거절로 세지 않고 `PAST_DUE`로 보내지 않는다. 다음 실행에서 새 주문 번호로 다시 시도한다. 같은 회차에서 3번 이어지면 회원 탓이 아닌 실패의 간격(24시간까지 1시간, 그 뒤 하루)을 따르고 ERROR를 남긴다. 첫 결제면 구독은 `FAILED`다(다시 청구하지 않는다).
- **재조회:** 같은 회차에 새 승인을 보내기 전에, 원인 모름으로 닫은 시도를 모두 다시 조회한다. 뒤늦게 `DONE`이면 그것을 승인으로 반영하고 새 승인을 보내지 않는다. 확인하지 못해도 보내지 않는다.
- **같은 주문의 승인은 다시 보내지 않는다.**
- **자동 환불**(끝났거나 해지한 구독에 승인된 결제): 환불 요청을 적고 취소를 보낸다. 보내기 전에 멈췄거나 결과를 모르거나 거절됐으면, 임대(3분)가 끝난 뒤의 실행이 조회해 `CANCELED`면 완료, `DONE`이면 **취소를 다시 보낸다**(전액 취소는 두 번 환불되지 않는다). 횟수는 응답을 받은 뒤에 **거절과 장애가 아닌 결과 불명만** 세고, 세었으면 다음 시도는 새 멱등키(`autorefund-<주문 번호>-<n>`)다. **장애**(시간 초과·연결 실패·5xx·408·429)와 보내기 전후의 중단은 세지 않고 같은 멱등키로 다시 보낸다. 5번을 센 뒤에는 결제를 `SUCCEEDED`로 두고 ERROR(`수동 환불 필요(refund manually)`)를 남기고 멈춘다. 장애만 이어지면 상한 없이 계속한다. 회원이 요청한 환불(`REFUNDING`)은 다시 보내지 않는다.
- **빌링키 삭제:** 200·`ALREADY_REMOVED_BILLING_KEY`·`INVALID_BILL_KEY_REQUEST`·`NOT_FOUND_BILLING`은 결제사에 키가 없는 것이므로 암호문을 지운다(뒤의 둘은 WARN). **장애**(시간 초과·연결 실패·5xx·408·429)는 횟수를 세지 않고 상한 없이 다시 한다. 그 밖의 모든 실패(거절·설정 문제, 장애가 아닌 결과 불명, 복호화 실패 포함)는 시도 횟수를 세고 5번 뒤에는 ERROR(`billing key deletion gave up`)를 남기고 멈춘다.
- **저장하지 못한 새 빌링키(구독 시작·카드 변경 공통):** 요청 처리가 바로 지운다. 성공이 아니면 ERROR(`new billing key not deleted`)를 남기고 삭제 필요 표시를 해 위 규칙으로 다시 지운다. 표시도 남기지 못하면 ERROR(`new billing key deletion not scheduled`)를 남기며 사람이 지워야 한다. 회원이 받는 응답은 삭제 결과와 무관하다.
- **한 실행의 제한:** 시작한 지 2분이 지나면 새 행을 가져가지 않는다. 결제사 호출이 시간 초과·연결 실패·5xx·408·429로 끝나면 그 실행의 남은 결제사 호출을 하지 않는다. 승인은 한 실행에 5건까지다.
- 하루(`scheduler.alert-after`)가 지나도 맞추지 못한 행은 계속 보며, 보는 실행마다 ERROR(`subscription result still unresolved`)를 남긴다. 빌링키 삭제(`delete_requested_at` 기준)와 자동 환불(`refund_requested_at` 기준)도 같다. 결제 조회부터 실패하는 자동 환불은 결제 요청 시각 기준의 ERROR다.

### 4.1.2 결제 실패 안내 메일

회원 탓인 갱신 결제 실패(카드 거절)를 메일로 알린다. 앱 내 알림은 보내지 않는다.

| 때 | 안내(`kind`) | 내용 |
| --- | --- | --- |
| 갱신 결제가 처음 거절돼 `ACTIVE` → `PAST_DUE` | `PAYMENT_FAILED` | 갱신 금액([4.1](#41-상태-전이)), 카드 끝자리(결제사가 가린 값), 다시 결제하는 때(`nextBillingAt`), 이용할 수 있는 기간(`benefitUntil`), 카드를 바꾸라는 안내, 구독 관리 링크 |
| 마지막 재시도까지 거절돼 `EXPIRED(PAYMENT_FAILED)` | `ENDED_PAYMENT_FAILED` | 구독이 끝났고 무료 한도가 적용된다는 것, 카드의 자동 결제 정보를 지운다는 것, 다시 시작하는 방법, 구독 관리 링크 |

- **보내지 않는 경우:** 중간 재시도의 거절, 회원 탓이 아닌 실패·원인 모름(상태가 바뀌지 않는다), 첫 결제 실패(화면에서 바로 안내한다), 해지 예약 중 거절돼 끝난 `EXPIRED(CANCELED)`.
- **기록과 발송:** 상태를 바꾸는 트랜잭션이 `subscription_notice` 행을 남긴다(같은 구독·회차·종류는 하나). 주기 처리가 마지막 단계에서 행을 가져가(`SKIP LOCKED`, 임대) 트랜잭션 밖에서 보내고 결과를 적는다.
- **보내기 직전 확인:** 지금 값으로 다시 판단하고, 문구의 시각·카드도 보낼 때의 값이다. `PAYMENT_FAILED`는 아직 `PAST_DUE`일 때, `ENDED_PAYMENT_FAILED`는 아직 `EXPIRED(PAYMENT_FAILED)`이고 다시 구독하지 않았을 때만 보낸다. 아니면 `SKIPPED`(`STATE_CHANGED`)다. 탈퇴했거나 메일 주소가 없으면 `MEMBER_INACTIVE`, 메일 발송이 꺼져 있으면 `MAIL_OFF`, 만든 지 하루(`notice.max-age`)가 지났으면 `STALE`이다.
- **발송 결과:** 메일 서버가 받으면 `SENT`(`ACCEPTED`). 전달되지 않은 것이 확실하면(연결·인증 실패, 4xx·5xx 거절) 10분 뒤 다시 보내고, 5번째에도 그러면 `FAILED`(`NOT_DELIVERED`)와 ERROR(`subscription notice gave up`)로 멈춘다. 받았는지 모르면(보내는 중 끊김·시간 초과) 두 번 보내지 않으려고 `SENT`(`OUTCOME_UNKNOWN`)로 닫는다. 한 실행에서 메일 서버 문제가 생기면 그 실행에서는 더 보내지 않는다.
- **발송 수단:** 비밀번호 재설정 메일의 SMTP 설정(`app.password-reset.mail.*`, 환경 변수 `PASSWORD_RESET_MAIL_*`)과 발신 주소를 같이 쓴다. 제목 머리는 기존 메일과 같은 `[agrimate] `다(코드 `SubscriptionNotices.SUBJECT_PREFIX`).
- **비밀 값:** 메일에는 카드 번호·빌링키·주문 번호를 넣지 않는다. 로그에는 안내 ID와 결과만 남기고 메일 주소는 남기지 않는다.

### 4.2 오류 코드

| `code` | HTTP | 언제 |
| --- | --- | --- |
| `SUBSCRIPTION_UNAVAILABLE` | 503 | 구독 기능이 꺼짐 |
| `SUBSCRIPTION_TERMS_VERSION_MISMATCH` | 400 | 약관 버전이 현재 값과 다름 |
| `SUBSCRIPTION_PAYMENT_DECLINED` | 400 | 카드 등록·첫 결제 거절(청구 안 됨) |
| `SUBSCRIPTION_PAYMENT_UNAVAILABLE` | 503 | 카드 등록 결과를 받지 못함, 또는 결제사 설정 문제(청구·환불 안 됨) |
| `SUBSCRIPTION_ALREADY_EXISTS` | 409 | 살아 있는 구독이 이미 있음 |
| `SUBSCRIPTION_NOT_FOUND` | 404 | 해지·해지 취소·환불·카드 변경할 살아 있는 구독(결제)이 없음 |
| `SUBSCRIPTION_STATE_CONFLICT` | 409 | 지금 상태에서 할 수 없음 |
| `SUBSCRIPTION_REFUND_PERIOD_EXPIRED` | 409 | 환불 기간 지남 |
| `SUBSCRIPTION_REFUND_PAID_USAGE` | 409 | 유료분 사용(또는 사용 중) |
| `SUBSCRIPTION_REFUND_DECLINED` | 409 | 결제사가 환불 거절 |

공통: 입력 누락·길이 초과 400 `INVALID_INPUT`, 비회원·탈퇴 회원 401 `AUTH_UNAUTHORIZED`. 시작·카드 변경은 429 `TOO_MANY_REQUESTS`, 503 `AUTH_STATE_UNAVAILABLE`([2장](#2-api))도 있다.

## 5. 가짜 결제사

`app.subscription.gateway=fake`(기본). 외부로 나가지 않는다. 시작(또는 카드 변경) 요청의 `authKey` **접두어**로 결과를 고른다. 카드는 항상 `{"issuerCode": "11", "last4": "789*"}`다.

| `authKey` 접두어 | 결과 |
| --- | --- |
| `fake-ok`(그 밖의 모든 값) | 시작·갱신·환불 모두 성공 |
| `fake-issue-decline` | 카드 등록 거절 → 400 `SUBSCRIPTION_PAYMENT_DECLINED` |
| `fake-issue-unknown` | 카드 등록 결과 불명 → 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |
| `fake-pay-decline` | 결제 거절 → 400 `SUBSCRIPTION_PAYMENT_DECLINED` |
| `fake-pay-unknown` | 결제 결과 불명 → 202 `PENDING`. 조회에 주문이 없어 5분 뒤 `FAILED` |
| `fake-refund-decline` | 시작 성공, 환불하면 409 `SUBSCRIPTION_REFUND_DECLINED` |
| `fake-refund-unknown` | 시작 성공, 환불하면 202 `REFUNDING`. 조회가 `DONE`이라 5분 뒤 `ACTIVE`로 |
| `fake-delete-fail` | 빌링키 삭제만 결과 불명(삭제 필요 표시가 남음) |
| `fake-renew-decline` | 첫 결제 성공, 2회차부터 거절 → `PAST_DUE` → 만료 |
| `fake-renew-unknown` | 첫 결제 성공, 2회차부터 청구는 되지만 응답을 잃음 → 5분 뒤 조회로 갱신 |
| `fake-renew-merchant` | 첫 결제 성공, 2회차부터 가맹점 쪽 문제(`INVALID_REQUEST`)로 거절 → 상태 유지, 1시간 뒤 재시도 |

가짜 결제사의 주문 기록은 메모리에만 있다. 앱을 다시 띄우면 이전 주문 조회가 "없음"이 되어 결과 불명 결제는 원인 모름(첫 결제면 `FAILED`)으로, `REFUNDING`은 그대로 남는다.

### 5.1 로컬에서 갱신·재시도·만료 일으키기

로컬 DB에서만 한다. 주기 처리는 1분마다 돈다. `lease_until = NULL`은 방금 처리한 행을 바로 다시 보게 한다.

```sql
-- 갱신 결제(ACTIVE) 또는 다음 재시도(PAST_DUE)
UPDATE subscription SET next_billing_at = '2000-01-01', lease_until = NULL
WHERE status IN ('ACTIVE', 'PAST_DUE') AND cancel_scheduled = FALSE;
-- 해지 예약 만료(해지 예약한 구독에만. 갱신할 구독의 current_period_end는 바꾸지 않는다: 회차 계산이 어긋난다)
UPDATE subscription SET current_period_end = '2000-01-01', lease_until = NULL
WHERE status = 'ACTIVE' AND cancel_scheduled = TRUE;
-- 결과를 모르는 결제·환불을 5분 기다리지 않고 맞추기
UPDATE subscription_payment SET requested_at = '2000-01-01', lease_until = NULL WHERE status IN ('REQUESTED', 'UNKNOWN');
UPDATE subscription_payment SET refund_requested_at = '2000-01-01', lease_until = NULL
WHERE status = 'SUCCEEDED' AND refund_requested_at IS NOT NULL;
```

약관 불일치는 다른 `termsVersion`, 중복 시작은 두 번 시작, 환불 기간 초과·유료분 사용은 `subscription_payment`의 `approved_at`을 8일 전으로 바꾸거나 `paid_used_at`을 채워 만든다.

로컬에서 켜기(값은 예시이며 키는 직접 만든다: `openssl rand -base64 32`):

```
SUBSCRIPTION_ENABLED=true
SUBSCRIPTION_GATEWAY=fake
APP_SUBSCRIPTION_ENCRYPTION_KEYS_1=<Base64 32바이트>
APP_SUBSCRIPTION_ENCRYPTION_ACTIVEKEYVERSION=1
```

## 6. 토스 응답과 분류

6.1·6.2는 2026-12-11 API 개별 연동 **테스트 키**로 직접 호출한 결과다(6.2의 날짜를 따로 적은 줄 제외)(계약 없이 자동결제가 된다). 그때는 카드 등록창을 거친 `authKey`의 발급 성공 응답을 실측하지 못했다. 등록창을 거친 흐름은 [6.3](#63-통합-확인)에 있다.

### 6.1 승인 실패의 갈래

HTTP 상태가 아니라 **코드**로 나눈다(목록은 `PaymentErrorCodes` 한 곳). 상태는 테스트 헤더 `TossPayments-Test-Code`로 실측한 값이다.

| 갈래 | 실측한 코드(HTTP) | 규칙 | 처리 |
| --- | --- | --- | --- |
| 카드 거절 | `REJECT_CARD_PAYMENT`·`REJECT_CARD_COMPANY`(403), `INVALID_REJECT_CARD`·`EXCEED_MAX_AMOUNT`·`INVALID_STOPPED_CARD`·`INVALID_CARD_EXPIRATION`·`NOT_SUPPORTED_CARD_TYPE`·`NOT_AVAILABLE_PAYMENT`(400) | 접두 `REJECT_`·`INVALID_REJECT_`·`INVALID_STOPPED_`·`INVALID_CARD_`·`EXCEED_`, 그리고 `NOT_SUPPORTED_CARD_TYPE`·`NOT_AVAILABLE_PAYMENT`·`INVALID_PASSWORD` | 첫 결제 `FAILED`, 갱신은 `PAST_DUE` 흐름 |
| 결제 수단을 못 씀 | `NOT_MATCHES_CUSTOMER_KEY`·`ALREADY_REMOVED_BILLING_KEY`(400) | 위 둘과 `INVALID_BILL_KEY_REQUEST`·`NOT_FOUND_BILLING` | 카드 거절과 같다(카드를 다시 등록해야 풀린다) |
| 결과 불명 | `PROVIDER_ERROR`·`DUPLICATED_ORDER_ID`(400), `FAILED_INTERNAL_SYSTEM_PROCESSING`·`FAILED_CARD_COMPANY_RESPONSE`·`UNKNOWN_PAYMENT_ERROR`(500) | 5xx 전부, 408·409·429, `PROVIDER_ERROR`, 접두 `FAILED_`·`UNKNOWN_`, `DUPLICATED_ORDER_ID`·`ALREADY_PROCESSED_PAYMENT`·`IDEMPOTENT_REQUEST_PROCESSING`·`ALREADY_CANCELED_PAYMENT`, 시간 초과·연결 끊김·redirect·읽을 수 없는 응답 | 조회로 맞춘다 |
| 그 밖(회원 탓 아님) | `UNAUTHORIZED_KEY`(401), `FORBIDDEN_REQUEST`(403), `INVALID_REQUEST`·`NOT_SUPPORTED_METHOD`(400) | 위에 없는 모든 4xx 코드 | 회원 상태를 바꾸지 않는다. ERROR에 코드만 |

발급·취소·삭제·조회의 확정 거절은 401 전부, 키·권한·요청 형식 코드, 카드·결제 건 사유가 아닌 403만 설정 문제(503)이고 나머지는 거절이다(취소 불가는 409 `SUBSCRIPTION_REFUND_DECLINED`). 결과 불명 규칙은 위와 같다.

### 6.2 그 밖의 실측

| 호출 | 실측 | 이 구현의 처리 |
| --- | --- | --- |
| 승인 | 200 `DONE`, `paymentKey`, `approvedAt`, `totalAmount` | 성공 |
| 같은 멱등키로 다시 승인 | 200, 같은 `paymentKey` | (다시 보내지 않음) |
| 거절된 요청을 같은 멱등키로 다시 | 정상 요청이어도 같은 거절 | 시도마다 새 멱등키 |
| 거절된 주문 번호 재사용 | 가능했음 | 그래도 시도마다 새 주문 번호 |
| 주문 조회: 테스트 헤더로 거절한 주문 | 404 `NOT_FOUND_PAYMENT` | 원인 모름 |
| 주문 조회: 승인 단계에서 거절된 주문 | 200 `ABORTED`, `paymentKey` 있음, `failure: {code, message}`, `approvedAt: null` | `failure.code`로 6.1 |
| 주문 조회: 승인·취소 | `DONE`, `CANCELED`(`balanceAmount: 0`) | [4.1.1](#411-주기-처리) |
| 전액 취소 | 200 `CANCELED`, `cancels[0].cancelStatus: "DONE"` | 성공 |
| 취소된 결제를 다시 취소 / 없는 결제 취소 | 400 `ALREADY_CANCELED_PAYMENT`(두 번 환불되지 않음) / 404 `NOT_FOUND_PAYMENT` | 결과 불명 → 조회 / 거절 |
| 빌링키 삭제 | 200 `{}` | 삭제됨 |
| 지운 빌링키 다시 삭제 / 없는(형식이 틀린) 키 삭제 | 400 `ALREADY_REMOVED_BILLING_KEY` / 400 `INVALID_BILL_KEY_REQUEST` | 삭제됨(뒤는 WARN). 삭제의 `NOT_FOUND_BILLING`은 실측한 적 없으나 같게 본다 |
| 잘못된 `authKey`로 발급 | 404 `NOT_FOUND_BILLING` | 카드 거절 |
| 발급 응답의 카드 | `number: "45184212****789*"`, `issuerCode: "41"` | `last4: "789*"` |
| 같은 `customerKey`·같은 카드로 빌링키를 두 번 발급(2026-12-14, 카드 번호 직접 발급 API) | **서로 다른 빌링키**가 나오고, 첫 키를 지워도 둘째 키로 승인된다. 다른 `customerKey`도 다른 키다 | 주기 처리의 빌링키 삭제가 같은 회원의 다른 행에 영향을 주지 않는 근거 |

**카드 앞자리 `433012`(`NOT_SUPPORTED_CARD_TYPE`)는 발급 경로에 따라 거절 단계가 다르다.**

- **카드 등록창:** 토스가 등록 단계에서 거절하고 `failUrl`로 보낸다(2026-12-14 토스 테스트 환경으로 확인). `authKey`가 없으므로 BE에는 요청이 오지 않는다.
- **서버 API로 카드 번호를 직접 보내 발급한 빌링키:** 발급은 되고 승인 단계에서 같은 코드로 거절된다. 조회는 200 `ABORTED`다(2026-12-11 토스 테스트 환경으로 확인).

### 6.3 통합 확인

2026-12-14에 BE·FE와 토스 테스트 환경(`SUBSCRIPTION_GATEWAY=toss`)으로 확인한 것이다. 시작, 해지·해지 취소, 환불(24초 뒤 빌링키 삭제), 다시 구독, 갱신, 갱신 거절(`NOT_MATCHES_CUSTOMER_KEY`) → `PAST_DUE` → 재시도 → `EXPIRED(PAYMENT_FAILED)`, 카드 변경(`ACTIVE`·`PAST_DUE`), 탈퇴는 이 계약대로였다. 네트워크가 끊긴 동안의 재시도는 결과 불명 → 조회 404 `NOT_FOUND_PAYMENT` → `FAILED`로 닫혔고 재시도 횟수에 들어가지 않았다. 로그에 키·`authKey`·빌링키·`customerKey`·카드 번호는 없었다. 구독을 끈 상태의 503이 ERROR와 스택 트레이스를 남기는 문제가 지적되어 그 뒤에 고쳤으며, 고친 코드는 토스 통합으로 다시 확인하지 않았다. 늦은 승인 판정과 유료분 사용 옮겨 적기의 변경도 토스 통합으로 확인하지 않았다.

## 7. 설정

| 설정(`app.subscription.`) | 환경 변수 | 기본값 | 비고 |
| --- | --- | --- | --- |
| `enabled` | `SUBSCRIPTION_ENABLED` | `false` | `true`/`false`만 |
| `gateway` | `SUBSCRIPTION_GATEWAY` | `fake` | `fake` 또는 `toss`. `prod` 프로필에서 켤 때는 `toss`만(아니면 기동 거부) |
| `toss.secret-key` | `TOSS_SECRET_KEY` | 없음 | `gateway=toss`면 필수. `test_`로 시작해야 함(실제 결제 계약이 없어 실제 돈이 움직이는 키는 받지 않는다) |
| `toss.base-url` | | `https://api.tosspayments.com` | |
| `toss.connect-timeout` | | `3s` | |
| `toss.response-timeout` | | `65s` | 승인 |
| `toss.short-response-timeout` | | `15s` | 발급·취소·삭제·조회 |
| `encryption.keys.<버전>` | `APP_SUBSCRIPTION_ENCRYPTION_KEYS_<버전>` | 없음 | 켜면 필수. Base64 32바이트, JWT 키와 달라야 함 |
| `encryption.active-key-version` | `APP_SUBSCRIPTION_ENCRYPTION_ACTIVEKEYVERSION` | 없음 | 켜면 필수 |
| `plan.code`·`name`·`amount`·`terms-version`·`refund-window` | | `plus-monthly`·`agrimate 플러스`·`990`·`plus-2026-12-11`·`P7D` | `amount`는 새 구독의 첫 결제와 요금제 안내에 쓴다. 기존 구독의 갱신에는 적용하지 않는다([4.1](#41-상태-전이)) |
| `plan.daily-limits.<용도>` | | `price-chat` 100, `crop-coaching` 30 | 무료 한도보다 작으면 기동 실패 |
| `notice.manage-url` | `SUBSCRIPTION_NOTICE_MANAGE_URL` | 없음 | 결제 실패 안내 메일의 구독 관리 링크(FE의 http(s) 절대 URL, 예: `https://<FE 도메인>/subscription/manage`). 비우면 "계정 메뉴의 ‘구독 관리’" 문구로 안내 |

주기 처리:

| 설정(`app.subscription.`) | 기본값 | 비고 |
| --- | --- | --- |
| `scheduler.enabled` | `true` | 구독이 켜진 서비스 인스턴스에서 주기 처리를 돌릴지 |
| `scheduler.interval` | `PT1M` | 실행 간격(첫 실행도 이만큼 뒤) |
| `scheduler.batch-size` | `20` | 한 실행에서 종류별 최대 행 수 |
| `scheduler.run-budget` | `PT2M` | 한 실행이 이 시간을 넘으면 새 행을 가져가지 않음 |
| `scheduler.max-approvals-per-run` | `5` | 한 실행의 승인 상한 |
| `scheduler.max-refund-attempts` | `5` | 자동 환불 취소의 상한(거절·장애가 아닌 결과 불명만 센다) |
| `scheduler.lease` | `PT3M` | 승인 + 짧은 응답 제한(80초)보다 길어야 함 |
| `scheduler.reconcile-after` | `PT5M` | 결과를 모르는 행을 보기 시작하는 시간. 위와 같은 하한 |
| `scheduler.alert-after` | `P1D` | 이 뒤에도 못 맞추거나 못 끝내면(삭제·자동 환불 포함) ERROR |
| `scheduler.max-delete-attempts` | `5` | 빌링키 삭제 실패의 상한(장애는 세지 않는다) |
| `renewal.retry-delays` | `P1D,P3D` | 첫 실패 기준 재시도 시각(개수 = 횟수) |
| `renewal.grace` | `P3D` | 첫 실패 뒤 혜택 유지 |
| `renewal.provider-error-delay` | `PT1H` | 회원 탓이 아닌 실패의 다음 시도(짧은 간격) |
| `renewal.provider-error-window` | `P1D` | 그 회차의 첫 실패 뒤 짧은 간격을 쓰는 시간 |
| `renewal.provider-error-slow-delay` | `P1D` | 그 뒤의 간격 |
| `renewal.late-start-after` | `PT1H` | 혜택이 끊긴 시간이 이보다 길거나 혜택이 끝난 뒤 이보다 늦게 갱신이 승인되면 새 기간을 승인 시각부터 잡음([4.1](#41-상태-전이)). 0보다 커야 함 |
| `notice.retry-delay` | `PT10M` | 전달되지 않은 것이 확실한 안내 메일의 다음 시도 |
| `notice.max-attempts` | `5` | 그 시도의 상한 |
| `notice.max-age` | `P1D` | 안내를 만든 뒤 이 시간이 지나도록 못 보냈으면 보내지 않음 |

운영 호스트의 예시는 [`deploy/prod.env.example`](../../deploy/prod.env.example)이다(기본 꺼짐, 비밀 값은 빈 값).

값 검사는 켰을 때만 한다. 데이터베이스 마이그레이션(`V202612111500`, 테이블 `billing_method`·`subscription`·`subscription_payment`·`subscription_consent`; `V202612141000`, 테이블 `subscription_notice`)은 스위치와 무관하게 적용된다.

## 8. 데이터와 보안

- 빌링키는 AES-256-GCM으로 암호화해 저장하고(회원 ID에 묶음), 결제사에서 지우면 암호문도 지운다.
- `subscription_payment.paid_used_at`은 유료분을 **마지막으로** 쓴 시각이다(쓸 때마다 갱신, [3장](#3-환불-규칙)). `paid_hold_until`은 진행 중 표시의 끝이다.
- 탈퇴한 지 30일이 지나면 탈퇴 회원 개인정보 정리(SCRUM-143, 2026-12-15에 켬)가 `billing_method`의 카드사 코드·끝 4자리를 지운다. 구독·결제 기록과 빌링키 암호문(결제사 삭제 전)은 남긴다([규칙](../db/member-withdrawal-purge.md)).
- 시크릿 키·빌링키·`authKey`·`customerKey`·카드 번호를 로그·예외 문구에 넣지 않는다. `customerKey`는 `billing-auth` 응답으로만 본인에게 준다.
- 결제사 호출은 DB 트랜잭션 밖이다. 의도를 먼저 적고(구독 `PENDING`·결제 `REQUESTED`, 또는 `REFUNDING`) 호출한 뒤 결과를 적는다. 승인과 회원이 요청한 취소는 다시 보내지 않는다. 자동 환불의 취소만 다시 보낸다.
- 주문 번호는 `sub-<구독 ID>-<회차>-<시도>-<요청 시각>`이며 시도마다 다르고 승인 멱등키로도 쓴다.

## 9. 남은 것

- 웹훅, 실제 결제 키 지원, 영수증 메일, 앱 내 알림, 가격 알림, 관리자 화면, 요금제 변경, 부분 환불, 주기 처리 감시 장치.
- 운영 환경의 테스트 결제 동작은 QA 8-13~21에서 확인했다. 운영 월 갱신과 메일 공급자를 통한 수신 확인은 남아 있다.

### 알려진 한계

- 재시도 시각이 이미 지난 `PAST_DUE`(주기 처리가 멈췄거나 회원 탓이 아닌 실패가 이어진 뒤)는 거절되면 다음 재시도를 곧바로(임대 3분 뒤) 한다.
- 혜택이 1시간(`renewal.late-start-after`) 안으로 끊긴 갱신은 직전 기간 끝에서 시작하므로 회원은 그만큼(최대 1시간)을 쓰지 못한 채 낸다. 1시간 넘게 밀려 다시 잡으면 그 전의 빈 기간은 청구하지 않는다. `PAST_DUE` 유예 동안 쓴 날은, 다시 잡으면 청구되지 않는다.
- 진행 중 표시는 호출이 끝나도 약 3분 남는다. 그사이 갱신이 승인되면 새 결제도 환불이 거절된다.
- 직전 기간에 시작해 새 기간에 끝난 유료분 호출은 끝난 시각을 적으므로 새 기간의 사용으로 본다.
- 요청 제한은 고정 창이라 창 경계에서는 짧은 시간에 20번까지 지나갈 수 있다. 회원별이므로 여러 계정의 요청을 합쳐 막지는 않는다.
- 원인 모름으로 닫은 시도의 재조회는 **다음 승인을 보내기 전**에만 한다. 그 뒤에 `DONE`이 되거나, 첫 결제였거나, 그 사이 구독이 끝났으면 발견하지 못한다(웹훅이 필요하다).
- 한 실행의 시간 예산은 새 행을 가져가는 것만 막는다. 이미 가져간 행의 호출은 끝까지 기다린다(승인 최대 65초).
- 결제 실패 안내 메일: 메일 서버가 받은 뒤 결과를 적기 전에 멈추면 임대(3분)가 끝난 뒤 한 번 더 보낼 수 있다. 받았는지 모르는 발송은 다시 보내지 않으므로 회원이 못 받을 수 있다. 메일 발송(`PASSWORD_RESET_MAIL_ENABLED`)이 꺼진 환경에서는 안내가 나가지 않는다.
- 결제사가 응답하지 못하는 행이 계속 있으면 그 행을 가져가는 실행마다 뒤의 처리가 밀린다.
- 카드 등록 결과를 받지 못하거나, 발급 뒤 저장·삭제·삭제 재시도 예약이 모두 실패하면 결제사에 쓰지 않는 빌링키가 남을 수 있다.
- 삭제에 5번 실패한 빌링키는 암호문과 삭제 필요 표시가 남은 채 더 시도하지 않는다(포기할 때의 ERROR뿐이다). 거절은 시도 간격이 임대(3분)라서 15분쯤이면 상한에 이른다. 자동 환불의 상한도 같다.
- 장애는 횟수를 세지 않으므로 한 건에만 계속 5xx 등이 오면 삭제·자동 환불이 끝나지 않는다(하루 뒤부터 ERROR). 결제사가 같은 멱등키에 장애 응답을 계속 되돌려주는지는 실측하지 않았다.
- 장애가 난 실행은 남은 행을 보지 않으므로, 하루 넘은 삭제·환불의 ERROR는 그 행을 가져간 실행에서만 남는다.
- 진행 중 표시(약 3분)가 끝난 뒤에 마친 유료분 호출은 그 사이 환불됐을 수 있다. 되돌리지 않고 ERROR(`paid usage finished after refund was requested`)만 남긴다.
- 유료분 사용 기록 저장이 실패하면 답은 정상이지만 진행 중 표시가 끝난 뒤 환불이 가능해진다(ERROR `ai paid usage record failed`).
- 결제 중에 탈퇴한 승인 건의 자동 환불은 맞추기(5분 뒤)가 하며, 구독이 꺼져 있으면 돌지 않는다.

## 10. 기존 공용 코드에 닿는 변경

다른 작업을 하는 사람이 놓치지 않게 적는다. "꺼짐"은 `app.subscription.enabled=false`(기본)다.

| 대상 | 변경 | 꺼져 있을 때 달라지는 것 |
| --- | --- | --- |
| `AiQuota`·`AiDailyLimits`(`AiConversationRunner`·`AiUsageQueryService` 포함) | 하루 한도를 `AiDailyLimits`에서 읽는다. `consume`이 유료분 사용 표지(`Optional<PaidUsage>`)를 돌려주고 실행 쪽이 `confirm()`한다 | 한도는 `app.ai` 값 그대로이고 DB를 읽지 않는다. 달라지는 동작은 없다(메서드 서명은 바뀌었다) |
| `AuthRateLimiter` | `checkSubscriptionCard` 추가, 회원별 제한의 공통 코드를 묶음 | 없음. 탈퇴 재인증 제한의 키·한도는 그대로다 |
| `PasswordResetMailer.sendNotice` | 코드 없는 알림 메일 메서드를 인터페이스에 추가(구현체는 모두 만들어야 한다) | 부르는 곳이 없다 |
| `MemberWithdrawalService` | 탈퇴 트랜잭션에서 `SubscriptionWithdrawal.record`를 부른다 | **꺼져 있어도** 구독 테이블(`subscription`·`billing_method`)을 조회한다. 행이 있으면 끝내고 삭제 필요 표시를 한다(빌링키 삭제는 켜진 주기 처리만 한다) |
| `ProfileService`의 `tier` | 내 정보 응답에 `tier` 추가 | 항상 `"FREE"`이고 DB를 더 읽지 않는다(필드는 생긴다) |
| `ErrorCode` | `SUBSCRIPTION_*` 추가 | 구독 경로만 503 `SUBSCRIPTION_UNAVAILABLE`을 낸다 |
| 새 테이블 5개(`billing_method`·`subscription`·`subscription_payment`·`subscription_consent`·`subscription_notice`) | Flyway `V202612111500`·`V202612141000`, [ERD](../db/erd.md) | **꺼져 있어도** 마이그레이션이 적용된다. 모두 `member`를 참조하므로 회원을 hard delete하는 작업·테스트 정리는 이 테이블을 먼저 지워야 한다 |
