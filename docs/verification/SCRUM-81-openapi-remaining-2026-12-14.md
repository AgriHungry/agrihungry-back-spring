# SCRUM-81 OpenAPI 나머지 연산 계약 (2026-12-14)

> 후속 결과 (2026-12-23 기준): 이 작업은 2026-12-18 PR #132(`e8ac6a7`)로 병합했고 이후 OpenAPI 코드는 바뀌지 않았다. 운영 Swagger UI와 `/v3/api-docs`는 외부에 공개하지 않으므로 생성 문서는 로컬·테스트에서만 확인한다. 12/17~18 운영 QA에서는 구독·탈퇴·알림 흐름의 실제 동작을 확인했지만 OpenAPI 문서 캡처는 아니다(§5 판정 경계는 그대로). [근거](../../README.md), [PR #132](https://github.com/AgriHungry/agrihungry-back-spring/pull/132)

- 기준: 브랜치 `fix/SCRUM-81-openapi-remaining`, 기준 커밋 `origin/dev` `c55efcf`(2026-12-18, PR #131 병합). 처음 출발점은 `d3c3189`(PR #119 병합)였고, 2026-12-18에 `c55efcf`로 fast-forward한 뒤 §1-1을 반영했다.
- 앞선 작업: [`SCRUM-81-openapi-contract-2026-12-08.md`](SCRUM-81-openapi-contract-2026-12-08.md)(PR #109, 8개 연산). 그 문서 §4 "남은 일" 1~3을 이어서 처리한다.
- 성격: **문서(OpenAPI)만** 고쳤다. 컨트롤러·서비스·보안 설정·HTTP 동작은 바꾸지 않았다.
- 실행 주체: 작성 세션(Claude)은 Maven·git 명령에 실행 권한이 없어 빌드·테스트·형식 검사·`/v3/api-docs` 캡처를 **실행하지 않았다(NOT RUN)**. 아래 실행 결과 자리는 Codex가 독립 실행한 결과로 채운다.

## 1. 진단 요약 (소스 기준, 수정 전)

8개 연산을 빼고 남은 74개 연산이 springdoc 기본값(성공 200만 있고, security·오류 응답 없음)이었다. 74개는 비가격 69개와 설정으로 켜지는 가격 조회 I-0~I-4 5개다.

| 항목 | 건수 |
| --- | --- |
| 성공 상태가 틀림(문서 200) | 30 (201×10, 202×3, 204×14, 302×3) |
| 필수 자격 증명 누락 | 50 (Bearer 47, 관리자 2 포함 / 가입 증명 쿠키 3) |
| 선택 인증 미표기 | 6 (M-7·M-10·M-11·R-1·CH-2·CH-3) |
| 오류 응답 누락 | 74 (전부) |
| 연산별 최고 심각도 | A(성공·보안) 56, B(오류만) 18 |

근거는 컨트롤러의 `ResponseEntity.created/accepted/noContent/FOUND`, `@PreAuthorize`(메서드·클래스), 선택 인증 분기(`AccessDeniedException`), `CredentialedRequestFilter`(Origin·쿠키), `AvailabilityRateLimitFilter`, 서비스의 `ErrorCode` 사용처, `GlobalExceptionHandler`·`AuthExceptionAdvice`다.

### 1-1. `c55efcf` 반영 (2026-12-18)

`d3c3189` 이후 40개 커밋을 반영했다. 작성 세션은 `git diff` 실행 권한이 없어 **`c55efcf` 소스를 표와 직접 대조**했다.

| 확인 | 결과 |
| --- | --- |
| 컨트롤러 매핑·`@PreAuthorize`·성공 상태(`created`·`accepted`·`noContent`·`status`) | 기존 74개는 그대로다. 새 컨트롤러는 `SubscriptionController`·`SubscriptionDisabledController`(`@Hidden`)뿐이다 |
| `ErrorCode` | 추가는 구독 블록(`SUBSCRIPTION_*` 10개)뿐이다. 기존 code의 상태는 그대로다 |
| 탈퇴 재인증(SCRUM-154) | M-18 `REAUTH_UNAVAILABLE`의 조건만 넓어졌다(확인된 이메일이 없어도 가입 때 제공자가 검증한 같은 주소면 보낸다). code·상태는 그대로이고 표 문구만 고쳤다 |
| 알림(SCRUM-149)·탈퇴 회원 정리(SCRUM-143) | N-1~N-5의 code(`NOTIFICATION_NOT_FOUND`·`INVALID_CURSOR`)·상태는 그대로다. 정리 작업은 API가 아니다 |
| 유료 구독(SCRUM-129) | 9개 연산을 표에 넣었다(§2-4) |

## 2. 바꾼 것

| 파일 | 내용 |
| --- | --- |
| `global/config/OpenApiCommonContracts.java` (새) | 선언형 표(83행: 필수 69, 설정으로 켜지는 가격 5·구독 9)와 공통 규칙. 표 바깥의 8개 연산은 건드리지 않는다 |
| `global/config/OpenApiOperationContracts.java` | 끝에서 `common.apply(openApi)`를 부른다. 헬퍼(`Problem`·`responses`·`problemResponse`·`typed`·`operation`·`existingSuccess`)를 package-private로 열었다. 예시 `instance`의 경로 변수 치환을 `{postId}` 하나에서 모든 `{…}`로 넓혔다(8개 연산은 `{postId}`뿐이라 결과가 같다). javadoc 정리 |
| `global/config/OpenApiConfig.java` | 공통 응답 컴포넌트 `components.responses.MethodNotAllowed`(405)·`NotAcceptable`(406)을 추가했다. `info.description`에 모든 연산 공통 오류(405·406·없는 경로 404·500)와 가격·구독 API 기본 꺼짐을 적었다. 쿠키 스킴 이름을 `OAuthCookieFactory`에서 가져와 공통 클래스에 넘긴다 |
| `OpenApiErrorContractIntegrationTest.java` | 테스트 5개를 추가했고 `unrelatedOperationsUntouched`를 재작성했다(§4) |
| `global/config/OpenApiCommonContractsTest.java` (새) | 컨텍스트 없는 단위 테스트(가격 API 선택 경로, 필수 연산 누락 시 실패, 공통 규칙) |

### 2-1. 공통 규칙

| 입력 | 붙는 것 |
| --- | --- |
| 성공 201 | 200의 본문을 옮기고 `Location` 헤더를 붙인다. 구독 시작(S-5)은 `Location`을 보내지 않으므로 붙이지 않는다(`createdWithoutLocation`) |
| 두 번째 성공(`alsoSuccess`) | 결과에 따라 상태가 갈리는 연산(S-5 201·202, S-8 200·202)은 같은 본문으로 두 번째 성공을 첫 성공 바로 뒤에 붙인다 |
| 성공 202 | 200의 본문을 옮긴다 |
| 성공 204 | 본문이 없다 |
| 성공 302 | 본문 없이 `Location` 헤더만 있다 |
| `params` (경로 변수·쿼리) 또는 JSON 본문 | 400 `INVALID_INPUT` |
| JSON 본문 | 415 `UNSUPPORTED_MEDIA_TYPE` |
| multipart | 400 `INVALID_IMAGE`, 413 `IMAGE_TOO_LARGE`, 415 |
| 선택 인증 | security `[{}, bearerAuth]`. 401 `AUTH_UNAUTHORIZED`("보낸 헤더 거부", 헤더가 없으면 비회원)·`AUTH_TOKEN_EXPIRED`, 503 `AUTH_STATE_UNAVAILABLE` |
| Bearer | security `[bearerAuth]`(쿠키가 있으면 같은 요구 안에 쿠키 스킴도 넣는다 = AND). 401 두 code, 503 `AUTH_STATE_UNAVAILABLE` |
| 관리자 | Bearer와 같고 403 `AUTH_FORBIDDEN`을 더한다 |
| Origin 검사 | 403 `AUTH_FORBIDDEN` |
| 쿠키만 쓰는 공개 연산(A-9·A-13·A-14) | security `[signupProofCookie]` |
| `retryAfter` | 429 응답에 `Retry-After` 헤더 |
| 모든 연산 | 500 `INTERNAL_ERROR` |

- 표에는 그 연산에만 있는 도메인 code와 발생 조건만 적는다. 같은 code가 규칙과 표에 다 있으면 표의 문구를 쓴다. 상태는 `ErrorCode.getStatus()`에서 가져온다. 오류 응답 모양은 8개 연산과 같다: `application/problem+json`, `allOf[ProblemDetail, {status enum, code enum}]`, code별 예시.
- 새 보안 스킴: `signupProofCookie`(A-8이 심는 가입 증명), `reauthPendingCookie`(M-16이 심는 탈퇴 재인증 확인). 둘 다 apiKey·cookie이고 이름은 `OAuthCookieFactory`에서 가져온다. HttpOnly라 Swagger UI에서 보내는 것은 보장하지 않는다고 설명에 적었다.
- 보호 연산 설명에 "본문 파싱 실패·경로 변수 형식 오류·Content-Type 불일치(multipart는 413도)는 인증 확인보다 먼저 응답될 수 있다"를 적었다.
- 표의 연산이 문서에 없으면 문서 생성을 실패시킨다(8개 연산과 같은 정책). 예외는 `optionalPath`로 표시한 가격 I-0~I-4와 구독 S-1~S-9뿐이다. 이들은 꺼져 있으면(기본) 숨겨진 컨트롤러가 503을 내서 문서에 경로가 없다. 그래서 문서에 있을 때만 붙이고, 설명과 `info.description`에 "기본 꺼짐, 꺼져 있으면 503 `PRICE_API_UNAVAILABLE`(구독은 `SUBSCRIPTION_UNAVAILABLE`)이며 문서에 나오지 않음"이라고 적었다.

### 2-2. 405·406

- 연산마다 붙이지 않았다. 모든 경로에 공통이라 74×2개는 잡음이고, 8개 연산의 "오류 상태 집합 정확히 일치" 단언과도 충돌한다. 대신 `components.responses.MethodNotAllowed`·`NotAcceptable`(problem+json, code enum 하나)과 `info.description`으로 표현했다.
- **406 본문 모양: 실행 확인 필요.** 소스상 406은 `GlobalExceptionHandler.handleExceptionInternal`에서 `NOT_ACCEPTABLE` ProblemDetail로 만들어진다. 하지만 클라이언트 Accept가 JSON 계열을 하나도 받지 않으면 본문을 쓸 형식이 없을 수 있다. 그래서 문구는 "Accept 조합에 따라 본문 형식이 달라질 수 있다"로 보수적으로 썼다. 런타임 테스트는 `Accept: application/json`으로 SSE 경로를 호출해 406과 (본문이 있으면) `NOT_ACCEPTABLE`만 확인한다.
- 참고(범위 밖): `Accept: application/json`으로 오류를 받으면 Content-Type이 `application/problem+json`이 아니라 `application/json`일 수 있다(Spring 메시지 변환기 선택). 문서는 기존 8개와 같이 problem+json만 적는다. 실행 확인 필요.

### 2-3. 소셜 콜백 302 (소스 확인)

- A-8 `OAuthLoginService.callback`, M-16 `WithdrawalReauthService.callback`: state 불일치·중복 파라미터·제공자 오류·저장소 장애(`RuntimeException`)를 모두 잡아 `FAILED` 결과로 바꾼다. 그래서 컨트롤러는 302(`status=FAILED`)로 응답한다.
- ProblemDetail이 되는 경우는 컨트롤러 첫 줄의 제공자 해석 실패(400 `UNSUPPORTED_PROVIDER`)와 꺼짐(A-8 503 `OAUTH_UNAVAILABLE`, M-16 503 `REAUTH_UNAVAILABLE`)뿐이다. 문서도 이 둘만 적었다. 400은 런타임 테스트로 확인하고, 503은 꺼짐 설정이 필요해서 테스트하지 않았다.

### 2-4. 유료 구독 S-1~S-9 (SCRUM-129, 조건부)

구독·결제 코드는 바꾸지 않았다(담당 고경민). 근거는 `SubscriptionController`·`SubscriptionDisabledController`·`SubscriptionService`·`AuthRateLimiter.checkSubscriptionCard`·`ErrorCode`와 `docs/subscription/subscription-contract.md` §2·§4.2다. `app.subscription.enabled`가 꺼져 있으면(기본, 테스트 프로필도 꺼짐) 숨겨진 컨트롤러가 9개 경로 모두 503 `SUBSCRIPTION_UNAVAILABLE`을 내므로 문서에 없다.

| ID | 연산 | 성공 | 인증·입력 | 도메인 code |
| --- | --- | --- | --- | --- |
| S-1 | GET `/plan` | 200 | 공개(`@PreAuthorize` 없음) | 없음 |
| S-2 | GET `/api/v1/subscription` (내 구독) | 200 | Bearer | 없음 |
| S-3 | GET `/payments` | 200 | Bearer | 없음 |
| S-4 | POST `/billing-auth` | 200 | Bearer, 본문 없음 | 없음 |
| S-5 | POST `/api/v1/subscription` (시작) | 201 `ACTIVE`·202 `PENDING`, `Location` 없음 | Bearer + JSON | 400 `SUBSCRIPTION_TERMS_VERSION_MISMATCH`·`SUBSCRIPTION_PAYMENT_DECLINED`, 409 `SUBSCRIPTION_ALREADY_EXISTS`, 429 `TOO_MANY_REQUESTS`(+`Retry-After`), 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |
| S-6 | POST `/cancel` | 200 | Bearer, 본문 없음 | 404 `SUBSCRIPTION_NOT_FOUND`, 409 `SUBSCRIPTION_STATE_CONFLICT` |
| S-7 | POST `/resume` | 200 | Bearer, 본문 없음 | 404, 409 `SUBSCRIPTION_STATE_CONFLICT` |
| S-8 | POST `/refund` | 200 `EXPIRED`·202 `REFUNDING` | Bearer, 본문 없음 | 404, 409 `SUBSCRIPTION_STATE_CONFLICT`·`SUBSCRIPTION_REFUND_PAID_USAGE`·`SUBSCRIPTION_REFUND_PERIOD_EXPIRED`·`SUBSCRIPTION_REFUND_DECLINED`, 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |
| S-9 | PUT `/payment-method` | 200 | Bearer + JSON | 400 `SUBSCRIPTION_PAYMENT_DECLINED`, 404, 409 `SUBSCRIPTION_STATE_CONFLICT`, 429(+`Retry-After`), 503 `SUBSCRIPTION_PAYMENT_UNAVAILABLE` |

- Bearer 연산에는 공통 규칙대로 401 `AUTH_UNAUTHORIZED`(서비스의 탈퇴 회원 확인 포함)·`AUTH_TOKEN_EXPIRED`, 503 `AUTH_STATE_UNAVAILABLE`, 500이 붙는다. JSON 본문(S-5·S-9)은 400 `INVALID_INPUT`, 415가 붙는다. S-5·S-9의 503 `AUTH_STATE_UNAVAILABLE`은 요청 제한 저장소 장애도 포함한다고 적었다.
- `PaymentErrorCodes`는 결제사 코드를 `SUBSCRIPTION_PAYMENT_DECLINED`(회원 탓)와 `SUBSCRIPTION_PAYMENT_UNAVAILABLE`(결제사 설정·장애)로 나누는 내부 분류다. API로 나가는 code는 이 둘뿐이라 결제사 코드는 문서에 옮기지 않았다.
- 보수적으로 둔 것: (1) 결과 불명(첫 결제·환불)은 오류가 아니라 202로 끝나므로 오류로 적지 않았다. (2) S-1은 공개라 Authorization 헤더 관련 401을 적지 않았다(다른 공개 연산과 같은 규칙). (3) S-2·S-3은 서비스가 회원 활성 여부를 다시 보지 않으므로 도메인 code가 없다. (4) S-1을 뺀 응답의 `Cache-Control: private, no-store`·`Vary: Authorization` 헤더는 문서에 적지 않았다(다른 연산과 같이 캐시 헤더는 범위 밖).

### 2-5. 하지 않은 것 (C 항목, 범위 밖)

- `Map<String,Object>` 요청 본문 10개(M-2·M-17·M-18·R-2·R-4·N-3·WG-2·WG-4·WG-6·WG-7)의 필드 스키마
- M-5 응답의 두 모양(oneOf)
- SSE·바이너리 이미지 응답 스키마, 304
- multipart `@RequestParam` 필드의 위치, `PageParams`·`CursorParams`의 query 모양

## 3. 연산 표 요약 (표에 있는 83개)

| 묶음 | 연산 | 성공 | 인증 |
| --- | --- | --- | --- |
| 소셜 로그인·가입 | A-7·A-8 / A-9 / A-13 / A-14 | 302 / 201 / 202 / 204 | 공개 / 쿠키+Origin |
| 비밀번호 재설정 | A-10 / A-11 / A-12 | 202 / 200 / 204 | 공개 |
| 비밀번호·탈퇴 | M-5 / M-6 / M-15 / M-16 / M-17 / M-18 | 200 / 204 / 200 / 302 / 200 / 202 | Bearer(M-15 +Origin, M-17·M-18 +쿠키·Origin) / M-16 공개 |
| 회원 | A-1·A-2 / A-3 / 검색·M-1·M-2·M-3·M-9 / M-4 / M-7·M-10·M-11 / M-8 / M-12 / M-13 / 프로필 이미지 | 200 / 201 / 200 / 204 / 200 / 200 / 201 / 204 / 200 | 공개 / 공개 / Bearer / Bearer / 선택 / 공개 / Bearer / Bearer / 공개 |
| 게시글 이미지·좋아요 | P-3 / P-9 / 미리보기 / 공개 읽기 / P-7 / P-8 | 201 / 204 / 200 / 200 / 201 / 204 | Bearer(공개 읽기만 공개) |
| 댓글 | R-1 / R-2 / R-4 / R-3 | 200 / 201 / 200 / 204 | 선택 / Bearer |
| 알림 | N-1·N-2·N-3·N-5 / N-4 | 200 / 204 | Bearer |
| 챌린지 | CH-1 / CH-2·CH-3 / CH-4 / CH-5·CH-7·CH-8·CH-10·사진 / CH-6·CH-11 / CH-9 / 대표 이미지 | 201 / 200 / 204 / 200 / 204 / 201 / 200 | 관리자 / 선택 / 관리자 / Bearer / Bearer / Bearer / 공개 |
| AI | AI-1·AI-2·AI-3 | 200 | Bearer |
| 출하 지켜보기 | WG-1·WG-3·WG-4·WG-7 / WG-2·WG-6 / WG-5·WG-8 | 200 / 201 / 204 | Bearer |
| 가격(조건부) | I-0~I-4 | 200 | 공개 |
| 유료 구독(조건부) | S-1 / S-2·S-3·S-4·S-6·S-7·S-9 / S-5 / S-8 | 200 / 200 / 201·202 / 200·202 | 공개 / Bearer / Bearer / Bearer |

연산별 도메인 code는 `OpenApiCommonContracts`의 표가 원본이다(이 문서에 다시 옮기지 않는다).

## 4. 테스트

### `OpenApiErrorContractIntegrationTest` (기존 6개 중 5개 유지 + 재작성 1 + 추가 5 = 11개)

| 메서드 | 단언 |
| --- | --- |
| 기존 `successStatuses`·`problemResponses`·`securityRequirements`·`runtimeErrorsMatchDocument`·`runtimeLogoutMatchesDocument` | 바꾸지 않았다(8개 연산의 정확한 계약) |
| `scopeBoundaryAndCommonResponses` (`unrelatedOperationsUntouched` 재작성) | 공개 연산(A-1·A-3)에는 security가 없고, 선택 인증(R-1)은 `[{}, bearerAuth]`다. 문서의 어떤 연산에도 405·406이 없다. `components.responses`의 405·406 code, `info.description` 문구 |
| `everyHandlerHasContract` | `requestMappingHandlerMapping`의 모든 `/api/**` 핸들러(`@Hidden` 제외)가 기존 8개 또는 표에 있고 문서에도 있다. 표의 필수 연산은 실제 핸들러다. 8개와 표는 겹치지 않는다 |
| `securityMatchesPreAuthorize` | 핸들러의 `@PreAuthorize`(메서드 또는 클래스)가 있으면 모든 보안 요구에 `bearerAuth`가 있고(익명 없음) 401 두 code가 있으며, `hasRole`이면 403 `AUTH_FORBIDDEN`이 있다. 없으면 Bearer를 필수로 적지 않는다 |
| `tableOperationsStructure` | 표의 모든 연산: 성공 상태 집합(두 번째 성공 포함, 순서대로), `location`이면 `Location`(아니면 없음), 204·302 본문 없음, 201·202 본문 있음. 오류는 problem+json + `allOf[ProblemDetail]`이고 code 상태가 `ErrorCode`와 같으며 예시 키 = code. 500이 있다. `Retry-After`. 인증 종류별 security. `$ref` 해결. 쿠키 스킴 이름 = `OAuthCookieFactory`. 테스트 프로필에서 문서에 있는 연산 수 = 표의 필수 연산 수(69, 가격 5·구독 9 제외) |
| `representativeErrorSets` | 7개 대표 연산의 오류 상태·code 집합이 정확히 같다(WG-2, R-1, CH-1, A-9, A-7, N-4, A-1). CH-1의 429에는 `Retry-After`가 없다. A-9·M-17의 security |
| `runtimeCommonErrorsMatchDocument` | DB 삽입 없이 실제 응답과 문서를 대조한다. Bearer 없는 GET `/notifications`·GET `/ai/usage`·POST `/watch-groups`(유효 JSON)·POST `/posts/1/likes` → 401 `AUTH_UNAUTHORIZED`. 허용되지 않은 Origin의 A-9 → 403. 없는 제공자의 A-7 → 400 `UNSUPPORTED_PROVIDER`. PUT `/api/v1/posts` → 405 `METHOD_NOT_ALLOWED`(problem+json). `Accept: application/json`인 GET `/notifications/stream` → 406(본문이 있으면 `NOT_ACCEPTABLE`) |

### `OpenApiCommonContractsTest` (새, 5개, 컨텍스트 없음)

| 메서드 | 단언 |
| --- | --- |
| `optionalPriceOperationsAreSkippedWhenAbsent` | 선택 경로는 I-0~I-4와 S-1~S-9뿐이고, 문서에 없으면 둘 다 건너뛴다 |
| `subscriptionOperationsAreDocumentedWhenPresent` | 합성 문서의 S-5에 201(`Location` 없음)·202·400·401·409·415·429·500·503이 이 순서로 붙고, Bearer security, 429 `Retry-After`, 400·503 code, 설명의 `SUBSCRIPTION_UNAVAILABLE`. S-1은 200·500만 있고 security가 없다 |
| `priceOperationIsDocumentedWhenPresent` | 합성 문서의 I-3에 200·400·404·500이 붙고 security가 없으며, 404 code와 설명이 맞다 |
| `missingRequiredOperationFails` | 필수 연산(WG-1)이 없으면 `IllegalStateException` |
| `commonRules` | M-2·CH-4·P-3·N-4·R-1에 대한 규칙 결과 |

### 실행 명령 (마스터·Codex)

```powershell
.\mvnw.cmd -B "-Dtest=OpenApiErrorContractIntegrationTest,AgrihungryApplicationTests,OpenApiCommonContractsTest" verify
```

- Spotless 형식 검사가 `verify` 마지막에 돈다. 새 코드는 손으로 쓴 형식이라 `spotless:apply`가 필요할 가능성이 높다(12/08과 같은 절차: apply 후 check, 의미 동일 확인).
- **8개 연산 불변 확인**: 수정 전(`c55efcf`)과 수정 후의 `target/scrum81-openapi-generated.json`을 JSON으로 비교한다. `/api/v1/auth/login|refresh|logout`, `/api/v1/posts` GET·POST, `/api/v1/posts/{postId}` GET·PATCH·DELETE의 연산 객체가 deep-equal이어야 한다. 기존 스키마도 불변이어야 하고, 추가되는 것은 보안 스킴 2개와 `components.responses` 2개뿐이어야 한다.

### 실행 결과

Claude: **NOT RUN**(Maven·git 실행 권한 없음). 아래는 마스터 실행 결과다.

Codex(마스터) 독립 실행 결과, 2026-12-18(KST), 기준 `c55efcf` + 이 브랜치 작업본:

- 1차(기준 `d3c3189`, 12/14): 대상 테스트 컴파일 실패 1건(`doesNotContain`에 `Set<?>`) → Claude 수정. 이어서 18개 중 2개 실패(`everyHandlerHasContract`·`securityMatchesPreAuthorize`가 src/test의 테스트 전용 컨트롤러를 잡음) → 핸들러 클래스 출처(test-classes)로 제외하도록 Claude 수정 → 18/18 통과.
- `c55efcf` 반영 후 `spotless:apply` → 위 실행 명령: **19개 통과, 실패·오류·스킵 0, BUILD SUCCESS**(Spotless 검사·JAR 포함). Docker가 꺼진 첫 실행은 통합 테스트 14개가 스킵되어 무효로 보고 Docker를 켠 뒤 다시 실행했다.
- **문서 비교**(`c55efcf` 기준선과 작업본의 `target/scrum81-openapi-generated.json`, 둘 다 같은 날 새로 생성): 기존 8개 연산 deep-equal, 연산 88개 → 88개(추가·삭제 없음, 테스트 전용 컨트롤러 포함 수), 기존 스키마 변경·추가 0, 새 보안 스킴 `signupProofCookie`·`reauthPendingCookie`, 새 `components.responses` `MethodNotAllowed`·`NotAcceptable`. 성공 상태 교정 30건: 200→201 10, 200→204 14, 200→202 3, 200→302 3. 구독 경로는 테스트 프로필에서 꺼져 있어 생성 문서에 없다(단위 테스트로만 확인).
- **전체 `.\mvnw.cmd -B verify`**: 2,173개 중 1개 실패 `ActualLoadScopeTest.loadsOnlyListedSeries`(가격 적재, 이 변경과 무관한 파일). 보고서 문자열 전체에 `"1200"` 등이 없어야 한다는 단언이 실행 시각 `startedAt`(`...38.100541200`)의 숫자와 우연히 겹쳐 실패했다. 같은 테스트 단독 재실행 3회 모두 통과. 이 변경은 가격 코드를 건드리지 않는다. 단언이 시각에 따라 흔들리는 기존 문제로 별도 후속으로 남긴다.
- `scripts/verify/scrum38-r2-rollout/offline_test.sh`의 수정 표시는 체크아웃 줄바꿈(CRLF) 차이뿐이라(`--ignore-cr-at-eol` diff 없음) 이 커밋에 넣지 않았다.

## 5. 남은 확인과 판정 경계

1. **406 본문 모양**과 `Accept: application/json`일 때 오류 Content-Type: 실행 확인 필요(§2-2).
2. 소셜 콜백의 503(`OAUTH_UNAVAILABLE`·`REAUTH_UNAVAILABLE`)은 소스로만 확인했다. 런타임으로는 400만 확인한다.
3. springdoc이 `OpenAPI` 빈의 `components.responses`를 생성 문서에 그대로 넣는지는 실행으로 확인해야 한다. `scopeBoundaryAndCommonResponses`가 이를 단언한다.
4. 연산별 도메인 code는 소스(컨트롤러·서비스·필터)를 읽고 정했다. 런타임으로 재현한 것은 §4의 표본뿐이다. 상태가 필요한 409·404·503 등은 각 도메인 통합 테스트가 런타임을 검증하며, 여기서는 문서 쪽만 단언한다.
5. 12/08에 남은 연산은 58개였는데 지금은 69개(+가격 5)다. 늘어난 11개 중 WG 8개를 뺀 나머지는 git 이력으로 확인하지 않았다. `everyHandlerHasContract`가 실제 핸들러 기준으로 누락을 막으므로 계약상 공백은 없다.
6. `c55efcf` 반영은 `git diff`가 아니라 현재 소스와 표의 직접 대조로 했다(§1-1). 기존 code가 새 위치에서 쓰이게 된 변경은 서비스 전수 grep이 아니라 매핑·`ErrorCode`·관련 서비스(탈퇴 재인증·알림) 위주로 확인했다.
7. 구독 S-1~S-9는 테스트 프로필에서 꺼져 있어 생성 문서·런타임으로는 확인하지 않는다. 합성 문서 단위 테스트(`subscriptionOperationsAreDocumentedWhenPresent`)만 있다. 켠 상태의 문서 캡처와 S-5·S-8의 202, 결제 오류 code는 구독 통합 테스트·실행으로 확인해야 한다.
8. 판정 경계: MockMvc·Testcontainers만 쓰는 BE 단독 확인이다. Swagger UI 수동 확인, 실제 FE·배포 환경, Notion API 명세 전수 대조는 **NOT PERFORMED**.
