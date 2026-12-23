# SCRUM-37 팔로우 API 인수 검토 (M-10~M-13)

> 독립 검토 기록이다. 처음 커밋(`7ae1dc8`·`d03c71e`)은 테스트·문서만 추가했다. CI에서 F1이 확인되어(§4·§6) 후속 커밋에서 `FollowService`의 쓰기 두 메서드만 교착 재시도로 감쌌고, 수정 커밋 `294b557`의 CI가 통과했다(§6). 컨트롤러·저장소·DTO·기존 팀 테스트의 단언은 바꾸지 않았다(단위 테스트 생성자 배선만 바뀜). 정책은 확정하지 않으며 수정은 마스터 검토 대상이다.

- 기준 커밋: `692ee81`(origin/dev 최신). 팔로우 구현은 PR #7(스키마)·#10(API)로 dev에 병합됐다.
- 근거(읽기 전용 조회, 2026-12-02): Jira SCRUM-37 완료 기준, Notion 35 API 명세 v2 §0·§2, 15 설계 착수 전 결정 사항(D14·D32), 15-1 설계 결정 검토표, `docs/db/follow.md`.
- 범위 밖: Docker 실행, 기존 DB·서버, Jira/Notion 쓰기, push·PR.

> 후속 결과 (2026-12-23 기준): §7.3·§7.5의 "M-6은 dev에 없다", "실제 탈퇴 연동은 미검증", Jira SCRUM-27 "해야 할 일"은 2026-12-04 기록이다. 이후 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)가 자기 회원 행 `FOR UPDATE` 뒤 양방향 팔로우를 지우고 전체 트랜잭션을 `DeadlockRetryTransaction`으로 재시도하며, 맞팔로우 동시 탈퇴는 실제 서비스를 부르는 `MemberWithdrawalIntegrationTest.mutualWithdrawalRetriesWholeTransaction`이 다룬다. SCRUM-27은 2026-12-10에 Jira 완료됐다. 운영 QA(2026-12-17~18)에서는 팔로우·언팔로우와 목록(6-27), 탈퇴 뒤 상대의 팔로워·팔로잉 수와 목록 정리(10-7)가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)). 이 테스트의 CI 결과는 이 문서에서 확인하지 않았다.

## 1. 완료 기준 대조

| Jira 완료 기준 | 구현 | 근거 | 판정 |
| --- | --- | --- | --- |
| 자기 팔로우·중복·탈퇴 차단, 팔로우/해제, 안정적 커서, 권한별 플래그 | 자기 팔로우 400 `CANNOT_FOLLOW_SELF`(+ DB CHECK), 중복 409 `ALREADY_FOLLOWING`(유일 키), 탈퇴 대상 404·탈퇴 요청자 401, 회원 행 ID 오름차순 `FOR SHARE`, `(created_at, id)` 키셋 커서, 게스트 플래그 false | 팀 `FollowApiIntegrationTest` 26건·`FollowSchemaTest` 12건: dev 최신 CI [`46790284196`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46790284196) 352 run, 0 fail, 0 skip. 이번 검토의 새 테스트(§3) | **충족**(F1 수정 포함, 수정 CI [`46793743115`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46793743115) 통과) |
| 팔로잉 탭의 페이지 방식 확정 | M-10은 M-11과 같은 커서(API v2 "팔로잉 탭 적용 가안") | 15 D14 상태 **세부 조건 미정**(페이지 편집 2026-12-02 01:45 기준). 15-1에 "팔로워와 같은 커서" 권장안이 있으나 확정 기록 없음. 코드 주석·follow.md §7.5도 "확정 아님" | **미충족**: 팀 결정 필요. 이 검토가 확정하지 않는다 |
| 실제 완료 선행 충족, 인수 조건·관련 PR 병합·CI 통과 | 완료 선행 W04(SCRUM-18)·W06(SCRUM-20)·W08(SCRUM-22) 모두 Jira **완료**. PR #10 체크 `ci` SUCCESS([`46435546678`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46435546678)) 후 dev 병합 | `gh pr view 10`, Jira 링크 | **부분**: dev 병합·CI는 확인. origin/main에는 아직 없음(main 반영이 기준인지는 팀 판단). 위 D14 기준이 남아 있음 |

참고: Relates 링크인 W13 탈퇴(SCRUM-27)는 **해야 할 일**이다. 완료 선행 목록에는 없지만, 탈퇴와의 경계는 실제 M-6이 아니라 follow.md §7.4 규칙을 흉내 낸 테스트 트랜잭션으로만 검증됐다. W13 구현 시 §7.4(자기 회원 행 먼저 `FOR UPDATE`, 양방향 DELETE 두 문장) 준수를 다시 확인해야 한다.

## 2. 잠정·미결 정책과 구현 동작

| 항목 | 팀 문서 상태 | 현재 구현 |
| --- | --- | --- |
| D14 팔로잉 탭 방식 | 세부 조건 미정, API v2 가안 | 커서(팔로워와 동일). 번호 방식으로 정해지면 같은 인덱스로 `LIMIT/OFFSET`만 바꾸면 됨(follow.md §3) |
| 자기 해제(M-13 자기 자신) | 명세 없음 | 404 `NOT_FOLLOWING` |
| 오류 우선순위 | 명세 없음 | 자기 400 → 요청자 비활성 401 → 대상 404 → 409/404. 목록: size 400 → 커서 400 → 대상 404 |
| `Location`이 가리키는 관계 단건 GET | 명세에 경로 없음 | 미구현(404 `RESOURCE_NOT_FOUND`) |
| 재팔로우 시 FOLLOW 알림 | D15 세부 조건 미정 | 새 관계이므로 새 알림(가안, 알림 테스트가 고정) |
| 탈퇴 회원 잔존 관계 집계 | D32 확정(같은 기준) | M-12·M-7·M-11 모두 활성 상대만 셈. 새 테스트로 세 값 일치 확인(§3) |

## 3. 추가한 테스트

| 파일 | 종류 | 내용 | 결과(로컬 / CI) |
| --- | --- | --- | --- |
| `member/service/FollowServiceAcceptanceTest` 13건 | 단위(Mockito, Docker 불필요) | 자기 팔로우·해제는 DB 접근 전 거부, 잠금 ID 오름차순(양방향), 요청자 비활성 401 우선, 대상 없음/탈퇴 404에서 쓰기·알림 없음, 중복 409에서 알림 없음, 성공 시 KST 마이크로초 시각·같은 관계 ID로 알림, 게스트 플래그 강제 false, `isMe` 계산, 잘못된 커서는 대상 조회 전 400, `nextCursor` 마이크로초 왕복 | 로컬 **PASS 13/13** / CI `46792159547`·`46793743115` 모두 PASS |
| `member/FollowAcceptanceCrossCheckIntegrationTest` 6건 | Testcontainers | 페이지 사이 경계 관계 해제·경계 회원 탈퇴 뒤 누락·중복 없음, 재팔로우한 회원이 다음 페이지에 반복되지 않음, 자기 목록 플래그, M-12/M-13 직후 플래그 즉시 변경, D32 세 값 일치 | 로컬 **미실행**(Docker 없음, `disabledWithoutDocker`로 SKIPPED) / CI `46792159547`·`46793743115` 모두 **PASS 6/6** |
| `member/FollowUnfollowRefollowRaceIntegrationTest` 1건 | Testcontainers, 비결정적 | 같은 회원의 해제 1 + 재팔로우 3 동시 HTTP ×15라운드: 201/204/409/404 이외(500) 없음, 행 수·FOLLOW 알림 수가 결과와 일치. 수정 후에도 단언을 약하게 하지 않고 회귀 테스트로 유지 | 로컬 **미실행**(Docker 없음) / CI `46792159547`(수정 전) **FAIL**, CI `46793743115`(수정 후) **PASS 1/1**(§6) |
| `member/service/FollowServiceDeadlockRetryTest` 12건 | 단위(Mockito, Docker 불필요) | INSERT 교착 → 롤백 → 새 트랜잭션에서 잠금(오름차순)부터 재시도 후 알림 1회·커밋 1회, 알림을 쓴 뒤 교착이면 시도 전체 롤백 후 새 관계 ID로 알림, 교착 뒤 중복 409·대상 탈퇴 404(커밋·알림 없음), 해제 교착 뒤 204/404, 팔로우·해제 3회 소진 시 교착 예외·커밋 0, 1205·커밋 실패·바깥 트랜잭션은 재시도 없음, 자기 요청은 트랜잭션을 열지 않음 | 로컬 **PASS 12/12** / CI `46793743115` PASS |
| `member/FollowDeadlockRetryIntegrationTest` 4건 | Testcontainers(결정적, 합성 1213) | 관계·FOLLOW 알림 INSERT 뒤 교착 → 둘 다 롤백, 재시도 201·관계 1행·알림 1건(커밋된 관계 ID 참조). 매번 교착 → 500·관계 0·알림 0. 해제 DELETE 뒤 교착 → 재시도 204. 매번 교착 → 500·관계 유지 | 로컬 **미실행**(Docker 없음) / CI `46793743115` **PASS 4/4** |

## 4. 발견 사항

| # | 분류 | 내용 | 처리 |
| --- | --- | --- | --- |
| F1 | **결함(CI 확인, 수정함)** | SCRUM-64에서 같은 회원의 좋아요 취소·재좋아요 경합이 InnoDB 교착(1213)으로 500을 냈고 `DeadlockRetryTransaction`으로 고쳤다(SCRUM-64 보고서 §6). `FollowService.follow/unfollow`는 같은 구조(회원 `FOR SHARE` → 유일 키 관계 INSERT/DELETE)인데 `@Transactional` 단일 시도라 재시도가 없다. 같은 경합에서 500 `INTERNAL_ERROR`가 날 가능성이 높다 | CI `46792159547`에서 확인(§6). `follow/unfollow`를 `DeadlockRetryTransaction`(1213만, 최대 3회, 새 트랜잭션)으로 감쌌다. 수정 CI `46793743115`에서 경합 탐침·재시도 통합 테스트 통과(§6). 한계는 §6 |
| F2 | 관찰 | follow.md §7.2의 "첫 페이지 이후에 생긴 관계는 커서 앞"은 `created_at` 순서 ≈ 커밋 순서를 전제한다. 시각은 INSERT 직전에 정해지므로, 커서 발급과 동시에 커밋되는 관계는 커서 뒤(이후 페이지)에 나타날 수 있다. 기존 항목의 누락·중복은 아니며 영향은 작다 | 문서 표현 조정 여부만 팀 판단 |
| F3 | 미충족 기준 | D14 미확정(§1) | 팀 결정 |

## 5. 검증 실행

| 명령 | 결과 |
| --- | --- |
| (첫 커밋) `./mvnw -B spotless:apply` 후 `./mvnw -B verify` | BUILD SUCCESS. Tests run 372, Failures 0, Errors 0, **Skipped 257**(Testcontainers 전부, Docker 없음) |
| (수정 후) `./mvnw -B spotless:apply` 후 `./mvnw -B verify` | BUILD SUCCESS. Tests run 388, Failures 0, Errors 0, **Skipped 261**(Testcontainers 전부, Docker 없음). spotless:check 통과 |
| (수정 후) `./mvnw -B test -Dtest=FollowServiceDeadlockRetryTest,FollowServiceAcceptanceTest,FollowDeadlockRetryIntegrationTest,FollowUnfollowRefollowRaceIntegrationTest,DeadlockRetryTransactionTest,PostLikeServiceDeadlockRetryTest` | 44 run, 0 fail, 5 skipped(Testcontainers 5건) |
| `python scripts/hooks/test_hooks.py` | 15 OK |
| `git diff --check` | 출력 없음 |

- 로컬 Testcontainers 테스트는 **하나도 실행되지 않았다**(Docker 없음). 위 표의 Skipped는 전부 로컬 미실행이며, Testcontainers 검증은 CI(§6)에서만 이뤄졌다. 수정 커밋 `294b557` 기준 CI `46793743115`에서 Skipped 0으로 모두 실행·통과했다.

## 6. CI 근거와 한계

CI [`46792159547`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46792159547)(head `d03c71e`, 수정 전): Tests run 372, Failures 1, Errors 0, Skipped 0.

- 실패: `FollowUnfollowRefollowRaceIntegrationTest.unfollowAndRefollowSameMember_noServerErrorAndRowsMatchOutcomes` — 15라운드 중 2·8라운드에서 M-12 응답 500 `INTERNAL_ERROR` 3건.
- 같은 시간대 서버 로그(필터해 확인, 인증 값·HTTP 덤프는 옮기지 않음): `GlobalExceptionHandler` "unhandled exception" 3건, 각각 `CannotAcquireLockException` ← `MySQLTransactionRollbackException: Deadlock found when trying to get lock`, SQL `INSERT INTO follow`, 위치 `FollowService.follow`(INSERT 줄). 잠금 대기 초과(1205)·DELETE 쪽 교착은 이 실행에서 보이지 않았다. 500 수와 교착 로그 수가 같아 실패와 교착을 연결했다.
- 해석: 회원 행 `FOR SHARE`는 공유 잠금이라 같은 관계의 쓰기를 직렬화하지 않는다. DELETE가 관계 행을 잡은 동안 INSERT 여러 건이 중복 검사 잠금을 기다리다 함께 삽입 의도 잠금을 요청하면 교착이 날 수 있다(SCRUM-64 `post_like`와 같은 구조). InnoDB 내부 잠금 기록(`SHOW ENGINE INNODB STATUS`)은 보지 않았으므로 경로는 관찰에 대한 해석이다.
- 같은 실행에서 통과: 이번 검토의 새 테스트 `FollowAcceptanceCrossCheckIntegrationTest` 6/6, `FollowServiceAcceptanceTest` 13/13. 팀 `FollowApiIntegrationTest` 26/26, `FollowSchemaTest` 12/12, `ProfileApiIntegrationTest` 24/24도 통과.
CI [`46793743115`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46793743115)(head `294b557`, 수정 후, 결론 success): Tests run 388, Failures 0, Errors 0, Skipped 0.

- 팔로우 관련: `FollowUnfollowRefollowRaceIntegrationTest` 1/1, `FollowDeadlockRetryIntegrationTest`(롤백·재시도) 4/4, `FollowAcceptanceCrossCheckIntegrationTest` 6/6 통과.
- 로컬과의 구분: 이 Testcontainers 결과는 CI에서만 얻었다. 로컬에서는 Docker 없이 단위 테스트만 실행했다(§5).
- CI 원본 로그·인증 값·쿠키는 이 문서에 옮기지 않았다.

한계:

- CI 한 번의 실패로 교착을 관찰했고, 수정 후 CI 한 번 통과는 비결정적 탐침이 이번 실행에서 500을 내지 않았다는 뜻일 뿐 모든 경합이 없다는 증명이 아니다.
- 재시도는 1213만 대상, 최대 3회로 제한된다. 3회를 모두 교착으로 소진하면 여전히 500이다.
- 잠금 대기 초과(1205)는 재시도하지 않으며 발생 시 500이 될 수 있다(이번 두 CI 실행에서는 관찰되지 않음).
- D14(팔로잉 탭 방식)는 여전히 **미결**이고 이 수정·CI와 무관하다.

## 7. 2026-12-04 재점검 (dev `0debaff`)

> 위 §1~§6은 2026-12-02 기록이며 고치지 않았다. 이 절은 최신 dev 기준의 재점검이다. Jira·Notion·GitHub는 읽기만 했고, 컨테이너 테스트는 로컬에서 실행하지 않았다(병렬 세션·낮은 메모리). Jira 상태 변경과 인수 승인은 담당자와 팀의 몫이다. 같은 날 이후 요청자가 승인한 인수 순서는 §7.5에 따로 적었고, §7.1~§7.4의 판정 기록은 고치지 않고 승인 반영 위치만 덧붙였다.

### 7.1 근거 구분

| 종류 | 기준·버전 | 내용 |
| --- | --- | --- |
| 현 코드 | `origin/dev` = `0debaff`(2026-12-04 10:24 KST) | `FollowController`·`FollowService`·`FollowJdbcRepository`·`FollowResponses`·`DeadlockRetryTransaction`은 PR #18(`829bb89`, 병합 `3cdc78b`) 이후 바뀌지 않았다. `global/response`의 커서 처리만 `4ed1ac2`(SCRUM-85, 커서 시각 오버플로 400)로 바뀌었다 |
| 로컬 단위 실행(이번) | `0debaff`, Docker 미사용 | `FollowServiceAcceptanceTest` 13, `FollowServiceDeadlockRetryTest` 12, `DeadlockRetryTransactionTest` 9, `PaginationTest` 7 = **41 run, 0 fail, 0 skip** |
| CI(기존, 이번에 로그 확인) | dev `0debaff` 실행 [`47243276834`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47243276834) success | 전체 718 run, 0 fail, 0 error, skip 1(가격 실데이터 인수 `RealSamplePriceAcceptanceIntegrationTest`, 팔로우와 무관). 팔로우: `FollowApiIntegrationTest` 26, `FollowAcceptanceCrossCheckIntegrationTest` 6, `FollowDeadlockRetryIntegrationTest` 4, `FollowUnfollowRefollowRaceIntegrationTest` 1, `FollowSchemaTest` 12 모두 skip 0 통과 |
| CI(기존, 재실행 안 함) | PR #18 `829bb89` [`46794569302`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46794569302), 병합 후 dev `3cdc78b` [`46795111005`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46795111005) | 둘 다 success(`gh run view`로 결론·head만 확인) |
| 명세·결정 | Notion API v2(2026-12-03 19:41 UTC 편집본), D14(2026-12-02 07:13 UTC 편집본) | §0 "알림·팔로워·팔로잉 목록은 커서(D14 결정)". D14 상태 **결정완료(변경 가능)**, 2026-12-02 고경민 승인: M-10·M-11 커서, M-8·M-9 페이지 번호 |

### 7.2 완료 기준 재판정

| Jira 완료 기준 | 판정 | 근거 |
| --- | --- | --- |
| 자기 팔로우·중복 차단 | **충족**(코드·CI) | `FollowService.follow` 자기 400 `CANNOT_FOLLOW_SELF`(DB 접근 전) + `ck_follow_not_self`, 중복 유일 키 → 409 `ALREADY_FOLLOWING`. 단위 `follow_self_*`·`follow_duplicate_*`(로컬), 통합 `follow_errors`·`concurrentFollow_onlyOneSucceeds`(CI) |
| 탈퇴 차단 | **데이터 상태 모의 범위에서 충족**, 실제 M-6 연동은 **미검증** | `member.status = WITHDRAWN`을 직접 만들거나 follow.md §7.4를 흉내 낸 트랜잭션: 대상 404·요청자 401·목록 제외(`withdrawalFirst_*`, `followFirst_withdrawalDeletesNewRelation`, `withdrawalRollback_keepsRelations`, `followingsCursor_boundaryMemberWithdrawsBetweenPages`, CI). 실제 탈퇴 서비스 호출이 아니다(§7.3). 인수 범위는 요청자 승인으로 이 모의 검증까지이며, 실제 M-6 연동 검증은 SCRUM-27 완료 조건으로 넘겼다(§7.5) |
| 팔로우·해제 | **충족**(코드·CI) | `follow_created`·`unfollow`·`unfollow_missingTarget`, 교착 재시도 단위 12·통합 4, 경합 탐침 1(CI). 재시도 소진·1205는 여전히 500 가능(§6 한계 유지) |
| 안정적 커서 | **충족**(코드·CI) | `(created_at, id)` 키셋, 목록 종류·대상 묶인 커서, 같은 시각 경계·경계 관계 해제·경계 회원 탈퇴·재팔로우 반복 없음(CI), 커서 왕복·잘못된 커서 DB 접근 전 400(로컬 단위) |
| 권한별 플래그 | **충족**(코드·CI) | 게스트 `isFollowing`·`isMe` 강제 false, 회원·본인 목록 플래그, 팔로우·해제 직후 즉시 변경(`list_guestFlagsAlwaysFalse`·`list_memberFlags` 로컬, `followers_*Flags`·`ownLists_viewerFlags`·`viewerFlag_flipsImmediately…` CI) |
| 팔로잉 탭 페이지 방식 확정 | **충족**(결정·코드 일치) | D14 결정완료(변경 가능). 코드 M-10 = M-11 커서. §1의 "미충족"은 2026-12-02 결정 전 기록이다. 마이그레이션 `V202612010935`의 "미확정" 주석은 Flyway 체크섬 때문에 그대로다 |
| 실제 완료 선행·PR 병합·CI | **선행·PR·CI 충족**, 인수 승인은 담당자 몫 | 완료 선행 W04(SCRUM-18)·W06(SCRUM-20)·W08(SCRUM-22) 모두 Jira 완료. PR #18 병합, dev CI 통과. `origin/main`에는 아직 없다(main 반영이 기준인지는 팀 판단) |

### 7.3 실제 탈퇴(M-6)와 순환

- 최신 dev `0debaff`에도 **M-6은 없다.** `git grep -nE '\.withdraw\(|\.unlink\(' -- src/main/java` 일치 없음(`Member.withdraw`·`SocialAccount.unlink`는 정의만 있음), `withdrawal|me/withdraw|WithdrawalService` 일치 없음. 원격 브랜치 전체(`origin/*`)의 `src/main/java`에서도 `me/withdrawal|\.withdraw\(|WithdrawalService` 일치 없음. 제목·브랜치에 SCRUM-27·withdraw·탈퇴가 든 PR 없음(최근 100건, 전체 상태). 열린 PR은 #46(SCRUM-36 이미지 정리), #45(SCRUM-23 Redis)뿐이다. Jira SCRUM-27은 **해야 할 일**.
- **모의와 실제의 차이.** 지금의 검증은 회원 상태 값을 바꾸거나 §7.4 규칙(자기 회원 행 `FOR UPDATE` → 양방향 DELETE 두 문장)을 테스트가 직접 실행한 것이다. 실제 M-6이 그 규칙을 지키는지, 같은 트랜잭션에서 좋아요·이미지·세션 정리 기록과 함께 커밋되는지, 맞팔로우한 두 회원이 동시에 탈퇴할 때 교착이 나는지(SCRUM-38 검토 §3.3의 추론, 미재현)는 **검증되지 않았다.** 상태만 바뀐 회원의 `follow` 행은 남아 조회에서만 빠진다.
- **순환.** SCRUM-37의 완료 선행에는 SCRUM-27이 없고 Relates 링크만 있다. 반면 SCRUM-27 본문의 "실제 연결·완료 선행"에는 W23(SCRUM-37)이 있다. SCRUM-37을 닫기 전에 실제 M-6 통합 검증을 요구하면 두 티켓이 서로를 기다린다. Jira SCRUM-37 본문(2026-12-02)도 "실제 탈퇴와의 통합 검증은 남아 있다"고 적고 진행 중을 유지한다. 실제 탈퇴 통합 검증을 SCRUM-27의 인수 조건으로 넘길지는 **팀 합의 사항이며 이 검토가 정하지 않는다.**(재점검 작성 당시 기록) → 이후 요청자가 SCRUM-27 완료 조건으로 넘기도록 승인했다(§7.5). 이 검토가 정한 것이 아니며, 실제 M-6 연동이 검증된 것도 아니다.

### 7.4 결함·변경

- 이번 재점검에서 독립적으로 고칠 수 있는 코드 결함은 찾지 못했다. 코드와 테스트는 바꾸지 않았고 이 절만 추가했다.
- §4 F2(동시 커밋 관계가 커서 뒤에 나타날 수 있다는 follow.md §7.2 표현)는 그대로 남아 있다. 문서 표현 조정 여부는 팀 판단이다.

### 7.5 인수 순서 승인 반영 (2026-12-04)

> 이 절은 §7.3의 순환에 대한 요청자 결정을 기록한다. 이 검토가 정한 것이 아니며, 팀 전체 합의로 적지 않는다. 승인 기록 위치: Jira SCRUM-27·SCRUM-37, Notion SCRUM-38 선행 요청(요청자 승인으로 기록됨, 이 문서 작업에서는 다시 조회·수정하지 않았다).

- **SCRUM-37 인수 범위.** 요청자는 2026-12-04 SCRUM-37의 인수 범위를 현재 팔로우 구현(§7.2의 코드·CI 근거)과 탈퇴 상태 **모의** 검증까지로 승인했다.
- **SCRUM-27로 넘긴 항목.** 실제 M-6 탈퇴 서비스에서의 다음 검증은 SCRUM-27 완료 조건으로 명시해 수행하도록 승인됐다.
  - 양방향 팔로우 관계 정리(follow.md §7.4: 자기 회원 행 `FOR UPDATE` → 양방향 DELETE 두 문장)
  - 탈퇴 회원의 조회 제외·팔로우 차단이 실제 탈퇴 경로에서도 유지되는지
  - 트랜잭션·잠금(좋아요·이미지·세션 정리와 같은 트랜잭션 커밋 여부 포함)
  - 맞팔로우한 두 회원의 동시 탈퇴 통합 검증(SCRUM-38 검토 §3.3의 교착 추론, 미재현)
- **순환 처리.** 이 승인으로 SCRUM-37 인수는 실제 M-6 통합 검증을 기다리지 않는다. 대신 그 검증 책임은 SCRUM-27에 있다.
- **현재 상태는 그대로다.** 실제 M-6은 dev `0debaff`에 없고(§7.3), 실제 탈퇴와 팔로우의 연동은 **여전히 미검증**이다. 이번 반영은 문서만 바꿨고 코드·테스트를 실행하거나 바꾸지 않았다. Jira 상태 전환은 담당자 몫이다.
