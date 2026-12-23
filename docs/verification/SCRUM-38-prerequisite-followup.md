# SCRUM-38 선행 인수 후속 (동시 병합 대조, 맞팔로우 동시 탈퇴)

> 2026-12-04 기록이다. 기준은 `origin/dev` `3fb6d15`(PR #45 SCRUM-23 병합. 그 앞이 #47 `7dbb310`, #46 `81e80d8`). Jira·Notion·GitHub는 읽기만 했다. push·PR·배포·티켓 상태 변경은 하지 않았다. [이전 검토](SCRUM-38-prerequisite-acceptance.md)(2026-12-03)의 후속이며 인수 판정이 아니다.

> 후속 결과 (2026-12-23 기준): §3의 "실제 탈퇴 M-6은 `dev`에 없다"와 §4·§5의 Jira 상태(SCRUM-36·SCRUM-23 진행 중, SCRUM-27 해야 할 일)는 2026-12-04 기록이다. 이후 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)가 구현됐고, 맞팔로우 동시 탈퇴는 합성 재현이 아니라 실제 서비스를 부르는 `MemberWithdrawalIntegrationTest.mutualWithdrawalRetriesWholeTransaction`이 다룬다. Jira에서 SCRUM-23·SCRUM-36은 2026-12-06, SCRUM-27은 2026-12-10에 완료됐다. 운영에서는 2026-12-17 QA에서 프로필 사진 업로드·교체·삭제가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 1-14). #46의 정리 재시도가 운영 R2에서 실제로 객체를 지우는지는 확인한 기록이 없다.

## 1. 닫힌 작업과 병합된 PR의 대조

`fix/SCRUM-38-acceptance-next`의 세 커밋을 만드는 동안 PR #46·#47이 `dev`에 병합됐고, 그 브랜치의 PR #48은 충돌해 닫혔다.

| 이전 커밋 | `dev`의 대응 | 이번 처리 |
| --- | --- | --- |
| `5c8403c` 프로필 이전 객체 삭제 기록·재시도(`V202612041000`) | #46이 **같은 버전·같은 테이블**을 구현했다(`ProfileImageCleanup.record`·`deleteNow`·`processDue`, [기록](SCRUM-36-profile-image-cleanup.md)). 저장소 미설정 시 기록 유지, 현재 이미지 보호, 롤백 시 기록 없음은 #46 테스트(`cleanupRespectsTransactionAndReference` 등)에 있다 | **가져오지 않았다.** 마이그레이션을 새로 만들지 않았다 |
| `5c8403c`의 `withdrawalSimulationUsesSameRecord` | #46 작업자는 회원 상태를 보지 않고 현재 키만 대조하므로, 키를 비운 탈퇴 회원도 같은 경로로 처리된다. 실제 M-6이 `record`를 부르는지는 테스트로 대신할 수 없다 | 가져오지 않았다(실제 M-6 검증 몫) |
| `de2549d` 맞팔로우 동시 탈퇴 교착 합성 재현 | 없다. #47 [SCRUM-37 §7.3·§7.5](SCRUM-37-follow-acceptance.md)는 이 교착을 "추론, 미재현"으로 적고 SCRUM-27로 넘겼다 | **가져왔다**(§2) |
| `fa8af9e` 문서 | 이미지 부분은 #46 기록과 겹치고 기준이 낡았다 | 이 문서로 다시 썼다. 다른 문서의 오래된 "재시도 없음" 문장에는 #46 기록 링크만 덧붙였다 |

## 2. 맞팔로우 동시 탈퇴 (합성)

`FollowApiIntegrationTest.mutualWithdrawal_deadlocksAndCompletesWithRetry`: 테스트가 직접 만든 두 트랜잭션이 [follow.md](../db/follow.md) §7.4 순서(자기 회원 행 `FOR UPDATE` → 상태 변경 → `follower_id` DELETE → `following_id` DELETE)를 따르고, 둘 다 첫 DELETE를 마친 뒤 두 번째를 시작하도록 순서를 강제한다. 각자 상대가 잡은 관계 행을 기다려 MySQL 교착(1213)이 나고, `DeadlockRetryTransaction`으로 감싸면 희생된 쪽이 한 번 더 실행돼 두 회원 모두 `WITHDRAWN`, `follow` 0행으로 끝난다. follow.md §7.4 6번에 규칙으로 적었다.

**실제 M-6의 검증이 아니다.** 알 수 있는 것은 §7.4 규칙만으로는 교착이 가능하고 재시도로 끝낼 수 있다는 것까지다. 실제 서비스가 재시도로 감싸는지, 좋아요·이미지·세션 정리가 같은 트랜잭션에 더해졌을 때의 잠금 경합, 재시도 소진 시 응답, 운영 발생 빈도는 모른다.

## 3. 사실 구분

| 범위 | 상태 |
| --- | --- |
| 실제 탈퇴 M-6 | `dev` `3fb6d15`에 없다(`src/main/java`에 `WithdrawalService`·`me/withdraw`·`.withdraw(` 호출 없음). Jira SCRUM-27 **해야 할 일** |
| 공동 인수 한계 | SCRUM-37은 요청자 승인 범위(구현 + 탈퇴 상태 **모의**)로 완료됐다. 모의·합성 테스트는 테스트가 만든 상태·트랜잭션이며, 실제 탈퇴 후 관계 정리·차단·동시 탈퇴는 SCRUM-27 완료 조건에 있다 |
| 실제 R2 | 이전 배포 검증(PR #38 포함 `632a69d`)은 #46 **이전** 버전이다. #46의 삭제 기록·재시도가 배포됐는지, 실제 R2에서 실패 뒤 재시도가 지우는지는 확인되지 않았다. 이번 작업도 R2를 호출하지 않았다 |
| 기존 고아 | #46 이전에 삭제 실패로 남은 객체는 키 기록이 없어 작업자가 처리하지 않는다. 버킷 목록과 `member.profile_image_key` 대조는 실제 R2 접근이 필요한 별도 작업이다. 커밋되지 않은 새 업로드의 고아도 #46 범위 밖이다 |

## 4. 선행 완료 조건 (2026-12-04 읽기 조회)

| 티켓 | Jira | 판단 근거 |
| --- | --- | --- |
| SCRUM-37 (W23) | **완료** | 승인 범위의 근거(#18, #47 병합·CI). 실제 M-6 연동은 SCRUM-27로 넘어갔다 |
| SCRUM-36 (W22) | 진행 중 | 완료 선행 W08(SCRUM-22)·W15(SCRUM-29)·W19(SCRUM-33)·W23(SCRUM-37) 모두 **완료**. 이미지 정리 차이는 #46 병합·CI로 코드상 해소. 남은 것: #46의 배포 반영과 실제 통합 확인. Jira 본문은 "실제 M-6 연동 미구현"도 진행 중 이유로 적는다 |
| SCRUM-23 (W09, FE) | 진행 중 | W07(SCRUM-21) 완료. BE 쪽 Redis 장애 응답 경계는 #45로 `dev`에 병합됐다([기록](SCRUM-23-redis-outage.md)). 완료 기준(다중 탭·만료 재전송·503·타임아웃·로그아웃 동기화)의 FE 인수는 이 BE 작업으로 판정할 수 없다 |

Notion "SCRUM-38 선행 인증·프로필·팔로우 인수 확인 요청"은 진행 중이고 `done_when`(세 선행의 인수 근거·상태 확인)은 체크되지 않았다. 이 문서로 충족됐다고 판정하지 않는다.

## 5. 순환 의존의 실제 해법

- SCRUM-27의 실제 완료 선행에는 W23(SCRUM-37)이 있고, SCRUM-37은 실제 M-6 통합 검증을 기다렸다. 요청자 승인(2026-12-04)으로 그 검증을 SCRUM-27 완료 조건으로 옮겼고, Jira SCRUM-27 본문에 추가 완료 기준(실제 탈퇴 호출 후 양방향 관계 정리·조회/차단, 트랜잭션·잠금, 맞팔로우 동시 탈퇴 통합 검증)이 적혀 있다. SCRUM-37이 완료돼 SCRUM-27의 W23 선행이 풀렸으므로 **순환은 더 없다.**
- SCRUM-36의 Jira 완료 선행에는 W13(SCRUM-27)이 없지만 본문은 M-6 연동 미검증을 진행 중 이유로 든다. SCRUM-27 본문은 "기존 재인증·세션·이미지·관계 정리 완료 기준도 그대로 유지"라고 적어 이미지 연동도 SCRUM-27이 검증한다. 따라서 SCRUM-36이 M-6를 기다릴 근거는 Jira 선행 정의에 없다. 이를 SCRUM-36 완료 판단에 어떻게 반영할지는 담당자 몫이다.
- 실제 M-6 구현 때 이 합성 테스트를 실제 서비스 호출로 바꾸면 SCRUM-27의 동시 탈퇴 근거가 된다.

## 6. 로컬 검증

Windows 로컬, 이 작업이 만든 일회용 Testcontainers(MySQL·Redis)만 썼다. 기존 서버·DB, KAMIS·OAuth, 실제 R2는 호출하지 않았다. 빈 메모리 약 1.2GB.

| 검증 | 결과 |
| --- | --- |
| `./mvnw spotless:check test -Dtest=FollowApiIntegrationTest` (기준 `7dbb310` + 이 테스트) | 27 run, 0 fail, 0 error, 0 skip. `deadlock, retrying in a new transaction: operation=withdrawal-simulation, attempt=1/3` 로그 확인 |
| 같은 사례만 2회 더 실행 | 각 1 run, 0 fail, 0 error, 0 skip |
| `3fb6d15`로 리베이스 뒤 같은 명령 | 27 run, 0 fail, 0 error, 0 skip. 같은 재시도 로그 1회 |
| `git grep -nE 'WithdrawalService\|me/withdraw\|\.withdraw\(' -- src/main/java` (`3fb6d15`) | 일치 없음 |

- 전체 `./mvnw verify`는 실행하지 않았고, push하지 않아 CI도 돌지 않았다.
