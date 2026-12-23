# 유료 구독 (SCRUM-129)

근거: Jira SCRUM-129, [유료 구독 API 계약](../subscription/subscription-contract.md). 마이그레이션은 [`V202612111500__create_subscription.sql`](../../src/main/resources/db/migration/V202612111500__create_subscription.sql)(테이블 네 개)과 [`V202612141000__create_subscription_notice.sql`](../../src/main/resources/db/migration/V202612141000__create_subscription_notice.sql)(하나)이다. 관계도는 [erd.md](erd.md) §4이고 컬럼·제약의 원본은 마이그레이션이다.
기본 꺼짐이며 토스 테스트 키만 받는다. API·상태 전이·환불·주기 처리·설정의 규칙은 계약 문서를 따르고 여기서 되풀이하지 않는다.

## 1. 테이블

| 테이블 | 한 행 | 핵심 |
| --- | --- | --- |
| `billing_method` | 등록한(또는 등록 중인) 결제 수단 하나 | `customer_key`(회원마다 하나의 무작위 값), `billing_key_cipher`(AES-256-GCM, 삭제하면 NULL), `delete_requested_at`·`deleted_at`·`delete_attempts` |
| `subscription` | 구독 하나(다시 구독하면 새 행) | `status`, `benefit_until`(PLUS 판정), `next_billing_at`, `billing_anchor_at`, `uk_subscription_live_member`(살아 있는 구독은 회원당 하나) |
| `subscription_payment` | 결제 시도 하나 | `UNIQUE (order_no)`, `UNIQUE (subscription_id, sequence_no, attempt_no)`, `paid_used_at`(유료분을 마지막으로 쓴 시각)·`paid_hold_until` |
| `subscription_consent` | 유료 약관 동의 한 번 | `terms_version`, `agreed_at` |
| `subscription_notice` | 보낼(보낸) 결제 실패 안내 하나 | `UNIQUE (subscription_id, sequence_no, kind)`, `status`, `attempts` |

`member`와의 관계: `billing_method`·`subscription`·`subscription_consent`가 `member_id` FK를 갖고, `subscription_payment`·`subscription_notice`는 `subscription`을 거친다. 메일 주소와 카드 번호 전체는 저장하지 않는다.

## 2. 삭제·보관

모든 FK는 `ON DELETE`·`ON UPDATE` 절이 없어 참조 중인 부모의 삭제를 거부한다.

| 사건 | 처리 |
| --- | --- |
| 구독 종료(해지 만료·환불·결제 실패) | 행은 남고 `EXPIRED`·`end_reason`을 적는다. 빌링키는 삭제 필요 표시 뒤 주기 처리가 결제사에서 지우고 암호문을 비운다 |
| 회원 탈퇴(M-6) | 같은 트랜잭션에서 살아 있는 구독을 끝내고 빌링키에 삭제 필요 표시를 한다. 결제·동의·안내 행은 지우지 않는다 |

## 3. 동시성

- 락 순서는 회원 → 구독 → 결제다.
- 갱신·재시도 결제의 금액은 설정값이 아니라 그 구독에서 마지막으로 승인돼 남아 있는 결제(`SUCCEEDED`)의 `amount`다(`findLatestPaidAmount`, SCRUM-175). 설정 가격을 바꿔도 다시 동의하지 않은 구독에는 적용하지 않으며, 결제 실패 안내 메일도 같은 금액을 적는다. 환불·취소한 결제(`REFUNDED`)는 보지 않는다. 승인된 결제가 없으면 설정값이다. 첫 결제와 `/plan`의 가격은 설정값이다.
- 주기 처리는 행을 `FOR UPDATE SKIP LOCKED`로 잠가 `lease_until`을 적고 커밋한 뒤, 트랜잭션 밖에서 결제사·메일 서버를 부른다([계약 4.1.1](../subscription/subscription-contract.md#411-주기-처리)).
