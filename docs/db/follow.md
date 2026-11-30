# 팔로우 관계 스키마 (W23, SCRUM-37 · 스키마만)

> **범위**: Flyway 마이그레이션·ERD·스키마 회귀 테스트만 다룬다. M-10~M-13 API, 서비스, JPA 엔티티, 알림(FOLLOW), D14 목록 방식은 범위 밖이며 아직 결정하지 않는다.

- 근거: 35 API 명세 v2 §0(삭제·커서)·§2 M-10~M-13·탈퇴 처리, 15 D14(미정)·D32(확정), 16 서비스·설계 정책(좋아요·팔로우 hard delete), 41-6 DB 규칙(`follow` 단수 테이블명, 네이밍, KST, Flyway)
- 스키마: `src/main/resources/db/migration/V202612010935__create_follow.sql`
- 검증: `src/test/java/com/agrihungry/member/domain/FollowSchemaTest.java` (Testcontainers MySQL 8.4 + Flyway, W06 `MemberSchemaTest`·W15 `CommunitySchemaTest` 형식)

## 1. ERD

```mermaid
erDiagram
    member ||--o{ follow : "follows (follower)"
    member ||--o{ follow : "is followed (followee)"
    follow {
        BIGINT id PK
        BIGINT follower_member_id FK "팔로우하는 회원(viewer)"
        BIGINT followee_member_id FK "대상 회원, follower와 다름(CHECK)"
        DATETIME(6) created_at "관계 생성 시각(KST), 목록 정렬 기준"
        DATETIME(6) updated_at "41-6 공통 컬럼, 관계는 수정하지 않음"
    }
```

## 2. 설계 결정

| 항목 | 결정 |
| --- | --- |
| 방향 | 행 하나 = `follower_member_id`가 `followee_member_id`를 팔로우. M-12 `POST /members/{memberId}/followers`의 경로 `memberId`가 followee, 인증 회원이 follower다. 맞팔로우는 역방향 행 두 개다 |
| 컬럼명 | 둘 다 `member`를 참조하므로 W15 `comment_mention.mentioned_member_id`처럼 `<역할>_member_id`를 쓴다. `following`은 목록 이름(M-10 팔로잉)과 헷갈려 `followee`를 쓴다 |
| 유일성 | `uk_follow_follower_member_id_followee_member_id`. 중복·동시 팔로우는 DB가 최종 차단하며 API는 중복 키를 `ALREADY_FOLLOWING`(409)으로 변환한다 |
| 자기 팔로우 | `ck_follow_not_self` CHECK. MySQL은 **참조 동작이 있는** FK 컬럼에 CHECK를 금지하지만, 이 FK들은 W15와 같이 `ON DELETE/ON UPDATE` 절이 없어 허용된다. API는 먼저 `CANNOT_FOLLOW_SELF`(400)로 거부하고 DB는 최종 방어선이다 |
| 참조 무결성 | `fk_follow_follower_member`, `fk_follow_followee_member` 실제 FK, 참조 동작 없음(InnoDB 기본 = 거부). 회원은 soft delete라 행이 남으므로 FK가 깨지지 않고, CASCADE가 없어 관계가 조용히 사라지지 않는다 |
| 삭제 | 팔로우 해제(M-13)와 탈퇴(M-6)는 **hard delete**(16·41-6). 해제 이력·`deleted_at`을 두지 않는다. 재팔로우는 새 `id`·`created_at` 행이다. 해제 대상이 없으면 삭제 건수 0 → `NOT_FOLLOWING`(404) |
| 시각 | `created_at`·`updated_at` KST `DATETIME(6)`, DB `DEFAULT` 없이 애플리케이션(`BaseTimeEntity`)이 채운다. 관계 행은 수정하지 않으므로 `updated_at = created_at` |
| 인덱스 | 유일 키(follower 선두) + `idx_follow_followee_member_id_created_at_id` + `idx_follow_follower_member_id_created_at_id`. FK는 이 인덱스들의 선두 컬럼을 재사용해 별도 자동 인덱스를 만들지 않는다(테스트로 고정) |

## 3. 목록 정렬 (D14 미결정과의 관계)

- API v2는 팔로워 목록(M-11)을 커서, 팔로잉 목록(M-10)은 **커서 가안(D14 세부 조건 미정)**으로 둔다. 두 목록 모두 "관계 생성 순서" `created_at DESC, id DESC`이며 비활성 회원을 제외한다.
- 이 스키마는 **정렬 키만** 지원한다. `(회원, created_at, id)` 인덱스는 커서(키셋 `(created_at, id) < (?, ?)`)와 번호 방식(`ORDER BY … LIMIT/OFFSET`) 모두에 같은 순서를 제공하므로 D14를 어느 쪽으로 정해도 스키마 변경이 필요 없다. 같은 시각의 관계는 `id`로 구분돼 순서가 안정적이다(테스트 `listOrder_stableByCreatedAtThenId`).
- 커서 형식·크기 제한·`INVALID_CURSOR` 판단은 API(W23·W24) 소관이며 여기서 정하지 않는다.

## 4. D32 집계 기준 (확정 계약에 대한 스키마 측 전제)

D32: M-1과 M-7은 `followingCount`·`followerCount`를 같은 기준으로 집계한다. API v2 §3: "팔로우 통계도 유효 관계 수", 저장형 카운트 없이 조회 시 계산.

| 값 | 스키마 측 계산 | 사용 인덱스 |
| --- | --- | --- |
| `followerCount(X)` | `SELECT COUNT(*) FROM follow WHERE followee_member_id = X` | `idx_follow_followee_member_id_created_at_id` |
| `followingCount(X)` | `SELECT COUNT(*) FROM follow WHERE follower_member_id = X` | `uk_follow_follower_member_id_followee_member_id` |
| `isFollowing(viewer, X)` | `(follower = viewer, followee = X)` 존재 여부 | 유일 키 |

- **유효 관계 = 존재하는 행**이 되도록 탈퇴 트랜잭션이 양방향 행을 함께 지운다(§5). 따라서 탈퇴 회원은 집계·목록에서 자연히 빠진다. 비정규화 카운트 컬럼은 두지 않는다.
- 목록(M-10/M-11)은 "비활성 회원 제외" 계약이 있으므로 API가 `member.status = 'ACTIVE'` 조인을 추가하는 것을 권장한다. 집계에도 같은 조인을 넣을지는 W22(M-1·M-7) 구현에서 목록과 같은 기준으로 맞춘다. 탈퇴 트랜잭션이 원자적이면 두 방식의 결과는 같다.

## 5. 데이터 소유와 동시성 (서비스 구현 전제)

| 항목 | 소유·처리 | 담당 |
| --- | --- | --- |
| 스키마 | BE Flyway 소유(41-6). ML·외부 배치는 이 테이블을 쓰지 않는다 | BE |
| 관계 생성·해제 | W23 서비스만 쓴다. 생성은 INSERT 후 중복 키 → `ALREADY_FOLLOWING`, 해제는 DELETE 건수 0 → `NOT_FOLLOWING`. 사전 SELECT 후 INSERT 경합은 유일 키가 막는다(테스트 `concurrentFollow_onlyOneCommits`) | W23 |
| 탈퇴 | M-6 트랜잭션이 회원 비활성화와 `DELETE FROM follow WHERE follower_member_id = ? OR followee_member_id = ?`를 함께 커밋한다(API v2 탈퇴 처리). 롤백 시 관계도 유지된다(테스트) | W13 |
| 탈퇴와 팔로우 경합 | FK는 회원 **존재**만 보장하고 ACTIVE 여부는 보장하지 않는다. 탈퇴 커밋 직전에 시작된 팔로우가 탈퇴 뒤에 커밋되면 탈퇴 회원 관계가 남을 수 있다. API v2의 "중요한 쓰기는 회원 상태 확인과 변경을 같은 트랜잭션에서 직렬화"에 따라 팔로우 생성은 대상·요청 회원 행을 `SELECT … FOR SHARE`(또는 동등한 잠금)로 ACTIVE 확인 후 INSERT하고, 탈퇴는 회원 행을 `FOR UPDATE`로 잠근 뒤 관계를 지우는 방식을 권장한다. 잠금 순서·방식은 W13·W23 구현에서 확정한다 | W13, W23 |
| 회원 물리 삭제·파기(D25) | 관계 행이 남아 있으면 FK가 거부한다. 탈퇴 시 관계가 이미 지워지므로 D25 파기 작업이 follow 때문에 막히지는 않는다 | D25 |
| 알림(FOLLOW) | 신규 팔로워 알림은 N-1~N-5(W35~) 소관이며 이 테이블에 알림 상태를 두지 않는다 | W35 |

## 6. 통합 가정 (확정 아님)

| 항목 | 가정 · 남은 결정 |
| --- | --- |
| 마이그레이션 순서 | dev 최신 `V202612010910`(W15) 뒤 `V202612010935`. 기본 Flyway 설정은 out-of-order를 거부하므로, 이 버전보다 **낮은** 버전의 마이그레이션이 이 파일보다 늦게 병합되면 이미 이 파일을 적용한 환경에서 실패한다. 병합 전 dev의 최신 버전을 다시 확인하고 필요하면 이 파일의 버전만 올린다(미병합이므로 수정 가능) |
| D14 | 팔로잉 탭 커서/번호 방식 미정. 스키마는 공통 정렬만 제공 |
| JPA 엔티티 | W23에서 `BaseTimeEntity` 상속 엔티티를 추가할 때 `ddl-auto: validate`가 이 스키마와 일치해야 한다. 이 브랜치는 엔티티를 추가하지 않는다 |
