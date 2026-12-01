# 알림 저장·조회·읽음 (W35, SCRUM-49)

> **상태**: N-1~N-4와 이벤트 저장의 BE 구현 초안. **실서비스 완료가 아니다.** 15 D15(중복 병합·읽음 경계·삭제된 대상·탈퇴 actor·보관 기간)는 "세부 조건 미정"이며, 아래 표의 **가안**은 팀 결정 전 임시 동작이다. 실제 완료 선행 W20(SCRUM-34)·W23(SCRUM-37)도 Jira상 진행 중이다. N-5 SSE는 W37(SCRUM-51) 범위로 구현하지 않았다.

- 근거: 35 API 명세 v2 §0(커서·오류·권한)·§6(N-1~N-5, 이벤트 표), 15 D15/D16, 16 서비스·설계 정책(알림), 42 WBS W35
- 코드: `notification/` 패키지, `V202612011500__create_notification.sql`, 원천 쓰기 연결은 `FollowService#follow`·`PostCommandService#create`·`CommentService#create`

## 1. API

| # | 경로 | 동작 |
| --- | --- | --- |
| N-1 | `GET /api/v1/notifications?cursor=&size=` | 본인 알림 `createdAt DESC, id DESC` 커서. 기본 20·최대 100. 커서는 목록 종류 `notifications`·수신자 ID에 묶임 → 다른 회원·다른 목록·위조 커서는 400 `INVALID_CURSOR`. 공백 커서는 첫 페이지 |
| N-2 | `GET /api/v1/notifications/unread-count` | `{count}` (본인 `read_at IS NULL`) |
| N-3 | `PATCH /api/v1/notifications/{id}` `{read:true}` | 200 `Notification`. 반복 요청도 200이며 첫 읽음 시각 유지(가안). `read`가 `true`가 아니면 400 `INVALID_INPUT`(읽지 않음 되돌리기 없음). 없는·타인 알림은 같은 404 `NOTIFICATION_NOT_FOUND` |
| N-4 | `POST /api/v1/notifications/read-all` | 204. 처리 시각(`created_at <= now`)까지의 본인 미읽음 일괄 처리(가안). 미읽음이 없어도 204 |

모두 인증 필수(`@PreAuthorize("isAuthenticated()")`, 없으면 401 공통 인증 오류)이며 `Cache-Control: private, no-store`.

`Notification` 형태는 API v2 §6 예시를 따른다: `notificationId, type, actor(MemberSummary), target, message, read, createdAt`. `target`은 종류별로 `{type:"MEMBER",memberId}` / `{type:"POST",postId}` / `{type:"POST",postId,commentId}`.

## 2. 이벤트와 수신자

| type | 저장 시점(같은 트랜잭션) | 수신자 | 원천(중복 판정) |
| --- | --- | --- | --- |
| FOLLOW | M-12 관계 INSERT 직후 | 팔로우 대상 | `FOLLOW` / `follow.id` |
| FOLLOWING_POST | P-4 게시글 INSERT 직후 | 작성자를 팔로우하는 **활성** 회원 전원 | `POST` / `post.id` |
| COMMENT | R-2 댓글·언급 INSERT 직후 | 게시글 작성자(활성, 본인 댓글 제외) | `COMMENT` / `comment.id` |
| MENTION | 〃 | 언급된 활성 회원(본인 제외) | `COMMENT` / `comment.id` |

- 자기 자신에게는 만들지 않는다(서비스 + `ck_notification_not_self`).
- **같은 수신자 중복**: `uk_notification_source_recipient (source_type, source_id, recipient_id)`. 댓글과 언급은 원천이 같은 댓글이므로 게시글 작성자를 언급하면 **MENTION 한 건**만 저장한다(API v2·D15 가안). 언급 ID 중복은 R-2 파서가 이미 제거한다.
- 유일 키 위반은 조용히 무시하지 않고(`INSERT IGNORE` 미사용) 원천 쓰기까지 롤백한다. 정상 흐름에서는 원천 행이 새로 생기므로 위반이 발생하지 않는다.
- 유일 키 앞쪽을 원천으로 둔 이유: 수신자 목록 쿼리가 이 키를 잘못 고르지 않게 하고(실제 MySQL EXPLAIN으로 확인), D15 삭제 대상 처리 때 원천 기준 조회에 쓸 수 있게 한다.

## 3. 트랜잭션 경계

- `NotificationWriter`는 `Propagation.MANDATORY`다. 원천 서비스의 쓰기 트랜잭션 안에서만 실행되고, 밖에서 부르면 예외다.
- 원천(팔로우·게시글·댓글)이 이후 단계에서 실패·롤백되면 알림도 함께 롤백된다. 반대로 알림 저장이 실패하면 원천도 커밋되지 않고 500이다. 테스트: `sourceRollback_leavesNoNotification`, `notificationFailure_rollsBackSource`.
- 중복 팔로우(409 `ALREADY_FOLLOWING`)·없는 언급 대상(404)처럼 원천이 실패한 요청은 알림을 남기지 않는다.
- 트레이드오프: 알림 저장 실패가 원천 쓰기 실패로 이어진다. 비동기·커밋 후 저장(아웃박스 등)은 SSE(W37) 연동과 함께 재검토한다. SSE 신호는 커밋 후(`AFTER_COMMIT`)에 보내야 롤백된 알림을 알리지 않는다.

## 4. 잠금·동시성

- 수신자 조회(`activeFollowerIds`, `activePostAuthorId`)는 **잠금 없는 스냅샷 읽기** 후 배치 INSERT다. `INSERT … SELECT`는 REPEATABLE READ에서 follow·member 행에 공유 잠금을 걸어, `docs/db/follow.md` §7.4 탈퇴 순서(자기 회원 행 배타 잠금 → follow 삭제)와 교착할 수 있어 쓰지 않았다.
- 결과: 탈퇴 트랜잭션이 커밋되기 직전에 읽힌 팔로워는 탈퇴 직후 FOLLOWING_POST 한 건을 받을 수 있다(로그인 불가라 노출되지 않음). 탈퇴 시 알림 정리 여부는 W13·D15/D25에서 정한다. 테스트 `withdrawalDuringPostFanOut_noDeadlock`(교착 없음, 둘 다 커밋).
- 동시 중복 팔로우: 관계 유일 키로 하나만 성공 → 알림 하나. 같은 수신자·원천 동시 INSERT: 두 번째가 첫 트랜잭션을 기다린 뒤 `DuplicateKeyException`. 단건·전체 읽음 동시 요청: 모두 성공하고 `read_at`은 처음 값 유지.
- 읽음 처리(N-3/N-4)는 회원 행을 잠그지 않는다. 탈퇴와 겹쳐도 읽음 플래그만 바뀌므로 "중요한 쓰기"로 보지 않았다.

## 5. 목록 쿼리

`notification n STRAIGHT_JOIN member m FORCE INDEX (PRIMARY)`로 `idx_notification_recipient_id_created_at_id`를 역순으로 읽다가 LIMIT에서 멈춘다. 회원 수가 적을 때 옵티마이저가 member 해시 조인을 골라 임시 테이블·filesort가 생기는 것을 MySQL 8.4.11 EXPLAIN에서 확인해 힌트를 넣었다(테스트 `listPlan_usesIndex`). 커서 시각은 팔로우 목록과 같은 규칙으로 마이크로초 단위·DATETIME 범위를 검증한다.

## 6. 미결·가안 (확정 아님)

| 항목 | 현재 동작(가안) | 결정 필요 |
| --- | --- | --- |
| 보관 기간 | 정리 작업 없음(무기한 저장) | D15. 11/24 논의의 90일은 예시일 뿐 확정 아님 |
| 삭제된 게시글·댓글 대상 | 목록·미읽음 수에 그대로 포함, `target`에 저장된 ID 유지(이동 시 기존 404) | D15 `target:null`/숨김/삭제 여부 |
| 탈퇴 actor | actor를 탈퇴 회원 공개 표시(`memberId:null, nickname:"탈퇴한 회원"`)로 가리고, FOLLOW `target.memberId`도 null | D15·D25 숨김/삭제 여부 |
| 탈퇴 수신자 | 알림 행 유지(로그인 불가) | W13 탈퇴 트랜잭션·D25 |
| 언팔로우 후 재팔로우 | 관계 행이 새로 생기므로 FOLLOW 새 알림(반복 시 반복 알림) | 스팸 억제 필요 여부 |
| 댓글 삭제·게시글 삭제 | 이미 만든 알림을 지우지 않음 | D15 |
| N-3 반복 | 200, 첫 읽음 시각 유지 | D15 확인 |
| N-4 경계 | 요청 처리 시각까지 생성된 미읽음 | D15(클라이언트가 본 마지막 알림 기준이 필요한지) |
| message 문구 | 서버 생성, 조회 시점 닉네임 | 문구·FE 조립 여부 |
| N-5 SSE·실시간 | 미구현 | W37 |

## 7. 검증

- `NotificationUnitTest`(DB 없음): 수신자 결정·MENTION 우선·자기 제외, 응답 JSON 형태, N-3 본문.
- `NotificationApiIntegrationTest`(Testcontainers MySQL 8.4·Redis 7.4, 실제 W08 로그인): 이벤트 4종, 롤백 양방향, MANDATORY, 스키마 제약, 동시성 4종, 커서 경계(동일 시각·크기별 전체 순회·새 항목 삽입 중 안정성·오류 커서·size), 실행 계획, 탈퇴 actor/삭제 대상, N-2~N-4와 본인 권한·401.
- Docker가 없는 환경에서는 통합 테스트가 건너뛰어진다(`disabledWithoutDocker`). 결과 보고 시 원래 설정(Testcontainers)과 대체 격리 DB 결과를 구분한다.
