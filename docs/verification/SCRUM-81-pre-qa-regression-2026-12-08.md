# SCRUM-81 BE 사전 회귀 매핑 (2026-12-08)

> 후속 결과 (2026-12-23 기준): §2 공백 1~3은 12/08 테스트 보강으로, 공백 4는 12/08 8개 연산에 이어 12/18 PR #132의 나머지 연산 보강으로 모두 처리했다(§2 안의 후속 표기는 당시 시점 그대로다). [근거](SCRUM-81-openapi-remaining-2026-12-14.md), [PR #132](https://github.com/AgriHungry/agrihungry-back-spring/pull/132)

- 기준: `docs/SCRUM-81-regression-refresh`, `origin/dev` `aa548098df145e26364ff1e24735813773b6f9a4`(PR #104 병합). 작성일 2026-12-08, 담당 이영후.
- 성격: SCRUM-55 최종 통합 인수 **전**에 BE 인증·권한·실패 경계를 기존 테스트에 다시 매핑하고 일부를 실행한 **사전 회귀(pre-QA)** 기록이다. 최종 통합 인수, 브라우저·운영 QA, Jira 완료 판정이 아니다. 선행 작업(SCRUM-28·45·48·51·54)이 끝나지 않았으므로 최종 판정은 그 뒤에 따로 한다.
- 방법: Claude가 소스·테스트 본문·계약 문서를 읽어 매핑하고, Codex가 4절의 A·B·C 묶음을 독립 실행했다. 제품 코드·테스트는 바꾸지 않았고 새 테스트도 만들지 않았다.
- 이전 기록: 2026-12-02 매핑과 92개 실행 결과는 [`SCRUM-81-be-regression-review.md`](SCRUM-81-be-regression-review.md)에 그대로 둔다. 그 결과는 `0a99ecb` 시점의 증거다.
- PR #104 병합 후 dev CI: [run 48053156761](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/48053156761) `aa548098df145e26364ff1e24735813773b6f9a4`에서 **success**(마스터가 API로 확인).

## 0. 상태 표기

| 표기 | 뜻 |
| --- | --- |
| **실행함 PASS(A/B/C)** | 이 커밋에서 4절의 해당 묶음으로 실행해 통과했다. A·B·C 합계 160개, 실패·오류·건너뜀 0. |
| **소스매핑만** | 테스트 본문을 읽고 단언을 확인했지만 이번에는 실행하지 않았다. |
| **미검증** | 이번 매핑·검색 범위에서 이 단언을 하는 기존 테스트를 찾지 못했다. 테스트가 없다는 것이 제품 결함을 뜻하지는 않는다. |

한 줄에 두 테스트가 있고 상태가 다르면 각각 적었다.

실행 방식 구분: **TC** = 실제 MySQL·Redis(Testcontainers) + MockMvc, **HTTP** = 실제 Tomcat 임의 포트·TCP(`RANDOM_PORT`), **슬라이스** = `@WebMvcTest`(보안 필터 끔, 테스트 전용 컨트롤러), **단위** = Spring 없음. 고장 주입은 **spy**(`@MockitoSpyBean`이 예외를 던짐), **proxy**(`RedisFaultProxy` TCP 중계), **pause**(Docker 컨테이너 일시정지), **CHECK**(테스트 중 MySQL 제약 추가), 가짜 외부는 **fakeOIDC**(loopback `FakeOidcProvider`, RS256·JWKS), **fakeRevoke**(loopback `FakeRevocationServer`), **mailCapture**(`CapturingPasswordResetMailer`, 메모리), **recStorage**(메모리 기록 저장소).

## 1. 매핑표

클래스 줄임: `AuthIT`=`auth/AuthIntegrationTest`, `PostIT`=`post/PostApiIntegrationTest`, `ImgIT`=`post/PostImageLifecycleIntegrationTest`, `WdIT`=`member/MemberWithdrawalIntegrationTest`, `RedisOutIT`=`auth/RefreshRedisOutageIntegrationTest`, `CC`=`global/support/CommonContractWebMvcTest`.

### 1.1 인증·세션·단일/전체 폐기

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| 로그인 200, refresh 쿠키 속성, Redis에는 해시만 | `AuthIT.login_success` | TC | 실행함 PASS(A) |
| 실패 4종이 같은 401 `AUTH_INVALID_CREDENTIALS`·같은 본문 | `AuthIT.login_failures_areGeneric` | TC | 실행함 PASS(A) |
| 보호 경로 401 `AUTH_UNAUTHORIZED`+`WWW-Authenticate`, 선택 경로 통과 | `AuthIT.bearer_protectedAndOptional` | TC | 실행함 PASS(A) |
| 만료 access: 세션·회원·버전이 살아 있을 때만 `AUTH_TOKEN_EXPIRED`, 아니면 `AUTH_UNAUTHORIZED` | `AuthIT.bearer_expired_splitsOnLiveSession` | TC | 실행함 PASS(A) |
| 재발급 회전·TTL, 재사용 401 `AUTH_REFRESH_REUSED`로 그 세션만 폐기, 동시 재발급 하나만 성공 | `AuthIT.refresh_rotates`, `AuthIT.refresh_reuse_killsOnlyThatSession`, `AuthIT.refresh_concurrent_oneWins` | TC | 실행함 PASS(A) |
| 단일 폐기: 로그아웃은 현재 기기만, 다른 기기 유지, 반복 204 | `AuthIT.logout_currentDeviceOnly`, `AuthIT.logout_collision`, `AuthIT.logout_verifiesPresentedHash` | TC | 실행함 PASS(A) |
| 전체 폐기(비밀번호 변경): 현재 세션만 새 버전, 다른 세션 access·refresh 401 | `auth/PasswordChangeIntegrationTest.success_promotesCurrentSessionOnly` | TC | 소스매핑만 |
| 전체 폐기(탈퇴): 모든 기기 Redis 세션 삭제, 이전 access·refresh 401, 다른 회원 유지 | `WdIT.endpointRunsWholeLifecycle` | TC | 실행함 PASS(B) |
| Redis 장애 503 `AUTH_STATE_UNAVAILABLE`(조회·로그아웃·로그인), 쿠키 안 건드림 | `AuthIT.bearer_redisDown_is503ForProtectedOnly`, `AuthIT.logout_redisUncertain_is503`, `AuthIT.login_rateStoreDown_is503`, `AuthIT.refresh_503Split`(앞 절반) | TC+spy | 실행함 PASS(A) |
| 회전 명령 후 불명 503 `AUTH_REFRESH_OUTCOME_UNKNOWN`, 쿠키 안 건드림 | `AuthIT.refresh_503Split`(뒤 절반) | TC+spy | 실행함 PASS(A) |
| 저장소 계층의 503 분리(조회·생성·폐기 vs 회전) | `auth/session/RedisFailureTest.storeFailures_areStateUnavailable`, `RedisFailureTest.rotateFailure_isOutcomeUnknown` | 단위 | 실행함 PASS(A) |
| 실제 TCP: 응답 없음·정지·연결 전 정지는 `AUTH_STATE_UNAVAILABLE` | `RedisOutIT.hungRedis_isStateUnavailableWithinFeLimit`, `RedisOutIT.stoppedRedis_isStateUnavailableWithinFeLimit`, `RedisOutIT.hungRedisWithoutConnection_isStateUnavailableWithinFeLimit` | TC+proxy | 소스매핑만 |
| 실제 TCP: 회전 응답 유실은 `AUTH_REFRESH_OUTCOME_UNKNOWN`이고 같은 쿠키 재시도는 401 `AUTH_REFRESH_REUSED`. 늦은 회전 적용, 포기한 명령 미재실행, 두 번 대기도 FE 제한 안 | `RedisOutIT.rotationReplyMissing_isOutcomeUnknownAlthoughRotated`, `RedisOutIT.lateRotation_isAppliedAfterOutcomeUnknown`, `RedisOutIT.redisLostBeforeRotation_staysOutcomeUnknownAndAbandonedCommandIsNotReplayed`, `RedisOutIT.slowLookupThenMissingRotationReply_staysWithinFeLimit` | TC+proxy | 소스매핑만 |
| 회전 직후 끊겨 라이브러리가 같은 명령을 다시 보내도 재사용 아님 | `RedisOutIT.rotationRetransmittedAfterDisconnect_isNotTreatedAsReuse` | TC+proxy | 소스매핑만 |

"불명 응답 뒤 자동 재시도 금지"의 BE 쪽 근거는 `RedisOutIT.rotationReplyMissing_isOutcomeUnknownAlthoughRotated`다(재시도하면 재사용으로 판정돼 세션이 닫힌다). 이 패스에서는 실행하지 않았다. FE가 실제로 재시도하지 않는지는 BE 테스트 범위 밖이다.

### 1.2 가입·소셜 이메일·탈퇴·제공자 재시도·재가입

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| 일반 가입 201, 동의 저장 | `member/controller/MemberSignupIntegrationTest.signUp_success_persistsMemberAndConsent_withoutAuth` | TC | 소스매핑만 |
| 소셜 이메일 A-13→A-14→A-9: 202·204·201, 증명 한 번만 소비, 재로그인 SUCCESS | `auth/SocialSignupEmailIntegrationTest.happyPath` | TC+fakeOIDC+mailCapture | 소스매핑만 |
| 확인 주소에 활성 계정이 있으면 409 `SOCIAL_EMAIL_CONFLICT`, 자동 연결 없음 | `SocialSignupEmailIntegrationTest.verifiedEmailConflictDoesNotLink`, `auth/SocialAuthIntegrationTest.matchingEmailNeverAutoLinks` | TC | 소스매핑만 |
| 메일 미전달은 그 코드만 무효, 결과 불명은 코드 유지 | `SocialSignupEmailIntegrationTest.deliveryFailures` | TC+mailCapture | 소스매핑만 |
| 비밀번호 탈퇴 형식 400 `INVALID_INPUT`, 증명 거부 코드, 시도 제한 429 | `WdIT.endpointRejectsInvalidShapes`, `WdIT.endpointRejectsUnusableProofs`, `WdIT.endpointIsRateLimited` | TC | 실행함 PASS(B) |
| 소셜 재인증 기본 꺼짐: M-15·M-16·M-18 503 `REAUTH_UNAVAILABLE`, M-17 400 `REAUTH_REQUIRED` | `WdIT.socialReauthDisabledByDefault` | TC | 실행함 PASS(B) |
| 탈퇴 저장소 실패 503 `AUTH_STATE_UNAVAILABLE`, 데이터·쿠키 그대로 | `WdIT.endpointReportsUnavailableState` | TC+spy(교착) | 실행함 PASS(B) |
| 소셜 탈퇴 전체 흐름(M-15→M-16→M-17→M-6 204), 두 세션 SSE 상한 안 종료, 재연결 401 | `notification/stream/SocialWithdrawalStreamIntegrationTest.socialWithdrawalClosesEverySessionStream` | HTTP+TC+fakeOIDC | 실행함 PASS(B) |
| 제공자 폐기 5xx 백오프 1·2·4·8·16분, 6번째 TERMINAL | `auth/oauth/ProviderRevocationWorkerIntegrationTest.retryBackoffAndCap` | TC+fakeRevoke | 소스매핑만 |
| 재가입한 같은 subject는 HELD_REJOINED(호출 없음), 대조군은 정확 비교 | `ProviderRevocationWorkerIntegrationTest.rejoinedAccountHeld`, `ProviderRevocationWorkerIntegrationTest.rejoinCheckIsExact` | TC+fakeRevoke | 소스매핑만 |
| 탈퇴 직후 같은 이메일·닉네임으로 재가입 → 새 id, 이전 콘텐츠·관계 안 이어짐 | `WdIT.identifiersAreReusableAfterCommit` / `MemberSignupIntegrationTest.signUp_afterWithdrawal_createsNewMember` | TC | 실행함 PASS(B) / 소스매핑만 |
| 소셜 식별자 재사용 → 새 회원, 이전 세션 401 | `SocialAuthIntegrationTest.withdrawnIdentityIsReusedAsNewMember` | TC | 소스매핑만 |

### 1.3 게시글 소유권·ADMIN 거부·DB 최신 역할

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| 수정: 비회원 401, 다른 회원 403 `AUTH_FORBIDDEN`, 관리자 403(**상태만**) | `PostIT.update_ownerOnly` | TC | 실행함 PASS(A) |
| 삭제: 비회원 401, 다른 회원 403 `AUTH_FORBIDDEN`, 작성자·ADMIN 204, 이후 404 `POST_NOT_FOUND` | `PostIT.delete_permissionsAndPreservation` | TC | 실행함 PASS(A) |
| 강등된 관리자는 타인 글 삭제 403(**상태만**), 행 유지 | `PostIT.delete_adminRoleReadFromDatabase` | TC | 실행함 PASS(A) |
| 탈퇴 회원의 쓰기는 서비스 안에서 `AUTH_UNAUTHORIZED`, 기존 토큰은 요청 단계 401 | `PostIT.writes_rejectWithdrawnActorInsideService`, `PostIT.writes_withdrawnTokenIsRejected` | TC | 실행함 PASS(A) |
| 화면 플래그 `isMine`·`canDelete`(비회원·타인·작성자·관리자) | `PostIT.detail_viewerFlags` | TC | 실행함 PASS(A) |
| 상세의 만료 토큰 401 `AUTH_TOKEN_EXPIRED`, Redis 장애 503 | `PostIT.detail_expiredToken`, `PostIT.detail_optionalAuth` | TC(+spy) | 실행함 PASS(A) |

### 1.4 이미지 실패·소유권

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| 잘못된 파일 400 `INVALID_IMAGE`, 비인증 401 | `ImgIT.uploadRejections` | TC+recStorage | 실행함 PASS(B) |
| 저장소 실패 503 `IMAGE_STORAGE_UNAVAILABLE`, 남은 예약은 작업자가 정리 | `ImgIT.uploadStorageFailureLeavesDueReservation`, `ImgIT.uploadReservationClaimedByCleanup` | TC+recStorage | 실행함 PASS(B) |
| 미리보기는 업로더만 200, 타인 404 `IMAGE_NOT_FOUND`, 만료 뒤 404 | `ImgIT.preview` | TC | 실행함 PASS(B) |
| 작성·수정에 타인·만료 이미지 404 `IMAGE_NOT_FOUND`, 같은 요청의 다른 변경도 저장 안 함 | `ImgIT.createRejectsForeignAndExpired`, `ImgIT.updateRejectsForeignAtomically` / `PostIT.update_foreignImageIsRejectedAtomically` | TC | 실행함 PASS(B) / 실행함 PASS(A) |
| 취소는 업로더만 204, 첨부 뒤 취소 409 `IMAGE_ALREADY_ATTACHED` | `ImgIT.cancel`, `ImgIT.createAttachesAndPublicRead` | TC | 실행함 PASS(B) |
| 삭제 실패는 백오프 뒤 재시도(멱등) | `ImgIT.cleanupRetriesWithBackoff` | TC+recStorage | 실행함 PASS(B) |

### 1.5 페이지·커서 경계 (Notion API v2 기준과 대조)

| 계약 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| page 기본 1, size 기본 20 | `CC.Pages.pages_defaults_returnsFirstPage`, `global/response/PaginationTest.pageParams_defaults_toZeroBasedPageable`, `PostIT.list_defaultOrderTiesAndPaging` | 슬라이스·단위·TC | 실행함 PASS(A) |
| page 0·음수 400 `INVALID_INPUT` | `CC.Pages.pages_zero_rejected`, `CC.Pages.pages_negative_rejected` | 슬라이스 | 실행함 PASS(A) |
| size 100 허용, 101 400 | `CC.Pages.pages_sizeLimit`, `CC.Cursors.cursors_sizeLimit` | 슬라이스 | 실행함 PASS(A) |
| 범위 밖 유효 page는 200 빈 content | `CC.Pages.pages_outOfRange_returnsEmptyContent`, `PostIT.list_defaultOrderTiesAndPaging`(page=3, 2147483647) | 슬라이스·TC | 실행함 PASS(A) |
| cursor 생략·빈 문자열·공백은 첫 페이지 | `CC.Cursors.cursors_first_returnsNextCursor`, `CC.Cursors.cursors_emptyOrBlank_returnsFirstPage`, `PaginationTest.cursorCodec_blank_isFirstPage` | 슬라이스·단위 | 실행함 PASS(A) |
| nextCursor 불투명 문자열, 끝에서 null | `CC.Cursors.cursors_follow_untilLast`, `CC.Cursors.cursors_exactSize_noNext`, `PaginationTest.cursorResponse_of_detectsNextPage` | 슬라이스·단위 | 실행함 PASS(A) |
| 형식 오류·다른 목록·넘침 400 `INVALID_CURSOR` | `CC.Cursors.cursors_malformed_rejected`, `CC.Cursors.cursors_otherList_rejected`, `CC.Cursors.cursors_instantOverflow_rejected`, `PaginationTest.cursorCodec_mismatch_invalidCursor` | 슬라이스·단위 | 실행함 PASS(A) |

`CC`는 테스트 전용 컨트롤러라 공통 규칙만 증명한다. 실제 커서 엔드포인트(팔로우·알림)의 같은 경계는 `member/FollowApiIntegrationTest`·`notification/NotificationApiIntegrationTest`에 `INVALID_CURSOR`·`nextCursor` 문자열이 있다는 것까지만 확인했고 본문은 매핑하지 않았다.

### 1.6 SSE 인증·장애·탈퇴

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| Redis·MySQL 정지 시 열린 스트림은 상한 안에 닫히고 새 연결 503 `AUTH_STATE_UNAVAILABLE`, Redis 복구 뒤 재연결 | `notification/stream/NotificationStreamOutageIntegrationTest.redisHang`, `NotificationStreamOutageIntegrationTest.mysqlHang` | HTTP+TC+pause | 실행함 PASS(C) |
| 소셜 탈퇴 뒤 모든 세션 스트림 종료·재연결 401 | §1.2 `SocialWithdrawalStreamIntegrationTest.socialWithdrawalClosesEverySessionStream` | HTTP+TC+fakeOIDC | 실행함 PASS(B) |
| 열기는 Bearer 헤더만: 없음·쿼리 token·불량 401 `AUTH_UNAUTHORIZED`, 만료 401 `AUTH_TOKEN_EXPIRED` | `notification/stream/NotificationStreamHttpIntegrationTest.openRequiresBearerHeader` | HTTP+TC | 소스매핑만 |
| 로그아웃은 그 세션 스트림만 닫고 재연결 401, 같은 회원 다른 세션·다른 회원 유지 | `NotificationStreamHttpIntegrationTest.logoutClosesOnlyThatSession` | HTTP+TC | 소스매핑만 |
| 비밀번호 변경 뒤 그 회원의 두 세션 스트림 종료, 다른 회원 유지 | `NotificationStreamHttpIntegrationTest.authVersionChangeCloses` | HTTP+TC | 소스매핑만 |
| 비밀번호 탈퇴: 틀린 비밀번호 400 유지, 204 뒤 두 세션 상한 안 종료·재연결 401 | `NotificationStreamHttpIntegrationTest.passwordWithdrawalClosesAllMemberStreams` | HTTP+TC | 소스매핑만 |
| access 만료 시각부터 tick 안에 종료, 늦게 발급한 token 스트림 유지 | `NotificationStreamHttpIntegrationTest.tokenExpiryCloses` | HTTP+TC | 소스매핑만 |

### 1.7 가격 배치 실패·재실행

| 단언 | 테스트 | 방식 | 상태 |
| --- | --- | --- | --- |
| 같은 입력 재실행은 무변경 | `price/acceptance/PriceLoadIntegrationTest.initialLoadAndIdenticalRerun`, `PriceLoadIntegrationTest.predictionBatchIsIdempotent` | TC(합성 데이터) | 실행함 PASS(C) |
| 실측 중간 DB 오류는 전부 롤백·FAILED 기록, 원인 제거 뒤 같은 입력 성공 | `PriceLoadIntegrationTest.actualDatabaseErrorRollsBackThenRetrySucceeds` | TC+CHECK | 실행함 PASS(C) |
| 거부 값 하나면 배치 FAILED·결과 0건, 이전 정상 배치 유지, 같은 키 재시도 거부·새 키 성공, 로그에 값 없음 | `PriceLoadIntegrationTest.rejectedValueFailsTheWholeBatch` | TC | 실행함 PASS(C) |
| 결과 INSERT 중 DB 오류는 부분 결과 없음, 새 키 성공 | `PriceLoadIntegrationTest.predictionDatabaseErrorLeavesNoPartialResults` | TC+CHECK | 실행함 PASS(C) |
| 조회 API는 SUCCEEDED 배치만, 신선도 8일째 미노출 | `price/PricePredictionApiIntegrationTest.onlySucceeded`, `PricePredictionApiIntegrationTest.latestBatch`, `PricePredictionApiIntegrationTest.freshness` | TC | 실행함 PASS(C) |
| 조회 오류 404 `REGION_NOT_FOUND`·`ITEM_NOT_FOUND`·`ITEM_NOT_AVAILABLE_IN_REGION`, 400 `INVALID_INPUT` | `PricePredictionApiIntegrationTest.errors` | TC | 실행함 PASS(C) |

모두 합성 값이다. 실제 KAMIS 최신 가격·운영 적재·배포 상태를 증명하지 않는다.

## 2. 2026-12-02 §4 공백 재확인

| # | 공백 | 현재 코드 결과 | 판정 |
| --- | --- | --- | --- |
| 1 | 일반 이메일 가입 API → 같은 회원 로그인 → 재발급 → 로그아웃 단일 흐름 | 테스트 트리에서 `post("/api/v1/members")`를 검색하면 `AuthIT.publicApis_unaffected`, `WdIT.identifiersAreReusableAfterCommit`, `MemberSignupIntegrationTest`, `SignupDocumentVersionContractTest`, `SignupDocumentVersionIntegrationTest`가 나오고, 이 중 가입한 회원으로 로그인·재발급·로그아웃까지 잇는 메서드는 찾지 못했다. `AuthIT`는 `insertMember`로 DB에 직접 넣는다 | **미검증(열림)**. 이번 매핑·검색 범위에서 확인하지 못했다는 뜻이고, 그런 테스트가 전혀 없다는 증명은 아니다 |
| 2 | 게시글 쓰기 경로의 만료 토큰 | `PostIT.create_requiresAuthentication` 본문은 토큰 없음·불량만 확인한다. 쓰기 경로의 `AUTH_TOKEN_EXPIRED` 단언은 찾지 못했다(공통 필터는 `AuthIT.bearer_expired_splitsOnLiveSession`, 게시글 상세는 `PostIT.detail_expiredToken`) | **미검증(열림)** |
| 3 | 관리자 수정 403·강등 관리자 삭제 403의 `code` | `PostIT.update_ownerOnly`에서 `otherToken` 줄은 `AUTH_FORBIDDEN`을 단언하지만 `adminToken` 줄은 `status().isForbidden()`만 본다. `PostIT.delete_adminRoleReadFromDatabase`도 상태만 본다(마스터가 해당 줄을 다시 읽어 확인) | **미검증(열림)**. 코드 결함 주장 아님 |
| 4 | OpenAPI의 엔드포인트별 오류 상태·code | `AgrihungryApplicationTests.openApi_isServed`는 `/v3/api-docs` 200·제목·`bearerAuth` 스킴·Swagger UI 200만 확인한다. `src/main` 컨트롤러에서 명시적 `@ApiResponse`·`@SecurityRequirement` 설정은 찾지 못했다. 다만 springdoc이 응답을 추론할 수 있으므로 생성된 문서에 오류 응답이 없다는 뜻은 아니다. 생성 문서는 열어 보지 않았다 | **미검증(열림)**. Swagger 검증 안 함 |

> **후속(2026-12-08 추가):** 공백 1·2·3을 겨냥한 테스트 보강은 [`SCRUM-81-regression-gap-followup-2026-12-08.md`](SCRUM-81-regression-gap-followup-2026-12-08.md)에 따로 기록한다(실행 결과는 그 문서에서 관리). 위 표와 이 문서의 나머지 내용은 `aa54809` 기준 당시 기록 그대로 둔다. 공백 4는 여전히 열려 있다.
>
> **후속(2026-12-08 추가):** 공백 4 중 8개 연산의 생성 문서 확인·보강은 [`SCRUM-81-openapi-contract-2026-12-08.md`](SCRUM-81-openapi-contract-2026-12-08.md)에 기록한다(나머지 연산은 열림).

네 항목 모두 "테스트로 확인되지 않음"이지 결함 확인이 아니다. 4번은 고칠지 판단하기 전에 생성 문서부터 읽어야 한다. 이 문서는 계약·문서화 방침을 새로 정하거나 바꾸지 않는다.

## 3. 계약 대조 (Notion API v2, 마스터 전달 내용 기준)

Notion 페이지(`423790e5-6418-81b7-9810-c68cde0ee87c`)는 이 세션에서 직접 열지 않았다. 아래는 마스터가 전달한 요약을 저장소 코드·테스트와 대조한 것이다.

| 항목 | 전달된 계약 | 코드(`ErrorCode`)·테스트 | 결과 |
| --- | --- | --- | --- |
| 페이지·커서 경계 | §1.5 | 같은 값, A에서 실행 PASS | 일치 |
| `REAUTH_UNAVAILABLE` | 503 | `ErrorCode` 503, `WdIT.socialReauthDisabledByDefault` 503 단언(B PASS) | 일치. `SCRUM-28-oauth-local-rehearsal.md`의 상태 코드 표 줄과 남은 결정 6번("503 대 Notion 400"), `SCRUM-27-social-withdrawal.md`의 "BE 판단" 문구는 Notion 변경 전 기록이다 |
| Redis 장애 vs 회전 불명 | 503 `AUTH_STATE_UNAVAILABLE` / 503 `AUTH_REFRESH_OUTCOME_UNKNOWN` | 두 코드 모두 503, `AuthIT.refresh_503Split`·`RedisFailureTest`가 분리 단언(A PASS) | 일치 |
| 불명 회전 자동 재시도 금지 | FE 규칙 | 재시도하면 401 `AUTH_REFRESH_REUSED`가 된다는 BE 근거는 `RedisOutIT.rotationReplyMissing_isOutcomeUnknownAlthoughRotated`(소스매핑만, 이번 패스 미실행) | BE 근거만 있음. FE 동작은 범위 밖 |

## 4. 실행 결과 (Codex 독립 실행, 2026-12-08)

JDK 25(`C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot`), `.\mvnw.cmd -B`. 전체 suite·live GMS·실제 제공자·R2·운영 환경은 실행하지 않았다.

| 묶음 | 명령 | 결과 | 시간 |
| --- | --- | --- | --- |
| A 기준선 | `.\mvnw.cmd -B "-Dtest=AuthIntegrationTest,PostApiIntegrationTest,CommonContractWebMvcTest,RedisFailureTest,PaginationTest" test` | 34+29+25+5+7 = **100 통과**, 실패·오류·건너뜀 0 | 1:00 |
| B 새 경계 | `.\mvnw.cmd -B "-Dtest=MemberWithdrawalIntegrationTest,SocialWithdrawalStreamIntegrationTest,PostImageLifecycleIntegrationTest" test` | 19+1+15 = **35 통과**, 실패·오류·건너뜀 0 | 1:00 |
| C 배치·SSE 장애 | `.\mvnw.cmd -B "-Dtest=PriceLoadIntegrationTest,PricePredictionApiIntegrationTest,NotificationStreamOutageIntegrationTest" verify` | 14+9+2 = **25 통과**, 실패·오류·건너뜀 0. `verify`라 JAR repackage BUILD SUCCESS, Spotless 487파일 clean | 1:34 |

- 합계 **160 통과**. 12/02 대비 `CommonContractWebMvcTest`가 24→25개.
- C만 `test`가 아니라 `verify`로 돌렸다. 그래서 패키징·Spotless 결과도 함께 나왔다.
- 방식: A·B·C 모두 실제 MySQL·Redis(Testcontainers)와 MockMvc 기반이고, B의 소셜 SSE는 실제 HTTP + fakeOIDC, B의 이미지는 recStorage다. C의 `NotificationStreamOutageIntegrationTest`는 자기 컨텍스트의 `mysqlContainer`·`redisContainer` 빈만 pause하고 `finally`에서 unpause한다.
- `NotificationStreamOutageIntegrationTest` 두 테스트 실측 합계 60.56초. 코드의 19초는 `stream.next` **한 번**의 대기 상한이고, 그 밖에 연결·로그인·503 확인 대기가 더 있다.
- 컨테이너: `TestcontainersConfiguration`은 컨텍스트마다 MySQL·Redis 한 쌍을 띄우고, Spring 컨텍스트 캐시 때문에 JVM이 끝날 때까지 남는다.
- 범위를 넓히려면 **D(선택, 미실행)** `RefreshRedisOutageIntegrationTest,PasswordChangeIntegrationTest,SocialSignupEmailIntegrationTest,ProviderRevocationWorkerIntegrationTest`로 §1의 "소스매핑만" 핵심 줄을 실행으로 올릴 수 있다. 이전 병합 작업에서 고른 회귀 67개와 겹치는지는 마스터가 판단한다.

## 5. 결론과 다음 확인 (유한)

문서만 바꾼 BE 사전 회귀에서 기존 테스트 160개(A 100·B 35·C 25)가 통과했다. 이것은 SCRUM-55 통합 인수나 운영 검증이 끝났다는 뜻이 아니다.

1. §2의 공백 1~4는 열려 있다. 테스트를 더할지는 마스터가 정한다.
2. `/v3/api-docs` 생성 문서를 실제로 받아 엔드포인트별 응답 정의를 확인한다. 명시적 설정은 찾지 못했고 생성 문서는 아직 검증하지 않았다.
3. 실제 커서 엔드포인트(`FollowApiIntegrationTest`·`NotificationApiIntegrationTest`)의 cursor 경계 본문을 매핑한다.
4. "소스매핑만" 줄을 실행으로 올리려면 4절의 D 묶음을 쓴다.

**판정 경계.** 이 문서와 A·B·C 결과는 BE 단독 사전 회귀다. MockMvc·Testcontainers·loopback 가짜 외부만 썼으므로 실제 FE·브라우저·HTTPS·Google·네이버·SMTP·R2·배포 환경은 증명하지 않는다. 부분 테스트가 통과해도 SCRUM-55 통합 인수나 사용자 시나리오 QA가 끝난 것이 아니다. 대상 환경 검증: **NOT PERFORMED**.
