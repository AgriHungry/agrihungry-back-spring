# 팔로우 관계 (W23·W24, SCRUM-37)

> **범위**: §1~§6은 스키마(Flyway·ERD·스키마 회귀 테스트), §7은 M-10~M-13 API 구현이다. 직접 SQL(MyBatis)로 접근한다. 알림(FOLLOW)·타인 좋아요 공개는 범위 밖이다.

- 근거: 35 API 명세 v2 §0(삭제·커서)·§2 M-10~M-13·탈퇴 처리, 15 D14(결정완료·변경 가능)·D32(확정), 16 서비스·설계 정책(좋아요·팔로우 hard delete), 41-6 DB 규칙(`follow` 단수 테이블명, 네이밍, KST, Flyway)
- 스키마: `src/main/resources/db/migration/V202612010935__create_follow.sql`
- 검증: `src/test/java/com/agrihungry/member/domain/FollowSchemaTest.java` (Testcontainers MySQL 8.4 + Flyway, W06 `MemberSchemaTest`·W15 `CommunitySchemaTest` 형식)

## 1. ERD

```mermaid
erDiagram
    member ||--o{ follow : "follows (follower)"
    member ||--o{ follow : "is followed (followee)"
    follow {
        BIGINT id PK
        BIGINT follower_id FK "팔로우하는 회원(viewer)"
        BIGINT following_id FK "대상 회원, follower와 다름(CHECK)"
        DATETIME(6) created_at "관계 생성 시각(KST), 목록 정렬 기준"
        DATETIME(6) updated_at "41-6 공통 컬럼, 관계는 수정하지 않음"
    }
```

## 2. 설계 결정

| 항목 | 결정 |
| --- | --- |
| 방향 | 행 하나 = `follower_id`가 `following_id`를 팔로우. M-12 `POST /members/{memberId}/followers`의 경로 `memberId`가 followee, 인증 회원이 follower다. 맞팔로우는 역방향 행 두 개다 |
| 컬럼명 | 16 서비스·설계 정책의 `(follower_id, following_id)`를 따른다. 두 컬럼 모두 `member.id`를 참조하며 `following_id`는 팔로우 대상이다 |
| 유일성 | `uk_follow_follower_id_following_id`. 중복·동시 팔로우는 DB가 최종 차단하며 API는 중복 키를 `ALREADY_FOLLOWING`(409)으로 변환한다 |
| 자기 팔로우 | `ck_follow_not_self` CHECK. MySQL은 **참조 동작이 있는** FK 컬럼에 CHECK를 금지하지만, 이 FK들은 W15와 같이 `ON DELETE/ON UPDATE` 절이 없어 허용된다. API는 먼저 `CANNOT_FOLLOW_SELF`(400)로 거부하고 DB는 최종 방어선이다 |
| 참조 무결성 | `fk_follow_follower_member`, `fk_follow_followee_member` 실제 FK, 참조 동작 없음(InnoDB 기본 = 거부). 회원은 soft delete라 행이 남으므로 FK가 깨지지 않고, CASCADE가 없어 관계가 조용히 사라지지 않는다 |
| 삭제 | 팔로우 해제(M-13)와 탈퇴(M-6)는 **hard delete**(16·41-6). 해제 이력·`deleted_at`을 두지 않는다. 재팔로우는 새 `id`·`created_at` 행이다. 해제 대상이 없으면 삭제 건수 0 → `NOT_FOLLOWING`(404) |
| 시각 | `created_at`·`updated_at` KST `DATETIME(6)`, DB `DEFAULT` 없이 애플리케이션(`BaseTimeEntity`)이 채운다. 관계 행은 수정하지 않으므로 `updated_at = created_at` |
| 인덱스 | 유일 키(follower 선두) + `idx_follow_following_id_created_at_id` + `idx_follow_follower_id_created_at_id`. FK는 이 인덱스들의 선두 컬럼을 재사용해 별도 자동 인덱스를 만들지 않는다(테스트로 고정) |

## 3. 목록 정렬 (D14)

- 15 D14(2026-12-02 승인, 결정완료·변경 가능): 팔로워 목록(M-11)과 팔로잉 목록(M-10)은 모두 커서를 쓴다. 두 목록 모두 "관계 생성 순서" `created_at DESC, id DESC`이며 비활성 회원을 제외한다. 작성 글(M-8)·좋아요한 글(M-9)은 페이지 번호다.
- 이 스키마는 **정렬 키만** 지원한다. `(회원, created_at, id)` 인덱스는 커서(키셋 `(created_at, id) < (?, ?)`)와 번호 방식(`ORDER BY … LIMIT/OFFSET`) 모두에 같은 순서를 제공하므로 D14 결정이 바뀌어도 스키마 변경이 필요 없다. 같은 시각의 관계는 `id`로 구분돼 순서가 안정적이다(테스트 `listOrder_stableByCreatedAtThenId`). 마이그레이션 `V202612010935`의 주석에 남은 "미확정" 표기는 결정 전 기록이며, 적용된 마이그레이션은 체크섬 때문에 고치지 않는다.
- 커서 형식·크기 제한·`INVALID_CURSOR` 판단은 API(W23·W24) 소관이며 여기서 정하지 않는다.

## 4. D32 집계 기준 (확정 계약에 대한 스키마 측 전제)

D32: M-1과 M-7은 `followingCount`·`followerCount`를 같은 기준으로 집계한다. API v2 §3: "팔로우 통계도 유효 관계 수", 저장형 카운트 없이 조회 시 계산.

| 값 | 스키마 측 계산 | 사용 인덱스 |
| --- | --- | --- |
| `followerCount(X)` | `SELECT COUNT(*) FROM follow WHERE following_id = X` | `idx_follow_following_id_created_at_id` |
| `followingCount(X)` | `SELECT COUNT(*) FROM follow WHERE follower_id = X` | `uk_follow_follower_id_following_id` |
| `isFollowing(viewer, X)` | `(follower = viewer, followee = X)` 존재 여부 | 유일 키 |

- **유효 관계 = 존재하는 행**이 되도록 탈퇴 트랜잭션이 양방향 행을 함께 지운다(§5). 따라서 탈퇴 회원은 집계·목록에서 자연히 빠진다. 비정규화 카운트 컬럼은 두지 않는다.
- 목록(M-10/M-11)은 "비활성 회원 제외" 계약이 있으므로 API가 `member.status = 'ACTIVE'` 조인을 추가하는 것을 권장한다. 집계에도 같은 조인을 넣을지는 W22(M-1·M-7) 구현에서 목록과 같은 기준으로 맞춘다. 탈퇴 트랜잭션이 원자적이면 두 방식의 결과는 같다.

## 5. 데이터 소유와 동시성 (서비스 구현 전제)

| 항목 | 소유·처리 | 담당 |
| --- | --- | --- |
| 스키마 | BE Flyway 소유(41-6). ML·외부 배치는 이 테이블을 쓰지 않는다 | BE |
| 관계 생성·해제 | W23 서비스만 쓴다. 생성은 INSERT 후 중복 키 → `ALREADY_FOLLOWING`, 해제는 DELETE 건수 0 → `NOT_FOLLOWING`. 사전 SELECT 후 INSERT 경합은 유일 키가 막는다(테스트 `concurrentFollow_onlyOneCommits`) | W23 |
| 탈퇴 | M-6 트랜잭션이 회원 비활성화와 양방향 관계 삭제(`DELETE FROM follow WHERE follower_id = ?`, `DELETE FROM follow WHERE following_id = ?`)를 함께 커밋한다(API v2 탈퇴 처리, 잠금 규칙 §7.4). 롤백 시 관계도 유지된다(테스트) | W13 |
| 탈퇴와 팔로우 경합 | FK는 회원 **존재**만 보장하고 ACTIVE 여부는 보장하지 않는다. W23 구현(§7.3)은 팔로우·해제 트랜잭션에서 두 회원 행을 ID 오름차순 `FOR SHARE`로 잠가 ACTIVE를 확인한 뒤 쓴다. 탈퇴(W13)가 지킬 규칙은 §7.4 | W13, W23 |
| 회원 물리 삭제·파기(D25) | 관계 행이 남아 있으면 FK가 거부한다. 탈퇴 시 관계가 이미 지워지므로 D25 파기 작업이 follow 때문에 막히지는 않는다 | D25 |
| 알림(FOLLOW) | 신규 팔로워 알림은 N-1~N-5(W35~) 소관이며 이 테이블에 알림 상태를 두지 않는다 | W35 |

## 6. 통합 가정 (확정 아님)

| 항목 | 가정 · 남은 결정 |
| --- | --- |
| 마이그레이션 순서 | `V202612010935`는 `V202612010910`(W15) 뒤로 dev에 이미 병합됐다. 적용된 마이그레이션은 수정하지 않는다(체크섬 검증). 팔로우 스키마 변경은 dev 최신보다 높은 버전의 새 파일로 추가한다. 기본 Flyway 설정은 out-of-order를 거부하므로 새 파일은 병합 직전 dev의 최신 버전보다 높아야 한다 |
| D14 | 팔로잉·팔로워 모두 커서(결정완료·변경 가능). 스키마는 공통 정렬 키를 제공 |
| 데이터 접근 | W23 API는 `FollowMapper`(MyBatis, `docs/db/mybatis.md`)를 쓴다 |

## 7. API 구현 (M-10~M-13)

- 코드: `member/controller/FollowController`, `member/service/FollowService`, `member/mapper/FollowMapper`(SQL은 `mapper/member/FollowMapper.xml`), `member/repository/FollowReader`, `member/dto/FollowResponses`
- 검증: `src/test/java/com/agrihungry/member/FollowApiIntegrationTest.java` (Testcontainers MySQL 8.4·Redis 7.4, 실제 W08 로그인)

### 7.1 계약

| # | 경로 | 인증 | 성공 | 오류 |
| --- | --- | --- | --- | --- |
| M-10 | GET `/api/v1/members/{memberId}/followings?cursor=&size=` | 선택 | 200 `{content: MemberListItem[], nextCursor}` | 404 `MEMBER_NOT_FOUND`, 400 `INVALID_CURSOR`·`INVALID_INPUT` |
| M-11 | GET `/api/v1/members/{memberId}/followers?cursor=&size=` | 선택 | 200 위와 같음 | 위와 같음 |
| M-12 | POST `/api/v1/members/{memberId}/followers` (본문 없음) | 필수 | 201 `{memberId, isFollowing:true, followerCount}`, `Location: /api/v1/members/{targetId}/followers/{viewerId}` | 400 `CANNOT_FOLLOW_SELF`, 409 `ALREADY_FOLLOWING`, 404 `MEMBER_NOT_FOUND` |
| M-13 | DELETE `/api/v1/members/{memberId}/followers` | 필수 | 204 | 404 `NOT_FOLLOWING`·`MEMBER_NOT_FOUND` |

- `MemberListItem` = `{memberId, nickname, bio, profileImageUrl, isFollowing, isMe}`. `isFollowing`은 **조회자**가 그 회원을 팔로우하는지, `isMe`는 그 회원이 조회자 본인인지다. 게스트는 둘 다 false(§0 응답 기본값).
- 선택 인증: 헤더 없음 → 게스트. 헤더가 있는데 인증 실패(불량·Basic 등 Bearer 아님·폐기·탈퇴 401 `AUTH_UNAUTHORIZED`, 만료 401 `AUTH_TOKEN_EXPIRED`, Redis 장애 503 `AUTH_STATE_UNAVAILABLE`) → 공통 인증 오류. 판정은 P-2와 같은 방식(헤더가 있는데 principal이 없으면 `AccessDeniedException` → `AuthExceptionAdvice`).
- 필수 인증(M-12·M-13)은 `@PreAuthorize("isAuthenticated()")`. 토큰 없음 401 `AUTH_UNAUTHORIZED`.
- 목록·쓰기 응답은 `Cache-Control: private, no-store`, `Vary: Authorization`.
- 비활성(탈퇴) 회원: 목록 대상이면 404 `MEMBER_NOT_FOUND`, 목록 항목이면 제외, 팔로우·해제 대상이면 404 `MEMBER_NOT_FOUND`. 요청자 본인이 잠금 시점에 비활성이면 401 `AUTH_UNAUTHORIZED`(게시글 쓰기와 같은 규칙).

### 7.2 커서·집계

- 정렬: 관계의 `created_at DESC, id DESC`(관계 생성 순서). 커서 위치는 **관계 행**의 `(created_at, follow.id)`이며 같은 시각은 `id`로 갈라 페이지 경계에서 누락·중복이 없다. 첫 페이지 이후에 생긴 관계는 커서 앞이므로 다음 페이지에 끼어들지 않는다.
- 커서는 기존 `CursorCodec`(v1, 목록 종류·대상 포함, URL-safe Base64) 그대로다. 목록 종류는 `followers`/`followings`, 대상(scope)은 경로의 `memberId`다. 다른 목록·다른 대상·형식 오류·DATETIME 범위(1000~9999년) 밖·마이크로초 단위가 아닌 시각은 400 `INVALID_CURSOR`. 생략·빈 값·공백은 첫 페이지. `size`는 `CursorParams`(기본 20, 1~100, 위반·숫자 아님 400 `INVALID_INPUT`).
- 커서 시각은 KST `DATETIME(6)` ↔ `Instant` 변환(KST 고정 오프셋 +09:00이라 모호성 없음).
- 검사 순서(명세 미정, 구현 선택): `size` 바인딩 → 커서 디코딩(DB 미사용) → 대상 회원 확인 → 목록.
- 팔로잉 목록(M-10)은 15 D14대로 팔로워 목록(M-11)과 같은 커서 방식이다(§3).
- `followerCount`(M-12): 같은 트랜잭션에서 INSERT 후 `follow JOIN member(ACTIVE)`로 센 **유효 관계 수**(D32). 팔로워 목록에 보이는 회원 수와 같은 기준이다. W22(M-1·M-7)의 `followerCount`·`followingCount`도 같은 기준(활성 회원 조인)을 권장한다.
- 쿼리 수: 목록 = 대상 확인 1 + 페이지 1(조회자 `isFollowing`은 상관 `EXISTS`로 같은 쿼리, 유일 키 사용). 팔로우 = 회원 잠금 2 + INSERT 1 + COUNT 1. 해제 = 회원 잠금 2 + DELETE 1.
- 인덱스: 목록은 `follow f STRAIGHT_JOIN member m`으로 follow를 먼저 읽어 `idx_follow_following_id_created_at_id`(팔로워)·`idx_follow_follower_id_created_at_id`(팔로잉)를 역순 범위 조회하고 LIMIT에서 멈춘다(filesort 없음, member는 PK). 작은 표본에서 옵티마이저가 member 전체 스캔 후 유일 키 조인을 고르는 것을 확인해 조인 순서를 고정했다. 키셋 조건은 `created_at <= :c AND (created_at < :c OR id < :id)`로 펼쳐 인덱스 범위가 되게 했다. 테스트 `listQueries_useRelationIndexes`가 `EXPLAIN`으로 고정한다.

### 7.3 쓰기 직렬화 (구현)

1. `viewerId == targetId`: 팔로우는 400 `CANNOT_FOLLOW_SELF`, 해제는 404 `NOT_FOLLOWING`(자기 관계는 CHECK로 존재할 수 없음. 명세에 별도 코드 없음).
2. 두 회원 행을 **ID 오름차순**으로 `SELECT status FROM member WHERE id = ? FOR SHARE`. 요청자 비활성 401, 대상 없음·비활성 404.
3. 팔로우: `INSERT`. 유일 키 충돌(`DuplicateKeyException`)은 409 `ALREADY_FOLLOWING`(동시 요청 포함, 하나만 커밋). 해제: `DELETE` 건수 0이면 404 `NOT_FOLLOWING`.
4. 공유 잠금은 커밋까지 유지된다. 서로를 동시에 팔로우하는 두 요청은 공유 잠금끼리 호환되고 다른 행을 쓰므로 교착이 없다(테스트).

### 7.4 탈퇴 서비스(W13)가 맞춰야 할 잠금 규칙

내부 서비스 `MemberWithdrawalService`(W13, [member-auth.md ‘탈퇴 DB 트랜잭션’](member-auth.md))가 아래 규칙을 따른다. `FollowApiIntegrationTest`의 `withdrawalFirst_*`·`followFirst_withdrawalDeletesNewRelation`·`withdrawalRollback_keepsRelations`·`mutualWithdrawal_deadlocksAndCompletesWithRetry`는 여전히 흉내 트랜잭션이고, `MemberWithdrawalIntegrationTest`는 **내부 서비스를 직접 호출해** 롤백·팔로우 경합·맞팔로우 동시 탈퇴(실제 InnoDB 교착 뒤 재시도)를 확인한다. 같은 테스트가 비밀번호로 재인증한 M-6 HTTP 호출의 관계 삭제도 확인한다. 소셜 재인증 경로의 M-6은 기본 꺼짐이며 같은 트랜잭션을 쓴다(SCRUM-27, `WithdrawalReauthIntegrationTest`). 이 문장을 쓸 때는 local·test 전용이었으나 이후 prod 기동 가드(4단계)가 더해졌고, 2026-12-17 운영 QA 3-7에서 Google 계정의 소셜 탈퇴 완료를 확인했다([SCRUM-27 소셜 탈퇴](../deployment/SCRUM-27-social-withdrawal.md)).

1. 탈퇴 트랜잭션은 **관계를 지우기 전에** 자기 회원 행을 배타 잠금한다: `SELECT … FROM member WHERE id = ? FOR UPDATE`(또는 상태 `UPDATE`를 먼저 실행). 잠금 없이 DELETE부터 하면 진행 중인 팔로우가 DELETE 뒤에 커밋돼 탈퇴 회원 관계가 남을 수 있다.
2. 다른 회원 행은 잠그지 않는다(팔로우는 오름차순 공유 잠금만 쓰므로 탈퇴의 단일 배타 잠금과 순환하지 않는다).
3. 관계 삭제는 인덱스를 타는 두 문장으로 나눈다: `DELETE FROM follow WHERE follower_id = ?`(유일 키), `DELETE FROM follow WHERE following_id = ?`(`idx_follow_following_id_created_at_id`). `WHERE follower_id = ? OR following_id = ?` 한 문장은 REPEATABLE READ에서 전체 스캔·광범위 잠금이 될 수 있어 권장하지 않는다.
4. 회원 비활성화·관계 삭제·좋아요 삭제·이미지 정리 기록·Redis 세션 정리 기록을 한 트랜잭션으로 커밋한다. 이후 같은 트랜잭션에 챌린지 인증·참여 삭제(SCRUM-112), 구독 종료 표시(SCRUM-129), 제공자 폐기 기록(SCRUM-27 3단계, `app.oauth.revocation.worker.enabled=true`일 때만)이 더해졌다(`MemberWithdrawalService`). 롤백 시 관계는 그대로다.
5. 결과: 팔로우가 먼저 잠금을 잡으면 탈퇴는 그 커밋을 기다렸다가 새 관계까지 지운다. 탈퇴가 먼저면 팔로우는 기다렸다가 `WITHDRAWN`을 읽고 쓰지 않는다(대상이면 404, 요청자면 401).
6. 맞팔로우한 두 회원이 동시에 탈퇴하면 3의 두 DELETE가 서로의 관계 행을 기다려 교착할 수 있다(`mutualWithdrawal_deadlocksAndCompletesWithRetry`: 순서를 강제한 흉내 트랜잭션에서 재현). W13의 DB 트랜잭션은 `DeadlockRetryTransaction`으로 감싼다. 재시도 소진 시의 M-6 응답과 운영 발생 빈도는 정하지 않았다.
7. 이미 진행 중인 일반 요청의 강제 취소는 보장하지 않는다(API v2 탈퇴 처리). 탈퇴 커밋 전에 시작해 이미 응답한 목록 조회는 탈퇴 직전 상태를 보일 수 있다.

### 7.5 명세에 정해지지 않아 구현에서 고른 세부 (팀 확인 필요)

| 항목 | 구현 |
| --- | --- |
| M-12 `Location` | 명세대로 `/api/v1/members/{targetId}/followers/{viewerId}`. 이 경로의 GET은 명세에 없어 구현하지 않았다(요청 시 404 `RESOURCE_NOT_FOUND`) |
| 자기 해제(M-13 자기 자신) | 404 `NOT_FOLLOWING` |
| 오류 우선순위 | 자기 팔로우 400 → 회원 상태(요청자 401, 대상 404) → 중복 409/없는 관계 404. 목록은 size 400 → 커서 400 → 대상 404 |
| 요청자 탈퇴 경합 | 잠금 후 요청자가 비활성이면 401 `AUTH_UNAUTHORIZED`(P-4~P-6과 같은 규칙) |
| 집계의 활성 조인 | `followerCount`는 활성 팔로워만 센다. W22 M-1·M-7도 같은 기준을 권장 |
| 선택 인증 표기 | dev의 P-2 방식(컨트롤러에서 헤더 확인, 헤더가 있는데 principal이 없으면 `AccessDeniedException`). 이 방식이 명세의 선택 인증 계약을 만족하므로 별도 전환 작업은 없다 |
