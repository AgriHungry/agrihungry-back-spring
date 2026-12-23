# SCRUM-81 BE 회귀 공백 보강 후속 (2026-12-08)

> 후속 결과 (2026-12-23 기준): §3의 공백 4(OpenAPI)는 12/08 8개 연산 보강에 이어 12/18 PR #132로 나머지 `/api/**` 연산까지 보강해 더는 열려 있지 않다. [근거](SCRUM-81-openapi-remaining-2026-12-14.md), [PR #132](https://github.com/AgriHungry/agrihungry-back-spring/pull/132)

- 기준: 브랜치 `test/SCRUM-81-auth-regression-gaps`, 출발점 `origin/dev` `1caab754005cfd104121f83f08a1810ac83eb978`(PR #106 병합). 작성일 2026-12-08.
- 대상: [`SCRUM-81-pre-qa-regression-2026-12-08.md`](SCRUM-81-pre-qa-regression-2026-12-08.md) §2의 공백 1·2·3. 공백 4(OpenAPI)는 이번 범위가 아니다.
- 성격: **테스트만** 추가·보강했다. 제품 코드, API 계약, 설정, 기존 기록의 결과는 바꾸지 않았다.
- 계약 기준(마스터 전달, Notion API v2): 보호 요청은 Redis 라이브 세션과 활성 DB 회원을 확인한다. 살아 있는 세션의 만료 access는 401 `AUTH_TOKEN_EXPIRED`, 무효·폐기는 401 `AUTH_UNAUTHORIZED`, 권한 없음은 403 `AUTH_FORBIDDEN`이다. 가입은 자동 로그인하지 않고, 로그아웃은 현재 기기만 닫으며, 재발급 회전·재사용 규칙은 그대로다.

## 1. 실행 결과

작성 세션(Claude)은 명령 실행 권한이 없어 직접 돌리지 않았다. 아래는 Codex가 독립 실행한 결과다(2026-12-08, JDK 25, Testcontainers MySQL·Redis).

```powershell
.\mvnw.cmd -B '-Dtest=AuthIntegrationTest,PostApiIntegrationTest,MemberSignupIntegrationTest' verify
```

| 묶음 | 결과 |
| --- | --- |
| `AuthIntegrationTest`(새 메서드 1개 포함) | 35 통과 |
| `PostApiIntegrationTest`(새 메서드 1개, 보강 2개 포함) | 30 통과 |
| `MemberSignupIntegrationTest`(변경 없음, 가입 계약 대조용) | 16 통과 |
| 합계 | **81 통과**, 실패·오류·건너뜀 0 |
| JAR·Boot repackage | 성공 |
| Spotless(`verify` 마지막 단계) | **FAIL**(변경한 테스트 파일 2개의 줄바꿈). 그래서 이 첫 `verify`는 형식 검사에서 실패로 끝났다 |

- Spotless 실패 뒤 Codex가 알려 준 줄바꿈만 손으로 고쳤다(`AuthIntegrationTest`의 `rotatedClaims` 대입과 회전 access `expired()` 단언, `PostApiIntegrationTest.problem`의 `content()` 체인). 로직은 바꾸지 않았다.
- 최종 재확인(Codex, 별도 실행): `.\mvnw.cmd -B spotless:check` **BUILD SUCCESS**, 487개 파일 중 수정 필요 0(2개 clean, 485개 cached).
- 수정본과 테스트를 실제로 돌린 Java 스냅샷 2개를 `git diff --no-index --ignore-all-space --ignore-blank-lines`로 비교한 결과 차이가 없었다. 공백만 바뀌었으므로 위 81개 통과는 그대로 유효하고 테스트는 다시 돌리지 않았다. `git diff --check`도 통과했다.
- 정리하면: 첫 `verify`에서 테스트 81개와 JAR·repackage는 성공했지만 형식 검사는 실패했다. 줄바꿈을 고친 뒤 별도로 돌린 `spotless:check`는 성공했다. 전체 `verify`를 다시 돌린 것은 **아니다**.

## 2. 공백별 보강

| # | 공백 | 테스트 | 무엇을 단언하나 |
| --- | --- | --- | --- |
| 1 | 일반 가입 → 같은 회원 로그인 → 재발급 → 로그아웃 단일 흐름 | `AuthIntegrationTest.signupThenLoginRefreshLogout_sameMember` (새 메서드) | `POST /api/v1/members`(HTTP, DB 직접 삽입 아님) 201·`Set-Cookie` 없음·`Location`, 새 회원 행(USER·ACTIVE·auth_version 0, 미리 넣은 회원과 다른 id), 동의 행(terms·privacy·marketing 1, `accepted_at` 있음, `document_version` NULL), Redis 세션 없음(자동 로그인 없음). 같은 이메일·비밀번호 로그인의 refresh 쿠키 속성과 access 클레임(새 회원 id·sid·버전), Redis 해시·회원 인덱스. 5분 뒤 재발급: 같은 sid에 새 refresh·새 access, 이전 해시는 `used`. 회전된 자격 증명으로 로그아웃 204·쿠키 삭제, 세션·`used` 삭제, 인덱스에는 같은 회원의 다른 기기만 남음. 로그아웃 뒤 **아직 만료 전인** 회전 전·후 access 둘 다 401 `AUTH_UNAUTHORIZED`, 회전 전·후 refresh 둘 다 401 `AUTH_UNAUTHORIZED`. 다른 기기 access·refresh는 계속 동작, 회원 행은 ACTIVE·버전 0 그대로 |
| 2 | 게시글 쓰기 경로의 만료 토큰 | `PostApiIntegrationTest.writes_expiredLiveSessionTokenIsRejectedBeforeWrite` (새 메서드) | 로그인으로 만든 **실제** 세션(Redis 해시의 memberId·authVersion 확인)의 sid·버전으로 `AccessTokenService.issue`가 발급한 토큰을, 테스트 시계(`MutableClock`)를 exp 정각으로 옮겨 만료시킨다(sleep·제품 시계 변경 없음). 작성·수정·삭제 모두 401 ProblemDetail(`application/problem+json`, `status` 401, `code` `AUTH_TOKEN_EXPIRED`), 게시글 수 그대로, 대상 글 행(작성자·분류·품목·제목·본문·`edited_at`·`updated_at`·`deleted_at`) 그대로, 세션 그대로. 대조로 같은 토큰을 exp 1초 전 시각에 쓰면 수정 200이므로, 401의 원인이 세션·버전이 아니라 만료뿐임을 보인다 |
| 3 | 관리자 수정 403·강등 관리자 삭제 403의 `code` | `PostApiIntegrationTest.update_ownerOnly`, `PostApiIntegrationTest.delete_adminRoleReadFromDatabase` (기존 메서드 보강) | 두 403 모두 ProblemDetail(`application/problem+json`, `status` 403, `code` `AUTH_FORBIDDEN`)과 글 행 전체 보존을 단언한다. 수정은 ADMIN도 타인 글을 못 바꾸고, 삭제는 토큰이 아니라 DB의 현재 역할(USER로 강등)로 판단한다는 기존 계약을 그대로 따른다 |

### 판단 근거와 경계

- 공백 1은 기본 테스트 설정(승인 문서 버전 없음)에서 `documentVersion` 없이 필수 동의를 보내는 기존 가입 계약을 따른다(`MemberSignupIntegrationTest.signUp_success_persistsMemberAndConsent_withoutAuth`와 같다). 버전 필수 모드는 `SignupDocumentVersionIntegrationTest`가 따로 다루며, 이 흐름과 결합해 검증하지는 않았다. SMTP·외부 키는 쓰지 않는다.
- 공백 2는 세션이 없거나 폐기된 토큰을 쓰지 않는다. 그런 토큰은 계약상 `AUTH_UNAUTHORIZED`이고 이미 `AuthIntegrationTest.bearer_expired_splitsOnLiveSession`이 공통 필터에서 분리를 단언한다.
- 공백 3은 이미 있던 상태·행 단언을 지우지 않고 더 강하게 했다. 다른 회원 403 줄은 원래부터 `AUTH_FORBIDDEN`을 단언하고 있어 그대로 두었다.
- 새 흐름은 `AuthIntegrationTest`의 기존 도우미(`login`·`loginOk`·`refresh`·`logout`·`tokensFrom`·`expectProtected`·`MutableClock`)를 그대로 썼다. 가입한 회원에 대해 로그인·회전 쿠키 속성(HttpOnly·SameSite·Path·Max-Age)과 로그아웃 쿠키 삭제는 **다시 단언한다**. 반면 Redis TTL 세부, refresh 재사용 감지(`AUTH_REFRESH_REUSED`), 동시 재발급은 별도 기존 테스트(`refresh_rotates`·`refresh_reuse_killsOnlyThatSession`·`refresh_concurrent_oneWins`)에 맡기고 새로 구현하지 않았다.

## 3. 남은 일

1. §2 공백 4(OpenAPI의 엔드포인트별 오류 상태·code)는 **열려 있다**. `/v3/api-docs` 생성 문서를 아직 확인하지 않았다.

> **후속(2026-12-08 추가):** 공백 4 중 8개 연산(A-4·A-5·A-6, P-1·P-2·P-4·P-5·P-6)의 생성 문서 확인과 보강은 [`SCRUM-81-openapi-contract-2026-12-08.md`](SCRUM-81-openapi-contract-2026-12-08.md)에 기록한다. 나머지 연산은 여전히 열려 있다. 위 내용은 당시 기록 그대로 둔다.

**판정 경계.** MockMvc와 Testcontainers만 쓰는 BE 단독 테스트다. 실제 FE·브라우저·HTTPS·소셜 제공자·SMTP·R2·배포 환경은 증명하지 않으며, SCRUM-55 통합 인수나 최종 QA 판정이 아니다. 대상 환경 검증: **NOT PERFORMED**.
