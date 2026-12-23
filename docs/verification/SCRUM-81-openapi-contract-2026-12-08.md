# SCRUM-81 OpenAPI 오류 계약 보강 (2026-12-08)

> 후속 결과 (2026-12-23 기준): §4의 "남은 일"(8개 밖의 연산, 가격 조회 API, 405·406)은 12/18 PR #132에서 이어서 처리했다. 8개 밖의 연산은 표 기반 공통 계약을 적용했고 405·406은 공통 응답 컴포넌트와 `info.description`으로 표현했다. 이 문서의 8개 연산 계약은 그대로 유지한다. [근거](SCRUM-81-openapi-remaining-2026-12-14.md), [PR #132](https://github.com/AgriHungry/agrihungry-back-spring/pull/132)

- 기준: 브랜치 `fix/SCRUM-81-openapi-contract`, 출발점 `origin/dev` `4051c9efdf90c77cdab4f8c23dd581a87750bd6c`(PR #107 병합). 작업 시작·기준선 캡처 2026-12-08, 최종 검증 2026-12-09(KST).
- 실행 주체: 작성 세션(Claude)은 Maven·Python 실행 권한이 없어 빌드·테스트·형식 검사를 **실행하지 않았다(NOT RUN)**(git 상태 확인만 했다). 아래 실행 결과는 모두 Codex가 독립 실행한 것이다.
- 대상: [`SCRUM-81-pre-qa-regression-2026-12-08.md`](SCRUM-81-pre-qa-regression-2026-12-08.md) §2 공백 4(OpenAPI의 엔드포인트별 오류 상태·code) 중 **8개 연산만**.
- 성격: **문서(OpenAPI)만** 고쳤다. 런타임 동작·API 응답·보안 설정은 바꾸지 않았다.

## 1. 기준선(수정 전 생성 문서)

임시 진단 테스트(`OpenApiErrorContractIntegrationTest`, 1단계)가 실제 컨텍스트의 `GET /v3/api-docs` 원문을 `target/scrum81-openapi-generated.json`에 저장했다. Codex가 2026-12-08에 독립 실행해 **1개 통과**했고, 같은 원문을 `target/scrum81-openapi-baseline.json`으로 보존했다(두 파일 33,515바이트, 동일). Claude는 테스트를 돌리지 않았고 보존된 원문을 직접 읽었다.

기준선 관찰(OpenAPI 3.1.0):

| 연산 | 생성 문서 | 실제 런타임 |
| --- | --- | --- |
| `POST /api/v1/auth/login` (A-4) | 200 `TokenResponse`만 | 200, 오류 400·401·415·429·503 |
| `POST /api/v1/auth/refresh` (A-5) | 200 `{"type":"object"}`만 | 200 `TokenResponse`, 쿠키 전용 |
| `POST /api/v1/auth/logout` (A-6) | 200(본문 없음)만, `Authorization` 헤더 파라미터 | **204**, 401 없음 |
| `GET /api/v1/posts` (P-1) | 200만 | 공개, 400 |
| `POST /api/v1/posts` (P-4) | 200 `PostDetail`만 | **201** + `Location`, Bearer 필수 |
| `GET /api/v1/posts/{postId}` (P-2) | 200만 | 선택 Bearer |
| `PATCH /api/v1/posts/{postId}` (P-5) | 200만 | Bearer 필수, 403 |
| `DELETE /api/v1/posts/{postId}` (P-6) | 200(본문 없음)만 | **204** |

- 8개 연산 모두 오류 응답 없음, `security` 없음, `components.schemas`에 ProblemDetail 없음. 전역 `security`도 없음.
- 문서의 **결함**이며 런타임 결함이 아니다. 전역 예외 처리기의 응답도 springdoc이 추론해 넣지 않았다.
- 가격 조회 API는 테스트 프로필에서 문서에 나타나지 않았다(이번 범위 밖).

## 2. 바꾼 것

| 파일 | 내용 |
| --- | --- |
| `global/config/OpenApiOperationContracts.java` (새) | springdoc `OpenApiCustomizer`. 위 8개 연산만 경로·메서드로 골라 성공 상태, 오류 응답, 보안 요구, 설명을 다시 쓴다. 대상 연산이나 참조 스키마(`TokenResponse`·`PostDetail`)가 없으면 문서 생성을 실패시킨다(경로 변경이 조용히 묻히지 않게) |
| `global/config/OpenApiConfig.java` | 위 customizer를 빈으로 등록(refresh 쿠키 이름은 `RefreshCookieFactory.name()`에서 가져온다). 클래스 설명을 실제 방식에 맞게 고쳤다 |
| `src/test/.../global/openapi/OpenApiErrorContractIntegrationTest.java` | 1단계 진단을 계약 회귀 테스트로 바꿨다(§3) |

선택 이유: 애너테이션(`@ApiResponse`)으로는 연산별 code를 좁힌 스키마·예시를 표현하기 번거롭고 `ErrorCode`와 연결되지 않는다. customizer는 상태·코드 이름·메시지를 `ErrorCode`에서 직접 가져와 표류를 줄인다. 대신 경로 문자열에 묶이므로 테스트가 대상 연산 존재를 강제한다.

문서 계약:

- **공통 스키마** `ProblemDetail`: `type`·`title`·`status`·`detail`·`instance`·`code`(enum = `ErrorCode` 전체)·선택 `errors[]`(`FieldErrorDetail` `{field, message}`). 필수: type·title·status·detail·code.
- **연산별 오류 응답**: media type `application/problem+json`, 스키마는 `allOf[ProblemDetail, {status enum=[해당 상태], code enum=[그 연산에서 가능한 코드]}]`, 코드별 예시(`ErrorCode` 메시지, 비밀 값 없음), 설명에 코드별 발생 조건.
- 상태·코드(소스 근거, 500 `INTERNAL_ERROR`는 8개 공통):
  - 로그인: 400 `INVALID_INPUT`, 401 `AUTH_INVALID_CREDENTIALS`, 415, 429 `TOO_MANY_REQUESTS`(+`Retry-After`), 503 `AUTH_STATE_UNAVAILABLE`
  - 재발급: 400, 401 `AUTH_UNAUTHORIZED`·`AUTH_REFRESH_REUSED`, 403 `AUTH_FORBIDDEN`(Origin), 415, 503 `AUTH_STATE_UNAVAILABLE`·`AUTH_REFRESH_OUTCOME_UNKNOWN`
  - 로그아웃: 400, 403, 415, 503 — **401 없음**
  - 목록: 400
  - 상세: 400(경로), 401 `AUTH_UNAUTHORIZED`·`AUTH_TOKEN_EXPIRED`, 404 `POST_NOT_FOUND`, 503
  - 작성: 400, 401, 404 `ITEM_NOT_FOUND`·`IMAGE_NOT_FOUND`, 415, 503
  - 수정: 작성 + 403 `AUTH_FORBIDDEN`, 404 `POST_NOT_FOUND`
  - 삭제: 400(경로), 401, 403, 404 `POST_NOT_FOUND`, 503
- `WWW-Authenticate`는 필수 헤더로 선언하지 않았다(서비스 단계 401에는 없다). 설명에만 적었다.
- **성공 상태**: 작성 201 `PostDetail` + `Location`, 로그아웃·삭제 본문 없는 204, 재발급 200 `TokenResponse`. 로그인·목록·상세·수정의 기존 200은 그대로 둔다.
- **보안 요구**(전역 요구 없음): 목록·로그인 없음(공개), 상세 `[{}, bearerAuth]`(선택, 헤더가 있는데 거부되면 비회원 대체 없이 401·503이라고 설명), 작성·수정·삭제 `[bearerAuth]`, 재발급 `[refreshCookie]`, 로그아웃 `[{}, bearerAuth, refreshCookie]`. 새 스킴 `refreshCookie`는 apiKey·cookie이며 HttpOnly라 Swagger UI에서 보낼 수 있다고 보장하지 않는다는 점과 Origin 요구를 설명에 적었다. 로그아웃의 `Authorization` 헤더 파라미터는 OpenAPI 명세상 무시되므로 지우고 보안 요구로 표현했다.
- 보호 연산 설명에 런타임 순서를 적었다: 본문 JSON 파싱 실패·경로 변수 형식 오류·지원하지 않는 Content-Type은 `@PreAuthorize`보다 먼저 400·415가 될 수 있다.

## 3. 테스트

`OpenApiErrorContractIntegrationTest`(기존 `AgrihungryApplicationTests`와 같은 컨텍스트 구성, DB 삽입 없음):

| 메서드 | 단언 |
| --- | --- |
| `successStatuses` | 위 성공 상태·스키마, 작성·로그아웃·삭제에 200 없음, 204에 content 없음, 8개 연산 안의 모든 `$ref`가 실제 스키마를 가리킴 |
| `problemResponses` | ProblemDetail·FieldErrorDetail 스키마, 연산별 오류 상태 집합과 상태별 code 집합이 정확히 일치, media type은 problem+json뿐, 예시의 status·code가 `ErrorCode`와 일치, 로그아웃 401 없음, 로그인 429 `Retry-After` |
| `securityRequirements` | 위 보안 요구, `refreshCookie` 스킴 이름 = `RefreshCookieFactory.name()`, 전역 요구 없음. 상세 401 설명은 "보낸 헤더 거부"이고 "헤더가 없거나"를 담지 않으며, 작성 401 설명은 헤더 없음을 포함함(§3 최종 리뷰 수정) |
| `unrelatedOperationsUntouched` | `GET /members/email-availability`, `POST /members`, `GET /posts/{postId}/comments`는 200만, 보안 요구 없음(범위 가드) |
| `runtimeErrorsMatchDocument` | 실제 응답의 status·code·Content-Type이 그 연산 문서의 code enum·예시 안에 있음: 로그인 잘못된 자격 증명 401, 쿠키 없는 재발급(Origin `http://localhost:5173`) 401, Bearer 없는 작성(유효 JSON) 401, 목록 `page=0` 400(+`errors[]`), 상세 `Authorization: Basic …` 401. 대조로 헤더 없는 상세 `GET /api/v1/posts/9223372036854775807`은 비회원으로 처리되어 404 `POST_NOT_FOUND`(없는 글이면 조회 기록 행을 만들지 않음, §3 최종 리뷰 수정) |
| `runtimeLogoutMatchesDocument` | 자격 증명·Origin 없는 로그아웃 `{}`는 본문 없는 204, 문서 204와 같음 |

- 요청 제한 결합 방지: 로그인 실패는 고유 이메일과 문서용 IP(`198.51.100.81`)를 쓴다. 키를 지우지 않으며 창이 지나면 사라진다. 다른 데이터는 지우지 않는다.
- 상태가 필요한 403(Origin·작성자)·503(Redis 장애)은 `AuthIntegrationTest`·`PostApiIntegrationTest`가 이미 검증하므로 다시 만들지 않았다.
- 문서 원문은 계속 `target/scrum81-openapi-generated.json`에 덮어쓴다(로컬 확인용, 커밋하지 않음, 출력하지 않음).

### 실행 결과 (Codex 독립 실행, 2026-12-09 KST, JDK 25, Testcontainers MySQL·Redis)

Claude: NOT RUN. 아래는 Codex 실행 결과다.

```powershell
.\mvnw.cmd -B '-Dtest=OpenApiErrorContractIntegrationTest,AgrihungryApplicationTests,AuthIntegrationTest,PostApiIntegrationTest,MemberSignupIntegrationTest' verify
```

| 묶음 | 결과 |
| --- | --- |
| `OpenApiErrorContractIntegrationTest` | 6 통과 |
| `AgrihungryApplicationTests` | 3 통과 |
| `AuthIntegrationTest` | 35 통과 |
| `PostApiIntegrationTest` | 30 통과 |
| `MemberSignupIntegrationTest` | 16 통과 |
| 합계 | **90 통과**, 실패·오류·건너뜀 0 |
| JAR·Boot repackage | 성공 |
| Spotless(`verify` 마지막 단계) | **FAIL**(Java 3개 파일 형식·줄바꿈). 그래서 이 `verify`는 형식 검사에서 실패로 끝났다 |

- 마스터가 `spotless:apply`를 실행했고 바뀐 파일은 `OpenApiConfig.java`·`OpenApiOperationContracts.java`·`OpenApiErrorContractIntegrationTest.java` 3개뿐이었다. 이어서 별도로 실행한 `spotless:check`는 **BUILD SUCCESS**(수정 필요 0, 511개 cached).
- 형식 적용 전 실제로 테스트한 Java 스냅샷 3개와 적용 후 파일을, 주석·공백을 무시하고 문자열·문자 리터럴은 보존한 실행 토큰으로 비교한 결과 **동일**했다. 의미 변경이 없으므로 위 90개 통과는 유효하며 전체 `verify`를 다시 돌린 것은 **아니다**. `git diff --check` 통과.
- 생성 문서 범위 비교(JSON 파싱, 기준선 vs 수정 후): 경로 55개·연산 66개 동일. **정확히 의도한 8개 연산만** 바뀌었고 나머지 58개 연산 객체는 deep-equal. 기존 스키마 60개 모두 deep-equal, 새 스키마는 `ProblemDetail`·`FieldErrorDetail` 2개, 새 보안 스킴은 `refreshCookie` 1개. 실제 페이로드의 스키마 type 표기는 OpenAPI 3.1에 맞았다. 크기 33,515 → 72,493바이트.
- 실제 런타임 오류 교차 확인(§3 표의 runtime 메서드) 모두 통과. Codex 리뷰에서 차단 지적 없음.

### 최종 리뷰 수정 (2026-12-09) — 위 90개 통과는 예비 결과

- Claude 최종 리뷰가 문서 결함 1건을 찾았다: 상세(P-2, 선택 인증)의 401 `AUTH_UNAUTHORIZED` 설명이 보호 쓰기와 같은 문구("Authorization 헤더가 없거나…")를 써서, 헤더 없는 비회원 요청도 401인 것처럼 읽혔다(실제는 비회원 200). 런타임 결함이 아니라 문서 문구 결함이다.
- 수정: `OpenApiOperationContracts.detail()`의 그 문구만 "보낸 Authorization 헤더를 받아들일 수 없다… 헤더가 없으면 401이 아니라 비회원으로 응답한다"로 바꿨다. 보호 쓰기가 쓰는 공통 문구(`BAD_TOKEN_401`)는 그대로다.
- 테스트 보강(같은 클래스, 메서드 수 6 그대로): `securityRequirements`에 상세·작성 401 설명 단언, `runtimeErrorsMatchDocument`에 헤더 없는 상세 404 `POST_NOT_FOUND` 대조(DB 삽입 없음).
- 따라서 위 90개 통과와 토큰 비교는 **수정 전 소스**에 대한 예비 결과이며 새 문자열·새 단언을 덮지 않는다.

### 최종 대상 재확인 (Codex 독립 실행, 2026-12-09 00:08 KST, 수정된 최종 소스)

Claude: NOT RUN.

```powershell
.\mvnw.cmd -B '-Dtest=OpenApiErrorContractIntegrationTest' verify
```

| 항목 | 결과 |
| --- | --- |
| `OpenApiErrorContractIntegrationTest` | **6 통과**, 실패·오류·건너뜀 0 (상세 401 새 문구 단언과 헤더 없는 상세 404 대조 포함) |
| JAR·Boot repackage | 성공 |
| Spotless | 511개 파일, 수정 필요 0 |
| 빌드 | **BUILD SUCCESS** (31.736초) |

- 최종 생성 문서 JSON 비교(기준선 vs 최종): **정확히 8개 연산만** 변경, 나머지 58개 연산 불변, 기존 스키마 60개 불변. 최종 페이로드 72,651바이트(앞의 72,493바이트는 문구 수정 전). `docker ps` 비어 있음(컨테이너 정리됨), `git diff --check` 통과.
- 실행 순서 정리: ① 수정 전 소스로 5개 클래스 `verify` 90개 통과(Spotless만 FAIL) → ② `spotless:apply` 후 `spotless:check` 통과(의미 동일 확인) → ③ 최종 리뷰로 상세 401 문구 수정·단언 추가 → ④ **최종 소스로** `OpenApiErrorContractIntegrationTest` 6개만 재실행, 빌드·형식 포함 전체 통과.
- 최종 소스에서 다시 돌린 것은 이 6개뿐이다. ①의 6개와 겹치므로 합계는 96이 아니라 고유 90개이며, 나머지 84개(`AgrihungryApplicationTests`·`AuthIntegrationTest`·`PostApiIntegrationTest`·`MemberSignupIntegrationTest`)는 최종 소스로 다시 돌리지 않았다. 마지막 변경은 문서 문자열과 이 클래스의 단언뿐이라 그 84개가 다루는 런타임 코드는 바뀌지 않았다.
- 참고: 출발점인 PR #107(`dev` `4051c9e`)의 병합 후 CI 실행 [48085205741](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/48085205741)은 completed/success(마스터가 API로 확인). 이 브랜치의 CI는 아니다.

## 4. 남은 일과 판정 경계

1. **위 8개 연산만 감사했다.** 나머지 연산(회원·팔로우·댓글·좋아요·이미지·알림·AI·비밀번호·소셜·탈퇴 등)은 여전히 springdoc 기본값(200만, 보안 요구 없음)이며 성공 상태(201·204)와 오류 계약을 확인하지 않았다. 공백 4는 **부분적으로만** 닫혔다. Swagger/OpenAPI 전체 공백이 닫혔다고 보지 않는다.
2. 가격 조회 API(I-0~I-4)는 테스트 프로필 생성 문서에 없어 확인하지 않았다.
3. 405·406처럼 모든 경로에 공통인 Spring MVC 오류는 8개 연산에도 적지 않았다.

4. 이 작업은 생성 문서만 바꿨다. 인증 컨트롤러·서비스·보안 처리기 등 런타임 소스는 건드리지 않았으므로 HTTP 동작 변경으로 해석하지 않는다.

**Notion API v2 대조.** 마스터가 Notion API v2를 읽고 다음만 확인했다: 보호 요청 401의 `AUTH_TOKEN_EXPIRED`·`AUTH_UNAUTHORIZED` 구분, 403 `AUTH_FORBIDDEN`, 재발급 503의 `AUTH_STATE_UNAVAILABLE`과 `AUTH_REFRESH_OUTCOME_UNKNOWN`(자동 재시도 금지) 구분. 8개 연산 전체에 대한 Notion 계약 직접 전수 대조는 **하지 않았다**.

**판정 경계.** MockMvc와 Testcontainers만 쓰는 BE 단독 확인이다. Swagger UI 수동 확인, 실제 FE·브라우저·배포(라이브) 환경, 상위(SCRUM-55) 인수와 최종 QA는 **NOT PERFORMED**.
