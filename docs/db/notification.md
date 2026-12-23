# 알림 저장·조회·읽음 (W35, SCRUM-49)

> 후속 결과 (2026-12-23 기준): FE 수신·재연결을 포함한 SSE 연동(SCRUM-51)은 2026-12-16에 완료됐다. 운영에서 연결 직후 신호·15초 heartbeat(12-04)·재연결(12-05)과 다른 계정의 댓글이 새로고침 없이 반영되는 것을 확인했고, 12-16 운영 브라우저에서 토큰 만료(스트림이 열린 지 약 1,800초에 끊긴 뒤 재발급·재연결), 비밀번호 변경, 탈퇴 때의 연결 종료를 확인했다. 페이지를 반복해 옮길 때 스트림이 429를 받는 현상은 알려진 한계로 받아들였다([SCRUM-51](https://rhrudals312.atlassian.net/browse/SCRUM-51)). 12-17 운영 통합 QA에서는 새 팔로워·새 글·댓글·언급 알림의 발생과 이동, 읽음·모두 읽음, 알림 화면의 실시간 반영을 확인했다(QA 6-11~6-16·6-20~6-22, [Notion 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)). 12-21 부하 시험은 SSE 연결 유지·수락만 보고 이벤트 수신은 확인하지 못했으며, 끊긴 연결이 다음 heartbeat 쓰기에서야 정리되는 문제는 SCRUM-163으로 남아 있다([부하 시험](../verification/SCRUM-160-load-test.md)). 알림 90일 정리(§9)는 `prod`에서 켤 수 없어 운영에는 적용되지 않았다. 아래 본문의 ‘초안’·‘남아 있다’·미검증 표현은 작성 시점의 상태다.

> **상태**: N-1~N-4와 이벤트 저장의 BE 구현 초안. **실서비스 완료가 아니다.** 15 D15는 "세부 조건 미정"이다. 그중 **2026-12-04 요청자가 승인한 작업 기준 세 가지**(삭제된 글·댓글 알림은 남기고 글 삭제는 `target:null`·댓글만 삭제는 글 target+`commentDeleted`(2026-12-17 변경), N-4는 서버 처리 시작 시각까지, 보관 90일은 **개발 기준**)를 반영했다(§1·§6·§9). 그 밖의 D15 항목(댓글·언급 병합, N-3 반복, 탈퇴 actor 등)은 팀 승인 전 **가안**이며, 90일의 운영 적용·운영 보관 기간은 D25와 함께 별도 확인이다. 실제 완료 선행 W04(SCRUM-18)·W16(SCRUM-30)·W20(SCRUM-34)·W23(SCRUM-37)은 Jira상 완료다(2026-12-04 조회, 인수 기록 `docs/verification/SCRUM-49-notification-acceptance.md`). N-5 SSE의 BE 신호·연결 수명 주기는 SCRUM-73에서 구현한 초안이다(§8, 값은 되돌릴 수 있는 가안). FE 수신·재연결(SCRUM-51)과 배포 환경 검증은 남아 있다.

- 근거: 35 API 명세 v2 §0(커서·오류·권한)·§6(N-1~N-5, 이벤트 표), 15 D15/D16, 16 서비스·설계 정책(알림), 42 WBS W35
- 코드: `notification/` 패키지, `V202612011500__create_notification.sql`, 원천 쓰기 연결은 `FollowService#follow`·`PostCommandService#create`·`CommentService#create`(후속: 댓글 수정 R-4에서 새로 추가된 언급의 MENTION은 `CommentService#update`, [community.md](community.md) §6)

## 1. API

| # | 경로 | 동작 |
| --- | --- | --- |
| N-1 | `GET /api/v1/notifications?cursor=&size=` | 본인 알림 `createdAt DESC, id DESC` 커서. 기본 20·최대 100. 커서는 목록 종류 `notifications`·수신자 ID에 묶임 → 다른 회원·다른 목록·위조 커서는 400 `INVALID_CURSOR`. 공백 커서는 첫 페이지 |
| N-2 | `GET /api/v1/notifications/unread-count` | `{count}` (본인 `read_at IS NULL`) |
| N-3 | `PATCH /api/v1/notifications/{id}` `{read:true}` | 200 `Notification`. 반복 요청도 200이며 첫 읽음 시각 유지(가안). `read`가 `true`가 아니면 400 `INVALID_INPUT`(읽지 않음 되돌리기 없음). 없는·타인 알림은 같은 404 `NOTIFICATION_NOT_FOUND` |
| N-4 | `POST /api/v1/notifications/read-all` | 204. 서버가 이 요청을 처리하기 시작한 기준 시각 T까지(`created_at <= T`, 같은 시각 포함) 생성된 본인 미읽음을 읽음(`read_at = T`)으로 바꾼다(2026-12-04 요청자 결정). 클라이언트 기준값(시각·마지막 ID)은 받지 않는다. 미읽음이 없어도 204 |

모두 인증 필수(`@PreAuthorize("isAuthenticated()")`, 없으면 401 공통 인증 오류)이며 `Cache-Control: private, no-store`.

`Notification` 형태는 API v2 §6 예시를 따른다: `notificationId, type, actor(MemberSummary), target, message, read, createdAt`. `target`은 종류별로 `{type:"MEMBER",memberId}` / `{type:"POST",postId}` / `{type:"POST",postId,commentId,commentDeleted:false}`(댓글이 삭제됐으면 아래 표).

**삭제된 대상(2026-12-04 요청자 결정, 2026-12-17 변경)**: 대상 글·댓글이 삭제(soft delete)돼도 알림은 목록과 미읽음 수에 그대로 남는다. 글이 삭제되면 삭제된 글로 이동하지 않도록 응답의 `target`이 `null`이다(키는 생략하지 않고 `"target": null`). 2026-12-17 요청자 결정으로, 댓글만 삭제되고 글이 살아 있으면 그 글로 이동할 수 있게 `target`을 글 대상으로 내리고 `commentDeleted:true`로 표시한다(FE는 글에서 "삭제된 댓글입니다"를 보여 주고, 글도 삭제됐으면 이동 없이 "삭제된 글입니다"를 안내한다).

| 종류 | 글 | 댓글 | `target` |
| --- | --- | --- | --- |
| FOLLOWING_POST | 살아 있음 | 해당 없음 | `{type:"POST",postId}` |
| FOLLOWING_POST | 삭제됨 | 해당 없음 | `null` |
| COMMENT·MENTION | 살아 있음 | 살아 있음 | `{type:"POST",postId,commentId,commentDeleted:false}`. 같은 글의 다른 댓글 알림은 영향 없음 |
| COMMENT·MENTION | 살아 있음 | 삭제됨 | `{type:"POST",postId,commentId:null,commentDeleted:true}`. 삭제된 댓글의 id는 내리지 않는다(키는 있고 값은 `null`) |
| COMMENT·MENTION | 삭제됨 | 무관 | `null`(삭제된 글 아래 댓글은 살아 있어도 숨김, 글 하위 접근 404와 일치) |
| FOLLOW | 해당 없음 | 해당 없음 | `{type:"MEMBER",memberId}`. actor가 탈퇴했으면 `memberId:null`(기존 가안, D15·D25 미확정) |

`commentDeleted`는 COMMENT·MENTION의 target에만 있고 항상 내린다(살아 있는 댓글은 `false`). 필드 모양이 고정이라 FE가 키 유무로 분기하지 않아도 되고, `commentId`가 `null`이면 글 링크만 만든다.

- 목록(N-1)과 단건 읽음(N-3) 응답은 같은 SELECT로 판단하므로 같은 알림의 target이 서로 다르지 않다. DB의 `post_id`·`comment_id`는 지우지 않는다(응답에서만 숨김). 글·댓글 복구 기능은 없다.
- 대상 글 작성자의 탈퇴는 글 삭제가 아니므로(D25, 공개 글 유지) target을 숨기지 않는다.

## 2. 이벤트와 수신자

| type | 저장 시점(같은 트랜잭션) | 수신자 | 원천(중복 판정) |
| --- | --- | --- | --- |
| FOLLOW | M-12 관계 INSERT 직후 | 팔로우 대상 | `FOLLOW` / `follow.id` |
| FOLLOWING_POST | P-4 게시글 INSERT 직후 | 작성자를 팔로우하는 **활성** 회원 전원 | `POST` / `post.id` |
| COMMENT | R-2 댓글·언급 INSERT 직후 | 게시글 작성자(활성, 본인 댓글 제외) | `COMMENT` / `comment.id` |
| MENTION | 〃 | 언급된 활성 회원(본인 제외) | `COMMENT` / `comment.id` |

- 후속(R-4, SCRUM-87): 댓글 수정에서 새로 추가된 언급 회원에게만 같은 트랜잭션에서 MENTION을 저장한다(`NotificationWriter.commentEdited`, 규칙은 [community.md](community.md) §6 ‘R-4 알림’).
- 자기 자신에게는 만들지 않는다(서비스 + `ck_notification_not_self`).
- **같은 수신자 중복**: `uk_notification_source_recipient (source_type, source_id, recipient_id)`. 댓글과 언급은 원천이 같은 댓글이므로 게시글 작성자를 언급하면 **MENTION 한 건**만 저장한다(API v2·D15 가안). 언급 ID 중복은 R-2 파서가 이미 제거한다.
- 유일 키 위반은 조용히 무시하지 않고(`INSERT IGNORE` 미사용) 원천 쓰기까지 롤백한다. 정상 흐름에서는 원천 행이 새로 생기므로 위반이 발생하지 않는다.
- 유일 키 앞쪽을 원천으로 둔 이유: 수신자 목록 쿼리가 이 키를 잘못 고르지 않게 하고(실제 MySQL EXPLAIN으로 확인), D15 삭제 대상 처리 때 원천 기준 조회에 쓸 수 있게 한다.

## 3. 트랜잭션 경계

- `NotificationWriter`는 `Propagation.MANDATORY`다. 원천 서비스의 쓰기 트랜잭션 안에서만 실행되고, 밖에서 부르면 예외다.
- 원천(팔로우·게시글·댓글)이 이후 단계에서 실패·롤백되면 알림도 함께 롤백된다. 반대로 알림 저장이 실패하면 원천도 커밋되지 않고 500이다. 테스트: `sourceRollback_leavesNoNotification`, `notificationFailure_rollsBackSource`.
- 중복 팔로우(409 `ALREADY_FOLLOWING`)·없는 언급 대상(404)처럼 원천이 실패한 요청은 알림을 남기지 않는다.
- 트레이드오프: 알림 저장 실패가 원천 쓰기 실패로 이어진다. 비동기·커밋 후 저장(아웃박스 등)은 SSE(W37) 연동과 함께 재검토한다. SSE 신호(§8)는 커밋 후(`AFTER_COMMIT`)에만 보내 롤백된 알림을 알리지 않는다. 읽음 처리의 신호(`NotificationsRead`)도 같으며, 트랜잭션이 없는 N-4는 UPDATE가 자동 커밋된 직후에 보낸다.

## 4. 잠금·동시성

- 수신자 조회(`activeFollowerIds`, `activePostAuthorId`)는 **잠금 없는 스냅샷 읽기** 후 여러 행 INSERT다(`NotificationMapper.insertAll`, 입력 순서대로 500행씩 한 문장). `INSERT … SELECT`는 REPEATABLE READ에서 follow·member 행에 공유 잠금을 걸어, `docs/db/follow.md` §7.4 탈퇴 순서(자기 회원 행 배타 잠금 → follow 삭제)와 교착할 수 있어 쓰지 않았다.
- 결과: 탈퇴 트랜잭션이 커밋되기 직전에 읽힌 팔로워는 탈퇴 직후 FOLLOWING_POST 한 건을 받을 수 있다(로그인 불가라 노출되지 않음). 탈퇴 시 알림 정리 여부는 이 문서를 쓸 때 W13·D15/D25에서 정할 일이었고, 이후 탈퇴 트랜잭션은 알림을 지우지 않으며 탈퇴 30일 뒤 개인정보 정리가 그 회원이 받은 알림(`recipient_id`)을 삭제한다([member-withdrawal-purge.md](member-withdrawal-purge.md)). 테스트 `withdrawalDuringPostFanOut_noDeadlock`(교착 없음, 둘 다 커밋).
- 동시 중복 팔로우: 관계 유일 키로 하나만 성공 → 알림 하나. 같은 수신자·원천 동시 INSERT: 두 번째가 첫 트랜잭션을 기다린 뒤 `DuplicateKeyException`. 단건·전체 읽음 동시 요청: 모두 성공하고 `read_at`은 처음 값 유지.
- 읽음 처리(N-3/N-4)는 회원 행을 잠그지 않는다. 탈퇴와 겹쳐도 읽음 플래그만 바뀌므로 "중요한 쓰기"로 보지 않았다.

## 5. 목록 쿼리

`notification n STRAIGHT_JOIN member m FORCE INDEX (PRIMARY)`로 `idx_notification_recipient_id_created_at_id`를 역순으로 읽다가 LIMIT에서 멈춘다. 삭제 대상 판단은 같은 문장의 `LEFT JOIN post p FORCE INDEX (PRIMARY)`·`LEFT JOIN comment c FORCE INDEX (PRIMARY)`로 행마다 PK 한 건씩(eq_ref)만 읽는다. 페이지당 쿼리 하나이며 행마다 추가 조회(N+1)는 없다. N-2 미읽음 수는 대상 삭제와 무관하므로 조인하지 않는다. 회원 수가 적을 때 옵티마이저가 member 해시 조인을 골라 임시 테이블·filesort가 생기는 것을 MySQL 8.4.11 EXPLAIN에서 확인해 힌트를 넣었다(테스트 `listPlan_usesIndex`). 커서 시각은 팔로우 목록과 같은 규칙으로 마이크로초 단위·DATETIME 범위를 검증한다.

## 6. 미결·가안 (확정 아님)

| 항목 | 현재 동작(가안) | 결정 필요 |
| --- | --- | --- |
| 보관 기간 | **개발 기준 90일(2026-12-04 요청자 결정)**. 정리 작업은 기본 꺼짐이고 local·test 프로필에서만 켤 수 있다(§9). 운영은 정리 작업 없음(무기한) | 운영 보관 기간·운영 적용은 D25와 함께 별도 확인 |
| 삭제된 게시글·댓글 대상 | **결정 반영(2026-12-04 요청자, 2026-12-17 변경)**: 목록·미읽음 수에 유지, 글이 삭제되면 `target:null`, 댓글만 삭제되면 글 target+`commentDeleted:true`(§1) | — |
| 탈퇴 actor | actor를 탈퇴 회원 공개 표시(`memberId:null, nickname:"탈퇴한 회원"`)로 가리고, FOLLOW `target.memberId`도 null | D15·D25 숨김/삭제 여부 |
| 탈퇴 수신자 | 알림 행 유지(로그인 불가). 후속: 탈퇴 30일 뒤 개인정보 정리가 수신 알림을 삭제한다(SCRUM-143, 운영은 2026-12-15 활성화, 첫 대상은 2027-01-05 이후) | — |
| 언팔로우 후 재팔로우 | 관계 행이 새로 생기므로 FOLLOW 새 알림(반복 시 반복 알림) | 스팸 억제 필요 여부 |
| 댓글 삭제·게시글 삭제 | 이미 만든 알림을 지우지 않음(결정과 일치, 응답 target만 바뀜: 글 삭제 null, 댓글만 삭제 `commentDeleted:true`) | — |
| N-3 반복 | 200, 첫 읽음 시각 유지 | D15 확인 |
| N-4 경계 | **결정 반영(2026-12-04 요청자)**: 서버 처리 시작 기준 시각까지(같은 시각 포함). 클라이언트 기준값 없음(§1·§10) | — |
| message 문구 | 서버 생성, 조회 시점 닉네임 | 문구·FE 조립 여부 |
| N-5 SSE 계약 값 | §8 | 팀 확인(SCRUM-73 가안), FE 수신·재연결은 SCRUM-51 |

## 7. 검증

- `NotificationUnitTest`(DB 없음): 수신자 결정·MENTION 우선·자기 제외, 응답 JSON 형태, N-3 본문.
- `NotificationApiIntegrationTest`(Testcontainers MySQL 8.4·Redis 7.4, 실제 W08 로그인): 이벤트 4종, 롤백 양방향, MANDATORY, 스키마 제약, 동시성 4종, 커서 경계(동일 시각·크기별 전체 순회·새 항목 삽입 중 안정성·오류 커서·size), 실행 계획, 탈퇴 actor/삭제 대상, N-2~N-4와 본인 권한·401.
- `NotificationApprovedPolicyIntegrationTest`(실제 API): 삭제 경계(댓글만 삭제 → 글 target+`commentDeleted`·글 삭제 아래 살아 있는 댓글 → `null`·같은 글의 다른 댓글·다른 글, COMMENT·MENTION 모두 목록과 N-3 일치), 목록·커서·N-3 응답 일치(탈퇴 actor 포함), N-4 경계(T−1µs·T·T+1µs), N-4 동시 생성(미커밋 선행 알림·처리 중 생성 알림), 클라이언트 기준값 무시.
- `NotificationRetentionIntegrationTest`(MySQL): 90일 경계(정확히 90일 유지·1µs 초과 삭제), 묶음·상한·이어서 실행, 두 인스턴스 동시 실행, 중간 묶음 실패 후 재시도, 인덱스·실행 계획. `NotificationRetentionTest`·`NotificationRetentionGateTest`(DB 없음): 경계 계산·중복 실행 건너뜀·스케줄러 실패 처리, 프로필·값 검증·기본 꺼짐.
- Docker가 없는 환경에서는 통합 테스트가 건너뛰어진다(`disabledWithoutDocker`). 결과 보고 시 원래 설정(Testcontainers)과 대체 격리 DB 결과를 구분한다.

## 8. N-5 실시간 신호 `GET /api/v1/notifications/stream` (SCRUM-73, 가안)

코드: `notification/stream/NotificationStreams`, `notification/controller/NotificationStreamController`.

### FE가 알아야 할 계약

| 항목 | 내용 |
| --- | --- |
| 요청 | `Authorization: Bearer <access token>`, `Accept: text/event-stream`. 쿼리 파라미터 자격 증명은 없다. 브라우저 기본 `EventSource`는 헤더를 못 넣으므로 `fetch` 스트리밍을 쓴다 |
| 열기 실패 | 공통 ProblemDetail. 401 `AUTH_TOKEN_EXPIRED`(재발급 후 재연결)·`AUTH_UNAUTHORIZED`, 503 `AUTH_STATE_UNAVAILABLE`, 429 `TOO_MANY_REQUESTS` + `Retry-After` |
| 이벤트 | `event: notification-change` / `data: {}` 한 종류. `id` 없음. 받으면 N-2를 다시 조회한다(목록을 보고 있으면 N-1도) |
| 보내는 때 | 연결 직후 1번, 본인 알림 INSERT가 커밋된 뒤, 읽음 처리(N-3·N-4)로 미읽음 수가 바뀔 때도 커밋 뒤에 보낸다(SCRUM-50). 이미 읽은 알림의 N-3 반복, 바꾼 것이 없는 N-4처럼 변경이 0건이면 보내지 않는다. 읽음을 처리한 기기를 포함해 그 회원의 모든 연결이 받는다. 여러 건이 하나로 합쳐질 수 있고, 반대로 N-2 값이 그대로일 수도 있다 |
| 유실 | 재전송 보장 없음(`Last-Event-ID` 무시). 연결 직후 신호를 받아 N-1·N-2(DB)로 복구한다 |
| heartbeat | 약 15초 동안 쓴 것이 없으면 comment `:hb` |
| 종료 | 별도 이벤트 없이 스트림이 끝난다. 늘어나는 대기(backoff)를 두고 다시 연결하고, 그 응답 상태로 재발급·로그아웃을 정한다. heartbeat가 45초 넘게 없으면 끊고 다시 연결하기를 권장한다 |

### 서버가 닫는 조건과 상한

| 조건 | 닫기까지 |
| --- | --- |
| access token 만료(현재 시계와 `exp` 비교) | 약 1초(tick) |
| 같은 기기 로그아웃·세션 소멸, 회원 비활성, `auth_version` 변경(비밀번호 변경·재설정) | 확인 간격 5초 + tick 1초 이내. 모든 쓰기 직전에도 확인한다 |
| Redis·MySQL 확인 오류 | 그 확인 즉시 |
| 저장소가 오류 없이 멈춰 확인이 끝나지 않음 | 마지막 성공 확인부터 15초 + tick |
| 애플리케이션 종료 | 웹 서버 graceful shutdown보다 먼저 |

- 위 시간은 **서버의 논리적 종료**(목록에서 제거, 이후 쓰기 없음) 기준이다. 그 연결에 이미 시작한 전송이 소켓에서 막혀 있으면 실제 EOF는 그 전송이 끝나거나 서블릿 컨테이너의 쓰기 타임아웃이 날 때까지 늦어질 수 있다. 그동안 연결 상한 계산에서는 이미 빠져 있다.
- 확인과 전송 사이에 상태가 바뀌면 그 한 번의 쓰기는 나갈 수 있다. 신호에는 데이터가 없고 N-1·N-2는 요청마다 다시 인증한다.
- 클라이언트가 말없이 끊으면 다음 쓰기(길어도 heartbeat 두 번)에서 정리한다.
- 상한: 회원당 5, 인스턴스당 200, 확인·전송 스레드 4(대기열 400, 연결당 작업 하나) + 타이머 1. 설정은 `app.notification.stream.*`(`NotificationStreamProperties`).
- 4개 스레드를 모두 막는 느린 저장소·소켓이 있으면 다른 스트림은 확인 지연으로 닫힌다(열어 두지 않는다). 신호 예약은 알림을 만든 쓰기 요청을 기다리게 하거나 실패시키지 않는다.
- 새 연결의 503은 기존 인증과 같은 경로라 저장소가 멈추면 각 클라이언트 타임아웃(Redis 명령 2초(SCRUM-23)·DB 연결 획득)만큼 늦게 온다. Redis 정지는 이 2초 오류로 다음 확인 때 스트림이 닫히며, 15초 확인 지연 상한은 그보다 오래 멈춘 확인(DB 등)에 남는다. 이를 위해 DB 연결 획득 실패(`TransactionException`)도 500이 아닌 503이 되도록 `AccessAuthenticator#findMember`를 고쳤다(보호 API 전체에 적용).

### 프록시·배포

- 응답 헤더: `Content-Type: text/event-stream`, `Cache-Control: private, no-store`, `Vary: Authorization`, `X-Accel-Buffering: no`.
- 프록시는 응답을 버퍼링·캐시·압축하지 않고, 유휴 읽기 타임아웃을 heartbeat(15초)보다 길게(60초 이상 권장) 둔다. 현재 `deploy/Caddyfile`은 바꾸지 않았다.
- **단일 BE 인스턴스 전제**: 신호는 쓰기를 처리한 인스턴스의 연결에만 간다. 인스턴스를 늘리면 인스턴스 간 전달 수단이 필요하다.

### 검증 범위

- `NotificationStreamsTest`(가짜 인증·emitter, 조작 시계): 5초 확인·만료 경계, 포화·합치기·막힌 전송, 상한·동시성·종료.
- `NotificationStream{Http,Outage,Shutdown}IntegrationTest`(로컬 Testcontainers MySQL·Redis, 실제 Tomcat HTTP): 인증 오류, 커밋·롤백, 로그아웃·비밀번호 변경·M-6 탈퇴·만료, 저장소 pause, 끊김 정리, graceful shutdown.
- M-6 탈퇴(`passwordWithdrawalClosesAllMemberStreams`): 실제 로그인 세션 두 개로 같은 회원의 스트림 두 개와 다른 회원의 대조 스트림 하나를 연 뒤, 실제 `POST /api/v1/members/me/withdrawal`(`agreed:true` + 비밀번호)를 부른다. 틀린 비밀번호는 400 `INVALID_CURRENT_PASSWORD`이고 회원은 `ACTIVE`로 남으며 두 스트림 모두 이후 신호를 받는다. 맞는 비밀번호는 204이고 그 뒤 DB 상태가 `WITHDRAWN`이며, 두 스트림은 호출 시점부터 잰 시간이 확인 상한(5초 + tick 1초, 테스트 여유 포함 8초) 안에 끝난다. 대조 스트림은 이후 신호를 받고, 탈퇴한 두 세션의 새 스트림 요청은 401 `AUTH_UNAUTHORIZED`다. 종료는 같은 요청 안의 즉시 종료가 아니라 다음 주기 확인에서의 논리적 종료이며, 테스트도 하한을 두지 않는다(위 상한 표와 같다).
- `NotificationStreamProxyIntegrationTest`: 로컬 컨테이너의 Caddy 2.11.9 + 저장소의 `Caddyfile`, 평문 HTTP/1.1만.
- **미검증(남은 확인)**: 배포 환경의 HTTPS·HTTP/2·실제 네트워크(인터넷·모바일)·부하. 탈퇴 뒤 브라우저(FE, SCRUM-51)의 재인증과 재연결 재시도·중단 동작. 소셜 `reauthToken` 탈퇴 경로의 SSE 종료.
- `ACTIVE`·`WITHDRAWN` 외의 정지 상태는 아직 없다.

## 9. 보관 기간 정리 (개발 기준 90일, 운영 미확정)

2026-12-04 요청자 결정: 알림 보관은 우선 **90일을 개발 기준**으로 적용한다. **운영 개인정보 보관 기간과 실제 운영 적용은 15 D25와 함께 별도로 확인한다.** 그래서 정리 작업은 운영에서 켤 수 없고, 운영 데이터 삭제는 하지 않는다.

코드: `notification/retention/NotificationRetention{,Gate,Properties,Scheduler}`, 마이그레이션 `V202612041500__add_notification_created_at_index.sql`.

| 항목 | 내용 |
| --- | --- |
| 켜기 | `app.notification.retention.enabled` 기본 `false`(값 없음도 꺼짐) = 정리 빈이 없고 아무것도 지우지 않는다. `true`는 `local` 또는 `test` 프로필이 활성이고 `prod`가 비활성일 때만 허용, 아니면 **기동 실패**(조용히 무시하지 않음). `true`/`false` 외 값(`yes`·`on`·`1`)도 기동 실패. 저장소의 `application.yml`·`application-prod.yml`·local 예시는 켜지 않는다(테스트로 고정) |
| 경계 | 서버 시계(KST, 마이크로초) `now`에서 `cutoff = now − 90일`. `created_at < cutoff`만 삭제, `created_at = cutoff`(정확히 90일)는 그 실행에서 유지. KST는 일광 절약 시간이 없어 90일 = 2,160시간. 읽음 여부·대상 삭제·탈퇴와 무관하게 생성 시각만 본다 |
| 묶음 | 후보 `SELECT id … FORCE INDEX (idx_notification_created_at_id) WHERE created_at < #{cutoff} ORDER BY created_at, id LIMIT #{limit}`(잠금 없는 읽기, 커버링) → `DELETE … WHERE id IN (…) AND created_at < #{cutoff}`(PK로만 잠금, 조건 재확인). 묶음마다 자동 커밋(트랜잭션 없음), 기본 500행 × 실행당 20묶음. 남으면 다음 실행이 이어서 지운다 |
| 주기 | 이전 실행이 끝난 뒤 `interval`(기본 1시간), 첫 실행도 기동 후 1시간. 스케줄러 스레드는 이미지 정리와 공유하므로 실행당 상한을 둔다 |
| 동시 실행 | 같은 인스턴스에서 겹치면 나중 실행은 건너뛴다. 여러 인스턴스가 동시에 돌아도 같은 행은 한 번만 지워진다(조건 재확인, 다른 쪽은 0행) |
| 장애 | 실패한 묶음은 롤백되고 앞 묶음은 커밋된 채 남는다. 스케줄러는 경고 로그만 남기고 다음 간격에 다시 시도한다 |
| 인덱스 | `idx_notification_created_at_id (created_at, id)`. 기존 인덱스는 모두 수신자·대상이 앞이라 이 조건에 쓸 수 없다. 마이그레이션은 **인덱스만 추가**하며 행을 바꾸지 않는다(모든 환경에 적용됨) |
| 조회 | N-1·N-2는 보관 기간으로 거르지 않는다(운영 미확정 정책을 조회에 적용하지 않기 위해). 그래서 정리 실행 사이 최대 한 간격 동안 90일이 지난 알림이 보일 수 있다 |

### 잔여 위험·미검증

- **운영 적용 미검증·미결정**: 운영 보관 기간(D25), 운영 데이터량에서 첫 실행의 소요 시간·잠금, 백업·로그의 보관은 확인하지 않았다. 운영에서 켜려면 D25 결정 후 게이트·문서를 바꾸는 별도 변경이 필요하다.
- 정리(PK 잠금)와 N-4(수신자·미읽음 인덱스 → PK)가 같은 사용자의 90일 넘은 미읽음 행을 동시에 건드리면 InnoDB 교착이 날 수 있다. 정리 쪽이 지면 다음 실행에서 다시 하고, N-4 쪽이 지면 그 요청은 500이다(N-4는 멱등이라 재시도하면 된다). 개발 환경에서만 켜지므로 받아들였다.
- 이 정리 작업은 탈퇴 수신자의 알림도 같은 기준(생성 시각)으로만 지운다. 탈퇴 시 즉시 삭제하지 않으며, 탈퇴 30일 뒤 개인정보 정리가 별도로 그 회원의 수신 알림을 지운다([member-withdrawal-purge.md](member-withdrawal-purge.md)).

## 10. N-4 기준 시각 세부

- 기준 시각 T는 `NotificationService#markAllRead`가 **DB 연결을 얻기 전에** 서버 시계로 한 번 잡는다(인증 필터 이후, 핸들러 처리 시작). 이 메서드에는 트랜잭션을 걸지 않는다: `@Transactional`이면 연결 풀에서 연결을 얻은 뒤에 본문이 실행되어 연결 대기 중에 생성된 알림까지 읽음 처리될 수 있다. UPDATE 한 문장은 자동 커밋으로도 원자적이다.
- 동시 생성: N-4의 UPDATE는 잠금 읽기라, 처리 시작 전에 생성됐지만 아직 커밋되지 않은 알림(생성 시각 ≤ T)은 그 커밋을 기다렸다가 읽음 처리한다. 처리 중 생성된 알림은 생성 시각이 T보다 늦으므로 미읽음이다(테스트 `readAll_concurrentCreation`).
- 남는 경계: 생성 시각은 T 이전인데 INSERT가 N-4의 잠금 이후에 도착한 알림(원천 트랜잭션이 T 전에 시각을 잡고 N-4가 끝날 때까지 INSERT하지 못한 경우)은 N-4가 끝난 뒤 커밋되므로 **미읽음으로 남는다**. 사용자가 처리 시점에 볼 수 없었던 알림이라 보수적으로 남는 쪽이며, 이를 없애려면 원천 쓰기와 N-4를 직렬화해야 해 적용하지 않았다.
- "처리 시작"을 인증 필터 이전(요청 도착 시각)으로 볼지는 해석의 여지가 있다. 차이는 인증 조회 시간(보통 수 ms)이며, 필요하면 필터에서 시각을 잡아 넘기는 방식으로 바꿀 수 있다.
