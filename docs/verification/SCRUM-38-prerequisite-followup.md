# SCRUM-38 선행 인수 BE 후속 (프로필 이미지 삭제 기록·재시도, 탈퇴 팔로우 대조)

> 2026-12-04 작업 기록이다. 기준은 `origin/dev` `0debaff`(PR #44 병합, CI [47243276834](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47243276834) 성공), 브랜치 `fix/SCRUM-38-acceptance-next`. Jira·Notion·GitHub는 읽기만 했다. push·PR·배포·티켓 상태 변경은 하지 않았고, 이 브랜치의 CI는 돌지 않았다. [이전 검토](SCRUM-38-prerequisite-acceptance.md)(2026-12-03)의 후속이다. 작업 worktree에는 `AGENTS.md`·`CLAUDE.md`가 없어 `README.md`의 저장소 규칙을 따랐다.

## 1. 대조 결과

| 항목 | 확인한 상태 | 이번 작업 |
| --- | --- | --- |
| R2 배포(503) | PR #38·#42와 Notion 요청 기록상 해결 | 다시 구현·확인하지 않음 |
| D13(bio)·D14(팔로우 커서) | 결정완료, 코드 일치([이전 검토](SCRUM-38-prerequisite-acceptance.md) §4) | 다시 구현하지 않음 |
| 교체·삭제 뒤 이전 프로필 객체 삭제 실패 | 경고 로그만 남고 기록·재시도 없음. API v2 §2와 불일치(SCRUM-36 검토 F4). SCRUM-32는 Jira 완료지만 이 차이는 `dev`에 남아 있었다 | **구현**(§2) |
| 탈퇴 회원 행의 이미지 키·URL(F5), 기존 `follow`·`post_like` 행, 세션·소셜 연결 | M-6(W13, SCRUM-27, 해야 할 일) 미구현이라 남는다. 조회에서는 가려지거나 제외된다 | M-6 범위. 구현하지 않음 |
| 탈퇴 회원 팔로우 처리(현재 기능) | M-12·M-13 대상 404·요청자 401, M-10·M-11·통계·팔로워 알림 대상에서 비활성 제외, 작성자 가림. 확인한 범위에서 새 결함 없음 | 코드 변경 없음 |
| 맞팔로우 동시 탈퇴 교착(이전 검토 §3.3의 미재현 추론) | 아직 M-6이 없다 | **합성 재현**(§4) |

Jira(읽기): SCRUM-23·36·37은 진행 중. SCRUM-36의 완료 선행에 남은 것은 SCRUM-37(W23), SCRUM-37의 남은 항목은 실제 탈퇴 통합 검증이다. SCRUM-23 후속으로 보이는 Draft PR #45가 열려 있고, 이 브랜치와 겹치는 파일은 `application.yml`(다른 설정 블록으로 예상, 병합은 해 보지 않음)이며 마이그레이션은 없다.

## 2. 프로필 이미지 삭제 기록·재시도

동작은 [profile.md](../db/profile.md) §6에 적었다. 요약:

| 명세·결정 | 구현 |
| --- | --- |
| API v2 §2 "DB 연결 해제와 파일 정리 작업 기록을 함께 커밋" | M-3·M-4 트랜잭션에서 `profile_image_cleanup` INSERT(`V202612041000`). 기록 실패면 해제도 롤백 |
| API v2 §2 "R2 삭제를 재시도" | 커밋 뒤 즉시 1회, 남으면 1분 주기 작업자가 지수 백오프(최대 6시간)로 계속 재시도 |
| D11 "DB 결과가 불명확하면 참조 중일 수 있는 객체는 삭제하지 않고 재조정" | 해제가 커밋됐을 때만 기록이 존재한다. 삭제 직전에 현재 이미지인지 다시 확인 |
| 응답 계약 | 변화 없음. 저장소 삭제 실패·미설정은 M-3 200, M-4 204 그대로 |

- 새 의존성·필수 환경 변수·수동 절차는 없다. 마이그레이션은 기동 시 Flyway가 적용한다. 설정 `app.image.cleanup.enabled`(기본 true)·`interval`(기본 1분).
- 게시글 이미지 작업자와 임대 시간·백오프를 `CleanupRetryPolicy`로 함께 쓴다(값 변화 없음).

## 3. 남는 한계

- **새** 객체 쪽 고아는 그대로다: 업로드 뒤 롤백에서 보상 삭제가 실패한 경우, 커밋 결과가 불명한 경우. 업로드 전 예약 기록이 필요하며 이번 범위(이전 객체)에 넣지 않았다.
- 이 변경 전에 삭제에 실패해 남은 객체는 키 기록이 없어 처리하지 않는다. 버킷 목록 대조는 하지 않았다.
- 재시도 횟수 상한·알림이 없다. 계속 실패하는 항목은 `profile_image_cleanup.attempts`·`last_error`와 경고 로그로만 보인다.
- 대기 항목이 있는 채 버킷을 바꾸면 삭제가 새 버킷으로 가고(없는 키도 성공) 이전 버킷 객체는 남는다.
- 실제 R2는 호출하지 않았다. 저장소는 가짜 구현으로 검증했다.
- 이전 앱으로 되돌리면 새 테이블의 대기 항목은 처리되지 않고 남을 것으로 본다. 이전 앱 + 새 스키마 기동은 **확인하지 않았다**.
- `app-rollback` 점검은 고정 이전 커밋과 마이그레이션이 같아야 하므로, 다음에 그 워크플로가 돌면(`paths`: Dockerfile·`deploy/**`·점검 스크립트) 의도된 가드에서 실패한다. 롤백 대상 재선정은 [SCRUM-79 기록](SCRUM-79-isolated-app-rollback.md)의 갱신 조건에 따른 팀 판단이라 바꾸지 않았다.

## 4. 탈퇴: 지금 증명한 것과 남는 통합 검증

아래 "합성"은 테스트가 직접 만든 트랜잭션이다. **실제 M-6의 검증이 아니다.**

| 관심사 | 지금 합성 격리로 증명 | SCRUM-27의 실제 M-6에서 남는 것 |
| --- | --- | --- |
| 이미지 해제 + 파일 정리 기록 | `ProfileImageApiIntegrationTest.withdrawalSimulationUsesSameRecord`: 롤백이면 둘 다 없고, 커밋이면 탈퇴 상태에서도 작업자가 객체를 지운다 | M-6 서비스가 자기 트랜잭션에서 `ProfileImageCleanup.schedule`을 부르는지, 204 뒤 URL 404 |
| 업로드 중 탈퇴 | `withdrawnDuringUploadCompensates`: 401, 새 객체 삭제 | 실제 서비스와의 경합 |
| 팔로우 ↔ 탈퇴 잠금 순서, 롤백 | `FollowApiIntegrationTest`의 `withdrawalFirst_*`, `followFirst_withdrawalDeletesNewRelation`, `withdrawalRollback_keepsRelations` | 흉내 트랜잭션을 실제 서비스 호출로 교체 |
| 맞팔로우 동시 탈퇴 | `mutualWithdrawal_deadlocksAndCompletesWithRetry`: 두 트랜잭션이 첫 DELETE를 마친 뒤 두 번째를 시작하도록 순서를 강제하면 교착이 나고, `DeadlockRetryTransaction`이면 한 쪽이 다시 실행돼 둘 다 탈퇴, `follow` 0행 | M-6이 DB 트랜잭션을 교착 재시도(또는 동등한 수단)로 감싸고 실제 호출로 검증. 좋아요 삭제 등이 더해지면 새 잠금 경합을 다시 본다. 운영에서의 발생 빈도는 알 수 없다 |
| 관계·본인 `post_like` 삭제, 소셜 연결 해제, 전체 세션 삭제, Redis 재시도 기록, 재가입 | 증명 불가(코드 없음) | 전부. 목록은 [이전 검토](SCRUM-38-prerequisite-acceptance.md) §3.3 |

SCRUM-27의 완료 선행에 SCRUM-37이 있어, 실제 M-6 검증을 SCRUM-37 완료 조건으로 두면 서로를 기다린다. 실제 탈퇴 통합 검증을 SCRUM-27의 인수 조건으로 옮길지는 팀 결정이며 이 문서가 정하지 않는다.

## 5. 로컬 검증

Windows 로컬, JDK 25. 통합 테스트는 이 작업이 만든 일회용 Testcontainers(MySQL 8.4·Redis 7.4)만 썼고 기존 서버·DB, KAMIS·OAuth, 실제 R2는 호출하지 않았다.

| 검증 | 결과 |
| --- | --- |
| `./mvnw spotless:check test`, `-Dtest`로 Testcontainers·`@SpringBootTest`를 쓰지 않는 48개 클래스 지정 | 356 run, 0 fail, 0 error, 0 skip |
| `ProfileImageApiIntegrationTest` | 17 run, 0 fail, 0 error, 0 skip |
| `FollowApiIntegrationTest` | 27 run, 0 fail, 0 error, 0 skip. 맞팔로우 동시 탈퇴 사례에서 `deadlock, retrying in a new transaction: operation=withdrawal-simulation, attempt=1/3` 로그 확인 |
| `PostImageLifecycleIntegrationTest` (백오프 공용화 회귀) | 15 run, 0 fail, 0 error, 0 skip |
| `ProfileImageExposureCrossCheckIntegrationTest`, `ImageDeliveryIntegrationTest` | 2·3 run, 0 fail, 0 error, 0 skip |
| [erd.md](../db/erd.md) §9: 마이그레이션 11개를 새 MySQL 8.4(`--network none`, tmpfs)에 적용 | 개수 `20 / 166 / 27 / 22 / 29 / 34 / 4`. 이어서 `restore-check-seed.sql` 적용 성공, 행 없는 테이블 0 |
| `python scripts/hooks/test_hooks.py`, `git diff --check` | 15건 OK, 통과 |

- 이 호스트에서는 메모리가 부족해 MySQL 컨테이너 준비가 약 2~2.5분 걸려 Testcontainers 기본 제한(120초)을 넘기도 했다. `FollowApiIntegrationTest`는 처음 두 번 컨텍스트 기동에 실패했다(27 errors, 단언 실패 아님). `ProfileImageApiIntegrationTest`는 원래 설정에서 재시도 끝에 기동해 통과했다. 나머지 네 통합 클래스의 통과 실행은 `TestcontainersConfiguration`에 `withStartupTimeoutSeconds(600)`을 **임시로** 넣고 실행한 뒤 되돌렸다(커밋에 없음).
- **전체 `./mvnw verify`(나머지 통합 테스트 클래스)는 로컬에서 실행하지 않았고**, push하지 않아 CI도 돌지 않았다.
- `restore-check.sh` 자체(GitHub 러너용)는 실행하지 않았다.
