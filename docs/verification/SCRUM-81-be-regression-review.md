# SCRUM-81 BE 방어적 회귀 검토

> 후속 결과 (2026-12-23 기준): §4의 공백 1~3은 2026-12-08에 테스트로 보강했고([`SCRUM-81-regression-gap-followup-2026-12-08.md`](SCRUM-81-regression-gap-followup-2026-12-08.md)), 공백 4(OpenAPI의 엔드포인트별 오류 상태·code)는 12/08 8개 연산([`SCRUM-81-openapi-contract-2026-12-08.md`](SCRUM-81-openapi-contract-2026-12-08.md))에 이어 12/18 PR #132로 나머지 `/api/**` 연산까지 보강했다([`SCRUM-81-openapi-remaining-2026-12-14.md`](SCRUM-81-openapi-remaining-2026-12-14.md), [PR #132](https://github.com/AgriHungry/agrihungry-back-spring/pull/132)). 아래 본문은 12/02 기준 기록 그대로 둔다.

- 기준: `docs/SCRUM-81-be-regression-review` `0a99ecb`(`origin/dev`와 동일), 검토일 2026-12-02, 담당 Lee
- 범위: 정상 인증 수명주기, 게시글 소유자 권한, 공개한 오류 계약에 대한 **기존 테스트 매핑**. 소스·테스트·계약 문서를 읽기만 했다. 코드 변경, 외부 대상 트래픽, commit·push는 없다.
- 규칙: 저장소에 `CLAUDE.md`·`AGENTS.md`는 없어 `README.md`와 PR 템플릿을 따랐다. ECC는 이 저장소에 없어 형제 저장소 `agrihungry-ml`(worktree `herring`)의 `.claude` 고정본(revision `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`, `verification-loop/SKILL.md` SHA-256이 `ECC-PROVENANCE.md`와 일치)을 읽고, diff 검토와 로컬·대상 환경 분리 보고만 적용했다.
- **Codex 독립 검증:** 기존 테스트 92개를 실행했다. 아래 표는 전체 테스트 매핑이며, 실행한 네 클래스와 결과는 5절에 기록했다.
- **2026-12-08 갱신:** 이 문서는 12/02 `0a99ecb` 기준 기록으로 그대로 둔다. `aa54809` 기준 사전 회귀 매핑과 §4 공백 재확인은 [`SCRUM-81-pre-qa-regression-2026-12-08.md`](SCRUM-81-pre-qa-regression-2026-12-08.md)에 있다. 92개 결과는 12/02 증거일 뿐 현재 커밋의 결과가 아니다.

## 1. 정상 인증 수명주기

계약: `docs/db/member-auth.md` "W08 구현 계약". `AuthIT` = `auth/AuthIntegrationTest`.

| 단계 | 기존 테스트 |
| --- | --- |
| 가입 | `MemberSignupIntegrationTest.signUp_success_persistsMemberAndConsent_withoutAuth` |
| 로그인 | `AuthIT.login_success`, `login_failures_areGeneric`, `login_invalidInput`, `login_successDoesNotConsumeLimit` |
| 보호·선택 인증 | `AuthIT.bearer_protectedAndOptional`, `bearer_roles` |
| access 만료·세션 유효성 | `AuthIT.bearer_expired_splitsOnLiveSession`, `bearer_live_requiresRedisAndMysql` |
| 재발급 | `AuthIT.refresh_rotates`, `refresh_reuse_killsOnlyThatSession`, `refresh_concurrent_oneWins`, `refresh_unauthorized_cases`, `refresh_inactiveOrVersionMismatch` |
| 로그아웃 | `AuthIT.logout_currentDeviceOnly`(폐기 후 access 401, 다른 기기 유지, 반복 204), `logout_byRefreshOnly_andExpiredAccess`, `logout_expiredAccessAlone_cannotRevoke`, `logout_collision` |
| 브라우저 요청 조건·쿠키 | `AuthIT.credentialedRequests_originContentTypeBody`, `cors_preflightAndExposedHeaders`, `logout_withoutCookie_allowsMissingOrigin`, `RefreshCookieFactoryTest` |
| 토큰 형식 | `AccessTokenServiceTest`, `RefreshTokenCodecTest` |

## 2. 게시글 소유자 권한

계약: `docs/db/community.md` §5.2~5.6, §7.1. 서버 판정은 `post/service/PostCommandService`.

| 동작 | 허용 | 기존 테스트 (`post/PostApiIntegrationTest`) |
| --- | --- | --- |
| 작성 | 활성 회원 | `create_success`, `create_requiresAuthentication` |
| 수정 | 작성자만(관리자 403) | `update_ownerOnly`, `update_missingOrDeleted` |
| 삭제 | 작성자·ADMIN | `delete_permissionsAndPreservation` |
| 최신 회원 상태·역할 | DB 기준 | `writes_rejectWithdrawnActorInsideService`, `writes_withdrawnTokenIsRejected`, `delete_adminRoleReadFromDatabase` |
| 화면 권한 표시 | `isMine`·`canDelete` | `detail_viewerFlags` |
| 첨부 이미지 소유 | 본인 업로드·해당 글 | `update_foreignImageIsRejectedAtomically`; `PostImageLifecycleIntegrationTest.preview`, `createRejectsForeignAndExpired`, `updateRejectsForeignAtomically`, `cancel` |
| 좋아요 | 인증 회원 | `PostEngagementIntegrationTest.like_requiresAuthentication`, `like_deletedOrMissingPostIsNotFound` |

## 3. 공개한 오류 계약

형식: RFC 9457 ProblemDetail + `code`(`global/exception/ErrorCode`).

| 상태·code | 기존 테스트 |
| --- | --- |
| 본문 필드(`type`·`title`·`status`·`detail`·`instance`·`code`·`errors`) | `CommonContractWebMvcTest.Errors.body_invalid_problemDetail`; 필터 단계는 `ErrorResponseWriterTest` |
| 400 `INVALID_INPUT`·`INVALID_CURSOR` | `CommonContractWebMvcTest`, `AuthIT.login_invalidInput`, `PostApiIntegrationTest.create_validation` |
| 401 `AUTH_INVALID_CREDENTIALS`·`AUTH_UNAUTHORIZED`·`AUTH_TOKEN_EXPIRED`·`AUTH_REFRESH_REUSED` | §1의 `AuthIT`, `PostApiIntegrationTest.detail_optionalAuth`, `detail_expiredToken` |
| 403 `AUTH_FORBIDDEN` | `AuthIT.bearer_roles`, `PostApiIntegrationTest.update_ownerOnly`, `delete_permissionsAndPreservation` |
| 404 `POST_NOT_FOUND`·`ITEM_NOT_FOUND`·`IMAGE_NOT_FOUND`·`RESOURCE_NOT_FOUND` | `PostApiIntegrationTest.detail_notFound`, `create_itemAndImageRules`, `PostImageLifecycleIntegrationTest`, `AgrihungryApplicationTests.unknownPath_problemDetail` |
| 405·406·415·500 | `CommonContractWebMvcTest.Errors`(`unexpected_hidesInternals` 포함) |
| 429 `TOO_MANY_REQUESTS`+`Retry-After` | `AuthIT.login_emailLimit`, `login_ipLimit_ignoresForwardedFor`, `availability_sharedIpLimit` |
| 503 `AUTH_STATE_UNAVAILABLE`·`AUTH_REFRESH_OUTCOME_UNKNOWN` | `AuthIT.refresh_503Split`, `bearer_redisDown_is503ForProtectedOnly`, `logout_redisUncertain_is503`, `RedisFailureTest` |

회원·팔로우·댓글·알림의 도메인 코드는 이번 범위에서 개별 매핑하지 않았다.

## 4. 확인한 공백 (후속 후보, 결함 판정 아님)

1. 가입 API → 로그인 → 재발급 → 로그아웃을 하나로 잇는 테스트는 매핑한 인증·가입 테스트에서 찾지 못했다. `AuthIT`는 회원을 DB에 직접 넣는다.
2. `PostApiIntegrationTest.create_requiresAuthentication`은 표시 이름에 ‘만료’가 있지만 본문은 토큰 없음·불량만 확인한다. 게시글 쓰기 경로의 `AUTH_TOKEN_EXPIRED` 직접 확인은 찾지 못했다(공통 처리는 `AuthIT`, 게시글 상세는 `detail_expiredToken`).
3. `update_ownerOnly`의 관리자 403과 `delete_adminRoleReadFromDatabase`는 상태만 확인하고 `code`는 확인하지 않는다.
4. OpenAPI 테스트(`AgrihungryApplicationTests.openApi_isServed`)는 문서 제공과 Bearer 스킴만 확인한다. 엔드포인트별 오류 상태·`code`가 OpenAPI에 실렸는지는 검증하지 않으며, 이번 매핑의 계약 기준은 `docs/db/*.md`와 `ErrorCode`다.
5. `member-auth.md` "남은 작업·주의"의 ‘Maven·테스트를 실행하지 못했다’는 W08 작성 당시 문구다. 이후 로컬 실행 기록은 `SCRUM-75-auth-deployment-review.md` §6에 있으나 현재 커밋의 증거를 대신하지 않는다.

## 5. 독립 실행과 판정 경계

Codex 독립 실행(JDK 25, Docker Testcontainers):

```powershell
.\mvnw.cmd "-Dtest=AuthIntegrationTest,PostApiIntegrationTest,CommonContractWebMvcTest,RedisFailureTest" test
```

- 통합 테스트 다수가 `@Testcontainers(disabledWithoutDocker = true)`이므로 실행 수와 함께 **skipped 수**를 확인해야 한다.
- 결과는 인증 통합 34개, 게시글 API 29개, 공통 HTTP 계약 24개, Redis 실패 처리 5개로 총 92개 통과다. 실패·오류·건너뜀은 모두 0개다. 전체 Maven verify는 실행하지 않았다.

**SCRUM-55 통합 인수는 별개다.** 이 문서의 테스트 매핑이나 BE 단독 `verify`가 성공해도 SCRUM-55 통합 인수를 수행하거나 통과한 것이 아니다. 테스트는 `test` 프로필과 MockMvc·Testcontainers 기반이라 실제 FE·브라우저·HTTPS·배포 환경을 증명하지 않는다. 대상 환경 검증: **NOT PERFORMED**.
