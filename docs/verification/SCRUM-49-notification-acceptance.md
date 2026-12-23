# SCRUM-49 알림 저장·조회·읽음 인수 검토 (N-1~N-4)

> **2026-12-04 갱신**: 이 검토 이후 요청자가 D15 중 세 항목(삭제 대상 `target:null`, N-4 서버 처리 시작 시각, 보관 90일 개발 기준)을 작업 기준으로 승인했고 이를 구현했다. 아래 §1~§5는 승인 전 검토 기록이며, 구현과 검증은 §6을 본다. §3의 `realDeletes_keepNotificationsAndTargetIds`는 승인된 동작에 맞춰 `realDeletes_keepNotificationsWithNullTarget`로 바뀌었다.

> 독립 검토 기록이다. 구현 결함은 발견하지 못해 **운영 코드는 바꾸지 않았다.** 실제 API 경계를 다시 확인하는 통합 테스트 1개(4건)와 이 문서를 추가하고, `docs/db/notification.md`의 오래된 선행 상태 문장 한 줄을 고쳤다. 정책(D15)은 확정하지 않으며 Jira·Notion은 바꾸지 않았다.

> 후속 결과 (2026-12-23 기준): §5·§6의 "M-6 탈퇴 API 미구현·배포 환경 미검증"은 2026-12-04 기록이다. Jira SCRUM-49는 2026-12-04에 완료됐고, 실제 탈퇴 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)는 알림을 지우지 않으며 탈퇴 30일 뒤 개인정보 정리(`WithdrawnMemberPurge`)가 탈퇴 회원이 받은 알림을 지운다. 운영 QA(2026-12-17~18)에서 알림 발생 네 종류(6-11~6-14)·읽음·모두 읽음(6-20)·새로고침 없는 도착(6-21)·빈 상태(6-22)·타인 알림 거부(9-5)가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)). 삭제된 댓글의 알림 이동은 이 QA에서 발견돼 고쳤다(SCRUM-149, §6의 2026-12-17 변경). 알림 90일 정리는 `application.yml`에서 기본 꺼짐이고 prod에서 켜면 기동을 거부하므로 운영에서 동작하지 않는다.

- 기준 커밋: `7f2bba7`(origin/dev 최신, 2026-12-04 fetch). 알림 구현은 BE PR #12(dev 병합 `7da2e6e`, 2026-12-01)이고, 이후 SSE(SCRUM-73)·이미지 전달(SCRUM-32)·프로필 이미지(SCRUM-36) 변경이 같은 패키지 일부를 거쳤다.
- 근거(읽기 전용 조회, 2026-12-04): Jira SCRUM-49(진행 중)와 링크된 SCRUM-18/29/30/34/37(모두 완료), Notion 35 API 명세 v2 §0·§6(N-1~N-5, 이벤트 표), 15 설계 착수 전 결정 사항 D15(**세부 조건 미정**), 15-1 설계 결정 검토표 D15 권장안, `docs/db/notification.md`.
- 범위 밖: N-5 SSE 계약(SCRUM-73·51), FE 연동(SCRUM-50), 배포 환경, SCRUM-77 작업물. 기존 서버·DB·타 세션 컨테이너는 건드리지 않았다.

## 1. 완료 기준 대조

| Jira 완료 기준 | 현재 구현 | 근거 | 판정 |
| --- | --- | --- | --- |
| 팔로우·팔로잉 대상 글·댓글·언급 이벤트 저장 | `NotificationWriter`가 M-12·P-4·R-2의 쓰기 트랜잭션 안(`MANDATORY`)에서 FOLLOW·FOLLOWING_POST(활성 팔로워 전원)·COMMENT·MENTION 저장. 원천 롤백 ↔ 알림 롤백 양방향 | `NotificationApiIntegrationTest` 이벤트 6건·롤백 3건, `NotificationUnitTest`, 팔로우 교착 재시도 후 알림 1건(`FollowDeadlockRetryIntegrationTest`) | **충족** |
| 같은 수신자 중복 처리·자기 알림 | 유일 키 `(source_type, source_id, recipient_id)` + 서비스 병합(작성자 언급 시 MENTION 한 건, 중복 언급 1회), 자기 알림은 서비스 제외 + `ck_notification_not_self` | 스키마 제약 2건, 동시 중복 INSERT·동시 팔로우·동시 언급 댓글 3건 | **충족**(MENTION 우선은 D15 **가안**) |
| 목록·미읽음·단건/전체 읽음 | N-1 `(createdAt DESC, id DESC)` 키셋 커서(수신자·목록 종류에 묶임), N-2 `{count}`, N-3 반복 200·첫 읽음 시각 유지, N-4 처리 시각까지 일괄·204 | 커서 5건(동일 시각 경계, 새 항목 삽입 중 안정성, 오류 커서, size, EXPLAIN), N-2~N-4 4건, 단건·전체 읽음 동시 1건 | **충족**(N-3 반복·N-4 경계는 D15 **가안**) |
| 타 계정 차단 | 모든 쿼리가 `recipient_id = 인증 회원`. 타인·없는 알림 같은 404 `NOTIFICATION_NOT_FOUND`, 다른 회원 커서 400 `INVALID_CURSOR`, 미인증 401, `Cache-Control: private, no-store`·`Vary: Authorization` | 팀 테스트 + 이번 `realEvents_isolatedPerRecipient` | **충족** |
| 보관 기간과 삭제된 알림 대상 처리 확정 | 정리 작업 없음(무기한), 삭제 대상도 목록·미읽음에 그대로 포함하고 target ID 유지 | Notion 15 D15 상태 "세부 조건 미정"(2026-12-04 00:26 편집본) | **미충족: 팀 결정 필요**(§2) |
| 실제 완료 선행·관련 PR 병합·CI 통과 | 완료 선행 W04·W16·W20·W23 모두 Jira 완료. PR #12 체크 `ci` SUCCESS([46565865766](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46565865766)) 후 dev 병합. dev 최신 CI [47261414072](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47261414072)(`7f2bba7`) 745 run·0 fail·1 skip(가격 실샘플 테스트), 알림 단위 6·API 통합 27·SSE 32 전부 통과 | `gh pr view 12`, `gh run view` | **부분**: dev 병합·CI 확인. main 반영은 없음. 위 D15 기준이 남음 |

## 2. D15 항목: 가안·구현·승인 구분

> 이 절의 표·선택지는 **2026-12-04 요청자 승인 이전** 기록이다. 표의 "승인된 결정: 없음"과 "현재 구현"은 당시 상태이며, 그 뒤 승인된 세 항목(삭제된 target `target:null`, N-4 서버 처리 시작 시각, 보관 90일 개발 기준)과 그 구현은 §6을 본다. 나머지 항목(댓글·언급 겹침, N-3 반복, 탈퇴 actor·수신자 처리)과 운영 보관 기간은 여전히 승인되지 않았다.

| 항목 | 승인된 결정 | 문서 가안(API v2 / 15-1 권장) | 현재 구현 |
| --- | --- | --- | --- |
| 댓글·언급 겹침 | 없음 | MENTION 한 건(양쪽 일치) | MENTION 한 건 |
| N-3 반복 | 없음 | 반복 성공(양쪽 일치) | 200, 첫 `read_at` 유지 |
| N-4 경계 | 없음 | API v2 "처리 시점까지", 15-1 "요청에서 정한 기준 시각까지" | 서버 처리 시각(`created_at <= now`). 클라이언트 기준 시각 파라미터 없음 |
| 삭제된 target | 없음 | API v2 "`target:null` 처리 팀 확인", 15-1 "링크를 숨김" | 숨기지 않음. target ID 유지, 따라가면 기존 404(`POST_NOT_FOUND`) |
| 탈퇴 actor | D25 방향(공개 응답에서 탈퇴 회원 익명 표시)만 있음 | 15-1 "익명 표시" | 탈퇴 회원 공개 표시로 가림(FOLLOW target.memberId도 null). 알림 자체는 유지 |
| 보관 기간 | 없음 | 15-1 초기 후보 90일(D25와 함께 확인), 11/24 논의에서 "예시일 뿐" | 정리 작업 없음 |

### 팀이 고를 선택지(구체안)

1. **삭제된 target**: (a) 현재대로 유지(FE가 404 처리) · (b) 응답에서 `target:null`로 내리고 목록·미읽음에는 남김 · (c) 목록·미읽음에서 제외. (b)는 조회 쿼리에 post/comment `deleted_at` LEFT JOIN만 추가하면 되고 스키마 변경이 없다. (c)는 N-2 집계 정의가 바뀌므로 FE 배지와 함께 정해야 한다.
2. **N-4 경계**: (a) 서버 처리 시각(현재) · (b) 요청 본문에 클라이언트가 본 마지막 `notificationId`/시각을 받아 그 이전만 처리. (b)는 계약 변경(본문 추가)이다.
3. **보관 기간**: (a) 무기한(현재) · (b) 90일 후보 + 정기 삭제 작업과 `created_at` 인덱스 추가 마이그레이션. 보관 기간은 D25(개인정보)와 같이 정해야 한다.
4. **탈퇴 수신자·actor 알림 행**: 현재 유지. M-6 탈퇴 API(W13, 미구현) 설계 때 삭제 여부를 같이 정한다.

### 현재 안전한 범위

위 네 항목을 정하지 않아도 N-1~N-4 계약 형태는 바뀌지 않는다(1(b)는 nullable 필드가 생기는 정도). FE(SCRUM-50)는 target 404를 이미 공통 404로 처리하면 되고, 결정 후 서버 쪽 변경은 작다.

## 3. 추가한 테스트

`notification/NotificationAcceptanceCrossCheckIntegrationTest` 4건(Testcontainers MySQL 8.4·Redis 7.4, 실제 W08 로그인). 팀 테스트가 SQL로 흉내 낸 경계를 실제 API로 다시 확인한다.

| 테스트 | 내용 |
| --- | --- |
| `realDeletes_keepNotificationsAndTargetIds` → (2026-12-04) `realDeletes_keepNotificationsWithNullTarget` | 실제 M-12·P-4·R-2로 네 종류 알림을 만든 뒤 R-3 댓글 삭제·P-6 게시글 삭제 → 알림 4건·각 미읽음 수 유지, 삭제 대상 알림도 N-3 200, 삭제된 게시글 조회는 404 `POST_NOT_FOUND`. 승인 전에는 target ID 유지를 단언했고, 승인 후에는 목록·N-3의 `target:null`과 FOLLOW의 MEMBER target 유지, DB 대상 ID 보존을 단언한다 |
| `realEvents_isolatedPerRecipient` | 실제 팔로우 알림이 수신자별로 갈리고, 다른 회원의 N-3은 404·N-4는 남의 미읽음을 바꾸지 않음 |
| `markRead_pathIdFormat` | N-3 경로 ID `abc`·`1.5`·long 범위 밖은 400 `INVALID_INPUT`, `0`·`-1`은 404 `NOTIFICATION_NOT_FOUND`, 미읽음 불변 |
| `withdrawnActor_markReadMaskedAndLaterEventUnread` | 탈퇴 actor 알림의 N-3 응답도 가림·N-1/N-3 `private, no-store`·`Vary: Authorization`, N-4 뒤 새로 생긴 알림은 미읽음 |

## 4. 검증 실행

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B spotless:apply` → `./mvnw -B spotless:check test -Dtest=NotificationUnitTest` | BUILD SUCCESS. spotless 통과, 테스트 소스 전체 컴파일, `NotificationUnitTest` 6/6 PASS |
| `./mvnw -B test -Dtest=NotificationAcceptanceCrossCheckIntegrationTest,NotificationApiIntegrationTest,NotificationUnitTest` | **환경 실패로 중단.** 새 테스트 4건 모두 컨텍스트 로드 오류: Testcontainers MySQL이 떴으나 JDBC 접속 실패(`Communications link failure`, 402초 재시도 후 포기). 같은 시각 다른 세션의 Testcontainers MySQL·Redis가 함께 돌고 있었고 여유 메모리가 약 1.6GB까지 떨어졌다. 다른 세션에 영향을 주지 않도록 이 실행(이 worktree 경로의 JVM만)을 중지했고, 이 실행의 컨테이너는 ryuk가 정리했다. 다른 세션 컨테이너는 건드리지 않았다 |
| `git diff --check` | 출력 없음 |

- **새 통합 테스트 4건은 아직 한 번도 통과한 적이 없다.** 단언은 코드 경로(`GlobalExceptionHandler` 400 매핑, R-3/P-6/P-2 동작)를 읽고 맞췄지만 실행 증거는 없다. PR CI(Testcontainers, Skipped 0) 또는 자원 여유가 있는 격리 환경에서 실행해야 한다.
- 팀 테스트(`NotificationApiIntegrationTest` 27건 등)의 통과 증거는 dev CI 47261414072뿐이다(§1).
- 위 두 문장은 당시(로컬 실행 실패 시점) 기록이다. **이후 PR #51 head `0828a5c`의 GitHub Actions run [47281335568](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47281335568) / job 144867403263(`ci`)이 성공했다**: 전체 826 run·0 failure·0 error·1 skip(가격 실샘플 `RealSamplePriceAcceptanceIntegrationTest`), `NotificationAcceptanceCrossCheckIntegrationTest` 4/4·`NotificationApiIntegrationTest` 27/27 통과(실패·skip 0). 로컬에서는 여전히 실행하지 않았다.

## 5. 잔여 위험·배포 미검증

- (승인 전 기록) D15 미결(§2)로 Jira 완료 기준 2번은 충족되지 않는다. 승인 후 상태는 §6 마지막 항목을 본다. 이 검토는 Jira를 완료로 옮기지 않는다.
- FOLLOWING_POST 수신자는 잠금 없는 스냅샷이라 탈퇴 커밋 직전 팔로워가 한 건 받을 수 있다(로그인 불가라 노출 없음, `notification.md` §4).
- 언팔로우 후 재팔로우마다 FOLLOW 알림이 새로 생긴다(스팸 억제 없음, 가안).
- 알림 저장 실패는 원천 쓰기 500으로 이어진다(같은 트랜잭션 설계 트레이드오프).
- M-6 탈퇴 API가 없어 탈퇴 경계는 DB 상태 변경 대역으로만 검증됐다.
- 배포 환경(EC2·프록시·실제 DB 데이터량)에서의 N-1 실행 계획·응답, FE 종 아이콘 연동은 미검증이다.

## 6. 2026-12-04 요청자 결정 반영 (구현·검증)

근거(읽기 전용 조회, 2026-12-04): Jira SCRUM-49 본문 "2026-12-04 알림 처리 요청자 결정", Notion 15 "2026-12-04 D15 알림 처리 요청자 결정", 35 API v2 §6 같은 제목의 절. 세 항목은 **요청자가 승인한 작업 기준**이며 D15의 다른 항목(댓글·언급 병합, N-3 반복, 탈퇴 actor·수신자 처리)은 승인되지 않았다. 이 작업은 그 항목들을 바꾸지 않았다. 기준: origin/dev `f7af2b7`을 이 브랜치에 병합한 뒤 작업(충돌 없음).

| 결정 | 구현 | 검증(테스트) |
| --- | --- | --- |
| 삭제된 글·댓글 알림은 목록·미읽음에 유지, `target:null` | 목록·N-3 공통 SELECT에 `LEFT JOIN post/comment`(PK eq_ref)로 삭제 여부를 함께 읽어 FOLLOWING_POST는 글 삭제 시, COMMENT·MENTION은 그 글 삭제 시 `target:null`(2026-12-17 변경: 댓글만 삭제되면 글 target에 `commentId:null, commentDeleted:true`). N-2는 변경 없음. DB 대상 ID 보존 | `NotificationUnitTest.deletedTarget_nullTargetMatrix`, `NotificationApprovedPolicyIntegrationTest.deletedTargets_onlyAffectedNotificationsLoseTarget`·`listAndSingleReadAgree`, 갱신한 `realDeletes_keepNotificationsWithNullTarget`·`withdrawnActorAndDeletedTarget`, 실행 계획 `listPlan_usesIndex`(p·c PK eq_ref 추가 단언) |
| N-4는 서버가 요청 처리를 시작한 시각까지 | 이전에도 `created_at <= 처리 시각`으로 구현돼 있었다. 기준 시각을 DB 연결을 얻기 전에 잡도록 `markAllRead`의 트랜잭션을 없앴다(UPDATE 한 문장, 자동 커밋). 클라이언트 기준값 없음 | `NotificationUnitTest.markAllRead_usesServerReferenceTimeOnce`, 통합 `readAll_boundaryIsServerReferenceTimeInclusive`(T−1µs·T 읽음, T+1µs 미읽음), `readAll_concurrentCreation`, `readAll_ignoresClientSuppliedBoundary` |
| 보관 90일은 개발 기준, 운영은 D25와 별도 확인 | 기본 꺼짐 정리 작업. local·test 프로필에서 명시적으로 켤 때만 동작, prod에서 켜면 기동 실패. `created_at < now−90일` 묶음 삭제, `(created_at, id)` 인덱스 마이그레이션(인덱스만) | `NotificationRetentionGateTest`, `NotificationRetentionTest`, `NotificationRetentionIntegrationTest`(경계·묶음·동시 실행·장애·인덱스/계획) |

### 실행 결과

| 명령 | 결과 |
| --- | --- |
| `mvnw spotless:apply test-compile` | BUILD SUCCESS(전체 테스트 소스 컴파일) |
| `mvnw surefire:test -Dtest=NotificationUnitTest,NotificationRetentionTest,NotificationRetentionGateTest,NotificationStreamsTest,PriceReadApiGateTest` | 80 run, 0 fail, 0 skip |
| Testcontainers 통합 테스트(`NotificationApiIntegrationTest`, `NotificationAcceptanceCrossCheckIntegrationTest`, `NotificationApprovedPolicyIntegrationTest`, `NotificationRetentionIntegrationTest`) | **로컬 미실행.** 같은 시각 다른 세션의 Testcontainers MySQL·Redis가 실행 중이었고 호스트 여유 메모리가 약 2.3GB라 격리·여유를 확인할 수 없어 실행하지 않았다(§4의 이전 실패와 같은 조건). **PR CI에서 확인해야 한다**(당시 기록). → 이후 PR #51 head `0828a5c`의 CI run [47281335568](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47281335568) / job 144867403263에서 `NotificationApprovedPolicyIntegrationTest` 5·`NotificationRetentionIntegrationTest` 6·`NotificationAcceptanceCrossCheckIntegrationTest` 4·`NotificationApiIntegrationTest` 27 모두 통과(실패·skip 0). 전체 826 run, 0 failure, 0 error, 1 skip(가격 실샘플 테스트) |

### 미검증·잔여

- 작성 당시 새·갱신 통합 테스트는 한 번도 실행되지 않았고, 실행 계획(p·c eq_ref, 정리 후보 인덱스)과 N-4 동시성(미커밋 행 잠금 대기) 단언은 MySQL 8.4 동작을 근거로 작성했다. **이후 PR CI(run 47281335568, `0828a5c`, Testcontainers MySQL 8.4)에서 이 단언을 포함한 위 네 통합 테스트 클래스가 모두 통과했다.** 로컬 실행 증거는 여전히 없다.
- 실제 탈퇴 API(M-6, W13 미구현)·운영 환경·운영 데이터량에서의 정리 작업과 90일의 운영 적용은 검증하지 않았다(운영에서는 켤 수 없다).
- 정리 작업과 N-4가 같은 90일 초과 미읽음 행을 동시에 건드릴 때의 교착 가능성, N-4 잠금 이후 도착한 "T 이전 생성" 알림이 미읽음으로 남는 경계는 `docs/db/notification.md` §9·§10에 기록했다.
- Jira 완료 기준 2번("보관 기간과 삭제된 알림 대상 처리 확정")은 삭제 대상은 요청자 결정으로 반영됐으나, 보관 기간은 개발 기준만 정해졌고 운영 기간은 D25 확인 전이다. 이 작업은 Jira·Notion을 바꾸지 않았다.
