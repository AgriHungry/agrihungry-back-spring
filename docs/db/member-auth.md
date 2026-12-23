# 회원·소셜 ID·세션 저장 설계 (W06, SCRUM-20)

- 근거: 35 API 명세 v2 §1·§2(A-1~A-14, M-5, M-6, M-15~M-18)와 말미 ‘인증 계약 결정과 후속 확인 (2026-12-02)’(D03·D07·D08)와 15 설계 착수 전 결정 사항의 D03·D07·D08 행(SCRUM-26에서 2026-12-02T12:23Z(UTC)에 두 페이지 모두 재조회), 16 서비스·설계 정책(회원·인증, ERD·DB), 41-5 인증, 41-6 DB 규칙, API·인증 설계 논의(2026-11-24) 결정란
- 스키마: `src/main/resources/db/migration/V202611301000__create_member.sql`, `V202611301010__create_social_account.sql`
- 검증: `src/test/java/com/agrihungry/member/domain/MemberSchemaTest.java` (Testcontainers MySQL 8.4 + Flyway)
- 비밀번호 변경·재설정, 소셜 로그인·탈퇴 재인증을 제공한다. 12월 17일 운영 QA에서 비밀번호 재설정 메일 수신(QA 2-4)과 Google 계정 탈퇴·재가입(SCRUM-154)을 확인했다. 설정 기본값과 운영 제공 조건은 §3.11 및 [소셜 탈퇴 배포 절차](../deployment/SCRUM-27-social-withdrawal.md)에 있다. [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)

## 1. MySQL ERD

```mermaid
erDiagram
    member ||--o{ social_account : "has"
    member {
        BIGINT id PK
        VARCHAR(255) email "NOT NULL"
        DATETIME(6) email_verified_at "NULL"
        VARCHAR(255) password_hash "NULL: 소셜 전용"
        VARCHAR(12) nickname "NOT NULL"
        VARCHAR(255) bio "NULL"
        VARCHAR(512) profile_image_url "NULL"
        VARCHAR(512) profile_image_key "NULL"
        VARCHAR(20) role "USER | ADMIN"
        VARCHAR(20) status "ACTIVE | WITHDRAWN"
        INT auth_version "DEFAULT 0"
        DATETIME(6) withdrawn_at "NULL"
        DATETIME(6) purged_at "NULL · 개인정보 정리 시각"
        VARCHAR(255) active_email "GENERATED, UK"
        VARCHAR(12) active_nickname "GENERATED, UK"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    social_account {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(20) provider "GOOGLE | NAVER"
        VARCHAR(255) subject "utf8mb4_bin"
        VARCHAR(255) provider_email "NULL"
        DATETIME(6) unlinked_at "NULL"
        VARCHAR(255) active_subject "GENERATED"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

| 제약 | 정의 | 의도 |
| --- | --- | --- |
| `uk_member_active_email` | `active_email = CASE WHEN status='ACTIVE' THEN email END` | 이메일 유일성은 **활성 회원에만** 적용(11/24 결정). 탈퇴 행은 NULL이라 여러 건 보관 가능 |
| `uk_member_active_nickname` | 위와 같은 방식 | 기존 닉네임 동작 유지: 활성 회원 기준 유일, 탈퇴 회원은 ‘탈퇴한 회원’으로 표시되므로 닉네임을 반납. D01(이메일·소셜 재가입)의 결정 사항이 아니라 별도의 기존 동작이다 |
| `ck_member_status` | ACTIVE ↔ `withdrawn_at IS NULL`, WITHDRAWN ↔ `NOT NULL` | 상태와 탈퇴 시각 불일치 방지 |
| `ck_member_role` | `role IN ('USER','ADMIN')` | 생산자 역할은 보류 |
| `uk_social_account_provider_active_subject` | `(provider, active_subject)`, `active_subject = CASE WHEN unlinked_at IS NULL THEN subject END` | 기존 계정은 `(provider, subject)`로 식별, 활성 연결 간 중복 금지 |
| `fk_social_account_member` | `member_id → member.id` | 실제 FK |

- MySQL에는 부분 인덱스(`WHERE status='ACTIVE'`)가 없어 **STORED 생성 컬럼 + UNIQUE**로 구현한다. 생성 컬럼은 도메인 객체와 매퍼 SQL에 담지 않는다.
- 이메일은 서비스에서 소문자로 정규화해 저장한다. 콜레이션(`utf8mb4_0900_ai_ci`)도 대소문자를 구분하지 않으므로 `A@x.com`과 `a@x.com`은 중복이다.
- 소셜 `subject`는 제공자 고유 ID라 대소문자를 구분해야 하므로 `utf8mb4_bin`을 쓴다.
- 이메일 계정과 소셜 계정은 같은 이메일이어도 자동 연결하지 않는다. 활성 이메일 충돌은 A-9의 `SOCIAL_EMAIL_CONFLICT`로 처리한다(W11).
- `email_verified_at`은 서비스가 소유권을 확인한 시각이다. 소셜 탈퇴에서 Google `auth_time`을 확인할 수 없을 때 M-18 메일을 보낼 주소의 기준이 된다. 이 값이 없어도 가입 때 제공자가 검증해 준 주소(`social_account.provider_email`)가 `member.email`과 같으면 그 주소로 보낸다(2026-12-17 결정). 둘 다 아니면 탈퇴를 보류한다.
- `auth_version`은 비밀번호 재설정(A-12)·비밀번호 변경·전체 로그아웃처럼 기존 세션을 무효화할 때 새 비밀번호(해당하는 경우)와 같은 트랜잭션에서 1 올린다. 보호 요청·재발급 시 Redis 세션의 값과 비교한다. **현재 코드에서 이 값을 올리는 곳은 비밀번호 변경(M-5, §3.4.1)과 비밀번호 재설정(A-12, §3.11)이다**(`MemberPasswordMapper`의 `replacePassword`·`resetPassword`. 가입 시 0). 전체 로그아웃은 구현하지 않았다. 변경·재설정·전체 로그아웃의 상세는 §3이다. 승인된 것은 변경의 ‘`auth_version`+1·현재 세션 승격·다른 세션 무효’와 전체 로그아웃의 ‘모든 세션 무효’(및 재설정의 기존 방향)이다. 증가 조건(토큰 버전 조건부 UPDATE)과 Redis 정리 방식(새 버전 N 미만 세션만 지우는 버전 인식 정리)은 **엔지니어링 제안**이며 사용자 확인 전까지 확립된 계약이 아니다(§3.6, §3.7.2). 다만 회원 인덱스 전체 삭제 같은 정리는 새로 만든 세션까지 지우므로 제안의 전제로 쓰지 않는다.
- 시간 컬럼은 KST `DATETIME(6)`이다. 생성·수정 시각은 서비스가 JVM 시간대와 무관하게 KST 시계(`ClockConfig`)로 만들어 매퍼에 넘긴다.

### 재가입 (D01 승인)

| 항목 | 결정 | 근거 |
| --- | --- | --- |
| 즉시 재가입 | **허용, 대기 기간 없음**. 탈퇴 트랜잭션이 커밋되어 활성 이메일·소셜 유일성이 해제되고 기존 계정의 인증이 차단되면, 같은 이메일 또는 같은 `provider+subject`로 즉시 가입할 수 있다 | D01 (사용자 승인) |
| 새 계정 | 새 `member.id` 발급. 기존 게시글·댓글·좋아요·팔로우 등 콘텐츠·관계를 연결하지 않고, 이전 `social_account` 행도 새 회원에 연결하지 않는다(이전 행은 해제 상태로 남는다) | 35 v2 §2 탈퇴 처리, D01 |
| 탈퇴 회원 복구 | 제공하지 않음. 활성 회원이 같은 이메일을 쓰면 DB가 재활성화를 거부 | 테스트 `reactivate_whenEmailTaken_rejected` |

**탈퇴 원자성과 인증 차단 (구현은 W13)**

- 회원 탈퇴(`ProfileMapper.markWithdrawn`)와 해당 회원의 모든 활성 `social_account` 해제(`unlinkSocialAccounts`)는 **하나의 DB 트랜잭션**에서 처리한다. 둘이 따로 커밋되면 이메일과 소셜 중 한쪽만 해제된 상태가 생긴다.
- 롤백되면 `active_email`·`active_subject`는 해제되지 않으므로 같은 이메일·`provider+subject`로 가입할 수 없다. 해제는 커밋 이후에만 일어난다.
- M-6 성공은 이 트랜잭션의 커밋을 전제로 하며, 성공 응답 이전에 기존 인증이 차단되어 있어야 한다. 보호 요청은 MySQL 회원 `ACTIVE`를 확인하므로(§2 흐름), 커밋 시점부터 Redis 세션 삭제 완료 여부와 관계없이 기존 계정은 차단된다. 따라서 M-6 성공은 Redis 정리 완료를 기다리지 않는다.
- W13은 Redis 세션 정리 재시도 기록을 같은 탈퇴 트랜잭션에서 저장한다. 커밋 후 Redis 삭제가 실패하면 이 기록으로 재시도한다(§2 탈퇴 행). 재시도 대상은 이미 차단된 세션의 정리이며, 재가입 허용 시점에는 영향을 주지 않는다.
- 외부 소셜 제공자 연결 해제(revocation)는 W13이 DB 탈퇴 트랜잭션과 별도로 처리한다. 이 문서의 `social_account` 해제는 DB 상태 변경만 뜻한다.

### 탈퇴 DB 트랜잭션 (W13, SCRUM-27)

- 코드: `member/service/MemberWithdrawalService`. 검증: `MemberWithdrawalIntegrationTest`(Testcontainers MySQL 8.4·Redis 7.4, 이미지 저장소는 메모리 가짜).
- **호출 전제(신뢰 경계):** 본인 확인(Bearer 세션), 동의(`agreed`), 재인증(비밀번호 또는 일회용 `reauthToken`)은 호출자가 끝내야 하며, 요청 본문의 회원 ID를 넘기면 안 된다. `withdraw(memberId)`는 증명을 확인하지 않는다. 비밀번호로 재인증한 호출자는 `withdraw(memberId, verifiedAuthVersion)`을 쓴다. 매 시도에서 회원 행 `FOR UPDATE` 안에서 `auth_version`을 다시 확인하므로, 대조 뒤의 비밀번호 변경·재설정은 401 `AUTH_UNAUTHORIZED`가 된다.
- **`Propagation.NEVER`:** 바깥 트랜잭션에서 부르면 `IllegalTransactionStateException`이다. 바깥 트랜잭션에 참여하면 교착 재시도를 할 수 없고, 커밋 전에 이미지 객체를 지우게 된다.
- **한 트랜잭션:** 회원 행 `FOR UPDATE`·활성 확인(이미 탈퇴면 401 `AUTH_UNAUTHORIZED`) → 프로필 이미지 키·URL 해제와 `profile_image_cleanup` 기록 → `WITHDRAWN` → 활성 `social_account` 해제 → `auth_session_cleanup` 기록 → 이 회원이 누른 `post_like` 삭제 → 팔로우 양방향 삭제 → 챌린지 인증·참여 hard delete와 인증 사진 삭제 기록(SCRUM-112) → 살아 있는 유료 구독 종료와 빌링키 삭제 필요 표시(SCRUM-129). 게시글·댓글과 다른 회원의 좋아요·관계, 등록한 챌린지는 남긴다. 상태·소셜 변경은 직접 SQL(MyBatis 매퍼)이다.
- **교착:** `DeadlockRetryTransaction`으로 전체를 최대 3회 실행한다. 모두 교착이면 예외가 나가고 커밋된 쓰기는 없다. Redis 세션 정리와 이미지 객체 삭제는 커밋 뒤에만 시도하며 실패하면 각 대기열 작업자가 다시 처리한다.
- **제공자 연결 폐기 기록(현재, SCRUM-27 3단계, 기본 꺼짐):** `app.oauth.revocation.worker.enabled=true`일 때만, 같은 트랜잭션에서 회원 행 잠금 뒤·소셜 해제 전에 활성 연결마다 `provider_revocation_outbox` 한 행을 넣는다. 소셜 재인증 증명과 같은 제공자·식별자이고 M-16에서 암호화한 access token이 있으면 `PENDING`, 그 밖(비밀번호 탈퇴·다른 제공자·token 없는 증명)은 `NEEDS_REAUTH`. 행은 탈퇴와 함께 커밋·롤백되고, 제공자 호출은 커밋 뒤 작업자만 한다. 꺼져 있으면(기본) 이전과 같다. 소셜 재인증을 prod에서 켜려면(4단계, 기본 꺼짐) 이 작업자가 검증된 키로 실제 켜져 있고 OAuth·FE 주소가 loopback이 아닌 https여야 하며, 아니면 기동을 거부한다. 기록·작업자 자체는 재인증과 별개로 켤 수 있다. 기동 통과는 운영 검증이 아니다. 상세: [SCRUM-27 3단계](../deployment/SCRUM-27-revocation-withdrawal.md), [4단계 운영 조건](../deployment/SCRUM-27-revocation-rollout.md)

**M-6 비밀번호 계정 경로** (`POST /api/v1/members/me/withdrawal`, `auth/service/WithdrawalService`)

| 요청·상태 | 응답 |
| --- | --- |
| 인증 없음·불량 | 401 공통 인증 오류 |
| `agreed`가 JSON `true`가 아님, `password`·`reauthToken` 중 정확히 하나가 아님(`null`은 생략), 문자열 아님·빈 값·1000자 초과 | 400 `INVALID_INPUT` |
| 비밀번호 불일치(72바이트 초과 포함) | 400 `INVALID_CURRENT_PASSWORD` |
| 비밀번호 시도 제한 | 429 `TOO_MANY_REQUESTS`+`Retry-After`. M-5와 카운터 공유(회원 5회·IP 30회/15분). API v2 M-6 오류 목록에는 없는 코드다 |
| 비밀번호 없는 계정이 `password` 전송 | 400 `REAUTH_REQUIRED` |
| `reauthToken` 전송, 소셜 재인증 꺼짐(기본) | 400 `REAUTH_TOKEN_INVALID` |
| `reauthToken` 전송, 소셜 재인증 켬(local·test, 또는 4단계 조건을 갖춘 prod) | M-17이 발급한 증명을 회원·세션·`auth_version`에 대해 1회 소비 → 같은 탈퇴 트랜잭션이 잠금 안에서 버전과 증명의 `(provider, subject)` 활성 연결을 재확인. 없음·만료·사용됨·다른 세션·연결 해제는 400 `REAUTH_TOKEN_INVALID`([SCRUM-27 소셜 탈퇴](../deployment/SCRUM-27-social-withdrawal.md)) |
| 대조 중·후 `auth_version` 변경, 이미 탈퇴 | 401 `AUTH_UNAUTHORIZED` |
| 저장소·트랜잭션 오류(교착 재시도 소진, 커밋 결과 불명 포함) | 503 `AUTH_STATE_UNAVAILABLE`. 커밋 결과 불명을 구분하는 계약 코드는 없다. 커밋됐다면 다시 보낸 요청은 401이다 |
| 성공 | 204, refresh 쿠키 삭제(발급과 같은 이름·Path·속성), `Cache-Control: no-store`. 오류 응답은 쿠키를 건드리지 않는다 |

**구현하지 않음·제한 (소셜 경로는 기본 꺼짐)**

| 항목 | 상태 |
| --- | --- |
| 소셜 재인증: M-15~M-18, 증명 발급·검증(W10) | 구현했으나 **기본 꺼짐**. local·test는 켜기만 하면 되고, prod는 SCRUM-27 4단계 가드 조건(폐기 작업자가 검증된 키로 실제 켜짐·loopback이 아닌 https 주소·켠 제공자)을 모두 갖출 때만 기동한다([4단계 문서](../deployment/SCRUM-27-revocation-rollout.md)). (4단계 전에는 prod에서 켤 수 없었다.) **(이 표를 쓸 때는 운영에서 켜지 않아 운영의 비밀번호 없는 계정이 탈퇴할 수 없었다.)** 후속: 2026-12-17 운영 QA 3-7에서 Google 본인 확인 → 이메일 코드 → 탈퇴 완료와 소셜 연결 해제를 확인했다(SCRUM-154, [BE PR #130](https://github.com/AgriHungry/agrihungry-back-spring/pull/130), [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)). 네이버 계정의 탈퇴 왕복은 확인하지 못했다. 상세·미결은 [SCRUM-27 소셜 탈퇴 문서](../deployment/SCRUM-27-social-withdrawal.md) |
| 제공자 연결 폐기와 재시도 기록 | (이전: 없음·보류.) **현재:** 로컬 구현, 기본 꺼짐 — 위 ‘제공자 연결 폐기 기록’과 [3단계 문서](../deployment/SCRUM-27-revocation-withdrawal.md). 소셜 재인증의 prod 활성화는 4단계 가드로 작업자 실제 켜짐·검증된 키·https 주소를 요구한다(기본 꺼짐, [4단계 문서](../deployment/SCRUM-27-revocation-rollout.md)). 실제 제공자·콘솔·FE 검증은 미결이다(후속: 소셜 재인증 왕복은 12-17 Google 운영 QA에서 동작했다. 운영의 실제 제공자 폐기 응답과 운영 스위치의 실제 값은 확인한 기록이 없다. [SCRUM-27 소셜 탈퇴 문서](../deployment/SCRUM-27-social-withdrawal.md) 후속 결과). 꺼져 있으면 `social_account.unlinked_at`은 DB 해제일 뿐이다 |
| SSE 연결의 즉시 종료 | 없음. 기존 연결의 주기적 재확인에 맡긴다(이 작업에서 검증하지 않음) |

제공자 연결 폐기의 재시도 기록은 API v2 탈퇴 처리가 같은 DB 트랜잭션에 요구하므로, 제공자 연동을 만들 때 이 트랜잭션에 더해야 한다(SCRUM-27 3단계에서 opt-in으로 더했다).

### 탈퇴 뒤 Redis 세션 정리 (W13, SCRUM-27)

- 코드: `auth/session/WithdrawnSessionCleanup`·`WithdrawnSessionCleanupScheduler`, `auth/mapper/SessionCleanupMapper`, `AuthSessionStore.purgeMember`. 스키마: `V202612041600__create_auth_session_cleanup.sql`. 검증: `WithdrawnSessionCleanupIntegrationTest`(Testcontainers MySQL 8.4·Redis 7.4, Redis 장애 중계). **내부 서비스를 직접 호출한 검증이다.**
- **차단은 DB, 정리는 사후.** 인증 차단은 커밋된 `WITHDRAWN`이 한다. 정리의 지연·실패는 탈퇴 결과와 재가입에 영향을 주지 않는다.
- **원자성.** `auth_session_cleanup`(회원당 1행, `member_id`·시도 횟수·다음 시각·마지막 실패 클래스명)을 탈퇴 트랜잭션에서 넣는다. 기록에 실패하면 탈퇴도 롤백된다. Redis 키·세션 id·토큰 해시는 DB에 저장하지 않는다.
- **즉시 시도.** 커밋 뒤 같은 요청 스레드에서 한 묶음을 시도하고 예외를 삼킨다. Redis가 응답하지 않으면 이 시도는 명령 제한(2초)까지 기다릴 수 있다. 커밋 결과를 알 수 없어 예외가 나간 경우에는 시도하지 않으며, 커밋됐다면 작업자가 처리한다.
- **작업자.** `app.auth.session-cleanup`(env `SESSION_CLEANUP_ENABLED`, 기본 켜짐, 1분, 한 실행에 최대 20묶음). 짧은 트랜잭션에서 `FOR UPDATE SKIP LOCKED`로 잠그고 1분 임대한 뒤, 트랜잭션 밖에서 Redis를 처리한다. 실패하면 2·4·8·16·32분, 이후 60분 간격으로 횟수 제한 없이 다시 시도하고, 그 실행은 첫 실패에서 멈춘다. 끄더라도 즉시 시도는 동작한다. 복원본·복제본 DB에서는 끈다.
- **한 묶음.** 회원 인덱스에서 sid를 최대 100개 읽고(`SRANDMEMBER`), Lua 스크립트 하나로 생성 차단 표식 저장 → 세션 HASH·`:used` 삭제 → 인덱스에서 sid 제거 → 남은 수 반환. 남은 수가 0이면 행을 지우고, 남으면 임대를 풀고 시도 횟수를 0으로 되돌린다. 세션이 이미 만료된 sid는 남은 `:used`와 인덱스 항목을 지운다. 다른 회원의 세션을 가리키는 항목은 인덱스에서만 뺀다. 인덱스가 비면 Redis가 키를 없앤다. 키 공간 전체를 훑지 않는다.
- **반복·중복.** 응답을 잃었거나, Lettuce가 같은 명령을 다시 보냈거나, 임대가 끝난 항목을 두 작업자가 겹쳐 처리해도 삭제 결과는 같다. 회원 id는 재사용하지 않으므로 재가입한 새 계정의 키는 대상이 아니다. 방어로, 항목의 회원이 `ACTIVE`면 Redis를 건드리지 않고 error 로그를 남긴 뒤 행을 버린다.
- **진행 중 로그인.** 탈퇴 커밋 전에 `ACTIVE` 확인을 통과한 로그인이 정리 뒤에 세션을 저장할 수 있다. 정리 스크립트가 `auth:member:{memberId}:closed`(24시간)를 남기고 세션 생성 스크립트가 이를 원자적으로 확인한다. 표식보다 먼저 저장된 세션은 인덱스에 있어 지워지고, 뒤의 생성은 거부되어 401 `AUTH_INVALID_CREDENTIALS`다. 회전·승격은 있는 세션만 바꾸므로 지운 세션을 되살리지 않는다.

**남은 한계**

| 한계 | 영향 |
| --- | --- |
| 커밋부터 첫 정리 성공까지 Redis 키가 남는다 | 그 키의 access·refresh는 MySQL 회원 상태 확인에서 거부된다. 이 사이에 늦게 끝난 로그인은 토큰을 돌려받을 수 있으나 같은 확인에서 거부된다 |
| 표식은 24시간, Redis에만 있다 | 로그인 하나가 24시간 넘게 멈췄거나, 정리 뒤 Redis가 표식을 잃은 상태에서 늦은 생성이 도착하면 키가 refresh TTL까지 남는다(인증은 불가) |
| 정리를 마친 뒤 Redis를 옛 스냅숏으로 복원 | 지운 키가 다시 생기며 다시 정리하지 않는다. TTL까지 남고 인증은 불가 |
| 회원 인덱스에 없는 세션 키 | 지우지 않는다(현재 생성·회전·승격 스크립트는 모두 인덱스에 넣는다). 인덱스가 유실되면 TTL로 사라진다 |
| 손상된 키(타입 불일치 등) | 그 회원의 항목은 계속 실패하며 `attempts`·`last_error`로 남는다. 알림·지표는 없다 |
| 진행 중 요청·SSE 연결 | 강제 취소하지 않는다 |
| 단일 Redis 노드 가정 | 스크립트가 여러 키를 함께 다룬다 |
| MySQL만 과거로 복원해 회원 id가 다시 발급되는 경우 | 남은 표식(24시간) 동안 그 id의 로그인이 거부될 수 있다. 기존 세션 키와의 충돌과 함께 복원 절차에서 Redis를 비워야 한다 |

**범위 경계**

- 이 문서와 W06 테스트는 스키마 제약(유일성 해제·롤백 시 유지)만 다룬다. 탈퇴 서비스·트랜잭션 조정은 W13, Redis 세션·인가 차단은 W08, 가입 흐름은 W07(이메일, 아래 ‘이메일 가입’)·W11(소셜)이 구현한다.
- 닉네임 반납은 D01과 무관하게 기존 활성 기준 유일성 동작을 따른다.

### 이후 작업으로 넘기는 항목

| 항목 | 담당 작업 |
| --- | --- |
| 최종 약관 문구·시행일 승인과 문서 버전 기록 활성화 | D02 승인 후(아래 W07 ‘가입 문서 버전’) |
| 세션 폐기 재시도 기록(탈퇴·비밀번호 재설정과 같은 트랜잭션) | W13 탈퇴(구현, 아래 ‘탈퇴 뒤 Redis 세션 정리’), W12 비밀번호 재설정(이 표를 쓸 때는 미구현, 이후 구현: §3.11) |
| 탈퇴 회원 개인정보 분리 보관·파기(백업·로그 포함) | 탈퇴 30일 뒤 DB 값 삭제는 SCRUM-143으로 구현(기본 꺼짐, [member-withdrawal-purge.md](member-withdrawal-purge.md)). 법정 보존 기록의 기한, 백업·로그는 미정 |

### 이메일 가입 (W07, SCRUM-21)

- 마이그레이션: `V202612010900__create_member_signup_consent.sql` (W15는 별도 번호 대역을 쓴다), `V202612031000__add_signup_consent_document_version.sql`
- 검증: `MemberSignupIntegrationTest`(HTTP 계약·저장·중복·재가입·동시 가입), `MemberInputPolicyTest`. 문서 버전은 아래 ‘가입 문서 버전’

```mermaid
erDiagram
    member ||--o| member_signup_consent : "가입 시 1건"
    member_signup_consent {
        BIGINT member_id PK,FK
        TINYINT terms_accepted "필수, CHECK = 1"
        TINYINT privacy_accepted "필수, CHECK = 1"
        TINYINT marketing_accepted "선택, 없으면 0"
        VARCHAR(32) document_version "NULL: 버전 확인 불가"
        DATETIME(6) accepted_at "KST"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

| 항목 | 구현 |
| --- | --- |
| API | 공개 `GET /api/v1/members/email-availability?email=`, `GET /api/v1/members/nickname-availability?nickname=` → 항상 `{available, reason}`(`reason`은 `null` 또는 `DUPLICATED`, **활성 회원 기준**). `POST /api/v1/members` → 201 `{memberId,email,nickname,createdAt(+09:00)}` + `Location: /api/v1/members/{id}`(조회 API M-7은 별도 작업) |
| 이메일 | `trim` + `toLowerCase(Locale.ROOT)` 후 비어 있지 않고 이메일 형태이며 255자 이하. 중복 비교는 DB 콜레이션을 따른다 |
| 닉네임 | 한글 완성형·영문·숫자 2~12자, 공백 제거하지 않음 |
| 비밀번호 | 유니코드 코드포인트 10자 이상, UTF-8 72바이트 이하, 문자 종류 강제·공백 제거 없음. 인코딩 전에 거부. `DelegatingPasswordEncoder`(`{bcrypt}`), 의존성은 `spring-security-crypto`만 |
| 약관 | `terms`·`privacy`가 `true`가 아니거나 `agreements`가 없으면 400 `TERMS_REQUIRED`. `marketing`은 선택(없으면 `false`). 문서 버전 `agreements.documentVersion`은 아래 ‘가입 문서 버전’ |
| 원자성 | 회원과 `member_signup_consent`를 한 트랜잭션에 저장한다. 약관 동의 기록 실패 시 회원도 롤백 |
| 오류 | 입력 오류 400 `INVALID_INPUT`(+`errors`), 409 `EMAIL_DUPLICATED`/`NICKNAME_DUPLICATED`. 동시 요청은 MySQL 오류 1062와 제약 이름(`uk_member_active_email`, `uk_member_active_nickname`)이 모두 일치할 때만 409로 변환하고, 그 외 DB 오류는 500으로 남긴다 |
| 가입 후 | 로그인·토큰·세션·쿠키를 만들지 않는다. `email_verified_at`은 `NULL` |
| 재가입 | 탈퇴 회원은 중복에서 제외되며 새 `member.id`로 가입한다(D01). 이전 회원의 동의 기록은 그대로 남는다 |

**수동 확인·미확정 항목 (구현하지 않음, 준비 완료로 간주하지 않는다)**

| 항목 | 상태 |
| --- | --- |
| 최종 약관·개인정보 처리방침 문구 | 미확정. 화면·법무 확인 필요 |
| 운영 문서 버전 | 저장 컬럼과 검증은 구현했고 **기본은 꺼져 있다**(승인 버전 없음). `v1` 원문 승인·게시·시행일은 미확정이다 |
| 가입·가용성 조회 요청 제한(D04) | W08(SCRUM-22)에서 가용성 조회(A-1·A-2)만 IP 30회/분으로 구현했다(아래 ‘W08 구현 계약’). 가입(`POST /members`) 제한은 D04에 포함되지 않아 구현하지 않았다 |
| 이메일 소유 확인(인증 메일) | 이 작업 범위 밖. 가입 직후 `email_verified_at`은 `NULL`. API v2 §1은 이메일 가입(A-3)의 형식·중복 검사만 유지하고 **가입 단계의 메일 인증은 생략**한다고 적었으므로 현재 구현과 일치한다. 소셜 가입(A-9)은 제공자 메일이 없거나 검증을 확인할 수 없을 때 A-13/A-14의 메일 인증(`EMAIL_VERIFICATION_REQUIRED`)이 있어 흐름이 다르다(§3.3 흐름별 표). 코드·증명 규칙은 §3.3이다. `email_verified_at`은 소셜 최초 가입이 A-14를 실제로 마친 경우에만 그 확인 시각으로 채운다(‘소셜 로그인 분기와 최초 가입’, §3.8-13). 이메일 가입은 계속 `NULL` |
| 소문자 정규화와 콜레이션 | 실제 운영 DB 콜레이션이 `utf8mb4_0900_ai_ci`인지 배포 전 확인 필요 |

`member_signup_consent`는 `member`를 참조하는 FK가 있으므로 회원 행을 직접 `DELETE`하는 테스트는 동의 기록을 먼저 지워야 한다. (W06 `MemberSchemaTest`는 동의 기록을 만들지 않아 영향 없음)

#### 가입 문서 버전 (SCRUM-21, Notion D02)

> 후속 결과 (2026-12-23 기준): 이 절은 `v1`을 기준으로 쓴 기록이다. 이후 가입 문서 v2·v3가 만들어졌고(FE `tests/signupDocuments.test.mjs`의 번들 v2·v3 검증), 2026-12-17 운영 QA 1-3은 문서 v3 동의로 가입을 확인했다. v3는 탈퇴 30일 뒤 개인정보 정리를 반영하기 위한 개정이다([member-withdrawal-purge.md](member-withdrawal-purge.md) ‘남은 일’). 운영 BE의 `SIGNUP_DOCUMENT_VERSION` 값은 이 저장소에 없어 이 문서에서 확인하지 않았다. 아래 `v1` 원문·시행일 ‘미확정’ 표기는 작성 시점의 상태다.

D02의 방향: 승인한 가입 문서 묶음은 `v1`과 시행일로 관리하고, 가입 시 실제 노출 버전과 동의 여부·시각을 저장하며, 확인할 수 없는 기존 가입에는 버전을 소급하지 않는다. **`v1` 원문 승인·게시·시행일은 아직 확정되지 않았다.** 코드·마이그레이션·기본 설정은 어떤 버전도 승인된 것으로 두지 않으며, 테스트의 `v1`은 테스트 전용 값이다.

**저장.** `member_signup_consent.document_version VARCHAR(32) NULL`. `NULL`은 ‘확인 불가’다. `DEFAULT`와 백필이 없으므로 기존 행과 버전을 보내지 않은 가입은 `NULL`이다. 필수 동의와 시각은 기존 `terms_accepted`·`privacy_accepted`·`accepted_at`이다.

**요청.** `POST /api/v1/members`의 `agreements.documentVersion`(선택 필드, JSON 문자열). 응답 형식은 바뀌지 않는다. 필드 이름과 오류 코드는 API v2 A-3에 아직 없는 **BE 제안(잠정)**이다.

| 설정(`SIGNUP_DOCUMENT_VERSION` / `…_REQUIRED`) | 필드 없음·`null` | 설정한 버전과 정확히 같음 | 그 밖의 문자열(빈 값·공백·대소문자 차이 포함) |
| --- | --- | --- | --- |
| 비어 있음 / `false` (**기본**) | 201, `NULL` | (설정한 버전이 없다) | 400 `TERMS_VERSION_MISMATCH` (`v1` 포함) |
| `v1` / `false` (전환) | 201, `NULL` | 201, `v1` | 400 `TERMS_VERSION_MISMATCH` |
| `v1` / `true` (필수) | 400 `TERMS_VERSION_MISMATCH` | 201, `v1` | 400 `TERMS_VERSION_MISMATCH` |
| 비어 있음 / `true` | 기동 거부 | | |

- 문자열이 아닌 값(숫자·boolean·객체·배열)은 400 `INVALID_INPUT`이다. 필수 동의가 없으면 버전보다 `TERMS_REQUIRED`가 먼저다. 거부한 요청은 회원·동의를 만들지 않는다.
- 설정 값 형식은 영문·숫자로 시작하는 32자 이하의 `[A-Za-z0-9._-]`이다. 어긋나면(앞뒤 공백·줄 끝 주석 포함) 기동을 거부한다.
- **보장 범위.** 서버는 보낸 문자열이 승인 설정과 같은지만 확인한다. 사용자가 그 원문을 실제로 봤는지는 증명하지 못한다. FE가 화면에 보여 주는 원문과 버전 값을 함께 묶어 배포해야 한다.
- 문서 원문·시행일은 DB에 없다. 버전 → 원문·시행일 대응은 D02와 문서 보관본에 남기고, 한 번 기록에 쓴 버전 문자열은 다른 원문에 다시 쓰지 않는다.
- 소셜 가입(A-9, `POST /api/v1/auth/oauth2/signup`)도 내부 서비스(`SocialSignupService`)에서 같은 검증을 적용한다.

**배포·이행 순서** (운영 배포는 이 작업에서 하지 않았다)

| 단계 | 할 일 | 상태 |
| --- | --- | --- |
| 1 | BE 배포(설정은 비움). Flyway가 NULL 컬럼을 추가한다. 배포 전 DB 백업은 기존 운영 절차를 따른다. 기존 FE 요청은 그대로 201이다 | FE 변경 없이 가능 |
| 2 | 문서 원문 승인, 버전·시행일·게시 URL 확정, FE·BE 계약(필드·오류 코드) 합의, API v2 A-3 갱신 | **미확정(선행 조건)** |
| 3 | 시행일 이후 BE에 `SIGNUP_DOCUMENT_VERSION=<승인 버전>`, `…_REQUIRED=false`를 넣고 재기동. **FE가 버전을 보내기 전에** 해야 한다(순서가 바뀌면 새 FE의 가입이 모두 400) | 2 이후 |
| 4 | FE 배포: 승인 원문을 표시하고 그 버전을 `agreements.documentVersion`으로 보낸다. `TERMS_VERSION_MISMATCH`는 새로고침 안내로 처리하고 버전을 바꿔 자동 재전송하지 않는다 | 3 이후 |
| 5 | 합성 가입으로 저장된 버전·동의·시각을 승인본과 대조하고, FE 배포 뒤에도 `NULL` 가입이 생기는지 확인한다 | 4 이후 |
| 6 | `…_REQUIRED=true`. 같은 때에 버전 없이 가입하는 `deploy/smoke.sh`, `scripts/ci/app-rollback-check.sh`, SCRUM-77 리허설 명령에 버전을 넣는다(넣지 않으면 가입 단계가 400) | 5 이후 |

3단계 전과 3~6단계의 버전 없는 가입은 `NULL`로 남으며 나중에 채우지 않는다.

**되돌리기**

- FE를 버전 없는 이전 판으로 되돌리려면 먼저 `…_REQUIRED=false`로 바꾼다. FE가 버전을 보내는 동안에는 `SIGNUP_DOCUMENT_VERSION`을 비우지 않는다.
- BE 앱만 이전 이미지로 되돌려도 컬럼은 남기며 지우지 않는다. 이전 앱의 INSERT는 `NULL`이 된다. 이전 앱은 모르는 필드인 `documentVersion`을 오류 없이 무시할 것으로 예상한다(이전 이미지로 확인하지 않았다). 그 기간의 노출 버전은 복구할 수 없으므로, FE가 이미 버전을 보낸다면 되돌리기 전에 가입을 계속 받을지 결정한다.
- `scripts/ci/app-rollback-check.sh`는 고정한 이전 커밋과 마이그레이션이 같아야 한다. SCRUM-32에서 `PREVIOUS_SHA`를 이 마이그레이션이 들어 있는 `dev` 병합 `58e7d12`로 올렸고, SCRUM-36 마이그레이션(`V202612041000`) 뒤에는 `81e80d8`로, 알림 인덱스 마이그레이션(`V202612041500`, PR #51) 뒤에는 `dev`의 `2b1760a`로 다시 올렸다. `2b1760a` 이후에 앱 소스를 바꾼 커밋이 없는 head에서는 이전·현재의 `src/main`·`pom.xml`이 같아, 점검은 재배포 절차와 상태 보존만 확인한다([SCRUM-79](../verification/SCRUM-79-isolated-app-rollback.md)). 또한 이 점검은 이 컬럼을 모르는 앱으로의 롤백을 확인하지 않는다.

**결정이 필요한 항목** (현재 구현은 되돌리기 쉬운 쪽을 택했다)

| 항목 | 선택지 | 현재 |
| --- | --- | --- |
| `v1` 원문·시행일·게시 | D02 승인 | 미확정. 설정 비움 |
| 요청 필드·오류 | `agreements.documentVersion` + 400 `TERMS_VERSION_MISMATCH` / 다른 이름·상태 | 앞의 안(잠정) |
| 버전 없는 가입 | FE 확인 뒤 필수화(권장) / 계속 허용(`NULL` 가입이 계속 생긴다) | 설정으로 선택, 기본 허용 |
| 다음 버전(`v2`) 전환 | 승인 버전 하나만, FE·BE 동시 전환(열려 있던 이전 화면의 가입은 400) / 유예 기간 동안 이전 버전도 허용 | 하나만 |
| 시행일 관리 | D02·문서 보관본에서 대응, 시행일에 설정 투입 / 설정에 시행 시각 추가 / 문서 버전 테이블 | 첫째 안 |
| 버전 `NULL` 기존 회원 | 그대로 둔다 / 재동의를 받는다(회원당 1건인 현재 표와 별도의 동의 이력 설계 필요) | 그대로 둔다 |
| 동의 기록 보유·파기 | D02·D25 | 이 작업에서 정하지 않았다 |

### 소셜 로그인 분기와 최초 가입 (W11, SCRUM-25 첫 조각)

분기와 가입의 서버 안쪽이다. A-7·A-8의 HTTP 경로, 제공자 어댑터, OAuth state, 콜백 리다이렉트·쿠키, A-9 HTTP(증명 쿠키·Origin 검사·응답·단계 경계)는 [소셜 로그인 롤아웃 문서](../deployment/SCRUM-25-oauth-rollout.md)에 있고 기본은 꺼져 있다. A-13·A-14(가입 이메일 확인)는 구현했고 **별도 설정으로 기본 꺼짐**이다(롤아웃 문서 §2.1, 코드·한도 값은 팀 확인 전 잠정).

**신뢰 경계.** 입력 `VerifiedProviderIdentity(provider, subject, email, emailVerified)`는 서버가 제공자 콜백을 검증한 뒤에만 만든다. `emailVerified`는 어댑터가 제공자의 검증을 확인할 수 있을 때만 참이며, Google은 검증한 ID 토큰의 `email_verified`가 참일 때만, 네이버는 근거가 없어 항상 거짓이다.

**분기 (`SocialLoginService`, API v2 A-8 상태).** 위에서부터 처음 맞는 것을 적용한다.

| 조건 | 결과 |
| --- | --- |
| 제공자 없음, subject가 공백 없는 ASCII 1~255자가 아님 | `FAILED` |
| 활성 `(provider, subject)` 연결 + 활성 회원 | `SUCCESS`: W08과 같은 새 기기 세션(`AuthService.openSession`). 이메일은 보지 않는다 |
| 위 연결의 회원이 비활성이거나 탈퇴 정리가 닫은 회원 | `FAILED` |
| 이메일 없음·미검증·가입 이메일 형식 아님 | `NEED_EMAIL_VERIFICATION`. A-13·A-14가 켜져 있으면 확인 대기 증명(제공자 이메일 미저장)을 발급하고, 꺼져 있으면 증명 미발급 |
| 정규화 이메일의 활성 회원 있음 | `EMAIL_CONFLICT`. 자동 연결하지 않는다 |
| 그 밖 | `NEED_PROFILE`: 가입 증명 발급 |

**가입 증명 (`SocialSignupProofStore`).** 256비트 난수. Redis `auth:social-signup:proof:<증명 SHA-256>` HASH(`provider`, `subject`, `email`, `expiresAt`)이며 증명 원문은 저장하지 않는다. subject·이메일은 계정 생성에 필요해 수명 동안 값 그대로 둔다. 확인·소비는 Lua 한 번이고 만료는 주입한 `Clock`으로 판정한다. **[잠정]** 유효 10분(API v2는 ‘짧은 유효기간’만 정한다). 같은 식별자에 증명이 여러 개 있을 수 있으며 중복 계정은 UNIQUE가 막는다. 어느 하나로 가입한 뒤 탈퇴하면, 남은 증명은 만료 전까지 다시 가입에 쓸 수 있다.

**최초 가입 (`SocialSignupService`, A-9).** 증명 확인(비소비) → 닉네임 형식·필수 약관·문서 버전(W07과 같은 규칙)·식별자·이메일·닉네임 중복 검사 → 증명 소비 → `member`(`password_hash` `NULL`, `email_verified_at`은 아래 ‘가입 이메일 확인’의 A-14 확인 시각 또는 `NULL`)·`social_account`·`member_signup_consent`를 한 트랜잭션(교착이면 재시도)으로 저장. 세션은 만들지 않는다.

| 상황 | 응답 코드 | 증명 |
| --- | --- | --- |
| 증명 없음·만료·사용됨, 식별자가 이미 가입됨 | `SIGNUP_TOKEN_INVALID` | — |
| 확인 대기 증명인데 A-14 전 | `EMAIL_VERIFICATION_REQUIRED` | 남음 |
| 닉네임 형식 / 약관 / 문서 버전 / 닉네임 중복(사전 검사) | `INVALID_INPUT` / `TERMS_REQUIRED` / `TERMS_VERSION_MISMATCH` / `NICKNAME_DUPLICATED` | 남음 |
| 이메일 선점(사전 검사) | `SOCIAL_EMAIL_CONFLICT` | 남음 |
| 소비 뒤 UNIQUE 경합 | `SOCIAL_EMAIL_CONFLICT` / `NICKNAME_DUPLICATED` / `SIGNUP_TOKEN_INVALID` | 소비됨 |
| 소비 뒤 그 밖의 DB 실패·커밋 결과 불명 | 500 (전용 코드 없음) | 소비됨 |
| 증명 저장소 장애 | 503 `AUTH_STATE_UNAVAILABLE` | 소비 응답을 못 받으면 불명 |

소비한 증명은 되살리지 않는다. 따라서 소비 뒤 닉네임 경합으로 `NICKNAME_DUPLICATED`를 받은 사용자도 소셜 로그인부터 다시 해야 한다. A-9 HTTP는 증명 쿠키를 201에서만 지우므로 쿠키가 남아도 증명이 유효하다는 뜻은 아니다. 소비 전 검사 실패만 입력을 고쳐 다시 보낼 수 있고, 소비·커밋 결과가 불확실하거나 소비 뒤 실패면 자동 재전송 없이 제공자 로그인부터 다시 한다(단계 경계와 FE 처리는 [롤아웃 문서 §2](../deployment/SCRUM-25-oauth-rollout.md)).

**가입 이메일 확인 (A-13·A-14, `SocialSignupEmailService`).** 확인 대기 증명(`emailCheck=1`, `email` 빈 값)에 6자리 코드의 HMAC·보낸 주소·만료·실패 횟수·재발송 시각을 같은 HASH로 둔다. A-14가 성공하면 같은 Lua 실행에서 `email`에 보낸 주소를, `emailVerifiedAt`에 그 확인을 판정한 서버 시각(주입한 `Clock`의 epoch ms)을 기록하고 코드 필드를 지운다(새 증명 없음, TTL 유지). 이후 A-9는 위 표와 같다. 이 경로의 `social_account.provider_email`은 `NULL`.

**`email_verified_at` (SCRUM-25, §3.8-13 권장 로컬 구현).** 팀 메모의 권장안을 로컬 범위로 구현한 것이며, 제공자 이메일 주장의 취급과 기존 행(배포 전 기록) 처리는 확정되지 않았다. A-9는 확인 대기 증명(`emailCheck=1`)이 가진 `emailVerifiedAt`을 KST `LocalDateTime`으로 바꿔 같은 가입 트랜잭션의 `member` INSERT에 넣는다. 가입 시각이 아니라 A-14 시각이므로 A-9가 늦어도 값은 같다.

| 경우 | `email_verified_at` |
| --- | --- |
| A-13 → A-14 성공 → A-9 | A-14 성공 시각(한 번만 기록. 확인 뒤 A-13·A-14는 거부되므로 재발송·재시도·A-9 사전 검사 실패로 바뀌지 않는다) |
| A-8 `NEED_PROFILE`(제공자 `email_verified` 주장만) | `NULL`. 제공자 검증은 서비스 소유 확인이 아니다 |
| 코드 틀림·만료·잠김(A-14 미성공) | 증명에 시각 없음, A-9는 `EMAIL_VERIFICATION_REQUIRED` |
| 배포 전에 A-14를 마친 진행 중 증명(필드 없음)·값이 epoch ms가 아님 | `NULL`. 가입은 그대로 된다(혼합 배포 호환, 값을 추정하지 않음) |
| 새 이메일 가입(A-3) | `NULL` |
| 기존 행 | 값을 바꾸지 않는다(백필·초기화 없음) |

이 값은 M-18 수신 주소 조건 중 하나일 뿐이다. `email_verified_at`이 `NULL`이어도 이 확인 기록의 제공자·식별자와 같은 활성 연결의 `provider_email`이 `member.email`과 같으면(정규화 후 비교) M-18이 `member.email`로 보내고, M-17은 같은 판단으로 주소를 골라 코드를 확인한다(2026-12-17 결정, SCRUM-154). 탈퇴가 성공해도 `email_verified_at`은 채우지 않는다. 연결에 `provider_email`이 없거나 두 주소가 다르거나 연결이 해제됐으면 503 `REAUTH_UNAVAILABLE`이다. M-18은 Google 재인증 시도가 실제로 `NEED_EMAIL_CODE`에 들어간 경우에만 쓰이며 기존 통제(확인 기록·연결 일치·한도 등, [SCRUM-27 문서 §3·§4](../deployment/SCRUM-27-social-withdrawal.md))를 모두 통과해야 한다. 네이버 재인증은 `NEED_EMAIL_CODE`를 내지 않는다. 테스트의 네이버 A-14 가입 픽스처는 DB 컬럼과 재인증 조회(`findReauthTarget`)의 경계만 확인하며, 네이버 회원이 Google M-18을 쓸 수 있다는 뜻이 아니다. 실제 제공자·SMTP 연동 확인과 기존 행의 확인 기록 처리는 이 범위 밖이며 미결이다. 값·응답·실패 처리는 [롤아웃 문서 §2.1](../deployment/SCRUM-25-oauth-rollout.md).

**남은 결정·작업.** 제공자 자격 증명 등록, 증명 TTL 확정, A-13·A-14 잠정 값(6자리·5분·발급당 5회·60초·수신 주소 5회/시간·IP 20회/시간)과 상태 코드의 팀 확인(§3.8-15·18), A-9 요청 제한, 제공자 이메일 주장의 취급, 이메일 가입·재설정 등 A-14 밖 흐름의 `email_verified_at` 설정 여부와 기존 행 처리(§3.8-13. 검증 이메일 경로의 `social_account.provider_email`은 가입 당시 제공자 검증을 확인한 주소이며 `email_verified_at`으로 쓰지 않는다. A-14 경로의 `provider_email`은 `NULL`이다. M-18은 `provider_email`이 `member.email`과 같을 때만 그 주소로 보낸다. 마이그레이션에 적힌 컬럼 주석 ‘검증 여부와 무관하게 참고용’은 이 서술과 다르며, 이 문단이 기준이다).

검증: `SocialAuthIntegrationTest`(Testcontainers MySQL 8.4 + Redis 7.4), `SocialSignupProofStoreTest`, `SocialSignupEmailIntegrationTest`.

## 2. Redis 인증 세션 (W08, SCRUM-22 구현 — 계약은 아래 ‘W08 구현 계약’)

Allowlist 방식이다. 세션이 Redis에 없으면 인증을 거부한다. 서버는 `noeviction`을 사용하고, 조회·저장 실패는 503 `AUTH_STATE_UNAVAILABLE`, 정상 조회에서 세션 없음·폐기는 401 `AUTH_UNAUTHORIZED`로 구분한다.

| 키 | 타입 | 내용 | TTL |
| --- | --- | --- | --- |
| `auth:session:{sessionId}` | HASH | `memberId`, `refreshHash`(현재 refresh token SHA-256, Base64url), `authVersion`, `createdAt`, `rotatedAt`, `refreshExpiresAt` | refresh 만료 시각(최대 14일). 회전 시 새 만료로 갱신 |
| `auth:session:{sessionId}:used` | SET | 소비된(회전 전) refresh token 해시 | 세션 키와 같음 |
| `auth:member:{memberId}:sessions` | SET | 회원의 `sessionId` 목록(전체 기기 차단용) | 회원 세션 중 가장 늦은 만료. 세션 생성·회전 시 연장 |
| `auth:member:{memberId}:closed` | STRING | 탈퇴 정리가 남기는 세션 생성 차단 표식(위 ‘탈퇴 뒤 Redis 세션 정리’) | 24시간 |

- `sessionId`는 로그인마다 새로 만드는 난수(UUID)다. access token(30분)에 `sid` 클레임으로 넣는다. 세션 TTL은 ‘가장 늦게 만료되는 유효 토큰까지’이므로 refresh 만료가 기준이다.
- refresh token 원문은 저장하지 않는다. HttpOnly 쿠키(`HttpOnly; SameSite=Lax; Path=/api/v1/auth`)로만 전달한다. `Secure`는 설정(`app.auth.cookie.secure`)을 따른다: local 프로필(HTTP)만 false, 기본값·prod 프로필은 true. 허용되는 자격 증명과 우선순위는 D05(아래), 운영 환경의 전달 방식은 D26 확정 전까지 미확정이다. 운영 도메인 `agrimate.site` 구매는 확인되어 도메인 미확보 보류는 해제됐고 Notion D26·D28 상태는 ‘논의 중’이다. 같은 사이트 하위 도메인 방향은 수용됐지만 구체적 FE/API 호스트명, DNS 관리, 인증서, 배포, CORS/쿠키 정책, 실제 브라우저 확인은 **검증하지 않았고** 전체가 완료된 것이 아니다. 따라서 D26(주소 구조·쿠키 전달 방식)은 주소 구성이 실제로 확인되고 결정되기 전까지 미확정이며, `SameSite=Lax` host-only 쿠키·허용 Origin 값은 그때 다시 확인한다. 어떤 경우에도 위 Redis 키 설계는 바뀌지 않는다.
- 소비된 해시는 세션이 유효한 동안 확인할 수 있어야 하므로 `:used` 집합의 TTL을 세션과 맞춘다.

### 흐름

| 동작 | 처리 |
| --- | --- |
| 로그인(A-4) | 세션 HASH 생성 → `:sessions`에 추가. 저장 실패 시 토큰을 발급하지 않음(503) |
| 보호 요청 | JWT 서명·만료 검증 → `auth:session:{sid}` 존재, `authVersion` 일치, MySQL 회원 `ACTIVE` 확인 |
| 재발급(A-5) | Lua 스크립트로 원자 처리: ① 제시 해시 = `refreshHash`(그리고 `authVersion` 일치) → 이전 해시를 `:used`에 넣고 새 해시로 교체, 세션 키·`:used` TTL 갱신(같은 만료), `:sessions`에 추가하고 만료는 **늘리기만** ② 제시 해시 ∈ `:used` → 그 세션의 세션 키·`:used` 삭제·`:sessions`에서 제거 후 `AUTH_REFRESH_REUSED` ③ 그 외·세션 없음 → `AUTH_UNAUTHORIZED`. 유예시간 0. 호출 전에 MySQL 회원 `ACTIVE`·`auth_version`을 확인한다 |
| 로그아웃(A-6) | D05(아래). 현재 `sid`의 세션 HASH·`:used` 삭제, `:sessions`에서 제거. usable 자격 증명이 없으면 204 |
| 탈퇴(M-6) | MySQL 탈퇴+소셜 해제+Redis 정리 재시도 기록을 단일 트랜잭션으로 커밋(M-6 성공은 커밋 필요, 이후 기존 인증은 회원 상태로 차단되어 Redis 정리 완료를 기다리지 않음) → `:sessions`의 모든 세션 삭제. 실패 시 같은 트랜잭션에서 저장한 재시도 기록으로 다시 삭제. 외부 제공자 revocation은 W13이 별도 처리 |
| 비밀번호 재설정(A-12) | **구현(§3.11)**: 증명을 소비한 뒤 새 비밀번호와 `auth_version` 증가를 한 트랜잭션에 커밋 → 버전 불일치로 기존 세션 즉시 무효. 재설정 서비스(`PasswordResetService`)는 Redis 세션 삭제나 정리 기록을 따로 만들지 않는다. 버전 인식 정리는 *제안*으로 남아 있다(§3.5·§3.7.2) |
| 비밀번호 변경(M-5) | **구현(§3.4.1)**: 토큰 버전 조건부 UPDATE로 해시 교체·`auth_version` 증가 커밋 → 현재 Redis 세션을 새 버전으로 승격하고 새 자격 증명 발급, 다른 세션은 버전 불일치로 무효. 다른 세션의 Redis 일괄 정리는 구현하지 않음(TTL) |
| 전체 로그아웃 | **승인·미구현**: 모든 세션 무효화. *제안*: 토큰 버전 조건부 `auth_version` 증가, 정리는 버전 인식 방식 (§3.6) |

- 폐기된 세션은 복구하지 않는다. Redis 데이터가 유실되면 다시 로그인한다.
- 동시 재발급은 FE가 탭 내 Promise 공유와 Web Locks로 직렬화한다(35 v2 FE 재발급 기준안). 서버는 유예시간 없이 두 번째 요청을 재사용으로 처리한다.

### W08 구현 계약 (SCRUM-22)

- 코드: `com.agrihungry.auth` (`controller`·`service`·`session`·`token`·`ratelimit`·`security`·`config`)
- 검증: `AuthIntegrationTest`(Testcontainers MySQL 8.4 + Redis 7.4, 인수 케이스 전체), `AccessTokenServiceTest`, `RedisFailureTest`, `RefreshTokenCodecTest`, `RefreshCookieFactoryTest`, `ClientIpResolverTest`

**API (`/api/v1/auth`)**

| API | 요청 | 성공 | 오류 |
| --- | --- | --- | --- |
| A-4 `POST /login` | `{email, password}` (이메일은 trim+소문자 정규화) | 200 `{accessToken, tokenType:"Bearer", expiresIn:1800}` + `Set-Cookie`(refresh) | 400 `INVALID_INPUT`, 401 `AUTH_INVALID_CREDENTIALS`(비밀번호 불일치·없는 이메일·탈퇴·비밀번호 없는 계정 모두 같은 응답), 429 `TOO_MANY_REQUESTS`+`Retry-After`, 503 `AUTH_STATE_UNAVAILABLE` |
| A-5 `POST /refresh` | 쿠키 + `Origin` + `application/json` `{}` | 200 A-4와 같은 본문 + 회전된 쿠키 | 401 `AUTH_UNAUTHORIZED`(쿠키 없음·형식 오류·세션 없음·불일치·비활성 회원·버전 불일치), 401 `AUTH_REFRESH_REUSED`, 503 `AUTH_STATE_UNAVAILABLE`, 503 `AUTH_REFRESH_OUTCOME_UNKNOWN` |
| A-6 `POST /logout` | 선택 `Authorization: Bearer`, 선택 쿠키, `Origin`, `application/json` `{}` | 204 + 쿠키 삭제 | 400 `INVALID_INPUT`(서로 다른 세션의 자격 증명), 503 `AUTH_STATE_UNAVAILABLE`(쿠키 삭제 안 함) |

- 토큰이 담긴 응답은 `Cache-Control: no-store`. 비밀번호·토큰·해시는 로그와 오류 메시지에 남기지 않는다(`toString` 마스킹, Redis 오류는 예외 클래스명만 기록).
- A-5·A-6 Origin: 세션을 읽기 전에, Spring `CorsFilter`보다 앞에서 `Origin`이 `app.cors.allowed-origins`(쉼표 구분, `*` 금지)의 값과 **정확히** 같은지 확인한다(불일치·중복 → ProblemDetail 403 `AUTH_FORBIDDEN`). A-5는 항상 Origin이 필요하다. A-6은 refresh 쿠키가 실려 있으면 필요하고, 쿠키가 없는 Bearer 전용·빈 자격 증명 요청은 Origin 없이도 허용하되 Origin이 있으면 일치해야 한다. 이후 모든 A-5·A-6에 대해 `application/json`이 아니면 415 `UNSUPPORTED_MEDIA_TYPE`, 본문이 `{}`가 아니면 400 `INVALID_INPUT`(W04 오류 형식 그대로). 쿠키는 SameSite=Lax와 이 확인으로 방어하며 CSRF 토큰은 쓰지 않는다.
- CORS: `/api/v1/**`에 설정된 origin만 정확히 허용(자격 증명 허용, `Retry-After` 노출, 메서드 GET·POST·PUT·PATCH·DELETE·OPTIONS, 헤더 Authorization·Content-Type·Accept). 허용되지 않은 Origin의 요청·preflight는 Spring CorsFilter가 403(본문 없는 일반 응답)으로 거부하며, ProblemDetail 403은 위 A-5·A-6 Origin 확인에만 적용된다.
- 쿠키 삭제는 발급과 같은 이름·Path·속성(`HttpOnly; SameSite=Lax; Path=/api/v1/auth`, Secure는 설정대로)에 `Max-Age=0`이다. A-5의 401 두 코드와 A-6 정상 완료(204)에서만 지우고, 503·400에서는 지우지 않는다.

**access token (HS256 JWT, 30분)**

- 클레임: `iss`(`app.auth.jwt.issuer`), `sub`(회원 id), `sid`, `auth_version`, `iat`, `exp`, `jti`. `iat`·`exp`는 JWT 규격상 초 단위이므로 발급 시각을 초로 내려 계산한다. 헤더 알고리즘은 HS256으로 고정(`none`·HS384/512 거부), 서명·`iss`·`sub`·`sid` 형식·`auth_version`·`exp` 검증 후에만 신뢰한다.
- 서명 키: `JWT_SECRET`(Base64, 디코딩 32바이트 이상). `application.yml`에 기본값이 없어 환경 변수가 없거나 형식이 틀리면 기동하지 않는다. 테스트 키는 `src/test/resources/application-test.yml`에만 있다.
- 보호 요청: JWT → Redis 세션(`sid`·회원·`authVersion` 일치) → MySQL 회원 `ACTIVE`·`auth_version` 일치. 모두 통과해야 인증된다. `exp`가 지난 토큰은 서명이 맞고 **위 세션·회원·버전 검사까지 통과할 때만** 401 `AUTH_TOKEN_EXPIRED`이고, 그 밖에는 401 `AUTH_UNAUTHORIZED`다. 조회 오류는 503 `AUTH_STATE_UNAVAILABLE`.
- 보호/선택 인증(이후 작업용): 체인은 기본 `permitAll`이며 유효한 Bearer가 있으면 `AuthenticatedMember`를 채운다(선택 인증, 불량·만료 토큰은 비로그인으로 처리해 기존 공개 API를 깨지 않는다). 보호 경로는 `@PreAuthorize("isAuthenticated()")`/`hasRole(...)`를 붙이며 거부 시 401(위 사유)·403 `AUTH_FORBIDDEN`·503이 ProblemDetail로 나간다. `/api/v1/auth/**`는 Bearer 필터를 거치지 않는다.

**refresh token·세션**

- 쿠키 값 `<sid>.<secret>`: `sid`는 난수 UUID(locator), `secret`은 256비트 난수. 서버에는 토큰 전체의 SHA-256(Base64url)만 저장한다. 키 형식이 맞지 않는 값은 Redis에 접근하지 않는다.
- 생성·회전/재사용·폐기는 각각 Lua 스크립트 한 번(원자). 생성·폐기의 결과가 `null`(확인 불가)이면 성공으로 보지 않고 503 `AUTH_STATE_UNAVAILABLE`이다. Boot 기본 사용자 자동 구성(`UserDetailsServiceAutoConfiguration`)은 제외했다. 세션 TTL은 14일(`app.auth.refresh.ttl`)이며 회전할 때마다 새로 14일로 갱신하고 `:used`는 같은 만료를 쓴다. 회원 인덱스는 만료를 늘리기만 한다.
- 재발급 실패 구분: 회전 명령을 보내기 **전**의 Redis·MySQL 조회 실패는 503 `AUTH_STATE_UNAVAILABLE`(FE가 안전하게 재시도 가능), 회전 명령을 보낸 **뒤**의 실패(타임아웃·연결 끊김 등)는 결과를 알 수 없어 503 `AUTH_REFRESH_OUTCOME_UNKNOWN`이다. 후자는 기존 쿠키를 지우지도 새 쿠키를 주지도 않으며, FE는 기존 쿠키로 자동 재시도하면 안 된다(재시도하면 회전이 이미 적용된 경우 재사용으로 판정된다).
- Redis 시간 제한(SCRUM-23): 명령 2초(`spring.data.redis.timeout`), 연결 2초(`connect-timeout`). 모든 Redis 사용처에 적용되는 전역 값이다. 재발급은 명령을 최대 두 번(조회·회전) 기다리며, 조회에서 멈추면 약 2초에 `AUTH_STATE_UNAVAILABLE`이 간다. 이 값은 **명령 하나의 대기 상한**이지 요청 전체의 상한이 아니다(MySQL 대기는 별도). 시간 초과는 명령이 실행되지 않았다는 뜻이 아니다: 이미 보낸 회전은 응답 뒤에 적용될 수 있으므로 `AUTH_REFRESH_OUTCOME_UNKNOWN`이다.
- 재전송: 응답 전에 연결이 끊기면 Lettuce는 재연결 뒤 같은 명령을 다시 보낸다. 회전 스크립트는 현재 해시가 이 호출의 새 해시면 성공으로 답해 자기 회전을 재사용으로 판정하지 않는다. 새 해시는 호출마다 새 난수이므로 유예시간 0은 그대로다. 근거: [SCRUM-23 Redis 장애 확인](../verification/SCRUM-23-redis-outage.md).

**로그아웃 자격 증명 (D05 승인)**

| 상황 | 처리 |
| --- | --- |
| usable 자격 증명 하나 | 그 세션만 폐기. usable = 만료 전 access(세션·회원 활성·버전 일치) 또는 **제시한 해시가 현재 해시와 일치**하는 refresh(sid 일치만으로는 불가, 회원 활성·버전 일치). 검증된 뒤에는 안정적인 `sid`+회원+`authVersion`만 원자적으로 대조해 폐기하므로, 검증 직후 refresh가 회전해도 폐기된다(해시 재확인 없음). 검증되지 않은 refresh로는 폐기하지 않는다 |
| 둘 다 usable, 같은 `sid` | 한 번만 폐기 |
| 둘 다 usable, 다른 `sid` | 400 `INVALID_INPUT`, 쿠키·세션 변경 없음 |
| usable 없음(만료 access만·낡은 refresh·세션 없음·비활성 회원) | 폐기 없이 쿠키 삭제 + 204. 만료 access만으로는 폐기할 수 없지만 유효한 refresh는 폐기할 수 있다 |
| Redis·MySQL 확인 불가 | 503, 쿠키 삭제 안 함 |

**요청 제한 (D04 승인, Redis 고정 창)**

| 대상 | 한도 | 키(해시) | 초과 |
| --- | --- | --- | --- |
| A-4 로그인 실패 | 정규화 이메일 5회/15분 **또는** IP 30회/15분 | `auth:rl:login:email:<창번호>:<sha256 앞 32hex>`, `auth:rl:login:ip:…` | 429 `TOO_MANY_REQUESTS` + `Retry-After`(초) |
| A-1·A-2 가용성 조회 | IP 30회/분(공유) | `auth:rl:availability:ip:<창번호>:<해시>` | 429 + `Retry-After` |

- 키에 창 번호(`epochSec / 창 길이`)를 넣고 TTL도 창 끝까지라 창 밖으로 잠금이 이어지지 않는다(다음 창에서 새로 센다). 시간은 주입한 `Clock`을 쓰므로 테스트에서 창을 움직일 수 있다.
- 로그인은 비밀번호 검증 **전에** 이메일·IP 카운터를 한 스크립트로 확인·예약하고, 성공(또는 자격 증명 실패가 아닌 사유로 종료)하면 되돌린다. 그래서 동시 시도가 검증 전에 몰려도 이메일당 검증은 창당 5회로 제한된다. 없는 이메일·탈퇴 계정·비밀번호 없는 계정도 같은 카운터와 같은 bcrypt 비용(더미 해시 대조)을 쓴다.
- IP는 `remoteAddr`이며 `app.auth.trusted-proxies`(IP/CIDR)를 설정한 경우에만, 그 프록시가 보낸 요청의 `X-Forwarded-For`에서 오른쪽부터 신뢰 프록시를 건너뛴 첫 주소를 쓴다. 설정이 없으면 헤더를 무시한다. 헤더 값은 `InetAddress.ofLiteral`로 IP 리터럴만 파싱하고(DNS 조회 없음, 호스트 이름·`%`스코프·대괄호 거부) 정규 표기로 바꿔 키에 쓴다. 가장 가까운 값이 잘못되었으면 신뢰 프록시의 직접 연결 주소를 쓴다. 키에는 이메일·IP 원문을 쓰지 않는다.
- 제한 저장소(Redis) 오류는 503 `AUTH_STATE_UNAVAILABLE`이며 제한 없이 통과시키지 않는다.
- 이메일 인증 코드(A-10 등)의 제한·발송은 이 절을 쓸 때 이후 작업이었고 구현하지 않았다(후속: A-10~A-12는 §3.11에서 구현, 발급 한도는 같은 절 ‘상태와 제한’). 승인된 값(만료·시도·재발송·증명)은 §3.3. **이 절을 쓸 때 구현된** 요청 제한은 로그인 실패와 A-1·A-2뿐이었다. API v2 §1(D04)은 코드 발송 한도를 이메일당 3회/15분·IP당 20회/시간으로 이미 명시한다(A-10 포함, 승인·미구현). 이 한도가 A-13·M-18에도 같은 값으로 적용되는지는 API v2에 적혀 있지 않다(§3.8-15). A-11 등 검증 실패 한도는 D07에 따르며 집계 범위는 공동 확인 중이다(§3.3).

**남은 작업·주의 (준비 완료로 간주하지 않는다)**

- 이 환경에서는 Maven·테스트를 실행하지 못했다(Bash 금지). `./mvnw -B spotless:apply verify`로 컴파일·포맷·Testcontainers 테스트 확인이 필요하다. 코드는 실행 검증 없이 작성되었다.
- 허용되지 않은 Origin이 붙은 기존 공개 API 요청도 이제 CorsFilter의 403으로 거부된다(Origin 헤더가 없는 서버 간 호출은 영향 없음).
- 단일 Redis 노드를 가정한다(Lua 스크립트가 여러 키를 함께 다룸). 클러스터로 바꾸면 해시 태그 설계가 필요하다.
- 로그인은 기존 쿠키의 이전 세션을 폐기하지 않는다(그 세션은 TTL로 만료). 필요하면 D05 후속으로 결정한다.
- 로그인 응답 본문(`memberId` 포함)은 명세 확정 전 최소 구성이다. 회원 정보 조회(M-7)는 별도 작업이다.
- 이메일·IP 카운터는 고정 창이라 창 경계에서 최대 2배까지 시도할 수 있다(D04 ‘제한된 창’ 범위).
- 가용성 조회 제한은 기존 `MemberSignupIntegrationTest`와 같은 Redis를 공유하는 컨텍스트에서 IP당 분당 30회를 쓴다(현재 그 테스트의 호출 수는 약 12회).

## 3. 승인된 인증 계약 (SCRUM-26, 2026-12-02 사용자 결정)

> 후속 결과 (2026-12-23 기준): 이 절이 ‘미구현’·‘후속 범위’로 적은 비밀번호 재설정 A-10~A-12(§3.11), 소셜 가입 이메일 확인 A-13·A-14, 소셜 탈퇴 재인증 M-15~M-18과 M-6의 `reauthToken`은 이후 구현됐다. 2026-12-17 운영 QA에서 비밀번호 재설정 메일 수신·코드 확인·새 비밀번호 로그인·다른 기기 로그아웃(QA 2-4~2-8)과 Google 소셜 가입·탈퇴(QA 3-1·3-7)를 확인했다([Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)). 전체 로그아웃(§3.6)만 구현하지 않았다. 아래 표의 ‘미구현’ 표기는 2026-12-02 작성 시점의 기록이다.

**읽는 법.** 이 절은 계약 문서이며, M-5의 현재 구현은 §3.4.1에 따로 적는다. §3의 나머지 분석·제안은 M-5 구현 전(2026-12-02)에 쓴 기록으로 보존하며, 그중 M-5에 대한 ‘미구현’·‘현재 코드’ 서술은 §3.4.1이 대신한다. 내용은 네 가지로 구분해 표시한다.

- **승인**: 2026-12-02 사용자 결정으로 작업 요약(마스터가 전달)에 적힌 값과 방향. 바꾸려면 사용자 결정이 필요하다. 2026-12-02T12:23Z(UTC)에 Notion 35 API 명세 v2(§0 입력 검증 표, 말미 ‘인증 계약 결정과 후속 확인’)와 15 설계 착수 전 결정 사항의 D03·D07·D08 행을 재조회했고, 두 페이지가 같은 방향을 적고 있음을 확인했다. D03은 15 페이지에서 ‘확정’(코드포인트 10개 이상·UTF-8 72바이트 이하를 가입·변경·재설정에 동일 적용, 가입 외 경로는 미구현)이고 API v2 §0도 같은 값이다. D07·D08은 15 페이지에서 ‘세부 조건 미정’으로 남아 있고 이는 API v2의 ‘공동 확인 진행 중’과 같은 상태다. 즉 **방향과 값만 승인**이고 세부 조건·정확한 HTTP 응답·동시성·부분 실패는 공동 확인 전이다. 두 페이지가 명시하지 않은 세부 의미는 승인으로 취급하지 않으며, 이 문서가 두 쪽의 기술적 응답까지 공동 확정했다고 주장하지 않는다(§3.8 아래 ‘공동 확인 대기 항목’).
- **추론**: 승인 문구를 구현 가능한 형태로 해석한 것. 사용자가 직접 정한 것이 아니므로 확인이 필요하다(§3.8-18).
- **제안**: 승인 값을 지키기 위해 고른 구현 방식. 키 이름·응답 코드·상태 코드·오류 코드 이름·스크립트 구성은 모두 제안이며 확립된 계약이 아니다. 구현 시 확정한다.
- **현재 코드**: 이 브랜치의 소스에서 확인한 동작. 근거 파일을 적었다.

표시가 없는 서술은 위 넷 중 하나로 읽는다. §3.4~§3.7의 처리 순서·SQL 조건·응답 의미·경쟁 분석·정리 방식은 승인 문구를 만족시키려는 **엔지니어링 제안과 그 분석**이며, 승인된 것은 §3.1 표의 ‘승인’ 열뿐이다. ‘…이다’로 쓰여 있어도 제안 문장은 제안이다.

**API v2 대응** (구현 여부는 문단 안의 매핑 목록을 따른다): 비밀번호 변경은 M-5 `PATCH /members/me/password` `{currentPassword,newPassword}`(인증: 본인, 이메일 인증 없음), 재설정은 A-10 `POST /auth/password-reset/codes` `{email}`→202 `{expiresIn}`, A-11 `POST /auth/password-reset/verifications` `{email,code}`→200 `{resetToken,expiresIn}`, A-12 `PATCH /auth/password-reset` `{resetToken,newPassword}`→204(모든 기존 세션 폐기, 이후 다시 로그인)이다. M-5는 `PasswordController`로 구현되었다(§3.4.1). 이 브랜치 소스의 인증·비밀번호 계열 매핑은 `AuthController`의 A-4·A-5·A-6, `MemberController`의 A-1·A-2·A-3, `PasswordController`의 M-5, `PasswordResetController`의 A-10~A-12, `WithdrawalController`의 M-6(**비밀번호 경로만**. `reauthToken`은 항상 거부)이다. A-7·A-8·A-9는 `OAuthController`가 처리하며 제공자별로 활성화한다. A-13·A-14·M-15~M-18과 OAuth 재인증은 후속 범위다. 매핑이 있다는 것은 운영 환경의 메일 발송·HTTPS 검증이 끝났다는 뜻이 아니다. 아래 §3.1 표 등에서 재설정을 ‘없음·미구현’으로 적은 서술은 A-10~A-12 구현 전의 기록이다. **전체 로그아웃은 API v2에 번호·경로·본문이 없다**(A-6은 현재 기기만, 모든 기기 차단은 탈퇴(M-6)뿐). 따라서 §3.6의 전체 로그아웃은 승인 요약의 방향만 있고 API 계약은 없다.

### 3.1 결정 요약과 현재 코드

| 영역 | 승인 | 추론·제안 (승인 아님) | 현재 코드 | 상태 |
| --- | --- | --- | --- | --- |
| 새 비밀번호 | 유니코드 코드포인트 **10자 이상**, UTF-8 **72바이트 이하**. 가입·변경·재설정 모두 | 같은 판정 함수를 세 경로가 공유(제안) | 가입·변경: `MemberInputPolicy.isValidPassword`, `@ValidPassword`(`SignupRequest`, `PasswordChangeRequest`). 재설정 API 없음 | 가입·변경 구현, 재설정 미구현 |
| 이메일 인증 코드 | 6자리 숫자, **5분** 만료, 실패 **5회**, 재발송 간격 **60초**, 재발송 시 이전 코드 무효. API v2·15 D07은 이를 재설정 흐름의 사용자 결정으로 적으며, 소셜 인증·재인증에 적용하는 범위는 공동 확인 중 | ‘실패 5회’의 범위(코드당)·5번째 실패의 효과(코드 폐기)·재발송 시 횟수 초기화·5분/60초의 기준 시각(§3.3 추론 표) | 없음(A-10 등 미구현, 메일 발송 코드 없음) | 미구현 |
| 인증 증명(proof) | **1회용**, **10분** 유효. API v2는 이 10분을 재설정 토큰(`resetToken`)에 명시한다. 소셜 가입(A-14)은 별도 증명을 반환하지 않고 가입 시도에 검증 결과를 기록하며, 탈퇴 `reauthToken`은 ‘짧은 유효기간’만 적혀 있다(§3.3 흐름별 표) | 소비 지점·이메일·목적 바인딩·소비 순서·원자성 방식(§3.3) | 없음 | 미구현 |
| 비밀번호 변경 | M-5 `PATCH /members/me/password` `{currentPassword,newPassword}`. DB `auth_version` +1, **현재 Redis 세션 승격** + 새 자격 증명 발급, 다른 세션 무효. 이메일 인증 없음, 소셜 전용 계정은 `PASSWORD_NOT_SET`. **성공 응답의 상태·본문·쿠키 형식은 미확정**(기존 204안 재검토 중) | 처리 순서·승격 스크립트·버전 인식 정리(§3.4, §3.7) | `PasswordChangeService`, `AuthSessionStore.promote` (§3.4.1) | 구현(응답 형태는 잠정) |
| 전체 로그아웃 | 모든 세션 무효(API v2에 해당 엔드포인트 없음, §3 도입부) | 토큰 버전 조건부 `auth_version`+1과 버전 인식 정리, 결과 불명 시 재시도 의미(§3.6, §3.8-10·21). 조건 없는 증가는 대안으로만 두며 권하지 않는다 | 없음. A-6은 현재 기기 세션만 폐기한다(D05) | 미구현 |
| 커밋 후 승격 실패 vs 커밋 결과 불명 | **서로 구분**하고, 전자는 ‘비밀번호 변경 완료·재로그인 필요’, 후자는 별도 상황(API v2 D08) | 응답 형태·상태 코드·오류 코드·쿠키 형식은 API v2도 ‘미확정’이며 여기 적은 값은 전부 제안(§3.4, §3.8-7·8) | 200 재로그인 필요 / 503 `PASSWORD_CHANGE_OUTCOME_UNKNOWN` (§3.4.1) | 구분은 승인, HTTP 응답은 개발용 잠정값으로 구현·공동 확인 대기 |

### 3.2 비밀번호 규칙 (가입·변경 구현, 재설정 미구현)

- 새 비밀번호는 가입·변경·재설정에서 같은 규칙(`MemberInputPolicy.isValidPassword`)을 쓴다. 공백 제거·문자 종류 강제 없음. 인코딩(bcrypt) 전에 거부한다.
- 로그인은 이 규칙을 적용하지 않는다. 72바이트 초과만 더미 해시 대조로 처리하고 최소 길이는 보지 않는다(`AuthService.login`). 이 동작은 유지한다.
- 현재 테스트는 경계(9/10/72/73자, 한글 24/25자, 이모지 9/10자, null)를 `MemberInputPolicyTest.password_boundaries`로 확인한다. 변경은 `PasswordChangeIntegrationTest`가 일부 경계(72바이트 접두 일치, 짧은·73바이트 새 비밀번호)를 확인하고, 재설정에는 아직 테스트가 없다.
- 이 환경에서 JDK 25 단일 파일 실행으로 확인한 현재 규칙의 빈틈(코드·테스트는 아직 없음):
  1. **짝 없는 서로게이트**는 코드포인트 1개로 세어지지만 `String.getBytes(UTF_8)`가 `?`(0x3F, 1바이트)로 바꾼다. 서로 다른 짝 없는 서로게이트(`\ud800`, `\ud801`)가 같은 바이트가 되는 것도 확인했다. 길이 검사와 bcrypt 입력이 모두 치환된 값을 쓰므로 서로 다른 비밀번호가 같은 해시 입력이 될 수 있다. JSON 요청의 `\ud800` 이스케이프가 실제로 이 경로까지 도달하는지는 **확인하지 못했다**(Jackson 동작 미검증). 거부할지 결정이 필요하다(§3.8-1).
  2. **정규화 없음**. 한글 ‘한’은 NFC 1코드포인트·3바이트, NFD(조합형 자모) 3코드포인트·9바이트임을 확인했다. 같은 글자라도 입력 방식에 따라 길이 판정과 해시 입력이 달라진다. 정규화를 도입하면 기존 해시와 호환되지 않으므로 변경·재설정을 구현하기 **전에** 정해야 한다(§3.8-2).
- **불변식(제안)**: `password_hash`를 쓰는 모든 경로(변경·재설정·소셜 전용 계정의 최초 설정 등)는 **같은 문장에서** `auth_version`을 올린다. 변경 처리의 ‘현재 비밀번호 확인 → 조건부 UPDATE’가 안전한 근거가 바로 이 불변식이다(비밀번호가 바뀌면 버전이 반드시 바뀌므로, 확인 이후 비밀번호가 바뀌었다면 버전 비교가 실패한다).

### 3.3 이메일 인증 코드와 증명

**승인된 값**

| 항목 | 값 |
| --- | --- |
| 코드 | 6자리 숫자 |
| 만료 | 5분 |
| 실패 한도 | 실패 5회 |
| 재발송 간격 | 60초 |
| 재발송 | 새 코드 발급 시 이전 코드는 무효 |
| 증명 | 코드 검증 성공의 산출물, **1회용**, 10분 유효(API v2는 재설정 토큰 10분으로 적음. 아래 흐름별 표 참고) |

**흐름별 구분 (API v2 §1·§2 설계 초안 기준. 이메일 가입 A-3만 구현됨, 비밀번호 재설정·소셜 가입 이메일 확인·소셜 탈퇴 재인증은 미구현)**

| 흐름 | 요청·응답 (API v2) | 증명·인증 | 이 문서와 관련된 차이 |
| --- | --- | --- | --- |
| 이메일 가입 A-3 (**구현됨**) | `POST /members` → 201 | 없음. 가입 단계의 메일 인증은 생략 | 현재 구현과 일치(§1 ‘이메일 가입’) |
| 비밀번호 재설정 A-10~A-12 (미구현) | A-10 `{email}`→202 `{expiresIn}`(가입 여부와 관계없이 같은 응답), A-11 `{email,code}`→200 `{resetToken,expiresIn}`, A-12 `{resetToken,newPassword}`→204 | 공개 요청. 코드 검증이 **재설정 토큰을 응답으로 돌려준다**(10분, 일회용 소비) | 코드 발송 한도 이메일당 3회/15분·IP당 20회/시간(D04). A-12는 모든 기존 세션을 폐기하고 새 자격 증명은 없음(§3.5) |
| 소셜 가입 이메일 확인 A-9·A-13·A-14 (A-9 구현, A-13·A-14는 구현·기본 꺼짐, 값은 잠정: §1 ‘소셜 로그인 분기와 최초 가입’) | A-13 `{email}`→202 `{expiresIn}`, A-14 `{code}`→**204**, A-9는 미검증 시 `EMAIL_VERIFICATION_REQUIRED` | 가입 증명(`signupToken`, 짧은 유효기간 일회용, 로컬 기준안은 별도 HttpOnly 쿠키)으로 인증. A-14는 증명을 새로 돌려주지 않고 **가입 시도에 입력 이메일의 검증 결과를 기록** | 제공자 메일이 없거나 제공자의 검증을 확인할 수 없을 때만 필요. 코드 TTL·실패·재발송 값이 위 승인 값과 같은지, 가입 증명의 TTL이 10분인지는 API v2에 없음 |
| 소셜 탈퇴 재인증 M-15~M-18, M-6의 `reauthToken` (미구현. M-6은 비밀번호 경로만 있다) | M-18 → 202 `{expiresIn}`, M-17 → 200 `{reauthToken,expiresIn}` | `reauthToken`: 회원·현재 세션·탈퇴 목적에 묶인 짧은 유효기간 일회용 | TTL·발급·검증 횟수 제한 값 미기재. 승인된 5분/5회/60초가 같은 값인지 API v2에 없음 |

이 표의 ‘10분’·‘6자리·5분·5회·60초’가 A-13·A-14·M-17·M-18에도 같은 값으로 적용되는지는 확정되지 않았다. API v2 §1의 해당 문장은 수치(6자리·5분·5회 실패·60초·재설정 토큰 10분)를 A-10 서술 안에서 ‘D07 사용자 결정’으로 적는다. 15 페이지 D07 행도 같은 수치를 재설정 코드·`resetToken`에 대한 ‘사용자 결정’으로 적고(이전 ‘가안’ 표현은 더 이상 없다), **소셜 인증·재인증에 적용하는 범위는 공동 확인 중**이라고 적는다. 12/2 말미 D07은 ‘재발송 시 이전 코드 무효·재설정 증명 일회용·발급 제한은 A-10 관련 기존 기준 유지’를 적고 실패 횟수의 집계 범위·소비 시점·발송 실패 응답을 공동 확인 대상으로 둔다. 따라서 위 값을 사용자가 정한 것은 재설정(A-10~A-12) 흐름까지이고, 소셜 흐름으로의 확장과 세부 의미는 공동 확인 대상이다(§3.8-18).

**추론된 세부 의미 — 승인 문구에 없으므로 확인이 필요하다(§3.8-18)**

| 항목 | 이 문서가 가정한 의미 | 다른 해석 |
| --- | --- | --- |
| 실패 5회의 범위 | **발급된 코드 1건당** 5회. 5번째 실패가 나면 그 코드를 폐기하고 새 코드를 받아야 한다 | 이메일(+목적) 단위 합산, 시간 창 단위 |
| 재발송과 실패 횟수 | 새 코드는 실패 횟수 0부터 | 재발송해도 횟수·일일 상한 유지(추측 공격에 훨씬 강함) |
| 5분의 기준 | 코드 발급(발송 저장) 시각. 재발송된 새 코드는 새 5분 | 메일 도착 시각 등(서버가 알 수 없음) |
| 60초의 기준 | 직전 발송 **요청이 저장된 시각** | 직전 메일 발송 성공 시각 |
| 코드 성공 시 | 코드는 삭제되고 증명이 생성된다 | 만료까지 코드 유지 |
| 증명 ‘1회용’의 의미 | 한 번 소비되면 재사용 불가. 소비는 증명을 요구하는 작업 **하나**(가입·재설정 등)에서만 가능 | — |
| 증명의 바인딩 | 이메일과 목적(purpose)에 묶인다. 다른 이메일·목적에는 소비 불가(§3.8-12) | 목적 없이 이메일만 |
| 증명 10분의 기준 | 증명 발급 시각 | 코드 발급 시각 |

**제안: Redis 저장 형태** (`noeviction`, 단일 노드 전제. 아직 존재하지 않는 키이며 이름은 가칭이다)

| 키 | 내용 | TTL |
| --- | --- | --- |
| `auth:emailcode:<목적>:<정규화 이메일 해시>` HASH | `codeHmac`, `failCount`, `issuedAt`, `expiresAt` | 5분(+정리용 여유) |
| `auth:emailcode:<목적>:<이메일 해시>:resend` | 재발송 간격 표식 | 60초 |
| `auth:emailproof:<증명 해시>` HASH | `emailHash`, `목적`, `expiresAt`. 증명 원문은 256비트 난수로 응답에만 담고 저장은 해시 | 10분(+정리용 여유) |

- 코드는 `SecureRandom`으로 000000~999999 균등 추출(앞자리 0 포함)한다.
- 6자리는 10^6(약 20비트)뿐이라 해시만으로는 유출 시 보호가 안 된다. `codeHmac = HMAC(서버 비밀, 목적|이메일|코드)`처럼 서버 비밀 키로 만든 값만 저장하고 코드 원문은 저장하지 않는다. 비교는 앱에서 만든 HMAC끼리 스크립트가 한다. 이메일·코드·증명 원문은 로그·오류 메시지에 남기지 않는다. HMAC 비밀 키의 보관·교체 방식은 정해지지 않았다.
- 만료 판정은 `expiresAt`과 주입한 `Clock`으로 하고 Redis TTL은 정리용으로만 둔다(현재 `AuthRateLimiter`와 같은 방식이라 `MutableClock`으로 경계 테스트 가능). 앱 인스턴스가 여러 대면 인스턴스 간 시계 오차만큼 경계가 흔들린다. 허용 오차와 Redis `TIME` 사용 여부는 구현 시 정한다.
- 발송(요청): Lua 스크립트 하나가 ‘재발송 간격 확인 → 새 코드 저장(이전 코드 덮어쓰기, `failCount`=0) → 간격 표식 설정’을 처리한다. 동시에 두 요청이 오면 하나만 통과하고 나머지는 제한 응답이다(상태·코드 제안: 429 `TOO_MANY_REQUESTS` + `Retry-After`, 기존 코드 재사용). 메일 발송은 이 스크립트 **뒤**에 한다.
- 검증: Lua 스크립트 하나가 ‘코드 존재·만료 확인 → 비교 → 불일치 시 `failCount` 증가, 5회째면 코드 삭제 → 일치 시 코드 삭제 + 증명 생성’을 처리한다. 스크립트가 직렬 실행되므로 같은 코드에 대한 동시 검증은 실패 5회를 넘길 수 없고 증명은 한 번만 생긴다.
- 증명 소비: Lua로 ‘읽고 삭제’를 원자 처리하며 이메일·목적이 소비 지점과 같고 만료 전일 때만 성공한다. 두 번째 사용은 실패다.

**실패 경계 (원자성을 주장하지 않는다)**

- 보장하는 것은 단일 Redis 노드에서 **스크립트 한 번의 원자성**뿐이다. Redis·MySQL·메일 서비스 사이의 분산 원자성은 없다. Redis Lua는 중간에 오류가 나도 앞선 쓰기를 되돌리지 않으므로 스크립트는 검사를 먼저, 쓰기를 나중에 한다.
- Redis 오류·결과 없음은 503 `AUTH_STATE_UNAVAILABLE`이며 제한·검증을 통과시키지 않는다(현재 로그인·가용성 제한과 같은 원칙). 명령을 보낸 뒤의 오류는 결과가 불명이다. 검증 스크립트가 성공했는데 응답을 못 받으면 코드는 이미 소비되고 클라이언트가 모르는 증명만 남는다(만료 시 사라짐). 사용자는 새 코드를 요청해야 한다. 증명 원문은 응답을 받은 쪽만 알기 때문에 보안상 해는 없고, 실패 횟수·재발송 간격만 소모될 수 있다.
- 발송 순서는 ‘저장 → 메일 발송’이다. 메일 발송이 실패하면 새 코드는 저장돼 이전 코드는 이미 무효인데 사용자는 코드를 받지 못한다. 이때 응답과 재발송 간격 표식 처리는 미결이다(§3.8-14). 또 메일이 실제로 도착했는지는 서버가 알 수 없으므로(발송 API 성공 ≠ 수신), 사용자가 코드를 못 받는 경우는 어떤 설계에서도 남는다.
- Redis 데이터가 유실되면 코드·증명이 사라지고 다시 요청한다(fail closed). 세션과 같다.
- 증명을 쓰는 MySQL 작업(가입·재설정 등)과의 경계(제안, §3.8-16): **입력 규칙 검증(저렴한 검사) → 증명 소비 → bcrypt → MySQL 트랜잭션** 순서다. 입력 오류로 증명이 소모되지 않게 검증을 먼저 하고, 증명 없이도 bcrypt 비용을 일으킬 수 있는 공격을 막기 위해 증명 소비를 bcrypt보다 앞에 둔다. 소비 뒤 MySQL이 실패하면 증명은 이미 소모돼 사용자는 이메일 인증을 다시 해야 한다. 반대 순서(커밋 후 소비)는 소비가 실패하면 10분 안에 같은 증명이 재사용될 수 있다. 재사용 가능성보다 재인증 비용을 택한다. 소비·커밋 사이에 예약(lock)을 두는 방식은 §3.8-16.

**남용 위험 (추론 ‘코드당 5회, 재발송 시 초기화’를 전제로 한 계산)**

- 재발송 간격 60초와 코드당 5회만 있으면 한 이메일에 대해 분당 5회, 하루 약 7,200회 추측이 가능하다. 매 코드가 새 난수이므로 성공 확률은 하루 약 0.72%(7,200/10^6)다.
- 같은 간격으로 하루 최대 1,440통의 메일이 피해자에게 갈 수 있다(메일 폭탄).
- 이메일·IP별 일일 발송·검증 한도(D04의 확장)는 승인 사항에 없으므로 구현 전 사용자 결정이 필요하다(§3.8-15). 실패 횟수가 재발송에도 유지되는 해석(§3.8-18)을 택하면 위 계산은 달라진다.

### 3.4 비밀번호 변경 (결과는 승인, 구현은 §3.4.1)

#### 3.4.1 현재 구현 (M-5, SCRUM-26)

결과(‘`auth_version`+1·현재 세션 승격·다른 세션 무효’, 두 실패의 구분)는 D08 승인이다. **아래 HTTP 응답 형태와 시도 제한 값은 사용자가 개발용으로 허용한 잠정 기본값**이며 API v2와의 공동 확인 전이다.

`PATCH /api/v1/members/me/password` (Bearer 필수, `application/json` `{currentPassword,newPassword}`)

| 상황 | 응답 | refresh 쿠키 |
| --- | --- | --- |
| 변경 커밋 + 현재 세션 승격 | 200 `{accessToken,tokenType:"Bearer",expiresIn:1800}`, `Cache-Control: no-store` | 새 값 발급(A-4·A-5와 같은 속성) |
| 변경 커밋 + 세션 전환 실패(Redis 오류·결과 없음, 세션 폐기·버전 불일치, 토큰 발급 실패) | 200 `{passwordChanged:true,reauthenticationRequired:true}`, `no-store` | 삭제 |
| 커밋 호출 전 저장소 실패(**변경 없음**), 인증·제한 저장소 장애 | 503 `AUTH_STATE_UNAVAILABLE` | 유지 |
| 커밋 호출 실패(**결과 불명**) | 503 `PASSWORD_CHANGE_OUTCOME_UNKNOWN`. 서버는 재실행하지 않고 Redis 세션을 건드리지 않음. 클라이언트도 자동 재시도 금지 | 유지 |
| 인증 실패, 읽은 시점·UPDATE 시점의 버전 불일치·비활성 | 401(기존 코드) | 유지 |
| 입력 오류(`currentPassword` 빈 값·1000자 초과, `newPassword` §3.2 위반) | 400 `INVALID_INPUT` | 유지 |
| 비밀번호 없는 계정 / 현재 비밀번호 불일치(72바이트 초과·알 수 없는 해시 형식 포함) | 400 `PASSWORD_NOT_SET` / 400 `INVALID_CURRENT_PASSWORD` | 유지 |
| 시도 제한 초과 | 429 `TOO_MANY_REQUESTS` + `Retry-After` | 유지 |

- **잠정 시도 제한**(D04 범위 밖): 현재 비밀번호 실패를 회원 5회/15분 **또는** IP 30회/15분으로 센다. 고정 창, 대조 전 예약·일치 시 반환, 키 `auth:rl:password:member|ip:…`로 로그인 카운터와 분리한다.
- 처리 순서: 회원 해시·버전 조회(토큰 버전과 일치) → 제한 예약 → 현재 비밀번호 대조 → 새 해시(트랜잭션 밖) → `UPDATE … WHERE id AND status='ACTIVE' AND auth_version=T` 커밋 → Lua 승격.
- 승격은 **이미 있는** 세션의 회원·버전(T)이 맞을 때만 T+1·새 refresh 해시로 바꾼다. 폐기된 세션은 다시 만들지 않는다. 이전 해시는 `:used`에 넣는다.
- A-5의 버전 불일치 정리(`revokeQuietly`)는 판정에 쓴 버전의 세션만 지워, 그 사이 승격된 세션은 남긴다.
- 남는 경쟁(모두 이전 버전 자격 증명은 거부): 커밋 전에 버전을 확인한 A-5가 승격 뒤에 회전하면 `AUTH_REFRESH_REUSED`로 세션이 닫힌다. A-5의 401 쿠키 삭제가 M-5 응답보다 늦게 도착하면 새 쿠키가 지워질 수 있어 FE 직렬화가 필요하다. 커밋 뒤·승격 전의 A-6은 낡은 자격 증명이라 폐기하지 않고 204이며, 이어지는 승격 세션은 남는다.
- 다른 세션의 Redis 항목 일괄 정리와 정리 재시도 기록은 구현하지 않았다. MySQL 버전 비교가 거부하며 TTL로 사라진다.
- 새 비밀번호가 현재와 같은 것은 거부하지 않는다. 짝 없는 서로게이트·정규화(§3.8-1·2)는 기존 가입 규칙 그대로이며 미결이다.
- 검증: `PasswordChangeIntegrationTest`, `PasswordChangeServiceTest`.

#### 3.4.2 구현 전 분석·제안 (기록 보존)

**승인된 결과**: DB `auth_version`을 1 올리고, **현재 Redis 세션을 새 버전으로 승격**하고 새 자격 증명(access + refresh)을 발급한다. 다른 모든 세션은 무효가 된다. 커밋 후 승격 실패와 커밋 결과 불명은 구분한다.

**현재 코드가 이미 해 주는 것**: 보호 요청은 JWT → Redis 세션(`authVersion` 일치) → MySQL 회원 `auth_version` 일치를 모두 요구한다(`AccessAuthenticator.authenticate`). 재발급(A-5)은 **제시한 refresh 해시가 현재 해시일 때** MySQL 버전과 세션 버전이 다르면 세션 삭제를 시도하고(`revokeQuietly`, 실패는 삼킨다) 401이다. 따라서 **MySQL 커밋이 곧 다른 세션의 무효화 시점**이며 Redis 정리는 이에 의존하지 않는다. 기존 테스트는 SQL로 `auth_version`을 직접 바꿔 확인한다: `AuthIntegrationTest.refresh_inactiveOrVersionMismatch`, `bearer_live_requiresRedisAndMysql`.

**현재 코드의 한계(승인된 변경 계약에 영향)**: ① 보호 요청·재발급의 MySQL 버전 확인과 이후 동작(재발급의 Redis 회전, 응답 발급) 사이는 원자적이지 않다. 확인 직후 다른 연산이 버전을 올리면 200으로 응답받은 자격 증명이 **발급 시점에도 이미 무효**일 수 있다(access 서명·refresh 쿠키 생성은 마지막 확인 뒤에 일어나므로, 그 사이 커밋된 버전 증가를 응답이 반영하지 못한다. §3.7.3). ② 로그인은 회원 행을 한 번 읽어 그 시점의 해시·버전으로 세션을 만든다(`AuthService.login`).

**제안: 처리 순서**

1. 인증(유효한 access) → 현재 `sid`·`auth_version`(= 토큰 값 T) 확보. API v2 M-5는 요청에 `currentPassword`를 포함하고 이메일 계정에서 현재 비밀번호를 확인한다고 적었다(오류: `INVALID_CURRENT_PASSWORD`, 소셜 전용 계정은 `PASSWORD_NOT_SET`, §7 표에서 둘 다 400 계열). 확인은 bcrypt 비교이므로 트랜잭션 **밖**에서 하고 3단계의 조건부 UPDATE가 그 사이의 변경을 막는다. 현재 비밀번호 추측 한도는 미결(§3.8-3).
2. 새 비밀번호를 §3.2 규칙으로 검증하고 bcrypt 해시를 만든다(트랜잭션 **밖**).
3. MySQL 트랜잭션: 즉시 실행되는 조건부 UPDATE `UPDATE member SET password_hash=?, auth_version=auth_version+1 WHERE id=? AND status='ACTIVE' AND auth_version=T`. 영향 행 0이면 동시에 다른 변경·재설정·전체 로그아웃·탈퇴가 먼저 커밋된 것이므로 401 `AUTH_UNAUTHORIZED`다(원인은 구분하지 않는다). 영향 행 1이면 같은 트랜잭션 안에서 새 버전 **N**(= T+1)을 읽어 정리 기록(§3.7.2)에 넣는다. 낙관적 잠금 열은 없으므로 조건부 UPDATE(또는 `SELECT … FOR UPDATE`)를 쓴다. 매퍼 UPDATE는 즉시 실행되어 문장 결과를 커밋 전에 안다.
4. **커밋 호출이 정상 반환된 뒤에만** Redis 승격을 호출한다. `@Transactional` 메서드 안이나 `afterCommit` 콜백에서 호출하면 커밋 예외와 승격 실패를 구분하기 어렵다. 트랜잭션 경계를 호출 쪽에서 직접 잡아 ‘본문 예외’와 ‘커밋 호출 예외’를 분류해야 한다. 현재 `DeadlockRetryTransaction`은 교착만 본문에서 표시하고 커밋 예외는 그대로 던질 뿐 이 분류를 호출자에게 노출하지 않으므로, 이 용도에는 별도 경계가 필요하다(교착 재시도 자체는 조건부 UPDATE라 안전).
5. 승격(Lua 한 번, 제안): 키 `session`·`used`·`memberSessions`. `memberId` 일치 **그리고** 세션의 `authVersion` = T일 때만, `authVersion`을 N으로, `refreshHash`를 새 해시로, 만료를 새 14일로 바꾸고 `:sessions`에 추가한다. refresh 해시는 조건으로 쓰지 않는다(A-6과 같은 이유: 검증 직후 회전해도 같은 세션이므로). 이전 해시를 `:used`에 넣을지는 §3.8-6.
6. 승격 성공 시 새 access(버전 N)와 새 refresh 쿠키를 발급해 응답한다.
7. 다른 세션의 Redis 항목 삭제는 §3.7.2의 **버전 인식 정리**(`authVersion < N`만 삭제)로 한다. ‘회원 인덱스 전체 삭제’나 ‘현재 sid 외 전부 삭제’는 쓰지 않는다. 실패해도 MySQL 버전 비교가 계속 차단하므로 보안이 아니라 정리 문제다.

**성공 응답의 의미 (제안·분석, 승인 사항 아님)**: 200은 ‘서버가 **이 요청의** 조건부 UPDATE 커밋과 Redis 승격 성공을 각각 한 번 관찰했다’는 뜻이다. 그 뒤 응답을 만들어 보내는 시점, 클라이언트가 받는 시점, 그 이후 어느 시점에도 새 자격 증명이 유효하다는 보장이 **아니다**. 발급(응답 생성) 시점조차 보장하지 않는다. 승격 호출과 응답 생성 사이에 다른 세션의 변경, 재설정, 전체 로그아웃, 탈퇴가 이미 커밋됐을 수 있고, 서버는 그 사이에 MySQL을 다시 읽지 않는 한 알 수 없으며 다시 읽어도 읽은 직후의 커밋은 막지 못한다. 그 경우 방금 받은 자격 증명은 첫 보호 요청이나 재발급에서 401이 되며(MySQL 버전 비교), 클라이언트는 이를 정상 동작으로 처리해 재로그인해야 한다(§3.7.3). 승격 후 MySQL을 다시 읽는 방식(§3.8-19)은 이 창을 줄일 뿐 없애지 못한다. ‘발급 시점에 유효했다’는 문구를 FE 지침·테스트·오류 설명에 쓰지 않는다.

**결과 구분** — 기준은 ‘서버가 커밋 결과를 알고 있는가’다. 아래 응답 형태·코드는 모두 제안이다. API v2 M-5는 성공 응답의 상태·본문·쿠키 형식을 ‘협의 중(기존 204안 재검토)’으로 두었고 사용자가 새 자격 증명 발급 방향을 승인했을 뿐이므로, 표의 `200`과 쿠키 형태는 **확정이 아니라 제안**이다. 정확한 HTTP 응답과 동시성 의미는 공동 확인 대기 상태다(§3.8 아래 ‘공동 확인 대기 항목’).

| 상황 | 서버가 아는 것 | 응답(제안) | 클라이언트 지침(제안) |
| --- | --- | --- | --- |
| 커밋 호출 **이전**에 실패(입력 오류, 영향 행 0, 교착·제약 등) | 커밋을 보내지 않았으므로 비밀번호 **변경 안 됨**. 기존 세션·자격 증명 그대로 | 400 `INVALID_INPUT` / 401 `AUTH_UNAUTHORIZED` / 기타 기존 코드 | 수정 후 재시도 가능 |
| 커밋 성공 + 승격 성공 | 변경 완료, 새 자격 증명 발급. 발급 시점에도 유효하다는 보장은 없다(§3.4 ‘성공 응답의 의미’) | 200, 새 access + 새 refresh 쿠키 | 새 자격 증명으로 교체 |
| **커밋 성공 + 승격 실패**(Redis 오류, 승격 결과 0 = 세션 없음·버전 불일치, 결과 없음) | 비밀번호는 **이미 변경됨**. 기존 자격 증명은 버전 불일치로 쓸 수 없고 새 자격 증명은 발급되지 않음 | 새 자격 증명 없이 ‘변경됨, 다시 로그인 필요’를 뜻하는 **별도 응답**(상태·코드·형태 미결 §3.8-7). 기존 refresh 쿠키는 쓸 수 없으므로 삭제해도 안전 | 새 비밀번호로 다시 로그인한다. 같은 요청을 재전송해도 이중 적용되지는 않지만(토큰 버전 T가 이미 낡아 401) 혼란스러운 401로 끝난다 |
| **커밋 결과 불명**(커밋 호출에서 난 연결 끊김·타임아웃 등 예외) | 비밀번호가 바뀌었는지 **모름** | 503 + 위와 구분되는 별도 코드(가칭 `PASSWORD_CHANGE_OUTCOME_UNKNOWN`, 코드·상태 미결 §3.8-8). **Redis를 건드리지 않고** 토큰도 쿠키 변경도 없음 | 결과를 단정하지 않는다(아래 ‘관찰의 한계’). 자동 재시도 금지 |

- ‘커밋 성공 + 승격 실패’에서 승격 명령이 이미 전송됐다면 Redis 쪽 상태도 불명이다(승격됐지만 응답을 못 받았을 수 있음). 어느 쪽이든 클라이언트에는 새 자격 증명이 전달되지 않았으므로 재로그인이 필요하다. 승격돼 남은 세션은 refresh 원문을 아무도 모르는 고아 항목으로, 버전 인식 정리나 TTL(≤14일)까지 남는다.
- 두 경우를 구분하는 이유: 전자는 ‘변경 확정, 재로그인’이고 후자는 ‘변경 여부 모름’이다. 같은 오류로 합치면 전자에서 사용자가 변경이 안 된 줄 알고 혼란을 겪거나, 후자에서 재로그인을 강요해 정상 세션을 버리게 된다.
- **커밋 결과 불명의 정리**: 정리 기록(§3.7.2)이 비밀번호 변경과 같은 트랜잭션에 있으면, 커밋이 실제로 적용됐을 때 기록도 함께 남으므로 요청 응답과 무관하게 다른 세션의 정리가 진행된다. 이 요청은 Redis를 건드리지 않는다.

**관찰의 한계 — 어떤 관찰도 결과 불명을 확정하지 못한다**

- 새 비밀번호로 로그인이 성공하면 ‘현재 비밀번호가 새 값’이라는 증거다. 사용자에게는 변경이 반영된 것으로 충분하지만, 이 요청이 적용됐다는 증명은 아니다(같은 값을 다른 요청이 설정했을 수도 있다). 로그인이 **실패**해도 변경이 안 됐다는 뜻이 아니다. 그 사이 다른 변경·재설정이 비밀번호를 다시 바꿨거나 로그인 제한(D04)에 걸렸을 수 있다.
- **기존 자격 증명이 계속 통해도 ‘변경되지 않았다’는 증거가 아니다.** 커밋이 응답 시점에는 아직 처리 중이어서 관찰 뒤에 적용될 수 있고, 반대로 기존 자격 증명이 통하지 않는 것도 변경 때문이라고 단정할 수 없다(전체 로그아웃·재설정·세션 만료·Redis 장애 등 다른 원인).
- **결과 불명 뒤 재시도 의미(제안)**: 같은 요청을 **같은 토큰(버전 T)** 으로 재전송하면 조건부 UPDATE(`auth_version=T`) 때문에 이중 적용이 없고, 그 사이 다른 로그인으로 만들어진 새 세션(버전 ≥ T+1)도 무효화하지 않는다. 첫 요청이 적용됐다면 재전송은 401, 적용되지 않았다면 재전송이 적용된다. 클라이언트는 응답만으로 둘을 구분할 수 없다. 안전한 이유는 ‘T 조건’이지 ‘재시도 자체’가 아니므로 **맹목적·자동 재시도는 권하지 않는다**(사용자가 새 비밀번호 입력을 확인한 뒤의 명시적 재시도만). 새로 로그인한 토큰(버전 ≥ T+1)으로 보내는 요청은 재시도가 아니라 **새 연산**이며 버전을 다시 올려 다른 세션을 무효화한다. 조건 없는 UPDATE였다면 이 안전성이 없다(§3.6).
- 서버가 같은 요청 안에서 새 연결로 읽어 판정하는 방식(§3.8-8)도 한계가 있다. ‘저장된 해시가 새 비밀번호와 일치하고 버전이 T+1’이면 적용된 것으로 볼 수 있지만, 그 밖의 결과(버전이 T 그대로, 또는 T+1보다 큼)는 ‘읽은 시점에 아직 적용되지 않았다’이거나 ‘다른 연산이 이어졌다’일 뿐 최종 결과가 아니다. 어떤 경우에도 불명을 성공이나 실패로 추정해 응답하지 않는다.

**동시성**은 §3.7.3의 표에서 변경·재설정·전체 로그아웃·로그인·재발급·승격 조합을 함께 다룬다.

### 3.5 비밀번호 재설정 (A-12, 기존 방향 + 새 규칙, 미구현)

- API v2 A-12는 `{resetToken,newPassword}`를 받아 204를 반환하고 모든 기존 세션을 폐기하며 이후 다시 로그인한다(설계 초안, 미구현). 유효한 재설정 증명(`resetToken`, §3.3 흐름별 표, 소비 지점 = 재설정)을 소비한 뒤(§3.3의 순서: 입력 검증 → 증명 소비 → bcrypt), MySQL 트랜잭션에서 비밀번호 해시와 `auth_version`+1을 같이 커밋한다(기존 §2 표와 같은 방향). 새 비밀번호는 §3.2 규칙이다. 이메일로 회원을 찾는 방식은 활성 회원(`active_email`)이며, 증명 소비 후 회원이 없거나 탈퇴했으면 계정 존재를 드러내지 않는 응답(§3.8-17)을 한다.
- UPDATE는 토큰 버전 조건이 없다(인증된 세션이 없으므로): `UPDATE member SET password_hash=?, auth_version=auth_version+1 WHERE id=? AND status='ACTIVE'`. 같은 트랜잭션에서 새 버전 **N**을 읽어 정리 기록에 넣는다. 조건 없는 증가는 멱등이 아니므로(그 사이 만들어진 세션까지 무효화), 안전은 **1회용 증명 소비**에 의존한다. 증명은 한 번만 소비되므로 같은 요청의 중복 전달·지연된 재전송은 증명 소비에서 거부되어 UPDATE에 도달하지 못한다. 반대로 소비 뒤 결과 불명이면 같은 요청을 재시도할 방법이 없고, 사용자가 이메일 인증부터 **새로** 시작한 두 번째 재설정은 새 연산이라 첫 재설정이 실제로 커밋됐다면 그 사이 새 비밀번호로 만든 세션도 무효화한다(의도된 결과이며 UI가 알려야 한다).
- 현재 세션이 없으므로 승격하지 않는다. 모든 세션이 커밋 시점에 무효가 되고 새 자격 증명도 발급하지 않는다. 사용자는 새 비밀번호로 로그인한다.
- Redis 세션 정리는 §3.7.2의 버전 인식 정리(`authVersion < N`)다. **재설정 직후 새 비밀번호로 로그인해 만든 세션(버전 ≥ N)은 지워지지 않는다.** 실패해도 MySQL 버전 비교가 차단한다.
- 커밋 결과 불명이면 503이며 재시도로 판정하지 않는다(증명은 이미 소비돼 사용자는 이메일 인증부터 다시 한다). 사용자는 다시 재설정하기 전에 새 비밀번호로 로그인해 보는 것이 안전하다(성공하면 첫 재설정이 적용된 것이므로 다시 재설정해 방금 만든 세션을 무효화할 이유가 없다. 실패해도 미적용을 뜻하지 않는다). 관찰의 한계는 §3.4와 같다. 증명 소비 순서의 이유는 §3.3.
- 계정 존재 비노출: API v2는 **A-10**이 가입 여부와 관계없이 같은 응답을 반환한다고 적었다(승인). A-11·A-12에서의 응답 차이와 응답 시간·메일 발송 여부 차이는 §3.8-17에 남는다.

### 3.6 전체 로그아웃 (‘모든 세션 무효’만 승인, 나머지는 제안, 미구현)

- **승인**: 모든 세션을 무효화한다. 현재 세션 포함인지, 새 자격 증명을 주는지는 승인 요약에 없다. API v2 §1·§2에도 전체 로그아웃 엔드포인트가 없다(§3 도입부). 아래는 추론·제안이다.
- **제안**: 현재 세션 포함 전부 무효, 새 자격 증명은 발급하지 않는다. 회원의 `auth_version`을 1 올려 커밋한다. 커밋이 곧 무효화 시점이고(§3.4의 현재 코드 동작), 이전 버전을 읽고 세션을 만드는 진행 중 로그인의 세션도 거부된다. 그 뒤 §3.7.2의 버전 인식 정리(`authVersion < N`)를 한다.
- **UPDATE 조건(제안, §3.8-10): 호출자가 인증된 토큰의 버전 T 조건을 건다.** `UPDATE member SET auth_version=auth_version+1 WHERE id=? AND status='ACTIVE' AND auth_version=T`. 영향 행 1이면 같은 트랜잭션에서 N(=T+1)을 읽어 정리 기록에 넣고, 0이면 그 자격 증명은 이미 무효이므로 401 `AUTH_UNAUTHORIZED`다(원인은 구분하지 않는다).
- **조건 없는 증가(`… WHERE id=? AND status='ACTIVE'`)를 권하지 않는 이유**: 이 방식은 멱등이 아니고, 인증(앞선 Redis·MySQL 확인)과 UPDATE가 별개 단계라 그 사이를 지난 요청이 **그 뒤에 생긴 세션까지** 무효화한다. ‘두 번 올려도 무해하다’는 전제는 성립하지 않는다.
  - **지연·중복 요청**: 요청 R이 인증을 통과한 뒤 UPDATE 전에 멈춰 있는 사이 다른 연산(변경·재설정·다른 기기의 전체 로그아웃)이 버전을 올리고 사용자가 새로 로그인하면, R의 UPDATE가 버전을 다시 올려 방금 만든 새 세션이 무효가 된다. 이미 폐기·유출된 access(30분)를 쥔 쪽이 재설정 직후 인증 창을 노려 새 세션을 지우게 만드는 정도의 방해(가용성)가 가능하며, 새 접근을 얻는 것은 아니다. 인증 창은 요청 처리 시간만큼이라 좁지만 0은 아니다. 조건부 UPDATE는 이 창을 닫는다(T가 이미 낡았으면 0행).
  - **재시도**: 첫 시도의 결과가 불명(아래 ‘결과 불명 뒤 재시도’)일 때 같은 요청을 다시 보내면, 첫 시도가 실제로 커밋됐고 그 뒤 새 세션이 만들어졌다면 재시도가 그 새 세션까지 무효화한다. 새 로그인 자격 증명으로 보낸 재시도는 특히 그렇다.
  - 조건부 방식의 비용: 동시 변경이나 재설정이 먼저 버전을 올렸다면 전체 로그아웃은 401이고 효과가 없다(‘이미 낡은 자격 증명의 요청’이므로). 이때 사용자는 전체 로그아웃이 됐는지 알 수 없다. 다만 그 자격 증명 시점의 모든 세션은 이미 무효이고(버전 T 세션 전부), 그 뒤 생긴 세션(변경이 승격한 세션·재설정 뒤 로그인)은 요청이 인증 당시 가진 의미의 ‘모든 세션’이 아니므로 남는 것이 맞다. 확실히 정리하려면 다시 로그인해 **새 연산**으로 전체 로그아웃을 요청한다(그 로그인 세션도 무효가 된다는 점을 UI가 알려야 한다).
  - 조건 없는 증가를 굳이 택한다면: 결과 불명 뒤 어떤 재시도도 하지 않고, 서버 쪽 멱등 키 기록(요청 ID와 결과 버전을 같은 트랜잭션에 저장)이 필요하다. 별도 저장소가 필요한 설계이므로 이 문서는 제안하지 않는다.
- **인증과 UPDATE 사이의 보안 의미 요약**: 인증은 시점 검사이고 UPDATE는 그 뒤 실행된다. 변경(§3.4)은 T 조건이 같은 문장 안에 있어 ‘인증 시점의 상태 = UPDATE 시점의 상태’가 보장되고 전체 로그아웃도 같은 조건을 쓴다. 재설정은 인증된 세션이 없고 1회용 증명이 같은 역할을 한다(§3.5).
- **Redis만으로 하는 방식은 권하지 않는다**: `SMEMBERS` 뒤 개별 삭제는 하나의 원자 동작이 아니라서 그 사이에 생성된 세션을 놓치고, 회원 인덱스가 유실되면 존재하는 세션을 알 수 없다.
- 성공 응답과 쿠키 삭제는 **MySQL 커밋 확인 뒤**에만 한다(상태 코드는 제안: 204 + 쿠키 삭제, A-6과 같은 형태). 커밋 뒤 Redis 정리 실패는 응답에 영향을 주지 않는다. 204는 ‘이 요청이 T→T+1을 커밋했다’는 뜻이며, 버전 T까지의 모든 자격 증명이 무효라는 것 외에 이후 상태는 보장하지 않는다(그 뒤 로그인한 세션은 유효).

**결과 불명 뒤 재시도 의미 (제안)** — 커밋 호출에서 연결 끊김·타임아웃 등이 나면 503 + 별도 코드 + 쿠키 삭제 없음 + Redis 호출 없음(제안, 코드 미정). 조건부 UPDATE는 ‘T 조건’ 덕에 **같은 자격 증명으로** 다시 보내도 새 세션을 무효화하지 않는다. 그러나 이것은 ‘이 연산이 멱등’이라는 뜻이 아니며 맹목적 재시도를 권하는 것도 아니다.

| 재시도 방식 | 결과 | 평가 |
| --- | --- | --- |
| 같은 자격 증명(버전 T)으로 다시 보냄(사용자의 명시적 재시도, 응답 불명 직후) | 첫 시도가 미적용이면 이번에 적용(204). 적용됐다면 0행이라 401 | 새 세션을 지우지 않는다. 401은 ‘첫 시도가 적용됨’과 ‘다른 이유로 T 무효’를 구별하지 못한다. 두 경우 모두 T 시점의 세션은 이미 무효 |
| 불명 이후 **새로 로그인한** 자격 증명(버전 ≥ T+1)으로 다시 보냄 | 재시도가 아니라 **새 연산**. 버전을 다시 올려 그 새 세션까지 무효화 | 사용자가 의도한 전체 로그아웃이면 허용하되 UI가 ‘방금 로그인한 기기도 로그아웃됨’을 알려야 한다. 불명 결과의 ‘재시도’로 자동 전송하지 않는다 |
| 클라이언트·프록시의 자동·맹목 재시도 | 같은 자격 증명이면 위 첫 행과 같지만, 중간에 재로그인·자격 증명 교체가 끼면 위 둘째 행이 된다 | **금지**. 전체 로그아웃·변경·재설정 요청은 자동 재시도하지 않는다 |
| 조건 없는 증가 방식에서의 재시도(비권장) | 첫 시도가 적용됐고 그 뒤 세션이 생겼다면 그 세션까지 무효화 | 어떤 재시도도 안전하지 않다 |

- 불명 뒤 401을 받으면 클라이언트는 로컬 인증 상태를 지우고 로그인 화면으로 간다. ‘다른 기기가 로그아웃됐는지’는 확인할 수 없고, 확실히 하려면 로그인 후 전체 로그아웃을 새 연산으로 다시 요청한다.
- 서버가 같은 요청 안에서 새 연결로 읽어 결과를 판정하는 방식(변경의 §3.8-8과 같은 한계)은 전체 로그아웃에도 ‘버전이 T+1 이상’이라는 사실만 알려 줄 뿐 그것이 이 요청 때문인지는 구분하지 못한다. 불명을 성공이나 실패로 추정해 응답하지 않는다.
- 어떤 자격 증명으로 호출할 수 있는지(A-6과 같은 usable 규칙인지)와 Origin 규칙은 §3.8-11이다.

### 3.7 공통 실패 경계·세션 정리·경쟁

#### 3.7.1 실패 경계

이 표는 **제안**이다. 승인된 것은 ‘커밋 후 승격 실패와 커밋 결과 불명을 구분하고 전자는 재로그인을 요구한다’(§3.1)뿐이다.

| 경계 | 제안 |
| --- | --- |
| MySQL 커밋 ↔ Redis 변경 | 둘을 묶는 트랜잭션은 없다. **MySQL 커밋을 먼저**, Redis는 그 뒤. 인증 판단의 기준은 MySQL `auth_version`·`status`이며 Redis 정리 실패는 보안 결함이 아니라 정리 지연이다 |
| Redis 승격이 필요한 경로 | 승격 실패는 비밀번호 변경을 되돌리지 않는다(되돌릴 수 없음). 대신 재로그인을 요구한다(§3.4) |
| MySQL 오류 | 커밋 호출 이전 오류 = 변경 없음. 커밋 호출의 예외 = 불명 |
| Redis 조회·저장 오류 | 503 `AUTH_STATE_UNAVAILABLE`, 통과시키지 않음 |
| Redis 명령 전송 후 오류 | 결과 불명으로 취급(A-5의 `AUTH_REFRESH_OUTCOME_UNKNOWN`과 같은 원칙) |
| 재시도 기록 | (SCRUM-27 갱신: **탈퇴**는 §1 ‘탈퇴 뒤 Redis 세션 정리’로 구현했다. 모든 세션이 대상이라 버전 구분 없이 지우며, `auth_session_cleanup`은 탈퇴 전용이다. 아래 서술은 나머지 흐름에 해당한다) 탈퇴·재설정·변경·전체 로그아웃의 Redis 정리 재시도 기록(§1 ‘이후 작업’)은 아직 테이블·마이그레이션이 없다. 없으면 정리는 TTL(≤14일)과 사용 시 `revokeQuietly`에 맡긴다. **이 경우에도 아래 버전 인식 규칙을 어기는 정리(인덱스 전체 삭제 등)는 하지 않는다** |
| 단일 Redis 노드 | Lua가 여러 키를 함께 다루므로 클러스터 전환 시 해시 태그 설계가 필요하다(§2 ‘남은 작업’과 같음) |
| MySQL 읽기 일관성(전제) | 로그인·보호 요청의 회원 조회는 커밋을 즉시 보는 단일 DB(primary)라고 가정한다. 읽기 복제본·지연이 생기면 커밋 직후에도 이전 버전·해시를 읽을 수 있어 아래 경쟁 분석이 달라진다(§3.8-20) |

#### 3.7.2 버전 인식 세션 정리 (제안)

**규칙**: 변경·재설정·전체 로그아웃의 Redis 정리는 ‘이 연산이 커밋한 새 버전 N’을 기준으로, **`authVersion < N`인 세션만** 삭제한다. 회원 인덱스(`auth:member:<id>:sessions`)를 통째로 지우거나 ‘현재 sid를 제외한 전부’를 지우는 방식은 쓰지 않는다. N 이후에 만들어졌거나 승격된 세션(로그인한 새 세션, 승격된 현재 세션, 뒤따른 연산이 만든 세션)을 지우기 때문이다.

**N 확정**: N은 같은 MySQL 트랜잭션 안에서 UPDATE 뒤 행 잠금을 쥔 상태로 읽는다(변경은 T+1). 커밋 전에 읽은 값에서 계산하거나 커밋 뒤에 다시 읽으면 다른 연산이 끼어들어 값이 어긋난다. 정리 기록(§3.8-9)은 `(memberId, N)`을 저장한다.

**정리 연산 (제안)**
1. 인덱스를 `SSCAN`으로 나눠 읽어 sid 목록을 얻는다(조회는 원자적이지 않아도 된다).
2. sid마다 Lua 스크립트 한 번: 세션 HASH가 없으면 인덱스에서 sid만 제거. 있으면 `memberId` 일치 **그리고** `tonumber(authVersion) < N`일 때만 세션·`:used`를 삭제하고 인덱스에서 제거. 그 밖에는 변경 없음. 버전 비교는 **숫자 비교**다(기존 `ROTATE`·`REVOKE`는 문자열 동등 비교만 한다).

**경쟁에 안전한 이유**
- 세션의 `authVersion`은 생성 시점의 회원 버전(또는 승격이 정한 값)이며 이후 바뀌는 것은 승격뿐이다(승격은 값을 올린다). 조건 `version < N`은 단조적이다. 한 번 참이 된 세션은 계속 참이고, N 이상인 세션은 이 기록으로 절대 삭제되지 않는다.
- 따라서 정리가 로그인·승격·뒤따른 변경/재설정/전체 로그아웃과 어떤 순서로 겹쳐도 N 이상의 세션은 살아남는다. 정리 기록은 **멱등**이고 몇 번 어느 순서로 다시 실행해도 안전하며, 오래된 기록의 지연된 재시도가 더 새로운 세션을 지울 수 없다.
- 스크립트 하나가 세션 하나만 다루므로(선언된 키 3개) 클러스터로 바꿔도 해시 태그만 맞추면 되고, 한 스크립트가 오래 Redis를 막지 않는다.

**남는 틈 (보안 문제 아님)**
- 정리가 끝난 **뒤에**, 커밋 이전에 읽은 낡은 버전으로 로그인이 세션을 만들면(`authVersion < N`) 그 세션은 정리되지 않고 남는다. MySQL 버전 비교가 계속 거부하며 TTL(≤14일)·사용 시 `revokeQuietly`로 사라진다. 필요하면 주기적 청소(정리 기록의 N으로 재실행)로 줄일 수 있다.
- 정리가 승격보다 먼저 실행되면 승격 대상인 현재 세션(`authVersion = T < N`)이 지워져 승격이 0을 반환한다. 이 경우 ‘커밋 성공 + 승격 실패’(재로그인 요구)로 처리되며 fail closed다. 정리 작업이 요청 처리와 별개 스레드·재시도로 돌 때 생길 수 있다. 피하려면 요청 경로의 승격을 먼저 하고 정리는 그 뒤에 시작하거나, 정리 기록에 제외할 sid를 함께 두는 방식이 있다(구현 선택).
- 인덱스가 유실·만료되면 정리가 세션을 찾지 못한다. 이때도 MySQL 비교가 차단한다.

**정리를 구현하지 않는 선택**: 버전 인식 연산이 구현되기 전에는 정리를 **구현하지 않고** TTL·`revokeQuietly`에 맡기는 것이 허용된다(보안은 MySQL 비교가 보장). 허용되지 않는 것은 위 규칙을 어기는 ‘인덱스 전체 삭제’다. 현재 코드에는 탈퇴 외에 일괄 삭제 경로가 없다.

#### 3.7.3 경쟁 조합 (변경·재설정·전체 로그아웃·로그인·재발급·승격)

전제: 모든 연산은 같은 회원 행의 `auth_version`을 쓴다. 인증 판단은 MySQL이 기준이다. ‘응답이 자격 증명을 줬다’는 ‘서버가 마지막으로 확인한 시점에 유효했다’일 뿐이다. 응답 생성 시점·수신 시점·이후의 유효를 모두 보장하지 않으며, 그 사이에 커밋된 더 나중의 버전 증가는 응답에 반영되지 않는다. 변경·전체 로그아웃의 UPDATE는 토큰 버전 T 조건부(제안), 재설정은 조건 없음(1회용 증명으로 보호)을 전제로 아래 표를 읽는다.

| 경쟁 | 결과 |
| --- | --- |
| 변경 ↔ 같은 토큰(버전 T)의 변경 중복 요청 | 조건부 UPDATE 하나만 커밋(영향 행 1), 나머지는 0 → 401. 이긴 쪽만 새 자격 증명을 받는다 |
| **같은 세션의 연속 변경** (변경1이 T→T+1, 변경1 응답의 새 자격 증명으로 변경2가 T+1→T+2) | 변경2는 **변경1의 응답을 받은 뒤에야** 시작할 수 있고, 응답은 승격 성공 뒤에 나가므로 변경1의 승격은 변경2의 커밋보다 **반드시 먼저** 끝난다. 이 순서에서 ‘변경1의 승격이 변경2 커밋 뒤에 실행’되는 경우는 존재하지 않는다. 변경2의 정리(N=T+2)는 T+1 이하의 낡은 세션을 지우고 변경2가 승격한 현재 세션(T+2)은 남긴다. 변경2를 변경1 응답 전에 이전 토큰(T)으로 보내면 연속 변경이 아니라 같은 토큰의 동시·중복 요청(첫 행)이다 |
| 변경1의 **늦은 승격**(변경1 커밋 뒤 승격 호출이 지연되는 사이 **다른 행위자**가 T+1→T+2로 올림) | 연속 변경이 아니라, 재설정(토큰 조건 없음) 또는 변경1 커밋 뒤 새 비밀번호로 로그인한 **다른 세션**(버전 T+1)의 변경·전체 로그아웃이 끼어든 경우에만 생긴다(변경1과 같은 토큰 T로 보낸 요청은 조건부 UPDATE에서 0행이라 끼어들 수 없다). 승격 조건(세션 `authVersion` = T)이 참이면 세션이 T+1로 승격되지만 MySQL은 이미 T+2라 그 자격 증명은 즉시 무효이고, 끼어든 쪽의 정리(N=T+2)가 먼저 실행됐다면 세션이 지워져 승격이 0을 반환해 ‘커밋 성공 + 승격 실패’(재로그인)가 된다. 변경1이 200을 반환하더라도 위 ‘성공 응답의 의미’대로 유효를 약속하지 않는다 |
| 변경(세션 S, 토큰 T) ↔ 다른 세션 S2(새 비밀번호로 로그인해 버전 T+1)에서의 변경 | S2의 변경이 T+1→T+2로 커밋하면 변경1(S)의 정리 기록(N=T+1)은 S2의 세션(버전 T+1)을 **지우지 않는다**(`< T+1`만 삭제). 변경2의 정리(N=T+2)가 S·S2의 낡은 세션을 지우되 변경2의 현재 세션(T+2)은 남긴다. 인덱스 전체 삭제였다면 변경1의 정리가 S2의 세션까지 지웠을 것이다 |
| 변경 ↔ 재설정 | 재설정은 토큰 버전 조건이 없다. 재설정이 먼저 커밋하면 변경은 401. 변경이 먼저면 재설정이 이어서 T+2로 올리고 변경이 받은 승격 세션(T+1)은 무효다. 재설정은 새 자격 증명을 만들지 않으므로 재설정 정리(N=T+2)가 승격 세션을 지워도 문제없다 |
| 변경 ↔ 전체 로그아웃(같은 토큰 T) | 둘 다 T 조건부라 **하나만** 커밋(영향 행 1)하고 나머지는 0행 401이다. 로그아웃이 이기면 204이고 변경은 401이라 승격·새 자격 증명이 없다. 변경이 이기면 변경이 승격한 세션(T+1)이 살아 있고 전체 로그아웃은 401이다(효과 없음, 위 §3.6의 ‘조건부 방식의 비용’). 전체 로그아웃 204 이후에는 T까지의 어떤 자격 증명도 쓸 수 없다 |
| 재설정 ↔ 재설정 | 둘 다 증명 하나씩을 소비해 커밋되고 버전이 두 번 오른다. 각 정리는 자기 N 미만만 지운다 |
| 재설정 ↔ 전체 로그아웃 | 재설정은 조건이 없어 항상 커밋(탈퇴 제외)한다. 재설정이 먼저면 전체 로그아웃(T)은 0행 401이다. 로그아웃이 먼저면 재설정이 이어서 한 번 더 올린다. 어느 순서든 T 시점의 세션은 모두 무효다 |
| 전체 로그아웃 ↔ 전체 로그아웃 | 같은 토큰 T면 하나만 성공하고 나머지는 401. 서로 다른 세션이 각자 T로 보내도 같은 T이므로 마찬가지다. 한쪽이 먼저 커밋하고 사용자가 새로 로그인한 뒤 지연된 쪽이 도착해도 T 조건 때문에 새 세션은 무효화되지 않는다(조건 없는 방식이면 무효화됨) |
| 변경 ↔ 같은 세션의 재발급(A-5) | 재발급이 MySQL 확인 뒤 이전 버전으로 회전 명령을 보냈다면, 승격 이후의 회전은 버전 불일치로 0 → 401 + 쿠키 삭제 응답이 된다. 그 응답이 변경 응답의 새 쿠키 **뒤에** 도착하면 새 쿠키가 지워져 로그아웃처럼 보인다. 반대로 회전이 승격보다 먼저 적용되면 재발급 응답은 낡은 버전의 access와 쿠키를 주고 승격이 해시를 다시 바꾼다. 어느 쪽이든 fail closed(재로그인)이며 서버가 응답 도착 순서를 막을 수 없으므로 FE가 변경과 재발급을 직렬화해야 한다(기존 Web Locks 기준) |
| 재발급(A-5) ↔ 변경/재설정/전체 로그아웃(다른 세션 포함) | 현재 코드에서도 재발급의 MySQL 버전 확인과 회전 사이는 원자적이지 않다. 확인 직후 버전이 오르면 회전이 성공해 200이 나가지만 그 access는 MySQL 비교에서 거부된다. 재발급의 200은 발급 시점의 유효조차 보장하지 않는다(마지막 MySQL 확인 이후의 커밋은 반영되지 않는다) |
| **지연된 전체 로그아웃·변경 요청**(인증은 통과했으나 UPDATE 전에 멈춤) ↔ 그 사이 재설정 + 새 로그인 | 토큰 버전 T 조건부 UPDATE이므로 지연된 요청은 0행 401이고 새 세션(버전 ≥ T+1)은 그대로다. 조건 없는 UPDATE였다면 새 세션이 무효화된다(§3.6) |
| 전체 로그아웃·변경 **결과 불명 뒤 재시도** ↔ 첫 시도의 실제 커밋 + 새 로그인 | 같은 자격 증명(T)의 재시도는 0행 401이라 새 세션을 지우지 않는다. 새 로그인 자격 증명으로 보내는 요청은 재시도가 아닌 새 연산이다(§3.6 ‘결과 불명 뒤 재시도 의미’) |
| 변경 ↔ 로그인(같은 회원) | 로그인은 회원 행을 한 번 읽어 그 해시·버전으로 세션을 만든다. 커밋 이전에 읽었다면 세션 버전은 낡았고 첫 보호 요청·재발급에서 거부된다(이전 비밀번호로 검증을 통과한 로그인도 같다). 커밋 이후에 읽으면 새 해시·새 버전이다. 낡은 세션은 정리 기록이 지우거나 TTL로 사라진다. 이 분석은 §3.7.1의 ‘즉시 일관 읽기’ 전제에 의존한다 |
| 변경/재설정/전체 로그아웃 ↔ 현재 기기 로그아웃(A-6) | A-6은 검증된 sid+회원+버전(T)을 대조해 폐기한다. 승격이 먼저 세션 버전을 T+1로 올렸다면 폐기는 불일치로 0이고 204·쿠키 삭제만 나간다. 이때 승격된 세션은 변경 응답이 준 새 자격 증명으로 계속 쓸 수 있다. 요청한 자격 증명(T)은 이미 무효이므로 ‘제시된 자격 증명이 더는 쓸 수 없다’는 A-6의 의미는 지켜진다 |
| 변경/재설정/전체 로그아웃 ↔ 회원 탈퇴 | 변경·재설정·전체 로그아웃의 UPDATE는 `status='ACTIVE'`를 조건으로 하고 탈퇴와 행 잠금으로 직렬화된다. 변경 커밋 뒤 탈퇴가 이어지면 승격된 세션도 `ACTIVE` 확인에서 거부된다. 탈퇴 정리(W13)는 인덱스 전체 삭제가 맞다(회원이 더는 쓸 수 없음) |

### 3.8 구현 선택·미결 항목 (사용자 승인 사항이 아님)

| # | 항목 | 선택지 | 권장·메모 |
| --- | --- | --- | --- |
| 1 | 짝 없는 서로게이트 | (a) 가입·변경·재설정에서 거부 (b) 그대로 | (a). 로그인은 같은 입력이 불일치로 처리되므로 영향 없음 |
| 2 | 유니코드 정규화(NFC) | (a) 하지 않음(현재) (b) 해시 전 NFC | 변경·재설정 구현 **전에** 결정. 도입하면 기존 해시와 호환 불가 |
| 3 | 변경 시 현재 비밀번호 확인 | API v2 M-5: `currentPassword` 요청 필드, 이메일 계정은 현재 비밀번호 확인(`INVALID_CURRENT_PASSWORD`) | **API v2 설계 초안에서 정해짐(구현은 아직 없음).** 확인이 없으면 30분짜리 access 하나로 비밀번호를 바꾸고 14일짜리 refresh를 새로 받게 되므로 확인은 필요하다(승격은 refresh 쿠키를 요구하지 않는다). 남은 미결: 현재 비밀번호 추측 한도(D04는 로그인 실패만 다루고 M-5의 한도는 적혀 있지 않음) |
| 4 | 새 비밀번호 = 현재 비밀번호 허용 | 허용 / 거부 | 미정(API v2에 언급 없음) |
| 5 | 소셜 전용 계정(`password_hash` NULL)의 변경·재설정·비밀번호 설정 | 변경(M-5): API v2가 `PASSWORD_NOT_SET`으로 거부. 재설정(A-10~A-12)·최초 설정: 허용 / 거부 | 변경은 API v2에서 거부로 정해짐(설계 초안). 재설정·최초 비밀번호 설정은 미정(로그인은 NULL을 불일치로 처리). 허용하면 §3.2 불변식(버전 증가) 적용 |
| 6 | 승격 시 이전 refresh 해시를 `:used`에 넣는가 | 넣음(회전과 같음) / 안 넣음 | 넣음 권장: 이전 쿠키 재제시는 재사용으로 그 세션 폐기. 안 넣으면 401만 나고 세션이 남는다 |
| 7 | 커밋 후 승격 실패 응답 형태·상태·코드 | 오류 응답(가칭 `PASSWORD_CHANGED_RELOGIN_REQUIRED`) / 200 + 재로그인 플래그 | 미정(전부 제안). 비밀번호는 변경됐으므로 변경이 안 된 것으로 오해하게 하는 형태는 피한다. 200 계열은 일반 클라이언트가 성공으로 오인해 토큰 부재를 놓칠 위험이 있고, 4xx/5xx 계열은 자동 재시도를 유발할 수 있다 |
| 8 | 커밋 결과 불명 응답·서버 재확인 읽기 | 503 + 가칭 별도 코드 / 기존 코드 재사용; 재확인 함·안 함 | 미정. 재확인은 ‘새 비밀번호 일치 + 버전 T+1’일 때만 확정으로 쓰고 그 밖은 계속 불명(§3.4 관찰의 한계) |
| 9 | 변경·재설정·전체 로그아웃의 Redis 정리 재시도 기록 | 신규 테이블 / TTL 의존 | 탈퇴(W13)와 같은 테이블로 통합 검토. 기록은 `(memberId, N)`을 담고 §3.7.2의 버전 인식 연산만 쓴다 |
| 10 | 전체 로그아웃 구현·UPDATE 조건 | 토큰 버전 T 조건부 `auth_version`+1 / 조건 없는 +1 / Redis 순회 | **조건부 권장**(지연·중복 요청과 결과 불명 재시도가 새 세션을 무효화하지 못함, §3.6). 조건 없는 +1은 멱등이 아니라 비권장, Redis 순회는 원자성·인덱스 유실 문제로 비권장. 어느 쪽이든 사용자 확인 전까지 제안이다 |
| 11 | 변경·전체 로그아웃의 자격 증명·Origin·쿠키 규칙 | A-6과 같은 usable 규칙 / access만 | 미정. 변경은 Bearer만 읽지만 응답이 쿠키를 설정하므로 Origin·CORS 확인 필요 여부도 결정 |
| 12 | 이메일 인증 코드 목적(purpose) 구분과 증명 바인딩 | 가입·재설정·소셜 충돌 등 분리 | 분리 권장(증명은 이메일+목적에 바인딩) |
| 13 | `email_verified_at` 설정 시점 | 가입 후 별도 인증 / 재설정 성공 시 설정 여부 / 소셜 A-14 성공 시 설정 여부 | 일부 정해짐: API v2는 이메일 가입(A-3)의 메일 인증을 생략한다(가입이 증명을 요구하지 않음, 현재 `POST /members`와 일치). 소셜 가입은 필요할 때 A-13/A-14로 인증한다. **소셜 A-14 성공 시 설정을 권장 로컬 구현으로 반영함**(SCRUM-25, 확인 시각을 증명에 원자적으로 기록해 A-9가 저장. 제공자 주장만으로는 설정하지 않음, 기존 행은 바꾸지 않음). 제공자 주장의 취급·기존 행 처리, 이메일 가입 후 별도 인증·재설정 성공 시 설정 여부는 미정 |
| 14 | 메일 발송 실패 시 코드·재발송 간격 표식 | 표식 해제 / 유지 | 해제 권장(사용자가 60초 기다리지 않게). 이전 코드는 이미 무효 |
| 15 | 코드 발송·검증의 이메일·IP 한도와 일일 상한 | 발송: API v2 D04 이메일당 3회/15분·IP당 20회/시간(A-10, 승인·미구현). 검증 실패 한도: D07, 집계 범위 공동 확인 중. 일일 상한·A-13·M-18 적용 여부: 미정 | 발송 한도 값은 정해졌다. §3.3 계산의 하루 메일 1,440통은 이 한도(이메일당 3회/15분 → 최대 288통/일)가 적용되면 달라지고, 추측 확률은 ‘실패 5회’의 범위(§3.8-18)에 달려 있다. 일일 상한과 다른 흐름의 적용 여부는 사용자 확인 필요 |
| 16 | 증명 소비 방식 | 먼저 소비(제안) / 소비·커밋 사이 예약 락 | 먼저 소비 |
| 17 | 코드·재설정 요청 응답에서 계정 존재 비노출 | A-10: API v2가 같은 응답으로 정함. A-11·A-12·A-13: 항상 같은 응답 / 구분 | A-10은 정해짐(설계 초안). 나머지는 같은 응답 권장(로그인과 같은 원칙). 응답 시간·메일 발송 여부 차이도 노출 경로 |
| 18 | **승인 문구의 세부 의미 확인** | ‘실패 5회’가 코드당인지 이메일 단위인지, 재발송 시 횟수 초기화 여부, 5번째 실패의 효과, 5분·60초·10분의 기준 시각, 증명 소비 지점·바인딩 | §3.3 ‘추론’ 표. 사용자(또는 원 결정 기록) 확인 전에는 추론으로만 취급 |
| 19 | 승격 후 MySQL 재확인 | 한다(재확인 결과가 N이 아니면 세션을 폐기하고 재로그인 응답) / 안 한다 | 창을 줄일 뿐 제거하지 못한다(재확인 직후 커밋 가능). 어느 쪽이든 §3.4 ‘성공 응답의 의미’는 같다 |
| 20 | MySQL 읽기 일관성 전제 | 단일 primary 읽기 확인 / 복제본 허용 | 현재 `application.yml`에 단일 `datasource`만 있다는 점만 확인했다. 복제본을 도입하면 §3.7.3 재검토 |
| 21 | 전체 로그아웃·변경의 결과 불명 뒤 재시도 의미와 401 해석 | 같은 자격 증명(T)의 명시적 재시도만 허용 / 서버 멱등 키 기록 / 재시도 없음 | 첫째 권장, 자동·맹목 재시도 금지. 재시도 401은 ‘첫 시도 적용’과 ‘다른 사유 무효’를 구분하지 못한다는 점을 수용할지 사용자 확인. 새 로그인 자격 증명의 요청은 새 연산이며 그 기기도 로그아웃된다는 UI 안내 필요(§3.6) |
| 22 | 재설정의 조건 없는 증가 | 현재(1회용 증명으로 보호) / 재설정 시작 시점의 버전을 증명에 묶어 조건부 | 현재안은 증명 하나당 증가 한 번이라 멱등성 문제가 없다. 이메일 인증 도중 로그인한 세션이 재설정 완료 시 무효화되는 것은 재설정의 의미(‘모든 세션 무효’)와 맞다 |

**공동 확인 대기 항목 (API v2·15 설계 착수 전 결정 사항 기준, 2026-12-02T12:23Z(UTC) 재조회)** — API v2 12/2 말미는 ‘API v2와의 상세 공동 확인은 진행 중’이라고 적고, 15 페이지의 D07·D08은 ‘세부 조건 미정’이다. 아래는 아직 확립된 계약이 아니다. D03은 15 페이지에서 ‘확정’이고 API v2 §0과 값이 일치하므로 이 표에서 뺐다. 이 표는 12-02 시점의 기록이다. 구현 뒤의 D03·D07·D08 ↔ API v2 대조(2026-12-04)는 [SCRUM-26 인증 계약 대조](../verification/SCRUM-26-contract-acceptance.md)를 본다.

| 항목 | 상태와 근거 | 이 문서의 관련 위치 |
| --- | --- | --- |
| M-5 성공 응답의 상태·본문·쿠키 형식 | API v2 §2 M-5 ‘성공 응답의 상태·본문·쿠키 형식은 협의 중 (기존 204안 재검토)’, 말미 D08 ‘정확한 HTTP 응답과 쿠키 형식은 미확정’ | §3.4 결과 구분 표, §3.8-7 |
| M-5 커밋 후 승격 실패·커밋 결과 불명의 HTTP 응답 | 구분 자체는 D08 승인. 상태·코드는 미확정 | §3.4, §3.8-7·8 |
| M-5·A-12·전체 로그아웃의 동시성·부분 실패 | API v2 말미 ‘동시성·부분 실패 설계 초안은 BE PR #24 참고, 상세 공동 확인 진행 중’ | §3.4~§3.7 전체(제안·분석) |
| M-5 다른 기기 폐기 방식 | API v2 §2 ‘v1의 refresh 폐기 규칙을 v2 세션 모델에 적용한 가안’ | §3.4, §3.7.2 |
| 코드 실패 5회의 집계 범위·소비 시점·발송 실패 응답 | API v2 말미 D07 ‘공동 확인이 필요하다’, A-10 서술 ‘실패 범위와 응답 등 세부 구현은 공동 확인 중’ | §3.3 추론 표, §3.8-14·18 |
| 6자리·5분·5회·60초·10분이 A-13·A-14·M-17·M-18에도 적용되는지 | API v2는 A-10 서술에서만 수치를 적고, 15 D07은 ‘소셜 인증·재인증 적용 범위는 공동 확인 중’이라고 적음 | §3.3 흐름별 표 |
| 전체 로그아웃 엔드포인트 | API v2에 번호·경로·본문 없음 | §3.6, §3.8-10·21 |

### 3.9 불일치와 현재 문서·코드의 한계

아래는 M-5 구현 전의 기록이다. 승격 연산(`AuthSessionStore.promote`)과 `auth_version`을 올리는 조건부 UPDATE는 이제 있다(§3.4.1). 버전 인식 일괄 삭제와 전체 로그아웃·재설정 경로는 여전히 없다.

- 이 문서의 기존 표현은 ‘비밀번호 재설정처럼 모든 세션을 무효화할 때’ 한 경우뿐이었다. 변경은 **현재 세션을 살리고** 나머지를 죽이는 점이 다르므로 §3.4의 승격 연산이 새로 필요하다(`AuthSessionStore`에는 `find`·`create`·`rotate`·`revoke`·`revokeQuietly`만 있다).
- 정리용 버전 인식 삭제도 새 연산이다. 기존 `REVOKE`는 sid·회원·(선택)해시·(선택)버전의 **동등** 비교만 하고, `ROTATE`·`REVOKE`의 버전 비교는 문자열이다.
- 코드에 `auth_version`을 올리는 경로가 없어, 현재 ‘버전 불일치’ 테스트는 SQL로 값을 직접 바꾼다. 올리는 쪽(조건부 UPDATE)은 새로 구현·검증해야 한다.
- 탈퇴(M-6)는 `auth_version`을 올리지 않고 회원 `ACTIVE` 확인으로 차단한다. 변경·전체 로그아웃은 `ACTIVE`가 유지되므로 `auth_version`이 유일한 차단 수단이다.
- 로그인은 이전 쿠키의 세션을 폐기하지 않는다(§2 ‘남은 작업’). 전체 로그아웃·변경 후에도 이 세션은 버전 불일치로 막힌다.
- 보호 요청·재발급은 MySQL 확인과 후속 동작이 원자적이지 않아 200이 ‘마지막 확인 시점에 유효했다’는 것 이상을 뜻하지 않는다. 발급 시점의 유효도 보장하지 않는다(§3.7.3). §2 흐름 표는 이를 따로 적지 않았다.
- 전체 로그아웃의 조건 없는 증가는 멱등이 아니다. 지연된 요청과 결과 불명 뒤 재시도가 그 사이 만들어진 새 세션을 무효화할 수 있어, 조건부 UPDATE와 ‘결과 불명 뒤 재시도 의미’(§3.6)를 제안한다. 이는 승인된 사항이 아니며 §3.8-10·21에서 확인이 필요하다.
- 이메일 코드·증명·발송 관련 코드, 설정(`AuthProperties`), 오류 코드(`ErrorCode`), 메일 발송 수단(의존성·환경 변수)이 모두 없다. 메일 서비스 선택은 이 계약에 포함되지 않는다.
- A-5 쿠키 삭제 규칙(401 두 코드와 A-6 204에서만 삭제)을 변경·전체 로그아웃 응답에 어떻게 적용할지는 §3.4·§3.6의 제안을 따르며 확정이 필요하다.

### 3.10 필요한 테스트 (작성 당시 목록)

‘비밀번호 변경’ 항목은 `PasswordChangeIntegrationTest`·`PasswordChangeServiceTest`가 핵심 경로를 확인하지만 아래 목록 전부를 덮지는 않는다(재설정·전체 로그아웃과의 경쟁 등). 그 밖의 항목은 해당 기능이 없어 작성되지 않았다.

단위(`MemberInputPolicyTest` 확장)
- 짝 없는 서로게이트(단독 high/low), NFD 한글, 경계(코드포인트 10 미만, 72/73바이트)가 가입·변경·재설정 입력 모두에 같은 결과인지

이메일 코드·증명 (Testcontainers Redis + `MutableClock`)
- 5분 직전 성공 / 5분 직후 만료. 6자리 형식(앞자리 0 포함). 코드 원문이 Redis·로그·응답에 없음
- 실패 4회 후 성공, 실패 5회째 코드 폐기(이후 올바른 코드도 거부), 새 코드로 횟수 0(§3.8-18에서 확정된 해석에 맞춰 조정)
- 재발송 59초 거부(`Retry-After`) / 60초 허용. 재발송 후 이전 코드 거부. 동시 재발송은 하나만 성공
- 같은 올바른 코드를 동시에 검증해도 증명은 하나만 생성. 동시 오답 10건이 실패 횟수를 5 넘게 올리지 못함
- 증명: 10분 직전 사용 / 직후 만료, 두 번째 사용 거부, 다른 이메일·목적에 사용 거부, 동시 소비는 하나만 성공
- Redis 장애(조회·저장·명령 후 오류)는 503이고 통과시키지 않음. 메일 발송 실패 처리(§3.8-14)
- 입력 검증 실패는 증명을 소모하지 않음(§3.3 순서)

비밀번호 변경 (Testcontainers MySQL + Redis)
- 정상: `auth_version` +1, 응답의 새 access의 `auth_version`·Redis 세션 `authVersion`·새 `refreshHash` 일치, 이전 access·refresh 거부, **다른 세션의 access·refresh 모두 401**, 새 비밀번호로 로그인 가능·이전 비밀번호 불가
- 승격이 refresh 해시와 무관하게 `sid`+버전으로만 조건 판정(승격 직전에 같은 세션이 회전해도 승격됨)
- 동시 변경 2건에서 하나만 성공하고 `auth_version`이 정확히 +1, 진 쪽 401
- **같은 세션의 연속 변경**: 변경1 응답의 자격 증명으로만 변경2를 시작하며(응답 전에 변경2를 보내는 경우는 ‘같은 토큰 동시 요청’ 테스트), 변경1의 승격이 변경2 커밋보다 먼저 끝나 있음을 확인하고, 변경2 성공 후 최종 버전이 +2, 최종 세션 `authVersion`·access의 `auth_version`이 T+2
- **늦은 승격**(연속 변경이 아님): 변경1 커밋 뒤 승격 호출을 멈춘 상태에서 **다른 행위자**(재설정, 또는 변경1 커밋 뒤 새 비밀번호로 로그인한 다른 세션의 변경)가 T+2를 커밋하게 한 뒤 승격을 풀면, 승격 결과가 무엇이든(성공 또는 정리가 먼저 지운 0) 변경1의 자격 증명은 첫 보호 요청·재발급에서 401. 변경1이 200을 반환하는 경우에도 ‘반환 시점 유효’를 단언하는 테스트를 쓰지 않는다(200 직후의 보호 요청이 401일 수 있음을 명시적으로 허용)
- 변경 ↔ 같은 세션 재발급, 변경 ↔ 로그인 경쟁에서 fail closed(이전 버전 자격 증명이 통하지 않음)
- **커밋 성공 + 승격 실패**(Redis 승격 호출만 실패하도록 주입): MySQL 값은 변경됨, 응답은 ‘변경됨·재로그인’ 응답이며 새 토큰 없음, 새 비밀번호로 로그인 가능, 이전 토큰으로 재전송해도 이중 적용 없이 401
- **커밋 결과 불명**(커밋 호출 예외를 주입): 별도 코드의 503, Redis 호출 없음, 쿠키 변경 없음, 두 경우의 응답 코드가 서로 다름. 불명 응답 뒤 실제 DB 상태가 ‘적용’·‘미적용’ 두 경우 모두에서 서버가 불명을 성공/실패로 단정하지 않음
- 커밋 전 실패(롤백)에서 비밀번호·버전·세션이 모두 그대로
- 탈퇴 직전·직후, 재설정·전체 로그아웃과의 경쟁

버전 인식 정리 (Testcontainers Redis, 필요하면 MySQL)
- 버전 < N 세션은 삭제, 버전 ≥ N 세션(커밋 뒤 로그인한 새 세션, 승격된 현재 세션)은 보존
- 오래된 정리 기록(N 작음)을 늦게 재실행해도 더 새로운 세션을 지우지 않음, 같은 기록을 여러 번 실행해도 결과 동일(멱등)
- 인덱스에만 있고 세션이 이미 없는 sid는 인덱스에서 제거. 버전 비교가 숫자 비교(예: 9 < 10)
- 정리 도중 새 세션 생성·승격이 겹쳐도 N 이상 세션은 삭제되지 않음
- 인덱스 전체 삭제 방식이 쓰이지 않음(회귀)

재설정·전체 로그아웃
- 재설정: 증명 필요·소비, 모든 세션 무효, 자동 로그인 없음, Redis 삭제 실패 시에도 기존 세션이 401, 증명 소비 후 MySQL 실패 시 증명 재사용 불가, 재설정 직후 새 비밀번호로 만든 세션이 늦은 정리에서 살아남음
- 전체 로그아웃: 모든 기기의 access·refresh 거부, 진행 중 로그인이 만든 세션도 거부, 커밋 불명에서 503이고 쿠키 유지, Redis 정리 실패에도 성공 응답
- 전체 로그아웃 **조건부 UPDATE**: 같은 토큰 T로 동시 2건이면 하나만 204·버전 +1이고 나머지는 401. 변경 ↔ 전체 로그아웃(같은 T) 경쟁은 둘 중 하나만 성공한다. 로그아웃이 성공하면 변경은 401이고 승격 세션이 없으며 T까지의 모든 자격 증명이 거부된다. 변경이 성공하면 로그아웃은 401이고 변경이 승격한 세션은 유효하다(‘효과 없음’이 문서와 일치)
- **지연된 요청이 새 세션을 지우지 않음**: 전체 로그아웃 요청을 인증 통과 뒤 UPDATE 직전에 멈추고, 그 사이 재설정(또는 다른 기기의 변경·전체 로그아웃)과 새 로그인을 마친 뒤 풀면 0행 401이고 새 세션의 access·refresh는 계속 유효하다. 같은 시나리오를 조건 없는 UPDATE로 바꾸면 새 세션이 무효가 됨을 보여 주는 대조 테스트(문서의 비권장 근거로만 사용, 구현에는 포함하지 않음)
- **결과 불명 뒤 재시도**(커밋 호출 예외 주입, 실제 DB 상태를 ‘적용’·‘미적용’ 두 경우로 나눔): 같은 자격 증명으로 다시 보내면 ‘적용’이었다면 401이고 그 사이 새 로그인으로 만든 세션은 유효, ‘미적용’이었다면 204·버전 +1. 어느 쪽에서도 새 로그인 세션의 버전이 건드려지지 않음. 불명 응답 자체는 쿠키 유지·Redis 호출 없음·서버가 성공/실패로 단정하지 않음. 클라이언트 쪽에 자동·맹목 재시도 경로가 없음(요청이 한 번만 나감)

회귀
- 기존 `AuthIntegrationTest`·`RedisFailureTest`·`MemberSignupIntegrationTest`·`MemberInputPolicyTest`가 계속 통과

### 3.11 비밀번호 재설정 구현 (A-10~A-12, SCRUM-26)

설정 기본값에서는 A-10이 503 `PASSWORD_RESET_UNAVAILABLE`를 반환한다. 운영에서는 SMTP 어댑터를 사용하며, 12월 17일 QA에서 등록한 주소로 코드가 도착했고 미가입 주소에는 같은 화면 안내를 표시했다(QA 2-4·2-5).

#### 3.11.1 SMTP 어댑터 (`SmtpPasswordResetMailer`)

- **선택**: `PasswordResetMailConfig`가 `app.password-reset.mail.enabled=true`일 때만 만든다. 켜면 `host`·`username`·`password`·`from`(표시 이름 없는 주소 하나)이 모두 필요하고, 하나라도 없거나 잘못되면 키 이름만 담은 오류로 기동을 거부한다(값은 메시지에 넣지 않는다). 생성 시 SMTP에 접속하지 않으며 actuator health에 메일 검사를 넣지 않는다(`spring-boot-starter-mail` 대신 `angus-mail`만 의존). 환경 변수: `.env.example`의 `PASSWORD_RESET_MAIL_*`.
- **보안**: `security=starttls`(기본, 587)는 STARTTLS를 **필수**로 하여 서버가 지원하지 않으면 인증·발송 전에 끊는다. `ssl`(465)은 처음부터 TLS다. 평문·무인증 모드는 없다. 서버가 TLS 연결에서 AUTH를 광고하지 않거나 쓸 수 있는 방식이 없거나 인증이 성공(235)하지 않으면 MAIL 전에 끊고 미전달로 끝낸다. 두 모드 모두 JVM 기본 신뢰 저장소로 인증서를 검증하고 서버 이름을 확인하며(`mail.smtp.ssl.checkserveridentity`), TLS 1.2·1.3만 쓴다. Jakarta Mail 디버그 출력(인증 정보가 찍힌다)은 끈다.
- **제한시간**: TCP 연결 5초·소켓 읽기 10초·쓰기 10초(각 60초 이하만 허용). 읽기·쓰기 값은 동작 한 번에 적용되며 발송 전체의 상한은 아니다. 발송 스레드는 2개라 서버가 느리면 대기열(100)이 차고 그 뒤 발급은 미전달로 무효화된다(`PasswordResetDispatcher`).
- **실패 분류(D07)**: 메시지 전송 전 실패(수신 주소 형식, 연결 거부·제한시간, TLS·서버 이름·인증 실패)와 서버의 4xx·5xx 거절(MAIL·RCPT·DATA)은 수락되지 않은 것이 확실하므로 `NotDeliveredException` → 그 발급만 무효화. 본문 전송 뒤 연결 끊김·응답 제한시간 등 결과를 알 수 없는 실패는 `DeliveryOutcomeUnknownException` → 코드를 유지하고 5분 만료를 따른다. 어느 경우든 A-10 응답은 대상이 아닌 이메일과 같은 202다.
- **메일 내용**: 제목 `[agrimate] 비밀번호 재설정 코드`(코드 없음. 코드 상수 `SmtpPasswordResetMailer.SUBJECT`, SCRUM-142에서 서비스 이름을 agrimate로 바꿈), 본문에 코드·5분 유효·1회용 안내. 봉투·헤더 발신자와 Message-ID 도메인은 `from`을 따른다.
- **로그**: 단계(`compose`·`connect`·`send`)·가장 안쪽 예외 클래스명·SMTP 응답 코드만 남긴다. 주소·코드·자격 증명·서버 응답 원문은 기록하거나 예외로 전파하지 않는다.
- **검증**(외부 연결 없음): `SmtpPasswordResetMailerTest`·`PasswordResetMailConfigTest`·`SmtpPasswordResetIntegrationTest`. 테스트가 직접 띄운 루프백 SMTP 수신기(`LocalSmtpReceiver`, STARTTLS·암묵적 TLS·AUTH PLAIN)와 실행마다 keytool로 만드는 일회용 자체 서명 인증서(`TestCertificate`), `.invalid`·`.test` 합성 주소·난수 자격 증명만 쓴다. 실행: `./mvnw test -Dtest='SmtpPasswordResetMailerTest,PasswordResetMailConfigTest'`(Docker 불필요), `./mvnw test -Dtest=SmtpPasswordResetIntegrationTest`(Docker: Testcontainers MySQL·Redis).
- **남은 일**: 공급자·발신 주소(SPF·DKIM·DMARC 포함)·검증 수신함 결정, 승인된 보관 경로로 비밀 값 주입, 검증 환경에서 실제 수신함으로 A-10~A-12 확인(후속: 2026-12-17 운영 QA 2-4~2-7에서 실제 수신함으로 코드 수신과 재설정을 확인했다. SPF·DKIM·DMARC 설정은 이 문서에서 확인하지 않았다). 공급자가 SMTP가 아닌 HTTP API만 제공하면 이 어댑터 대신 같은 실패 분류를 따르는 구현이 필요하다.

**API** (`/api/v1/auth/password-reset`, 공개, `application/json`, 성공 응답 `Cache-Control: no-store`, 쿠키를 읽거나 바꾸지 않음)

| API | 요청 | 성공 | 오류 |
| --- | --- | --- | --- |
| A-10 `POST /codes` | `{email}` | 202 `{expiresIn:300}` | 400 `INVALID_INPUT`, 429 `TOO_MANY_REQUESTS`+`Retry-After`, 503 `PASSWORD_RESET_UNAVAILABLE`(발송 수단 없음, 전역), 503 `AUTH_STATE_UNAVAILABLE` |
| A-11 `POST /verifications` | `{email, code}`(숫자 6자리) | 200 `{resetToken, expiresIn:600}` | 400 `INVALID_INPUT`(형식, 실패 횟수에 넣지 않음), 400 `RESET_CODE_INVALID`, 400 `RESET_CODE_EXPIRED`, 503 `AUTH_STATE_UNAVAILABLE` |
| A-12 `PATCH` | `{resetToken, newPassword}` | 204. 새 자격 증명 없음, 다시 로그인 | 400 `INVALID_INPUT`(**토큰 소비 전**), 400 `RESET_TOKEN_INVALID`, 503 `AUTH_STATE_UNAVAILABLE`, 503 `PASSWORD_RESET_OUTCOME_UNKNOWN` |

**A-10 계정 존재 비노출**
- 대상은 활성이고 `password_hash`가 있는 회원이다. 없는 이메일·탈퇴·비밀번호 없는(소셜 전용) 계정도 같은 제한, 같은 조회, 같은 Redis 저장, 같은 202를 거친다. 이들의 코드는 어떤 입력과도 일치하지 않고 발송하지 않는다.
- 발송은 요청 스레드 밖(스레드 2, 대기열 100, 재시도·영속화 없음)에서 한다. 수신자별 발송 실패는 항상 같은 202다. 전역 503(발송 수단 없음)과는 다른 경우다.
- 대기열 거절과 `NotDeliveredException`(전달되지 않은 것이 확실)은 **그 발급의 코드만** 무효화한다. 더 새로운 코드는 건드리지 않는다. 키·만료·실패 횟수는 남겨 대상이 아닌 이메일과 A-11 응답이 같다. 재발급 간격·발급 횟수는 되돌리지 않는다. 그 밖의 발송 예외는 전달 여부를 모르므로 코드를 유지한다. 무효화 저장이 실패하거나 프로세스가 종료되면 코드는 만료까지 남는다.

**상태와 제한** (시간은 주입한 `Clock`, Redis 오류·결과 없음은 503)

| 항목 | 값·동작 |
| --- | --- |
| 발급 제한(D04) | 이메일 3회/15분, IP 20회/시간(고정 창, 대상 여부 무관, 되돌리지 않음). 이메일당 재발급 간격 60초. 거부한 요청은 세지 않음 |
| 코드 | `SecureRandom` 6자리, 5분. Redis에는 `HMAC-SHA256(하위 키, 이메일 해시:코드)`만 저장. 하위 키는 `JWT_SECRET`에서 용도 라벨로 파생(새 환경 변수 없음, 서명 키를 바꾸면 진행 중 코드는 무효) |
| 실패 한도(D07) | 발급 코드 1건당 5회, 5번째 실패에 폐기. 새 코드는 0회부터이며 이전 코드를 덮어씀 |
| `RESET_CODE_EXPIRED` | 발급 5분 뒤부터 10분까지(키 보존 기간). 입력한 코드의 맞고 틀림과 무관. 그 뒤 키가 사라지면 `RESET_CODE_INVALID` |
| 증명(`resetToken`) | 256비트 난수, 저장은 SHA-256 키. 10분, 1회용(Lua 읽고 삭제). **회원 id와 코드 발급 시점의 `auth_version`에 묶음** |
| Redis 키 | `auth:pwreset:code:<이메일 SHA-256>`, `auth:pwreset:proof:<토큰 SHA-256>`, `auth:rl:reset:email:…`·`auth:rl:reset:ip:…`·`auth:rl:reset:resend:…`. 원문 이메일·코드·토큰은 저장·기록하지 않음 |

**A-12 처리와 실패 경계**
1. 입력 검증(§3.2 규칙) → 증명 원자 소비 → bcrypt(트랜잭션 밖) → `UPDATE … SET password_hash, auth_version+1 WHERE id AND status='ACTIVE' AND auth_version=<증명의 값> AND password_hash IS NOT NULL` → 커밋.
2. 커밋 시점에 이전 버전의 모든 access·refresh가 거부된다. Redis 세션 일괄 삭제는 하지 않는다(M-5와 같이 버전 비교 + TTL).
3. 증명 발급 뒤 M-5 변경·다른 재설정·탈퇴가 있었으면 0행이라 `RESET_TOKEN_INVALID`이고 새 비밀번호를 덮어쓰지 않는다. 같은 이메일로 다시 가입한 계정에도 쓸 수 없다.
4. 소비한 증명은 커밋 전 실패에도 되살리지 않는다. 커밋 호출 실패는 `PASSWORD_RESET_OUTCOME_UNKNOWN`이며 재실행하지 않는다. 커밋이 적용됐다면 먼저 발급해 둔 다른 증명도 버전 조건 때문에 무효다. **적용되지 않았다면** 아직 소비하지 않은 다른 증명은 만료까지 유효하다(정상 동작).

**잠정 결정·확인 대기**
- 소셜 전용 계정 제외(§3.8-5)는 잠정이다.
- 증명의 `auth_version` 조건은 §3.5의 ‘조건 없는 UPDATE’ 제안 대신 택했다(§3.8-22).
- `RESET_CODE_INVALID`·`RESET_CODE_EXPIRED` 이름은 SCRUM-26 검토에서 전달받은 API v2 명칭이다. 구현 작업에서는 API v2 원문을 다시 조회하지 않았고, 2026-12-04 [계약 대조](../verification/SCRUM-26-contract-acceptance.md)에서 원문과 이름이 같음을 확인했다. HTTP 400, 시도 소진·무효를 `INVALID`로 합치는 것, 10분 보존, `PASSWORD_RESET_UNAVAILABLE`·`PASSWORD_RESET_OUTCOME_UNKNOWN`·`AUTH_STATE_UNAVAILABLE`의 이름·상태는 잠정이다.
- ‘실패 5회’의 범위, 5분·60초·10분 기준 시각(§3.8-18), 재발급 간격 거부의 429, 발송 실패 처리(§3.8-14: 간격 표식 유지)는 공동 확인 대상이다.

**한계**
- 일 단위 발급 상한과 고정 시간창 경계의 제한 정책은 운영 검토 대상이다.
- A-11에는 별도 IP 제한이 없다. 운영 전에 추가 요청 제한과 모니터링을 검토한다.
- 프록시 신뢰 설정이 없으면 IP 한도는 프록시 하나로 합산된다.
- 응답 시간의 동일성은 코드 구조로만 맞췄고 측정하지 않았다.
- 재설정은 `email_verified_at`을 설정하지 않고(§3.8-13) 로그인 실패 카운터를 초기화하지 않는다.
- 검증: `PasswordResetIntegrationTest`, `PasswordResetUnavailableIntegrationTest`, `PasswordResetDispatcherTest`(Testcontainers MySQL 8.4 + Redis 7.4, 발송은 테스트 전용 메모리 대역).
