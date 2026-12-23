# SCRUM-36 프로필·내 글·좋아요한 글 API 인수 검토 (M-1·M-2·M-7~M-9)

> 독립 검토 기록이다. 테스트·문서만 추가했고 운영 코드는 바꾸지 않았다. 정책은 확정하지 않으며 마스터 검토 대상이다.
>
> 2026-12-04 후속: F4(이전 프로필 객체 삭제 기록·재시도)는 PR #46([기록](SCRUM-36-profile-image-cleanup.md))으로 `dev`에 들어갔다. F5와 실제 탈퇴(M-6) 검증은 남아 있다.

> 후속 결과 (2026-12-23 기준): §1·§4·§6의 "W19·W23 선행 미완료", "인수 완료로 판정하지 않는다", "탈퇴(M-6) 미구현"(F1·F5)은 2026-12-02 기록이다. 이후 Jira에서 SCRUM-33은 2026-12-02, SCRUM-37은 2026-12-04, SCRUM-36은 2026-12-06에 완료됐고, D13(자기소개 규칙)은 결정완료로 코드와 일치한다([SCRUM-38 선행 인수 §4](SCRUM-38-prerequisite-acceptance.md)). 실제 탈퇴 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)가 한 트랜잭션에서 프로필 이미지 키·URL 해제와 정리 기록, 본인 좋아요·양방향 팔로우 삭제를 하므로 F1·F5의 전제가 바뀌었다. 격리 R2에서 탈퇴 시 객체 삭제가 확인됐고([SCRUM-27 R2 탈퇴 확인](SCRUM-27-r2-withdrawal.md)), 운영 QA(2026-12-17~18)에서 프로필 사진 올리기·바꾸기·지우기(1-14), 닉네임·소개 변경(1-13), 남의 프로필·좋아요한 글(6-28)을 확인했다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)).

- 기준 커밋: 최초 검토 `3cdc78b`. **재조정 기준 `733c1d3`**(origin/dev, PR #19 SCRUM-32 이미지 수명주기 병합)을 이 브랜치에 merge(충돌 없음, 팀 변경 그대로). §6에서 PR #19가 바꾼 프로필 코드를 다시 확인했다. 프로필 구현은 PR #13(`34025cf`, dev 병합 2026-12-01, 체크 `ci` SUCCESS [`46578875615`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46578875615)).
- 근거(읽기 전용 조회, 2026-12-02): Jira SCRUM-36 완료 기준·링크, Notion 35 API 명세 v2 §0·§2·§3, 15 설계 착수 전 결정 사항(D13·D32·D01/D25), `docs/db/profile.md`.
- 범위 밖: Docker 실행, 기존 DB·서버, Jira/Notion 쓰기, push·PR.
- CI 근거: 이 브랜치 head `116e249`에 대한 워크플로 `ci` 실행 [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754)(pull_request, 2026-12-02 완료, success). Tests **473**, Failures 0, Errors 0, Skipped 0. 로컬에서는 Testcontainers를 실행하지 않았다(§5); 통합 테스트 결과는 이 CI 실행에서만 나온다.

## 1. 완료 기준 대조

| Jira 완료 기준 | 구현 | 근거 | 판정 |
| --- | --- | --- | --- |
| 공개·본인 응답과 통계를 구분 | M-1 `MyProfile`만 `email`·`socialProviders`·`hasPassword`·`role`·`createdAt`(+09:00). M-7 `PublicProfile`은 API v2 §2 목록 + `isMe`·`isFollowing`, `joinedAt` KST 날짜. 네 통계는 한 쿼리(`ProfileJdbcRepository.profile`)를 공유(D32 확정) | 팀 `ProfileApiIntegrationTest` 24건(응답 키 집합 고정 포함). 새 단위 테스트가 두 DTO의 직렬화 키를 API v2와 정확히 대조, 실제 API 교차 검증(§3) | **충족**(CI [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754) 통과, §5) |
| 본인 전용 좋아요 목록의 소유 권한 검사, 공개 여부 확장 지점 분리 | M-9는 `/members/me/liked-posts`만 있고 `@PreAuthorize` + `LikedPostsAccessPolicy`(게스트 401, 타인 403)를 목록 조회 전에 호출 | 팀 테스트(서비스 직접 호출 403/401), 새 단위 테스트(거부 시 저장소 무접촉), 새 통합 테스트(타인 경로 404·쿼리 파라미터로 소유자 변경 불가) | **충족** |
| 실제 완료 선행 충족, 인수 조건·관련 PR 병합·CI 통과 | 완료 선행(Jira 본문): W08·W15·W19·W23 | Jira 조회: W08 SCRUM-22 **완료**, W15 SCRUM-29 **완료**, W19 SCRUM-33 **해야 할 일**(하위 SCRUM-63 진행 중·SCRUM-64 해야 할 일), W23 SCRUM-37 **진행 중**. PR #13 dev 병합·CI 통과, origin/main 미반영 | **미충족**: W19·W23이 Jira상 완료가 아니다. 본문 규칙("해당 항목 완료 전에는 이 작업을 완료로 옮기지 않는다")에 따라 **인수 완료로 판정하지 않는다** |

참고: Relates/관련 W13 탈퇴(SCRUM-27)는 **해야 할 일**이다. 탈퇴 경계(관계 삭제, 회원 행 잠금)는 실제 M-6이 아니라 팀 테스트의 모사 트랜잭션으로만 검증됐다.

## 2. 잠정·미결 정책과 구현 동작

| 항목 | 팀 문서 상태 | 현재 구현 |
| --- | --- | --- |
| D13 자기소개 허용 문자·최대 길이·null 삭제 | **세부 조건 미정**(15, 2026-12-02 01:45 기준) | 저장 컬럼 상한 255 코드포인트, NUL·짝 없는 서로게이트만 거부, 정규화 없음, `null`=지우기(API v2 가안). 새 `ProfileRequestParserTest`는 이를 **가안으로 명시해** 기록만 한다 |
| D32 네 통계 같은 기준 | **확정** | 한 쿼리 공유. 팔로우 통계는 활성 상대만, 받은 좋아요는 삭제되지 않은 글의 `post_like` 행 전부 |
| 받은 좋아요에 탈퇴 회원·자기 좋아요 포함 | API v2 "유효 좋아요 합계"; 탈퇴 시 좋아요 삭제는 M-6(W13) 몫; 자기 글 좋아요 허용 여부 명세 없음 | 둘 다 P-1 `likeCount`와 똑같이 센다(§4 F1). W13 구현 후 수렴 예정 |
| 탈퇴 회원 프로필 | API v2 "프로필은 404", D01/D25 방향 미정 | M-7·M-8 404 `MEMBER_NOT_FOUND`, 본인 경로 401. 탈퇴 작성자의 글은 M-9에 남고 작성자는 ‘탈퇴한 회원’ |
| M-9 공개 설정 | 범위 밖(API v2) | 본인 전용. 공개 경로 없음 |
| M-8·M-9 정렬 | API v2 | 게시글 `createdAt DESC, id DESC`(M-9는 좋아요 시각 순 아님) |

## 3. 추가한 테스트

| 파일 | 종류 | 내용 | 결과(로컬 / CI) |
| --- | --- | --- | --- |
| `member/service/ProfileServiceAcceptanceTest` 9건 | 단위(Mockito, Docker 불필요) | M-1·M-7 직렬화 키 집합이 API v2와 정확히 일치·공개 응답이 소셜 제공자를 읽지 않음, 두 응답 통계 동일, KST 날짜/오프셋(UTC 날짜가 다른 시각으로), 게스트·본인 `isFollowing` 강제 false, 탈퇴·미존재 404(M-8 글 미조회)·본인 401(M-2 쓰기 없음), M-9 거부 시 저장소 무접촉, 본인 ID·offset·범위 밖 페이지 ID 미조회 | 로컬 **PASS 9/9** / CI 통과(실행 전체 473건 0 실패·0 skip) |
| `member/controller/ProfileRequestParserTest` 7건 | 단위 | 생략 vs `null` 구분, `nickname:null` 400, 알 수 없는 키(`email`·`role`·`memberId`·`postCount`) 무시, bio 가안 상한·문자(D13 미정으로 표시), 두 필드 오류 동시 보고 | 로컬 **PASS 7/7** / CI 통과(실행 전체 473건 0 실패·0 skip) |
| `member/ProfileImageExposureCrossCheckIntegrationTest` 2건(재조정 때 추가) | Testcontainers, 메모리 저장소 | 실제 M-3 URL이 M-1·M-7(게스트·회원)·M-8·M-9 작성자 요약에 같은 값, `profile_image_key`·키 값은 어떤 응답에도 없음, M-1·M-7 키 집합 불변, M-3·M-4가 네 통계 불변, M-4 뒤 전부 `null`. 탈퇴(상태 모사) 작성자는 키·URL이 남아도 요약 `profileImageUrl:null`, M-7 404 | 로컬 **미실행**(Docker 없음, SKIPPED) / CI **PASS 2/2** |
| `member/ProfileAcceptanceCrossCheckIntegrationTest` 3건 | Testcontainers | 실제 P-7·P-8·재좋아요·P-6 뒤 M-1/M-7(게스트·회원) `postCount`·`receivedLikeCount` = M-8 `totalElements`·`likeCount` 합 = P-1 합, 각 회원 M-9 즉시 반영. 실제 M-12·M-13 뒤 M-7 `isFollowing`·`followerCount` = M-12 응답 = M-1 / M-11 개수, 조회자 `followingCount`, 게스트 false. 타인 좋아요 목록 경로 404 `RESOURCE_NOT_FOUND`(게스트·타인·본인 토큰), `?memberId=` 등으로 소유자 변경 불가 | 로컬 **미실행**(Docker 없음, `disabledWithoutDocker`로 SKIPPED) / CI **PASS 3/3** |

중복 회피: 팀 `ProfileApiIntegrationTest`(직접 삽입 기반 24건), SCRUM-64 `PostEngagementCrossCheckIntegrationTest`(동시 좋아요 8건 → M-7, 삭제 글 섞인 개수), SCRUM-37 `FollowAcceptanceCrossCheckIntegrationTest`(M-12/M-7/M-11 팔로워 수)와 겹치는 단언은 넣지 않았다. 새 통합 테스트는 **순차적 상태 변화**(취소·재좋아요·삭제·해제) 후 프로필 쪽 반영과 M-9 경로 소유권만 본다.

## 4. 발견 사항

| # | 분류 | 내용 | 처리 |
| --- | --- | --- | --- |
| — | 운영 결함 | 코드 검토, 로컬 단위 테스트, CI [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754)(head `116e249`, 473건 0 실패·0 오류·0 skip, 새 교차 검증 3/3·2/2 PASS)에서 운영 결함은 **찾지 못했다**. 새 Testcontainers 테스트는 로컬에서는 실행되지 않았고 CI에서만 검증됐다 | 추가 조치 없음. 아래 미결 항목은 별도 |
| F1 | 관찰(정책 의존) | `receivedLikeCount`·P-1 `likeCount`는 탈퇴 회원이 남긴 좋아요와 자기 글 좋아요를 센다. API v2의 "유효 좋아요"와는 W13이 탈퇴 시 좋아요를 삭제해야 일치한다. 두 값은 서로 일치하므로 D32 위반은 아니다 | W13 구현 시 재확인. 자기 좋아요 허용 여부는 팀 판단 |
| F2 | 미충족 기준 | 완료 선행 W19(SCRUM-33)·W23(SCRUM-37) Jira 미완료(§1) | 팀/선행 작업 완료 대기 |
| F3 | 미결 정책 | D13 미정. bio 규칙은 가안이며 새 파서 테스트도 가안으로 표시 | 팀 결정 후 파서·테스트 갱신 |

## 5. 검증 실행

### 5-1. 재조정(base `733c1d3`, merge `6012dc6` 이후)

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B spotless:apply` | 새 테스트 파일만 정리. 팀 파일 변경 없음 |
| `./mvnw -B verify` | BUILD SUCCESS. Tests run **473**, Failures 0, Errors 0, **Skipped 294**(Testcontainers 전부, Docker 없음). 새/기존 단위: `ProfileServiceAcceptanceTest` 9/9, `ProfileRequestParserTest` 7/7, 팀 `ProfileImageServiceTest` 3/3 PASS. spotless:check 통과 |
| `python scripts/hooks/test_hooks.py` | OK |
| `git diff --check` | 출력 없음 |

- 팀 `ProfileImageApiIntegrationTest`·`PostImageLifecycleIntegrationTest`와 새 `ProfileImageExposureCrossCheckIntegrationTest`를 포함한 Testcontainers 테스트는 **로컬에서 하나도 실행되지 않았다**(위 Skipped 294는 전부 로컬 미실행).

### 5-1-CI. 현재 head `116e249` CI

| 실행 | 결과 |
| --- | --- |
| 워크플로 `ci` [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754), pull_request, head `116e249` | success. Tests **473**, Failures 0, Errors 0, **Skipped 0**. `ProfileAcceptanceCrossCheckIntegrationTest` **3/3**, `ProfileImageExposureCrossCheckIntegrationTest` **2/2** PASS |

- 로컬 `verify`와 같은 473건이 CI에서는 Docker가 있어 하나도 건너뛰지 않았다. 따라서 로컬 Skipped 294건은 CI에서 실행·통과했다. 원시 로그는 옮기지 않았다.

### 5-2. 최초 검토(base `3cdc78b`)

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B spotless:apply` 후 `./mvnw -B test -Dtest=ProfileServiceAcceptanceTest,ProfileRequestParserTest,ProfileAcceptanceCrossCheckIntegrationTest,ProfileApiIntegrationTest` | BUILD SUCCESS. 43 run, 0 fail, 0 error, **27 skipped**(Testcontainers 3 + 24, Docker 없음) |
| `./mvnw -B verify` | BUILD SUCCESS. Tests run 407, Failures 0, Errors 0, **Skipped 264**(Testcontainers 전부, Docker 없음). spotless:check 통과 |
| `python scripts/hooks/test_hooks.py` | 15 OK |
| `git diff --check` | 출력 없음 |

- 로컬 Testcontainers 테스트는 **하나도 실행되지 않았다**(Docker 없음). Skipped는 전부 로컬 미실행이다. 이 시점(`3cdc78b`) 결과는 기록으로만 남기며, 현재 head의 CI 결과는 §5-1-CI를 본다.

## 6. PR #19(SCRUM-32) 재조정 검토 — base `733c1d3`

이전 검토(§1~§5, `3cdc78b`)는 PR #19 코드를 포함하지 않는다. 아래는 PR #19 diff(`3cdc78b..733c1d3`, 56파일)를 프로필 범위에서 다시 읽은 결과다.

| 영역 | PR #19 변경 | 기존 인수 판단 영향 |
| --- | --- | --- |
| M-1·M-7 DTO | `ProfileResponses`에 `ProfileImage(profileImageUrl)` 레코드만 추가. `MyProfile`·`PublicProfile` 필드 불변 | 키 집합 단위 테스트 그대로 통과(수정 불필요). 새 통합 테스트로 업로드 후에도 키 집합 불변 확인 |
| 프로필 읽기 쿼리 | `ProfileJdbcRepository.profile`은 여전히 `profile_image_url`만 읽는다. 키는 `lockProfileImage`(M-3·M-4 전용)만 읽음 | 키 비노출을 코드로 확인 + 새 통합 테스트 단언 |
| 통계(D32) | 통계 쿼리 변경 없음. 이미지 작업은 `member` 행만 갱신 | 영향 없음. 새 테스트가 M-3·M-4 전후 네 통계 동일 단언 |
| 소유권 | M-3·M-4는 `/members/me/...`만, `@PreAuthorize`, 서비스가 활성 재확인(401). 삭제는 `profile-images/{memberId}/` 접두어 키만 | 기존 M-9 소유권 판단과 독립. 타인 이미지 변경 경로 없음(코드 확인) |
| M-8·M-9 `thumbnailUrl` | `PostQueryService`가 `PostImageUrls`로 변경(`LEGACY_PUBLIC`/`PRIVATE` 구분) | 프로필 인수 테스트는 썸네일을 단언하지 않음. 게시글 이미지 동작은 SCRUM-32 범위 |
| 스키마 | `member.profile_image_key` 추가, `post_image` 컬럼·CHECK·`post_image_cleanup` 추가 | 기존 교차 검증의 삽입 헬퍼는 이미 `usingColumns`라 새 NOT NULL 기본값 컬럼과 충돌 없음(코드 확인, CI [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754)에서 실행·통과) |

**새 기능 범위(SCRUM-32, 이 작업에서 재구현·확정하지 않음)**: M-3·M-4 업로드·교체·해제, 오류 코드 `INVALID_IMAGE`·`IMAGE_TOO_LARGE`·`IMAGE_STORAGE_UNAVAILABLE`, multipart 전역 처리, R2/local/none 저장소, P-3·P-9 게시글 이미지.

**Notion 대조(35 API 명세 v2 §2·§3, 2026-12-02 읽기 전용)**

| 명세 | 구현 | 판정 |
| --- | --- | --- |
| M-3 PUT multipart `file` → 200 `{profileImageUrl}`, 오류 3종 | 일치 | 일치 |
| M-4 DELETE → 204 | 일치(이미지 없어도 204) | 일치 |
| 탈퇴 작성자 `profileImageUrl:null` | `PostQueryService` 마스킹 | 일치(새 테스트, 상태 모사) |
| "교체·삭제에서 DB 연결 해제와 **파일 정리 작업 기록을 함께 커밋**하고 R2 삭제를 재시도" | 프로필은 커밋 뒤 즉시 삭제, 실패 시 **로그만**(정리 기록·재시도 없음). 게시글 이미지는 `post_image_cleanup` 대기열 사용 | **불일치(F4)**. 팀 `docs/db/profile.md` §6이 "고아 객체 정리 주기·복구 D11 미결"로 명시. 이 작업에서 정하지 않음 |
| 장당 20MB | 20,000,000바이트(D11 확정 전 공통 하한) | 명세도 "기준안"이라 미결 |
| 탈퇴 시 프로필 이미지 연결 해제(M-6) | M-6 미구현(W13) | 미구현, 새 테스트는 키·URL 잔존 상태에서 노출만 확인 |

**추가 발견**

| # | 분류 | 내용 | 처리 |
| --- | --- | --- | --- |
| F4 | 명세-구현 차이(정책 미결) | 위 표: 프로필 이미지 이전 객체 삭제 실패 시 정리 기록·재시도 없음 | 팀/D11 결정. SCRUM-32 후속 여부 마스터 판단 |
| F5 | 관찰 | 탈퇴 회원 행에 `profile_image_key`·URL이 남을 수 있다(M-6 미구현). 응답에서는 가려진다 | W13 구현 시 해제·객체 정리 확인 |

Jira 재조회(읽기 전용, 2026-12-02): W08 SCRUM-22 완료, W15 SCRUM-29 완료, W19 SCRUM-33 **해야 할 일**(하위 SCRUM-63 완료로 바뀜, SCRUM-64 해야 할 일), W23 SCRUM-37 **진행 중**, W18 SCRUM-32 진행 중(PR #19 dev 병합), W13 SCRUM-27 해야 할 일.

인수 판정은 바뀌지 않는다: §1의 W19·W23 선행 미완료로 **인수 완료를 주장하지 않는다**. PR #19 이후 운영 결함은 단위 테스트, 코드 확인, CI [`46797332754`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46797332754)(head `116e249`, 473건 통과)에서 찾지 못했다.

남은 미결(CI 통과와 무관):

- W19(SCRUM-33)·W23(SCRUM-37) 완료 선행 미완료(F2).
- D13 자기소개 규칙 미정(F3).
- 프로필 이미지 이전 객체 정리 기록·재시도 부재(F4, D11). 후속: [SCRUM-36 프로필 이미지 정리 후속](SCRUM-36-profile-image-cleanup.md)에서 교체·해제 경로를 구현했다(CI 통합 확인 전).
- 탈퇴(M-6, W13 SCRUM-27) 미구현: 실제 탈퇴 연동(관계·좋아요 삭제, 프로필 이미지 해제)은 상태 모사로만 검증됐다(F1·F5).
