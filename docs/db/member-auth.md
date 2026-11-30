# 회원·소셜 ID·세션 저장 설계 (W06, SCRUM-20)

- 근거: 35 API 명세 v2 §1·§2(A-1~A-14, M-6, M-15~M-18), 16 서비스·설계 정책(회원·인증, ERD·DB), 41-5 인증, 41-6 DB 규칙, API·인증 설계 논의(2026-11-24) 결정란
- 스키마: `src/main/resources/db/migration/V202611301000__create_member.sql`, `V202611301010__create_social_account.sql`
- 검증: `src/test/java/com/agrihungry/member/domain/MemberSchemaTest.java` (Testcontainers MySQL 8.4 + Flyway)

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
        VARCHAR(20) role "USER | ADMIN"
        VARCHAR(20) status "ACTIVE | WITHDRAWN"
        INT auth_version "DEFAULT 0"
        DATETIME(6) withdrawn_at "NULL"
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

- MySQL에는 부분 인덱스(`WHERE status='ACTIVE'`)가 없어 **STORED 생성 컬럼 + UNIQUE**로 구현한다. 생성 컬럼은 JPA에 매핑하지 않는다.
- 이메일은 서비스에서 소문자로 정규화해 저장한다. 콜레이션(`utf8mb4_0900_ai_ci`)도 대소문자를 구분하지 않으므로 `A@x.com`과 `a@x.com`은 중복이다.
- 소셜 `subject`는 제공자 고유 ID라 대소문자를 구분해야 하므로 `utf8mb4_bin`을 쓴다.
- 이메일 계정과 소셜 계정은 같은 이메일이어도 자동 연결하지 않는다. 활성 이메일 충돌은 A-9의 `SOCIAL_EMAIL_CONFLICT`로 처리한다(W11).
- `email_verified_at`은 서비스가 소유권을 확인한 시각이다. 소셜 탈퇴에서 Google `auth_time`을 확인할 수 없을 때 M-18 메일을 보낼 주소의 기준이 된다. 검증된 주소가 없으면 탈퇴를 보류한다.
- `auth_version`은 비밀번호 재설정(A-12)처럼 모든 세션을 무효화할 때 새 비밀번호와 같은 트랜잭션에서 1 올린다. 보호 요청·재발급 시 Redis 세션의 값과 비교한다.
- 시간 컬럼은 KST `DATETIME(6)`이다. JPA Auditing은 JVM 시간대와 무관하게 KST 시계(`JpaAuditingConfig`)를 쓴다.

### 재가입 (D01 승인)

| 항목 | 결정 | 근거 |
| --- | --- | --- |
| 즉시 재가입 | **허용, 대기 기간 없음**. 탈퇴 트랜잭션이 커밋되어 활성 이메일·소셜 유일성이 해제되고 기존 계정의 인증이 차단되면, 같은 이메일 또는 같은 `provider+subject`로 즉시 가입할 수 있다 | D01 (사용자 승인) |
| 새 계정 | 새 `member.id` 발급. 기존 게시글·댓글·좋아요·팔로우 등 콘텐츠·관계를 연결하지 않고, 이전 `social_account` 행도 새 회원에 연결하지 않는다(이전 행은 해제 상태로 남는다) | 35 v2 §2 탈퇴 처리, D01 |
| 탈퇴 회원 복구 | 제공하지 않음. 활성 회원이 같은 이메일을 쓰면 DB가 재활성화를 거부 | 테스트 `reactivate_whenEmailTaken_rejected` |

**탈퇴 원자성과 인증 차단 (구현은 W13)**

- 회원 탈퇴(`member.withdraw()`)와 해당 회원의 모든 활성 `social_account.unlink()`는 **하나의 DB 트랜잭션**에서 처리한다. 둘이 따로 커밋되면 이메일과 소셜 중 한쪽만 해제된 상태가 생긴다.
- 롤백되면 `active_email`·`active_subject`는 해제되지 않으므로 같은 이메일·`provider+subject`로 가입할 수 없다. 해제는 커밋 이후에만 일어난다.
- M-6 성공은 이 트랜잭션의 커밋을 전제로 하며, 성공 응답 이전에 기존 인증이 차단되어 있어야 한다. 보호 요청은 MySQL 회원 `ACTIVE`를 확인하므로(§2 흐름), 커밋 시점부터 Redis 세션 삭제 완료 여부와 관계없이 기존 계정은 차단된다. 따라서 M-6 성공은 Redis 정리 완료를 기다리지 않는다.
- W13은 Redis 세션 정리 재시도 기록을 같은 탈퇴 트랜잭션에서 저장한다. 커밋 후 Redis 삭제가 실패하면 이 기록으로 재시도한다(§2 탈퇴 행). 재시도 대상은 이미 차단된 세션의 정리이며, 재가입 허용 시점에는 영향을 주지 않는다.
- 외부 소셜 제공자 연결 해제(revocation)는 W13이 DB 탈퇴 트랜잭션과 별도로 처리한다. 이 문서의 `social_account.unlink()`는 DB 상태 변경만 뜻한다.

**범위 경계**

- 이 문서와 W06 테스트는 스키마 제약(유일성 해제·롤백 시 유지)만 다룬다. 탈퇴 서비스·트랜잭션 조정은 W13, Redis 세션·인가 차단은 W08, 가입 흐름은 W07(이메일, 아래 ‘이메일 가입’)·W11(소셜)이 구현한다.
- 닉네임 반납은 D01과 무관하게 기존 활성 기준 유일성 동작을 따른다.

### 이후 작업으로 넘기는 항목

| 항목 | 담당 작업 |
| --- | --- |
| 약관 동의 정책 버전·최종 약관 문구 | 팀 확인 후 별도 마이그레이션(아래 W07 참고) |
| 세션 폐기 재시도 기록(탈퇴·비밀번호 재설정과 같은 트랜잭션) | W13 탈퇴, W12 비밀번호 재설정 |
| 탈퇴 회원 개인정보 분리 보관·파기(백업·로그 포함) | 보관 기간 팀 확인 후 |
| 자기소개 허용 문자·최대 길이 | 팀 확인 후 `bio` 길이 조정 마이그레이션 |

### 이메일 가입 (W07, SCRUM-21)

- 마이그레이션: `V202612010900__create_member_signup_consent.sql` (W15는 별도 번호 대역을 쓴다)
- 검증: `MemberSignupIntegrationTest`(HTTP 계약·저장·중복·재가입·동시 가입), `MemberInputPolicyTest`

```mermaid
erDiagram
    member ||--o| member_signup_consent : "가입 시 1건"
    member_signup_consent {
        BIGINT member_id PK,FK
        TINYINT terms_accepted "필수, CHECK = 1"
        TINYINT privacy_accepted "필수, CHECK = 1"
        TINYINT marketing_accepted "선택, 없으면 0"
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
| 약관 | `terms`·`privacy`가 `true`가 아니거나 `agreements`가 없으면 400 `TERMS_REQUIRED`. `marketing`은 선택(없으면 `false`) |
| 원자성 | 회원과 `member_signup_consent`를 한 트랜잭션에 저장한다. 약관 동의 기록 실패 시 회원도 롤백 |
| 오류 | 입력 오류 400 `INVALID_INPUT`(+`errors`), 409 `EMAIL_DUPLICATED`/`NICKNAME_DUPLICATED`. 동시 요청은 MySQL 오류 1062와 제약 이름(`uk_member_active_email`, `uk_member_active_nickname`)이 모두 일치할 때만 409로 변환하고, 그 외 DB 오류는 500으로 남긴다 |
| 가입 후 | 로그인·토큰·세션·쿠키를 만들지 않는다. `email_verified_at`은 `NULL` |
| 재가입 | 탈퇴 회원은 중복에서 제외되며 새 `member.id`로 가입한다(D01). 이전 회원의 동의 기록은 그대로 남는다 |

**수동 확인·미확정 항목 (구현하지 않음, 준비 완료로 간주하지 않는다)**

| 항목 | 상태 |
| --- | --- |
| 최종 약관·개인정보 처리방침 문구 | 미확정. 화면·법무 확인 필요 |
| 운영 정책 버전 | 미확정. 값을 임의로 정하지 않았고 `member_signup_consent`에 버전 컬럼이 없다. 확정 후 컬럼 추가 마이그레이션 + 기존 행 처리 방안 필요 |
| 가입·가용성 조회 요청 제한(D04) | 미확정. 제한 값·키·저장소를 정하지 않았고 임시 구현도 넣지 않았다. 확정 전까지 `TOO_MANY_REQUESTS`는 이 API에서 동작하지 않는다. 가용성 조회는 공개이므로 계정 존재 여부 열거에 노출된다 |
| 이메일 소유 확인(인증 메일) | 이 작업 범위 밖. 가입 직후 `email_verified_at`은 `NULL` |
| 소문자 정규화와 콜레이션 | 실제 운영 DB 콜레이션이 `utf8mb4_0900_ai_ci`인지 배포 전 확인 필요 |

`member_signup_consent`는 `member`를 참조하는 FK가 있으므로 회원 행을 직접 `DELETE`하는 테스트는 동의 기록을 먼저 지워야 한다. (W06 `MemberSchemaTest`는 동의 기록을 만들지 않아 영향 없음)

## 2. Redis 인증 세션 (W08에서 구현)

Allowlist 방식이다. 세션이 Redis에 없으면 인증을 거부한다. 서버는 `noeviction`을 사용하고, 조회·저장 실패는 503 `AUTH_STATE_UNAVAILABLE`, 정상 조회에서 세션 없음·폐기는 401 `AUTH_UNAUTHORIZED`로 구분한다.

| 키 | 타입 | 내용 | TTL |
| --- | --- | --- | --- |
| `auth:session:{sessionId}` | HASH | `memberId`, `refreshHash`(현재 refresh token SHA-256, Base64url), `authVersion`, `createdAt`, `rotatedAt`, `refreshExpiresAt` | refresh 만료 시각(최대 14일). 회전 시 새 만료로 갱신 |
| `auth:session:{sessionId}:used` | SET | 소비된(회전 전) refresh token 해시 | 세션 키와 같음 |
| `auth:member:{memberId}:sessions` | SET | 회원의 `sessionId` 목록(전체 기기 차단용) | 회원 세션 중 가장 늦은 만료. 세션 생성·회전 시 연장 |

- `sessionId`는 로그인마다 새로 만드는 난수(UUID)다. access token(30분)에 `sid` 클레임으로 넣는다. 세션 TTL은 ‘가장 늦게 만료되는 유효 토큰까지’이므로 refresh 만료가 기준이다.
- refresh token 원문은 저장하지 않는다. 로컬에서는 HttpOnly 쿠키(`HttpOnly; SameSite=Lax; Path=/api/v1/auth`)로만 전달한다. `Secure`는 로컬 HTTP에서는 생략하고 HTTPS에서는 붙인다. 허용되는 자격 증명과 우선순위는 D05가 정하며, 운영 환경의 전달 방식은 D26 확정 전까지 보류한다. 어떤 경우에도 위 Redis 키 설계는 바뀌지 않는다.
- 소비된 해시는 세션이 유효한 동안 확인할 수 있어야 하므로 `:used` 집합의 TTL을 세션과 맞춘다.

### 흐름

| 동작 | 처리 |
| --- | --- |
| 로그인(A-4) | 세션 HASH 생성 → `:sessions`에 추가. 저장 실패 시 토큰을 발급하지 않음(503) |
| 보호 요청 | JWT 서명·만료 검증 → `auth:session:{sid}` 존재, `authVersion` 일치, MySQL 회원 `ACTIVE` 확인 |
| 재발급(A-5) | Lua 스크립트로 원자 처리: ① 제시 해시 = `refreshHash` → 이전 해시를 `:used`에 넣고 새 해시로 교체, 세 키 TTL 갱신 ② 제시 해시 ∈ `:used` → 세션·`:used` 삭제 후 `AUTH_REFRESH_REUSED` ③ 그 외·세션 없음 → `AUTH_UNAUTHORIZED`. 유예시간 0 |
| 로그아웃(A-6) | 초안: Bearer access 또는 HttpOnly refresh로 `sid`를 식별한다(허용 자격 증명·우선순위는 D05). 현재 `sid`의 세션 HASH·`:used` 삭제, `:sessions`에서 제거. 이미 없으면 204 |
| 탈퇴(M-6) | MySQL 탈퇴+소셜 해제+Redis 정리 재시도 기록을 단일 트랜잭션으로 커밋(M-6 성공은 커밋 필요, 이후 기존 인증은 회원 상태로 차단되어 Redis 정리 완료를 기다리지 않음) → `:sessions`의 모든 세션 삭제. 실패 시 같은 트랜잭션에서 저장한 재시도 기록으로 다시 삭제. 외부 제공자 revocation은 W13이 별도 처리 |
| 비밀번호 재설정(A-12) | `auth_version` 증가 커밋 → 버전 불일치로 기존 세션 즉시 무효 → Redis 세션 삭제는 재시도 |

- 폐기된 세션은 복구하지 않는다. Redis 데이터가 유실되면 다시 로그인한다.
- 동시 재발급은 FE가 탭 내 Promise 공유와 Web Locks로 직렬화한다(35 v2 FE 재발급 기준안). 서버는 유예시간 없이 두 번째 요청을 재사용으로 처리한다.
