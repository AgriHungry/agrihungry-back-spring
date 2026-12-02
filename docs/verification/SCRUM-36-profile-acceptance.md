# SCRUM-36 프로필·내 글·좋아요한 글 API 인수 검토 (M-1·M-2·M-7~M-9)

> 독립 검토 기록이다. 테스트·문서만 추가했고 운영 코드는 바꾸지 않았다. 정책은 확정하지 않으며 마스터 검토 대상이다.

- 기준 커밋: `3cdc78b`(origin/dev 최신, SCRUM-64·SCRUM-37 병합 후). 프로필 구현은 PR #13(`34025cf`, dev 병합 2026-12-01, 체크 `ci` SUCCESS [`46578875615`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46578875615)).
- 근거(읽기 전용 조회, 2026-12-02): Jira SCRUM-36 완료 기준·링크, Notion 35 API 명세 v2 §0·§2·§3, 15 설계 착수 전 결정 사항(D13·D32·D01/D25), `docs/db/profile.md`.
- 범위 밖: Docker 실행, 기존 DB·서버, Jira/Notion 쓰기, push·PR.

## 1. 완료 기준 대조

| Jira 완료 기준 | 구현 | 근거 | 판정 |
| --- | --- | --- | --- |
| 공개·본인 응답과 통계를 구분 | M-1 `MyProfile`만 `email`·`socialProviders`·`hasPassword`·`role`·`createdAt`(+09:00). M-7 `PublicProfile`은 API v2 §2 목록 + `isMe`·`isFollowing`, `joinedAt` KST 날짜. 네 통계는 한 쿼리(`ProfileJdbcRepository.profile`)를 공유(D32 확정) | 팀 `ProfileApiIntegrationTest` 24건(응답 키 집합 고정 포함). 새 단위 테스트가 두 DTO의 직렬화 키를 API v2와 정확히 대조, 실제 API 교차 검증(§3) | **충족**(CI 확인 대기, §5) |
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
| `member/service/ProfileServiceAcceptanceTest` 9건 | 단위(Mockito, Docker 불필요) | M-1·M-7 직렬화 키 집합이 API v2와 정확히 일치·공개 응답이 소셜 제공자를 읽지 않음, 두 응답 통계 동일, KST 날짜/오프셋(UTC 날짜가 다른 시각으로), 게스트·본인 `isFollowing` 강제 false, 탈퇴·미존재 404(M-8 글 미조회)·본인 401(M-2 쓰기 없음), M-9 거부 시 저장소 무접촉, 본인 ID·offset·범위 밖 페이지 ID 미조회 | 로컬 **PASS 9/9** / CI 미실행(push 안 함) |
| `member/controller/ProfileRequestParserTest` 7건 | 단위 | 생략 vs `null` 구분, `nickname:null` 400, 알 수 없는 키(`email`·`role`·`memberId`·`postCount`) 무시, bio 가안 상한·문자(D13 미정으로 표시), 두 필드 오류 동시 보고 | 로컬 **PASS 7/7** / CI 미실행 |
| `member/ProfileAcceptanceCrossCheckIntegrationTest` 3건 | Testcontainers | 실제 P-7·P-8·재좋아요·P-6 뒤 M-1/M-7(게스트·회원) `postCount`·`receivedLikeCount` = M-8 `totalElements`·`likeCount` 합 = P-1 합, 각 회원 M-9 즉시 반영. 실제 M-12·M-13 뒤 M-7 `isFollowing`·`followerCount` = M-12 응답 = M-1 / M-11 개수, 조회자 `followingCount`, 게스트 false. 타인 좋아요 목록 경로 404 `RESOURCE_NOT_FOUND`(게스트·타인·본인 토큰), `?memberId=` 등으로 소유자 변경 불가 | 로컬 **미실행**(Docker 없음, `disabledWithoutDocker`로 SKIPPED) / CI 미실행 |

중복 회피: 팀 `ProfileApiIntegrationTest`(직접 삽입 기반 24건), SCRUM-64 `PostEngagementCrossCheckIntegrationTest`(동시 좋아요 8건 → M-7, 삭제 글 섞인 개수), SCRUM-37 `FollowAcceptanceCrossCheckIntegrationTest`(M-12/M-7/M-11 팔로워 수)와 겹치는 단언은 넣지 않았다. 새 통합 테스트는 **순차적 상태 변화**(취소·재좋아요·삭제·해제) 후 프로필 쪽 반영과 M-9 경로 소유권만 본다.

## 4. 발견 사항

| # | 분류 | 내용 | 처리 |
| --- | --- | --- | --- |
| — | 운영 결함 | 코드 검토와 로컬 단위 테스트에서 운영 결함은 **찾지 못했다**. 단, 새 Testcontainers 3건은 로컬에서 실행되지 않았으므로 실제 API 연동 결과는 CI 확인 전까지 미검증이다 | CI 실행 후 판단 |
| F1 | 관찰(정책 의존) | `receivedLikeCount`·P-1 `likeCount`는 탈퇴 회원이 남긴 좋아요와 자기 글 좋아요를 센다. API v2의 "유효 좋아요"와는 W13이 탈퇴 시 좋아요를 삭제해야 일치한다. 두 값은 서로 일치하므로 D32 위반은 아니다 | W13 구현 시 재확인. 자기 좋아요 허용 여부는 팀 판단 |
| F2 | 미충족 기준 | 완료 선행 W19(SCRUM-33)·W23(SCRUM-37) Jira 미완료(§1) | 팀/선행 작업 완료 대기 |
| F3 | 미결 정책 | D13 미정. bio 규칙은 가안이며 새 파서 테스트도 가안으로 표시 | 팀 결정 후 파서·테스트 갱신 |

## 5. 검증 실행

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B spotless:apply` 후 `./mvnw -B test -Dtest=ProfileServiceAcceptanceTest,ProfileRequestParserTest,ProfileAcceptanceCrossCheckIntegrationTest,ProfileApiIntegrationTest` | BUILD SUCCESS. 43 run, 0 fail, 0 error, **27 skipped**(Testcontainers 3 + 24, Docker 없음) |
| `./mvnw -B verify` | BUILD SUCCESS. Tests run 407, Failures 0, Errors 0, **Skipped 264**(Testcontainers 전부, Docker 없음). spotless:check 통과 |
| `python scripts/hooks/test_hooks.py` | 15 OK |
| `git diff --check` | 출력 없음 |

- 로컬 Testcontainers 테스트는 **하나도 실행되지 않았다**(Docker 없음). Skipped는 전부 로컬 미실행이다. 새 통합 테스트는 CI에서만 검증될 수 있으며, push·PR은 이 작업 범위 밖이라 CI 결과가 없다.
