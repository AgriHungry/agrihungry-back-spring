# 탈퇴 회원 개인정보 정리 (SCRUM-143)

> 후속 결과 (2026-12-23 기준): 운영에서는 2026-12-15 20:25에 `WITHDRAWAL_PURGE_ENABLED=true`, `WITHDRAWAL_PURGE_RETENTION=P30D`(실행 시각은 기본값 04:30 KST)로 켰다. 켤 때 30일이 지난 대상은 0명이었고(탈퇴 2명, 가장 이른 대상일 2027-01-05) DB 백업을 만들었다. 실제 삭제 대상이 생긴 뒤의 처리 결과는 아직 확인하지 못했다([README](../../README.md) ‘남은 과제’). 12월 17일 운영 QA 1-3은 가입 문서 v3 동의로 가입을 확인했다(아래 ‘남은 일’의 v3). [Jira SCRUM-143](https://rhrudals312.atlassian.net/browse/SCRUM-143) · [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)

탈퇴한 지 보관 기간(기본 30일)이 지난 회원의 개인정보를 하루 한 번 지운다. **기본 꺼짐**이며, 지운 값은 애플리케이션으로 **되돌릴 수 없다**.

- 코드: `member/service/WithdrawnMemberPurge`·`WithdrawnMemberPurgeScheduler`, `member/mapper/MemberPurgeMapper`, `member/config/WithdrawalPurgeProperties`
- 스키마: `V202612151000__add_member_purged_at.sql`(`member.purged_at`, `idx_member_status_purged_at_withdrawn_at`). 이 마이그레이션은 데이터를 바꾸지 않는다.
- 검증: `WithdrawnMemberPurgeIntegrationTest`, `WithdrawnMemberPurgeConnectionIntegrationTest`(풀 커넥션 수), `WithdrawnMemberPurgeDisabledIntegrationTest`, `MemberPurgeMigrationTest`, `WithdrawalPurgePropertiesTest`
- 근거: 2026-12-15 요청자 결정(30일, 하루 1회). Notion D02(2026-12-04)의 ‘최대 5일’을 이 기간이 대신한다. 가입 문서 반영은 이 작업 범위가 아니다(아래 ‘남은 일’).

## 1. 대상과 처리

- 대상: `status = 'WITHDRAWN'`이고 `withdrawn_at < 지금 - 보관 기간`이며 `purged_at IS NULL`. 정확히 보관 기간이 된 회원은 다음 실행에서 처리한다. 하루 한 번이므로 실제 삭제는 기간이 지난 뒤 최대 하루 늦다.
- 회원마다 한 트랜잭션: 회원 행 `FOR UPDATE` → 대상 재확인 → 정리 → `purged_at`. 교착이면 그 트랜잭션을 다시 실행한다.
- 한 회원이 실패하면 그 회원만 롤백하고 나머지를 계속한다. 다음 실행에서 다시 시도한다.
- 한 실행에 최대 `batch-size`명(기본 500), 탈퇴가 오래된 순이다.
- 여러 인스턴스가 겹쳐 돌아도 행 잠금과 재확인 때문에 회원마다 한 번만 정리한다.
- 로그에는 처리·실패한 회원 수와 회원 번호, 예외 종류만 남긴다.

## 2. 지우는 것

| 표 | 처리 | 이유 |
| --- | --- | --- |
| `member.email` | `withdrawn-<회원 번호>@invalid` | NOT NULL이라 자리표시 값. `.invalid`는 배달되지 않는 예약 도메인이고, 점 없는 도메인이라 가입·재설정 입력 검증을 통과하지 못한다 |
| `member.nickname` | `탈퇴한 회원` | 화면 표시와 같은 말. 공백이 있어 가입 닉네임 규칙을 통과하지 못한다 |
| `member.password_hash`, `bio`, `email_verified_at` | NULL | |
| `member.profile_image_url`, `profile_image_key` | NULL. 키가 남아 있으면 `profile_image_cleanup`에 넣어 객체를 지운다 | 탈퇴가 이미 비우므로 보통 값이 없다 |
| `social_account` | 그 회원의 행 삭제 | 제공자 식별값과 제공자 이메일 |
| `provider_revocation_outbox` | 그 회원의 행 삭제(상태 무관) | 제공자 식별값과 남아 있을 수 있는 token 암호문. 작업자가 처리 중이던 행은 보내기 전 소유 확인에서 건너뛰거나 결과 기록이 0행이 된다 |
| `notification`(`recipient_id`) | 삭제 | 그 계정에 귀속된 알림 |
| `watch_group`, `watch_item` | 삭제 | 본인만 보는 데이터 |
| `post_daily_view` | 행은 남기고 `member_id`를 NULL, `guest_hash`를 행마다 새 32바이트 난수로 | 행은 조회 기록으로 남긴다(조회수는 `post.view_count`에 따로 있다). 난수는 회원 값에서 계산하지 않는다 |
| `ai_usage_log` | `question`, `answer`를 NULL | 원문. 행·토큰 수·상태는 남긴다(30일 원문 정리가 꺼져 있어도 지운다) |
| `billing_method` | `card_issuer_code`, `card_last4`를 NULL | 카드를 가리키는 표시 값 |

탈퇴 시점에 이미 지운 것(`post_like`, 양방향 `follow`, `challenge_participation`·`challenge_checkin`, 프로필 이미지)은 다시 다루지 않는다.

## 3. 남기는 것

| 대상 | 내용 | 비고 |
| --- | --- | --- |
| `member` 행 | `id`, `role`, `status`, `auth_version`, `created_at`, `withdrawn_at`, `purged_at` | 게시물과 기록의 소유 관계를 유지한다 |
| `post`, `comment`, `post_image` | 제목·내용·첨부 이미지 | 작성자는 ‘탈퇴한 회원’. 본문이나 사진에 본인이 적은 개인정보는 그대로 남는다 |
| `comment_mention` | 관계 | 응답은 `memberId:null`, ‘탈퇴한 회원’ |
| `notification`(`actor_id`) | 다른 회원이 받은 알림 | 행위자는 ‘탈퇴한 회원’으로 표시한다 |
| `challenge` | 등록한 챌린지(`created_by`) | |
| `member_signup_consent` | 동의 항목·시각·문서 버전 | |
| `subscription`, `subscription_payment`, `subscription_notice`, `subscription_consent` | 금액·시각·상태, 결제사 주문 번호·결제 키, 동의 약관 버전 | 결제 등 보존 대상 기록. 보존 기한은 이 작업에서 정하지 않았다 |
| `billing_method` | `customer_key`(무작위 값), `billing_key_cipher`, 삭제 상태 | 결제사 삭제가 아직이면 암호문으로 마저 지워야 한다. 삭제가 확인되면 구독 주기 처리가 암호문을 비운다 |
| `auth_session_cleanup`, `profile_image_cleanup`, `challenge_image_cleanup`, `post_image_cleanup` | 회원 번호·객체 키 | 작업이 끝나면 각 작업자가 지운다 |

## 4. 설정

| 설정 | 환경 변수 | 기본값 | 규칙 |
| --- | --- | --- | --- |
| `app.member.withdrawal-purge.enabled` | `WITHDRAWAL_PURGE_ENABLED` | `false` | `true`일 때만 작업 빈과 예약 작업을 만든다 |
| `app.member.withdrawal-purge.retention` | `WITHDRAWAL_PURGE_RETENTION` | `P30D` | 1일 미만이면 꺼져 있어도 기동 실패 |
| `app.member.withdrawal-purge.cron` | `WITHDRAWAL_PURGE_CRON` | `0 30 4 * * *` | Spring cron(초 분 시 일 월 요일), Asia/Seoul |
| `app.member.withdrawal-purge.batch-size` | 없음 | `500` | 1~5000 |

켠 직후에는 실행하지 않고 다음 cron 시각에 처음 실행한다. 그 시각에 앱이 떠 있지 않았으면 그날 실행은 건너뛰고 다음 날 처리한다.

## 5. 켜는 순서

1. 이 코드를 **꺼진 채** 배포해 마이그레이션을 적용한다.
2. DB 백업을 만들고 복원할 수 있는지 확인한다.
3. 대상 수를 읽기 전용으로 센다. 탈퇴한 지 30일이 넘은 기존 회원은 첫 실행에서 모두 대상이다.

   ```sql
   SELECT COUNT(*) FROM member
   WHERE status = 'WITHDRAWN' AND purged_at IS NULL AND withdrawn_at < NOW(6) - INTERVAL 30 DAY;
   ```

   `withdrawn_at`은 KST 벽시계 값이므로 `NOW(6)`의 세션 시간대를 KST로 맞춰서 센다.
4. `WITHDRAWAL_PURGE_ENABLED=true`로 다시 띄운다. 복원본·복제본 DB로 띄울 때는 목적을 확인하기 전까지 끈다.
5. 다음 날 로그의 `withdrawn member purge.` 줄에서 처리·실패 수를 확인한다. 같은 회원 번호가 계속 실패하면 원인을 고친다(실패가 `batch-size`명 이상 쌓이면 뒤의 회원이 밀린다).

## 6. 되돌리기와 백업 복원

- 끄면 그 뒤로 지우지 않을 뿐, 이미 지운 값은 돌아오지 않는다. 필요하면 백업에서만 확인할 수 있다.
- 탈퇴 **뒤**, 정리 **전** 시점의 백업을 복원하면 회원이 `WITHDRAWN`·`purged_at IS NULL`이므로 작업을 다시 실행할 때 다시 지운다.
- 탈퇴 **전** 시점의 백업을 복원하면 그 회원은 활성 상태로 돌아오며 이 작업의 대상이 아니다. 탈퇴를 다시 적용하는 절차는 여기에 없다.
- 백업 파일 자체에는 지우기 전 값이 남는다. 백업·로그의 보관과 순환은 이 작업 범위가 아니다.

## 남은 일

- 가입 문서 v2는 ‘탈퇴해도 남는다’고 적고 있다. 운영에서 켜기 전에 위 2·3 표에 맞춰 v3로 고친다. (후속: 12월 17일 운영 QA 1-3에서 문서 v3 동의로 가입했다. v3 본문이 위 표와 일치하는지는 이 문서에서 확인하지 않았다.)
- 결제 기록 등 법정 보존 대상의 기한과 파기, 이메일 삭제 요청 처리, 알림 90일 만료 정리, 백업·로그 순환.
