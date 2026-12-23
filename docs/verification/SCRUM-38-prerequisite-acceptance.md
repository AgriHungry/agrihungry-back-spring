# SCRUM-38 선행 인수 검토 (인증·프로필·팔로우, FE 연결 검증 가능 여부)

> 2026-12-03 검토 기록이다. 기준은 `origin/dev` `58e7d12`. Jira·Notion·GitHub는 읽기만 했다. Jira 상태 변경과 인수 승인은 담당자와 팀의 몫이며 이 문서가 대신하지 않는다.
>
> 2026-12-04 후속: §5의 이전 객체 삭제 기록·재시도는 PR #46([기록](SCRUM-36-profile-image-cleanup.md))으로 `dev`에 들어갔고, §3.3 맞팔로우 동시 탈퇴 교착의 합성 재현과 선행 재대조는 [후속 기록](SCRUM-38-prerequisite-followup.md)에 있다. 아래 본문은 2026-12-03 시점 그대로다.
>
> 2026-12-03 수정: 마스터 독립 검토에 따라 §1·§2·§6의 배포 HTTPS·도메인 기술을 고치고 §2의 순환 의존 관계를 풀어 썼다. 배포 HTTPS 인증 결과는 조정자가 전달한 **기존 근거**(Notion SCRUM-76, BE PR #34, FE PR #26)이며, 이 수정에서는 해당 기록을 다시 열거나 배포 환경에 접속해 재실행하지 않았다.

> 후속 결과 (2026-12-23 기준): §1·§2·§3의 "완료 인수할 수 없다", 선행 티켓 "진행 중", "실제 탈퇴(M-6)는 dev에 구현돼 있지 않다", §6의 "운영 HTTPS 프로필·팔로우 미확인"은 2026-12-03 기록이다. 이후 Jira에서 SCRUM-36·SCRUM-23(FE)은 2026-12-06, SCRUM-37은 2026-12-04, SCRUM-38(FE)은 2026-12-07, SCRUM-27은 2026-12-10에 완료됐다. 실제 탈퇴 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)가 구현돼 §3.3의 필요 코드 목록(관계·좋아요 삭제, 프로필 이미지 해제와 정리 기록, 세션 정리 기록)을 한 트랜잭션에서 처리한다. 운영 QA(2026-12-17~18)에서 프로필·팔로우·탈퇴 흐름이 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 1-13, 1-14, 6-27, 6-28, 10-7). 프로필 사진 업로드·교체·삭제도 운영에서 1-14로 확인됐다.

## 1. 결론

- **SCRUM-38은 지금 완료 인수할 수 없다.** 착수·완료 선행인 W09(SCRUM-23)·W22(SCRUM-36)·W23(SCRUM-37)가 모두 Jira **진행 중**이다.
- **실제 탈퇴(M-6, W13, SCRUM-27)는 dev에 구현돼 있지 않다.** 그래서 "실제 탈퇴 후 프로필·팔로우 노출/차단과 기존 관계 처리"의 통합 검증은 **미수행**이며, 새 통합 테스트도 추가하지 않았다.
- **FE의 프로필·팔로우 연결 검증은 로컬 격리 BE를 대상으로 지금 가능하다.** 실제 탈퇴는 구현이 없어 검증할 수 없고, 실제 R2 이미지는 검증하지 않았다(§6).
- **배포 HTTPS는 인증 범위만 확인됐다.** FE `https://app.agrimate.site`와 API `https://api.agrimate.site`에서 합성 계정의 가입·로그인, 재발급, 로그아웃을 확인한 기존 근거가 있다. **프로필·팔로우의 운영 HTTPS 연결은 확인하지 않았다**(§6).
- 탈퇴 회원을 DB 상태로 흉내 낸 범위의 노출·차단 동작에서는 새 결함을 찾지 못했다. D13·D14는 코드가 결정과 일치했고, 남아 있던 "가안·미정" 표기만 고쳤다. 프로필 이미지의 이전 객체 삭제·재시도는 **명세와 코드가 다르다**(§5).

## 2. 세 선행 티켓의 상태와 인수 근거

| 티켓 | Jira 상태 | 완료 선행 | 확인한 근거 | 남은 것 |
| --- | --- | --- | --- | --- |
| SCRUM-23 (W09, FE 인증 연동) | 진행 중 | W05 완료, W08 완료, **W07(SCRUM-21) 진행 중** | 티켓 기록: FE `ab37985` ↔ BE `34025cf` 격리 HTTP 세션 검증(347 tests). 이 검토에서 재실행하지 않았다. 배포 HTTPS의 가입·로그인·재발급·로그아웃은 별도의 기존 근거가 있다(§6) | SCRUM-21(D02 승인). 배포 HTTPS 근거를 인수에 어떻게 반영할지는 담당자 판단 |
| SCRUM-36 (W22, 프로필 API) | 진행 중 | W08·W15·W19(SCRUM-33) 완료, **W23(SCRUM-37) 진행 중** | BE dev CI(아래), D13 반영 확인(§4), 기존 검토 `SCRUM-36-profile-acceptance.md` | 형식상 완료 선행은 SCRUM-37 하나. 이미지 정리·재시도 차이(§5), 실제 탈퇴 검증(§3) |
| SCRUM-37 (W23, 팔로우 API) | 진행 중 | W04·W06·W08 **모두 완료**. SCRUM-27은 선행이 아니다 | PR #18 병합(`3cdc78b`, CI 46794569302 성공), D14 결정·코드 일치(§4), BE dev CI(아래), 기존 검토 `SCRUM-37-follow-acceptance.md` | 실제 탈퇴와의 통합 검증(§3) |

- PR #20(SCRUM-36 인수 검토)은 `497c52e`로 dev에 병합됐고 CI 46798195374가 성공했다.
- 현재 dev `58e7d12`의 CI [47044178157](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47044178157): **583 run, 0 fail, 0 error, 0 skip**. 이 중 `ProfileApiIntegrationTest` 24, `ProfileAcceptanceCrossCheckIntegrationTest` 3, `ProfileImageExposureCrossCheckIntegrationTest` 2, `FollowApiIntegrationTest` 26, `FollowAcceptanceCrossCheckIntegrationTest` 6, `FollowDeadlockRetryIntegrationTest` 4, `FollowSchemaTest` 12, `AuthIntegrationTest` 34가 skip 0으로 통과했다.
- 기존 SCRUM-36·37 검토 문서의 "D13·D14 미결정", "W19 미완료"는 그 작성 시점의 기록이다. 지금은 D13·D14가 결정됐고 SCRUM-33이 완료다.

**순환 의존 주의.** Jira의 선행 관계는 한 방향이다.

- SCRUM-37의 완료 선행에는 **SCRUM-27이 없다**. SCRUM-36의 완료 선행에도 없다(두 티켓 모두 관련 링크만 있다).
- 반대로 SCRUM-27의 완료 선행에는 SCRUM-37이 **있다**. 즉 SCRUM-27이 SCRUM-37의 완료를 기다린다.
- 그래서 SCRUM-37을 닫기 전에 실제 M-6 통합 검증을 요구하면 두 티켓이 서로를 기다리게 된다.
- 순환을 피하는 선택지는 **실제 탈퇴 통합 테스트를 SCRUM-27에서 수행**하는 것이다(목록은 §3.3). 이는 선택지이며 **팀 합의가 끝난 사항이 아니다**. SCRUM-27의 인수 조건으로 넘길지는 팀 결정이다.

## 3. 탈퇴 연동

### 3.1 구현이 없다는 근거 (`58e7d12`)

| 확인 | 결과 |
| --- | --- |
| `git grep -nE '\.withdraw\(\|\.unlink\(' -- src/main/java` | 일치 없음. `Member.withdraw()`와 `SocialAccount.unlink()`는 정의만 있고 호출자가 없다 |
| `git grep -niE 'withdrawal\|me/withdraw' -- src/main/java` | 일치 없음. M-6 경로·서비스가 없다 |
| 원격 브랜치 12개(`origin/*`)에서 `me/withdrawal\|\.withdraw\(\|WithdrawalService` 검색(`src/main/java`) | 일치 없음 |
| 열린 PR | #38(SCRUM-32 초안), #16(SCRUM-41 초안)뿐. 제목에 SCRUM-27·탈퇴·withdraw가 있는 PR 없음(전체 상태, 최근 100건) |
| `AuthSessionStore` | 단일 세션 생성·회전·승격·폐기만 있다. 회원의 전체 세션을 지우는 메서드가 없다 |
| 마이그레이션의 테이블 | Redis 세션 정리 재시도 기록, 프로필 이미지 정리 기록 테이블이 없다. `post_image_cleanup`은 게시글 이미지 비공개 버킷 전용이다 |
| Jira SCRUM-27 | **해야 할 일** |

### 3.2 DB 상태를 직접 바꿔 확인된 범위

아래는 `member.status = WITHDRAWN`을 직접 만들거나 [follow.md §7.4](../db/follow.md)를 흉내 낸 트랜잭션으로 검증한 것이다. **실제 M-6의 검증이 아니다.**

| 동작 | 현재 결과 | 대표 테스트 |
| --- | --- | --- |
| M-7·M-8 대상이 탈퇴 | 404 `MEMBER_NOT_FOUND` | `ProfileApiIntegrationTest.public_notFoundAndRejectedToken`, `memberPosts_withdrawnMember` |
| 본인이 비활성인 M-1·M-2 | 401, 쓰기 없음 | `self_inactiveMemberIsUnauthorized`, `update_blockedByWithdrawal` |
| M-9에 남은 탈퇴 작성자의 글 | 포함, 작성자 가림 | `liked_withdrawnAuthor` |
| M-10·M-11 대상이 탈퇴 / 목록 속 탈퇴 회원 | 404 / 목록·개수에서 제외, 커서 유지 | `FollowApiIntegrationTest.lists_missingOrWithdrawnTarget`, `lists_excludeInactiveMembers`, `FollowAcceptanceCrossCheckIntegrationTest.followingsCursor_boundaryMemberWithdrawsBetweenPages` |
| M-12·M-13 | 대상 탈퇴 404, 요청자 탈퇴 401 | `follow_errors`, `unfollow_missingTarget`, `withdrawalFirst_blocksFollowOfTarget`, `withdrawalFirst_blocksFollowByViewer` |
| 팔로우 통계 | 비활성 상대 제외(M-1·M-7·M-11·M-12 일치) | `stats_sameDefinitionAcrossEndpoints`, `followerCount_agreesAcrossFollowProfileAndList` |
| 게시글·댓글의 탈퇴 작성자 | `memberId: null`, "탈퇴한 회원", 이미지 없음 | `PostApiIntegrationTest.detail_withdrawnAuthor`, `CommentApiIntegrationTest.list_withdrawnAuthorAndMention`, `ProfileImageExposureCrossCheckIntegrationTest.withdrawnAuthor_imageHiddenAndProfileNotFound` |
| 인증 | 로그인·access·재발급 거부, SSE 종료 | `AuthIntegrationTest.bearer_live_requiresRedisAndMysql`, `refresh_inactiveOrVersionMismatch`, `NotificationStreamHttpIntegrationTest.withdrawnMemberCloses` |
| 프로필 이미지 업로드 중 탈퇴 | 401, 방금 올린 객체 삭제 | `ProfileImageApiIntegrationTest.withdrawnDuringUploadCompensates` |

**기존 관계는 상태만 바꿔서는 처리되지 않는다.** `follow` 행은 남은 채 조회에서만 빠진다. `post_like` 행은 남아 P-1 `likeCount`와 `receivedLikeCount`에 계속 들어간다. `profile_image_key`·URL, 소셜 연결, Redis 세션도 그대로다. API v2의 탈퇴 처리(좋아요·팔로우 삭제, 이미지 해제와 정리 기록)는 M-6이 해야 한다.

### 3.3 필요한 티켓·코드·검증

SCRUM-27의 선행: 착수 W06(SCRUM-20, 완료)·**W10(SCRUM-24, 진행 중)**. 완료 W08(완료)·**W10(SCRUM-24)**·**W11(SCRUM-25, 해야 할 일)**·**W18(SCRUM-32, 진행 중)**·**W23(SCRUM-37, 진행 중)**.

필요한 코드:

1. `POST /api/v1/members/me/withdrawal`(`agreed` + `password` 또는 `reauthToken`)과 오류 계약. 소셜 재인증은 W10·W11이 먼저다.
2. 한 MySQL 트랜잭션: 자기 회원 행 `FOR UPDATE` → `Member.withdraw()` → 활성 `SocialAccount.unlink()` → `follow` 양방향 DELETE 두 문장(§7.4) → 본인 `post_like` DELETE → 프로필 이미지 해제와 **파일 정리 기록** → **Redis 세션 정리 재시도 기록**.
3. 위 두 기록의 테이블(새 마이그레이션)과 재시도 작업자, 회원 전체 세션 삭제, 소셜 제공자 연결 해제.

확인이 필요한 설계 위험(코드가 없어 **재현하지 않은 추론**): 맞팔로우한 두 회원이 동시에 탈퇴하면 각자 §7.4의 두 DELETE를 실행하면서 상대의 `follow` 행을 서로 기다려 교착할 수 있다. §7.4는 다른 요청(팔로우)과의 순환만 다룬다. W13은 이 경합을 테스트하고 필요하면 `DeadlockRetryTransaction`을 써야 한다.

SCRUM-27에서 실제 M-6으로 통과시켜야 할 통합 검증:

- 204 뒤 기존 access·refresh 401, SSE 종료, 비밀번호 재설정이 계정을 드러내지 않음.
- M-7·M-8·M-10·M-11 대상 404, 상대의 목록·통계에서 제외, `follow` 양방향 행 0, 본인 `post_like` 행 0과 `likeCount`·`receivedLikeCount` 감소.
- 글·댓글 유지와 작성자 가림, 회원 검색 제외, 같은 이메일·소셜 재가입 시 새 ID이고 관계가 이어지지 않음.
- 실제 탈퇴 서비스와의 경합: 팔로우·좋아요·M-2·M-3·게시글/댓글 쓰기·임시 이미지 업로드·취소·맞팔로우 동시 탈퇴. 지금의 흉내 트랜잭션을 실제 서비스 호출로 바꾼다.
- 롤백 시 전부 유지, Redis·저장소·제공자 실패 시 기록이 남고 재시도됨.

함께 볼 것: 알림 읽음 처리(N-3·N-4)는 트랜잭션 안에서 회원 상태를 다시 잠그지 않고 요청 단계 인증에만 의존한다. 명세는 진행 중인 요청의 취소를 보장하지 않으므로 결함으로 분류하지 않았다. M-6의 "중요한 쓰기" 직렬화 대상인지 W13에서 정한다.

## 4. D13·D14: 결정과 코드

| 결정 (Notion, 2026-12-02 승인, 결정완료·변경 가능) | 코드 | 검증 | 판정 |
| --- | --- | --- | --- |
| D13: bio 최대 255 코드포인트, NUL·짝 없는 서로게이트 거부, 명시적 `null` 삭제, 생략 유지 | `ProfileRequestParser`, `ProfileService.update` | `ProfileRequestParserTest`(Docker 없음), `ProfileApiIntegrationTest.update_partial`·`update_validation`(CI) | 일치 |
| D14: M-10·M-11 커서, M-8·M-9 페이지 번호 | `FollowController`(`CursorParams`), `ProfileController`(`PageParams`) | 팔로우·프로필 통합 테스트(CI) | 일치 |

이번 변경은 동작을 바꾸지 않는다.

- `follow.md`·`profile.md`·`member-auth.md`, 관련 Javadoc, 테스트 설명의 "가안·미정" 표기를 결정에 맞췄다.
- `ProfileRequestParserTest`에 짝 없는 하위 서로게이트, 뒤집힌 순서, 끝에 남은 상위 서로게이트의 거부 사례를 추가했다.
- 마이그레이션 `V202612010935`의 D14 "미확정" 주석은 Flyway 체크섬 때문에 고치지 않았다.
- Notion(고치지 않음): API v2 §0 변경 표의 "팔로잉 탭에도 같은 커서를 적용하는 안"과 §8의 "팔로잉 탭의 커서 적용 여부를 확인" 표기가 D14 결정 뒤에도 남아 있다.

## 5. 프로필 이미지 삭제·재시도 차이

| 근거 종류 | 내용 |
| --- | --- |
| 명세 (API v2 §2) | 교체·삭제에서 DB 연결 해제와 **파일 정리 작업 기록을 함께 커밋**하고 R2 삭제를 **재시도**한다 |
| 결정 (D11 "첨부·만료 경합과 실패 복구", 결정완료·변경 가능) | 접근 해제와 삭제 예약을 DB에 먼저 커밋한 뒤 멱등 삭제·재시도. 제목과 서술은 첨부·취소·만료 중심이라 프로필 이미지를 명시하지는 않는다 |
| 코드 (`ProfileImageService`) | 커밋 뒤 이전 객체를 한 번 삭제하고, 실패하면 경고 로그만 남긴다. 정리 기록·재시도 없음. 게시글 이미지는 `post_image_cleanup`으로 구현돼 있다 |
| 테스트 | `ProfileImageApiIntegrationTest`의 "이전 객체 삭제가 실패해도 200/204 … 고아 객체" 두 사례가 현재 동작을 고정한다 |
| 진행 중 작업 | 초안 PR #38은 같은 서비스를 바꾸지만 마이그레이션이나 프로필 정리 대기열을 추가하지 않고 "고아로 기록"을 유지한다(이 검토 시점) |

판정: **명세 미충족.** 담당은 SCRUM-32(완료 기준에 "교체·취소·만료·실패 정리와 재시도")이고 M-6의 "프로필 이미지 해제 + 정리 기록"도 여기에 의존한다. 진행 중인 PR #38과 같은 파일이며 마이그레이션·작업자가 필요해 이 브랜치에서 구현하지 않았다. 탈퇴 행에 `profile_image_key`·URL이 남는 문제(SCRUM-36 검토 F5)도 같은 범위다.

## 6. FE 연결 검증 가능 여부

| 범위 | 가능 여부 | 근거·조건 |
| --- | --- | --- |
| 가입·로그인·재발급·로그아웃(로컬 격리 BE) | 가능. SCRUM-23 완료는 아님 | SCRUM-21이 남음. 배포 HTTPS 결과는 아래 별도 행 |
| 가입·로그인·재발급·로그아웃(배포 HTTPS) | **확인됨**(기존 근거, 이 범위만). SCRUM-23 완료는 아님 | FE `https://app.agrimate.site` ↔ API `https://api.agrimate.site`, 합성 계정: 가입·로그인 확인. 로그인 200, 재발급 200, 로그아웃 204. 가입 자체의 정확한 상태 코드는 확인하지 않았다. 근거 위치: Notion SCRUM-76, BE PR #34, FE PR #26. 이 수정에서 재조회·재실행하지 않았다 |
| 내 프로필·타인 프로필·팔로우/해제·목록(D13·D14) | **가능**(로컬 격리 BE) | SCRUM-38 티켓 기록: FE `031748d` 실제 HTTP 클라이언트 ↔ BE `07daafb`에서 D13·D14 30건 통과(브라우저 화면은 미확인). 이 검토에서 재실행하지 않았다 |
| `07daafb` → `58e7d12` BE 변경 | 프로필·팔로우 컨트롤러·서비스와 `AuthController` 파일은 변경 없음. 바뀐 BE에 대한 FE 재검증은 없다 | 가입에 선택 필드 `agreements.documentVersion`(기본 설정은 필수 아님), 커서 시각 오버플로를 400으로 처리, 비밀번호 변경·재설정·SSE 추가와 그에 따른 인증 내부(`AccessAuthenticator`·`AuthSessionStore`) 변경 |
| 실제 탈퇴 후 화면 | **불가** | M-6 미구현(§3) |
| 실제 R2 이미지 업로드·정리 | **미검증** | R2에 접근하지 않았다. 정리·재시도는 §5 미충족 |
| 내 프로필·타인 프로필·팔로우/해제·목록(배포 HTTPS) | **미확인** | 위 인증 근거에 들어 있지 않다. 로컬 격리 BE 결과로 대신하지 않는다 |
| 배포 환경의 쿠키 속성·Origin 거부·브라우저별 동작 | **이 문서에서는 확인하지 않음** | 위 상태 코드 결과만으로 판정하지 않는다. 배포된 BE·FE 커밋도 이 문서에서 대조하지 않았다 |

SCRUM-38 티켓 기록상 FE PR #20·#21은 병합됐고 FE dev CI 46870211577이 있다. FE 저장소는 이 검토에서 확인하지 않았다.

## 7. 이번 브랜치의 로컬 검증

- `./mvnw spotless:check test -Dtest=<컨테이너·Spring Boot 통합 컨텍스트를 쓰지 않는 테스트 클래스>`: **241 run, 0 fail, 0 error, 0 skip**, BUILD SUCCESS. 모든 테스트 소스는 컴파일됐다.
- `python scripts/hooks/test_hooks.py`: 15건 OK. `git diff --check`: 통과.
- **Testcontainers 통합 테스트는 로컬에서 실행하지 않았다**(공유 Docker 데몬 접근 금지). 이 브랜치의 커밋은 push하지 않아 **CI도 돌지 않았다**. 통합 테스트 파일의 변경은 설명 문구뿐이며, 위 CI 결과는 변경 전 `58e7d12`의 것이다.
