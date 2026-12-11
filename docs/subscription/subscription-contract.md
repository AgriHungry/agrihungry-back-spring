# 유료 구독(agrimate 플러스) API 계약 — EXP-subscription BE-1

> **상태: 실험 구현.** 브랜치 `exp/subscription`. 설정 기본값은 **꺼짐**이고 `prod` 프로필에서는 켤 수 없다. 결제는 가짜 결제사 또는 토스페이먼츠 **테스트 환경**만이다. 토스 구현은 로컬 가짜 HTTP 서버로만 시험했고 **실제 토스 서버는 한 번도 호출하지 않았다.** DB(MySQL)가 필요한 통합 테스트는 작성만 했고 실행하지 못했다.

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

경로 끝에 `/`를 붙이지 않는다. 구독이 꺼져 있으면 위 경로는 인증·본문과 무관하게 모두 503 `SUBSCRIPTION_UNAVAILABLE`이다.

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

`testPayment`가 `true`면 FE는 실제로 청구되지 않는 시험 결제라고 보여 준다. 이 구현에서는 항상 `true`다. 약관 본문은 이 API에 없다.

### 2.2 카드 등록과 시작

1. `POST /billing-auth` → `{"customerKey": "agm_3f0c…"}`. 회원마다 하나이며 다시 불러도 같다.
2. FE가 이 `customerKey`로 토스 카드 등록창(자동결제)을 연다. 성공 주소로 `authKey`가 돌아온다. 가짜 결제사에서는 등록창 없이 [5장](#5-가짜-결제사)의 값을 `authKey`로 쓴다.
3. `POST /api/v1/subscription`

```json
{"authKey": "…", "termsVersion": "plus-2026-12-11"}
```

`termsVersion`은 회원이 동의한 `plan.termsVersion`이다. 시작 요청 한 번이 동의 기록 한 건이다. 서버는 동의 → 빌링키 발급 → 첫 결제 순서로 처리한다. 첫 결제는 최대 60초 이상 걸릴 수 있으므로 FE의 요청 제한 시간을 70초 이상으로 둔다.

| 결과 | 응답 |
| --- | --- |
| 결제 성공 | 201, `status=ACTIVE`. 기간은 승인 시각부터 한 달 |
| 카드 등록 거절, 결제 거절 | 400 `SUBSCRIPTION_PAYMENT_DECLINED`. 구독은 생기지 않고 빌링키는 지운다 |
| 카드 등록 결과를 받지 못함 | 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE`. 청구되지 않았다. 카드 등록부터 다시 한다 |
| 결제 결과를 받지 못함 | 202, `status=PENDING`, `tier=FREE`. **다시 결제를 시도하게 하지 않는다**("결제를 확인하고 있습니다") |
| 살아 있는 구독이나 `PENDING`이 있음 | 409 `SUBSCRIPTION_ALREADY_EXISTS` |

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
  "card": {"issuerCode": "11", "last4": "1234"},
  "refund": {"available": true, "deadline": "2026-12-18T10:00:00+09:00", "reason": null}
}
```

구독한 적이 없으면(첫 결제에 실패한 시도만 있어도):

```json
{
  "tier": "FREE", "status": "NONE", "cancelScheduled": false,
  "currentPeriodStart": null, "currentPeriodEnd": null, "benefitUntil": null, "nextBillingAt": null,
  "card": null,
  "refund": {"available": false, "deadline": null, "reason": "NO_PAYMENT"}
}
```

| 필드 | 뜻 |
| --- | --- |
| `status` | `NONE`, `PENDING`, `ACTIVE`, `PAST_DUE`(BE-2), `REFUNDING`, `EXPIRED` |
| `card.issuerCode` | 토스 카드 발급사 코드(두 자리 문자열). FE가 이름으로 바꾼다 |
| `card.last4` | 토스가 가려 보낸 번호의 끝 4자리. **가림 문자(`*`)가 섞일 수 있다** |
| `card` | `EXPIRED`·`NONE`이면 `null` |
| `refund.reason` | 불가 사유: `NO_PAYMENT`, `PERIOD_EXPIRED`, `PAID_USAGE`, `NOT_ACTIVE`. 가능하면 `null` |
| `refund.deadline` | 환불 기한(이 시각 포함). `ACTIVE`가 아니면 `null` |

하루 한도는 이 응답에 없다. `/plan`이나 `/api/v1/ai/usage`를 쓴다.

**주의:** 상태 전환 스케줄러(BE-2)가 없으므로 기간이 지나도 `status`는 `ACTIVE`로 남는다. 혜택 여부는 `tier`(또는 `benefitUntil`)로 판단한다.

### 2.4 해지와 해지 취소

- `cancel`: `ACTIVE`를 해지 예약한다(`cancelScheduled=true`, `nextBillingAt=null`). 낸 기간 끝까지 PLUS다. 이미 예약이면 그대로 200.
- `resume`: 기간 끝 전에 예약을 되돌린다. 예약이 없으면 그대로 200. 기간이 지났으면 409 `SUBSCRIPTION_STATE_CONFLICT`.
- 살아 있는 구독이 없으면 404 `SUBSCRIPTION_NOT_FOUND`, `PENDING`·`REFUNDING`이면 409 `SUBSCRIPTION_STATE_CONFLICT`.

## 3. 환불 규칙

가장 최근 성공 결제를 **전액** 환불한다. 조건:

1. 승인 시각부터 **168시간 이내**(그 시각 포함).
2. **유료분을 쓰지 않았다.** 그날 사용 횟수가 무료 한도를 넘는 AI 호출(질문 31번째부터, 사진 11번째부터)이 횟수를 돌려받지 않고 끝나면 그 결제에 "유료분 사용"이 남는다. 모델 일시 장애로 횟수를 돌려받은 호출과 횟수를 쓰지 않는 확인 단계는 세지 않는다.

**진행 중인 유료분 호출:** 무료 한도를 넘는 호출은 실행 전에 "진행 중" 표시를 남긴다(대화 전체 시간 예산 + 2분, 기본 2분 45초). 표시가 남아 있는 동안은 `PAID_USAGE`로 거절한다. 그 호출이 일시 장애로 끝나도 **약 3분 동안은 환불이 거절**되고, 그 뒤에 다시 요청하면 된다. 환불이 먼저 시작됐다면 그 호출은 실행하지 않고 429 `AI_QUOTA_EXCEEDED`다.

처리: `REFUNDING`(혜택 없음) → 결제사 전액 취소 →

| 결과 | 상태 | 응답 |
| --- | --- | --- |
| 성공 | 결제 `REFUNDED`, 구독 `EXPIRED`, 빌링키 삭제 | 200 내 구독 |
| 확정 거절 | `ACTIVE`로 되돌림 | 409 `SUBSCRIPTION_REFUND_DECLINED` |
| 결과 불명 | `REFUNDING` 유지(BE-2가 확인) | 202 내 구독 |

## 4. 상태와 오류

### 4.1 상태 전이(BE-1)

```
(없음) ──시작──▶ PENDING ──결제 성공──▶ ACTIVE ──환불 요청──▶ REFUNDING ──성공──▶ EXPIRED(REFUNDED)
                   │                      ▲                       │
                   │                      └──────환불 거절────────┘
                   └──거절·등록 실패──▶ FAILED
PENDING·ACTIVE·PAST_DUE·REFUNDING ──회원 탈퇴──▶ EXPIRED(WITHDRAWN)
```

- 해지 예약은 상태가 아니라 `ACTIVE`의 `cancelScheduled`다.
- 살아 있는 구독(`PENDING`·`ACTIVE`·`PAST_DUE`·`REFUNDING`)은 회원당 하나다(DB 제약). `FAILED`·`EXPIRED` 뒤에는 다시 구독할 수 있다.
- 결제 상태: `REQUESTED` → `SUCCEEDED` | `FAILED` | `UNKNOWN`, `SUCCEEDED` → `REFUNDED`.
- 회원 탈퇴는 구독을 즉시 끝내고 혜택을 끝낸다. 빌링키 삭제를 한 번 시도하고 실패하면 삭제 필요 표시가 남는다. **자동 환불은 하지 않는다.**

### 4.2 오류 코드

| `code` | HTTP | 언제 |
| --- | --- | --- |
| `SUBSCRIPTION_UNAVAILABLE` | 503 | 구독 기능이 꺼짐 |
| `SUBSCRIPTION_TERMS_VERSION_MISMATCH` | 400 | 약관 버전이 현재 값과 다름 |
| `SUBSCRIPTION_PAYMENT_DECLINED` | 400 | 카드 등록·첫 결제 거절(청구 안 됨) |
| `SUBSCRIPTION_PAYMENT_UNAVAILABLE` | 503 | 카드 등록 결과를 받지 못함(청구 안 됨) |
| `SUBSCRIPTION_ALREADY_EXISTS` | 409 | 살아 있는 구독이 이미 있음 |
| `SUBSCRIPTION_NOT_FOUND` | 404 | 해지·해지 취소·환불할 구독(결제)이 없음 |
| `SUBSCRIPTION_STATE_CONFLICT` | 409 | 지금 상태에서 할 수 없음 |
| `SUBSCRIPTION_REFUND_PERIOD_EXPIRED` | 409 | 환불 기간 지남 |
| `SUBSCRIPTION_REFUND_PAID_USAGE` | 409 | 유료분 사용(또는 사용 중) |
| `SUBSCRIPTION_REFUND_DECLINED` | 409 | 결제사가 환불 거절 |

공통: 입력 누락·길이 초과 400 `INVALID_INPUT`, 비회원·탈퇴 회원 401 `AUTH_UNAUTHORIZED`.

## 5. 가짜 결제사

`app.subscription.gateway=fake`(기본). 외부로 나가지 않는다. 시작 요청의 `authKey` **접두어**로 결과를 고른다. 카드는 항상 `{"issuerCode": "11", "last4": "1234"}`다.

| `authKey` 접두어 | 결과 |
| --- | --- |
| `fake-ok`(그 밖의 모든 값) | 시작·환불 모두 성공 |
| `fake-issue-decline` | 카드 등록 거절 → 400 `SUBSCRIPTION_PAYMENT_DECLINED` |
| `fake-issue-unknown` | 카드 등록 결과 불명 → 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |
| `fake-pay-decline` | 첫 결제 거절 → 400 `SUBSCRIPTION_PAYMENT_DECLINED` |
| `fake-pay-unknown` | 첫 결제 결과 불명 → 202 `PENDING` |
| `fake-refund-decline` | 시작 성공, 환불하면 409 `SUBSCRIPTION_REFUND_DECLINED` |
| `fake-refund-unknown` | 시작 성공, 환불하면 202 `REFUNDING` |
| `fake-delete-fail` | 시작·환불 성공, 빌링키 삭제만 실패(삭제 필요 표시가 남음) |

나머지 경우: 약관 불일치는 다른 `termsVersion`, 중복 시작은 두 번 시작, 기간 초과·유료분 사용은 `subscription_payment`의 `approved_at`을 8일 전으로 바꾸거나 `paid_used_at`을 채워 만든다(로컬 DB에서만). `PENDING`·`REFUNDING`에서 빠져나오는 기능은 아직 없으므로 로컬에서는 그 행을 지우거나 새 회원을 쓴다.

로컬에서 켜기(값은 예시이며 키는 직접 만든다: `openssl rand -base64 32`):

```
SUBSCRIPTION_ENABLED=true
SUBSCRIPTION_GATEWAY=fake
APP_SUBSCRIPTION_ENCRYPTION_KEYS_1=<Base64 32바이트>
APP_SUBSCRIPTION_ENCRYPTION_ACTIVEKEYVERSION=1
```

## 6. 설정

| 설정(`app.subscription.`) | 환경 변수 | 기본값 | 비고 |
| --- | --- | --- | --- |
| `enabled` | `SUBSCRIPTION_ENABLED` | `false` | `true`/`false`만. `prod` 프로필에서 `true`면 기동 거부 |
| `gateway` | `SUBSCRIPTION_GATEWAY` | `fake` | `fake` 또는 `toss` |
| `toss.secret-key` | `TOSS_SECRET_KEY` | 없음 | `gateway=toss`면 필수. `test_`로 시작해야 함 |
| `toss.base-url` | | `https://api.tosspayments.com` | |
| `toss.connect-timeout`·`response-timeout` | | `3s`·`65s` | |
| `encryption.keys.<버전>` | `APP_SUBSCRIPTION_ENCRYPTION_KEYS_<버전>` | 없음 | 켜면 필수. Base64 32바이트, JWT 키와 달라야 함 |
| `encryption.active-key-version` | `APP_SUBSCRIPTION_ENCRYPTION_ACTIVEKEYVERSION` | 없음 | 켜면 필수 |
| `plan.code`·`name`·`amount`·`terms-version`·`refund-window` | | `plus-monthly`·`agrimate 플러스`·`990`·`plus-2026-12-11`·`P7D` | |
| `plan.daily-limits.<용도>` | | `price-chat` 100, `crop-coaching` 30 | 무료 한도보다 작으면 기동 실패 |

값 검사는 켰을 때만 한다. 데이터베이스 마이그레이션(`V202612111500`, 테이블 `billing_method`·`subscription`·`subscription_payment`·`subscription_consent`)은 스위치와 무관하게 적용된다.

## 7. 데이터와 보안

- 빌링키는 AES-256-GCM으로 암호화해 저장하고(회원 ID에 묶음), 결제사에서 지우면 암호문도 지운다.
- 시크릿 키·빌링키·`authKey`·`customerKey`·카드 번호를 로그·예외 문구에 넣지 않는다. `customerKey`는 `billing-auth` 응답으로만 본인에게 준다.
- 결제사 호출은 DB 트랜잭션 밖이다. 의도를 먼저 적고(구독 `PENDING`·결제 `REQUESTED`, 또는 `REFUNDING`) 호출한 뒤 결과를 적는다. 승인·취소를 자동으로 다시 보내지 않는다.
- 주문 번호는 `sub-<구독 ID>-<회차>-<구독 생성 시각>`이며 승인 멱등키로도 쓴다.

## 8. 하지 않은 것(BE-2)

- 갱신 결제 스케줄러, `PAST_DUE` 전환·재시도(1·3일 뒤, 유예 3일), 기간 끝 만료(`EXPIRED` 전환).
- `PENDING`·`REFUNDING`·결제 `REQUESTED`/`UNKNOWN` 행의 결과 맞추기(주문 번호 조회는 구현만 해 두었다). 빌링키 발급 뒤 중단되면 결제 행 없는 `PENDING`이 남을 수 있다.
- 빌링키 삭제 재시도, 카드 변경, 결제 내역 API, 웹훅.
- 가격 알림, 알림 발송, 약관 문서 본문, 운영 설정.

### BE-2 전까지의 한계

- 기간이 끝난 `ACTIVE` 구독이 살아 있는 구독으로 남아 **다시 구독하면 409**다(혜택은 이미 없다).
- 결제 중에 회원이 탈퇴하면 승인된 결제가 환불되지 않은 채 남을 수 있다(ERROR 로그).
- 카드 등록 결과를 받지 못하면 결제사에 쓰지 않는 빌링키가 남을 수 있다.
- 유료분 사용 기록 저장이 실패하면 답은 정상이지만 진행 중 표시가 끝난 뒤 환불이 가능해진다(ERROR 로그 `ai paid usage record failed`).
- 토스 자동결제(빌링)는 별도 계약이 필요하다고 문서에 있다. 테스트 키로 되는지는 확인하지 못했다.
