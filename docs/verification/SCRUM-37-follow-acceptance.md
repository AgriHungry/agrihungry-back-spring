# SCRUM-37 팔로우 API 인수 검토 (M-10~M-13)

> 독립 검토 기록이다. 팀의 기능 코드(`member/controller|service|repository|dto/Follow*`)와 기존 테스트는 바꾸지 않았다. 정책을 확정하지 않으며, 의심 결함은 별도 수정 작업 전에 마스터 검토로 넘긴다.

- 기준 커밋: `692ee81`(origin/dev 최신). 팔로우 구현은 PR #7(스키마)·#10(API)로 dev에 병합됐다.
- 근거(읽기 전용 조회, 2026-12-02): Jira SCRUM-37 완료 기준, Notion 35 API 명세 v2 §0·§2, 15 설계 착수 전 결정 사항(D14·D32), 15-1 설계 결정 검토표, `docs/db/follow.md`.
- 범위 밖: Docker 실행, 기존 DB·서버, Jira/Notion 쓰기, push·PR.

## 1. 완료 기준 대조

| Jira 완료 기준 | 구현 | 근거 | 판정 |
| --- | --- | --- | --- |
| 자기 팔로우·중복·탈퇴 차단, 팔로우/해제, 안정적 커서, 권한별 플래그 | 자기 팔로우 400 `CANNOT_FOLLOW_SELF`(+ DB CHECK), 중복 409 `ALREADY_FOLLOWING`(유일 키), 탈퇴 대상 404·탈퇴 요청자 401, 회원 행 ID 오름차순 `FOR SHARE`, `(created_at, id)` 키셋 커서, 게스트 플래그 false | 팀 `FollowApiIntegrationTest` 26건·`FollowSchemaTest` 12건: dev 최신 CI [`46790284196`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46790284196) 352 run, 0 fail, 0 skip. 이번 검토의 새 테스트(§3) | **충족**. 단 F1(동시 해제·재팔로우) 미검증 |
| 팔로잉 탭의 페이지 방식 확정 | M-10은 M-11과 같은 커서(API v2 "팔로잉 탭 적용 가안") | 15 D14 상태 **세부 조건 미정**(페이지 편집 2026-12-02 01:45 기준). 15-1에 "팔로워와 같은 커서" 권장안이 있으나 확정 기록 없음. 코드 주석·follow.md §7.5도 "확정 아님" | **미충족**: 팀 결정 필요. 이 검토가 확정하지 않는다 |
| 실제 완료 선행 충족, 인수 조건·관련 PR 병합·CI 통과 | 완료 선행 W04(SCRUM-18)·W06(SCRUM-20)·W08(SCRUM-22) 모두 Jira **완료**. PR #10 체크 `ci` SUCCESS([`46435546678`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46435546678)) 후 dev 병합 | `gh pr view 10`, Jira 링크 | **부분**: dev 병합·CI는 확인. origin/main에는 아직 없음(main 반영이 기준인지는 팀 판단). 위 두 기준이 남아 있음 |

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

| 파일 | 종류 | 내용 | 로컬 결과 |
| --- | --- | --- | --- |
| `member/service/FollowServiceAcceptanceTest` 13건 | 단위(Mockito, Docker 불필요) | 자기 팔로우·해제는 DB 접근 전 거부, 잠금 ID 오름차순(양방향), 요청자 비활성 401 우선, 대상 없음/탈퇴 404에서 쓰기·알림 없음, 중복 409에서 알림 없음, 성공 시 KST 마이크로초 시각·같은 관계 ID로 알림, 게스트 플래그 강제 false, `isMe` 계산, 잘못된 커서는 대상 조회 전 400, `nextCursor` 마이크로초 왕복 | **PASS 13/13** |
| `member/FollowAcceptanceCrossCheckIntegrationTest` 6건 | Testcontainers | 페이지 사이 경계 관계 해제·경계 회원 탈퇴 뒤 누락·중복 없음, 재팔로우한 회원이 다음 페이지에 반복되지 않음, 자기 목록 플래그, M-12/M-13 직후 플래그 즉시 변경, D32 세 값 일치 | **SKIPPED**(Docker 없음, `disabledWithoutDocker`) |
| `member/FollowUnfollowRefollowRaceIntegrationTest` 1건 | Testcontainers, 비결정적 | 같은 회원의 해제 1 + 재팔로우 3 동시 HTTP ×15라운드: 201/204/409/404 이외(500) 없음, 행 수·FOLLOW 알림 수가 결과와 일치 | **SKIPPED**(Docker 없음) |

## 4. 발견 사항

| # | 분류 | 내용 | 처리 |
| --- | --- | --- | --- |
| F1 | **의심 결함(미검증)** | SCRUM-64에서 같은 회원의 좋아요 취소·재좋아요 경합이 InnoDB 교착(1213)으로 500을 냈고 `DeadlockRetryTransaction`으로 고쳤다(SCRUM-64 보고서 §6). `FollowService.follow/unfollow`는 같은 구조(회원 `FOR SHARE` → 유일 키 관계 INSERT/DELETE)인데 `@Transactional` 단일 시도라 재시도가 없다. 같은 경합에서 500 `INTERNAL_ERROR`가 날 가능성이 높다 | 탐침 테스트만 추가. 로컬 미실행이라 결함을 관찰하지 못했다. CI에서 실패하면 로그의 `Deadlock found`로 확인한 뒤 별도 수정 작업(예: 좋아요와 같은 재시도 실행기 적용)으로 넘긴다. **마스터 판단 전에는 이 테스트를 수정 없이 병합하면 CI가 실패할 수 있다** |
| F2 | 관찰 | follow.md §7.2의 "첫 페이지 이후에 생긴 관계는 커서 앞"은 `created_at` 순서 ≈ 커밋 순서를 전제한다. 시각은 INSERT 직전에 정해지므로, 커서 발급과 동시에 커밋되는 관계는 커서 뒤(이후 페이지)에 나타날 수 있다. 기존 항목의 누락·중복은 아니며 영향은 작다 | 문서 표현 조정 여부만 팀 판단 |
| F3 | 미충족 기준 | D14 미확정(§1) | 팀 결정 |

## 5. 검증 실행

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B spotless:apply` 후 `./mvnw -B verify` | BUILD SUCCESS. Tests run 372, Failures 0, Errors 0, **Skipped 257**(Testcontainers 전부, Docker 없음). spotless:check 통과 |
| `./mvnw -B test -Dtest=FollowServiceAcceptanceTest,FollowAcceptanceCrossCheckIntegrationTest,FollowUnfollowRefollowRaceIntegrationTest,FollowApiIntegrationTest` | 46 run, 0 fail, 33 skipped(단위 13건만 실제 실행) |
| `python scripts/hooks/test_hooks.py` | 15 OK |

- 새 Testcontainers 7건은 로컬·CI 모두 **아직 실행되지 않았다**. 통과·실패 모두 이 문서에서 주장하지 않는다.
- 팀 팔로우 테스트 26건의 통과 근거는 dev 최신 CI 1회(`46790284196`)다. 로컬에서는 건너뛰었다.
