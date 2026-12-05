# SCRUM-77 BE 통합 리허설 보충 기록 (2026-12-05, W39-A 이영후 BE 범위)

[로컬 데모 리허설](SCRUM-77-be-demo-rehearsal.md)과 [최근 소매 표본 격리 검증](SCRUM-77-recent-retail-sample.md)의 보충이다.

- 소스: BE `origin/dev` `a082714`, 브랜치 `docs/SCRUM-77-integrated-rehearsal`. 변경은 이 문서 하나다.
- **배포 환경은 공개 읽기만 했다.** 운영에 POST·PATCH·DELETE를 보내지 않았고, 계정을 만들거나 로그인하지 않았다. KAMIS 호출 0.
- 인증 흐름은 loopback의 일회용 MySQL·Redis에서 실행했다. **운영 UI의 인증 리허설과 실제 소매가 시연은 남아 있으며, 이 문서는 SCRUM-77·SCRUM-53 완료 근거가 아니다.**
- 절차: BE 저장소에 `CLAUDE.md`·`AGENTS.md`가 없어 `README.md`와 상위 작업 공간 `CLAUDE.md`를 따랐다. ECC는 `agrihungry-ml/.claude` 고정본(revision `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`)의 `verification-loop`·`code-reviewer`를 읽었고 두 파일의 SHA-256이 `ECC-PROVENANCE.md`와 일치했다.
- 기준 블로커: [SCRUM-77 실제 소매가·통합 시연 환경 확인 요청](https://app.notion.com/p/42a790e56418811f9f97e6f8c7647187)의 "2026-12-05 통합 환경 현재 상태" 절.

## 1. 배포 환경 공개 확인 (2026-12-05 15:04~15:08 KST)

배포 버전은 블로커 기록의 값이다: API BE `93f65f1`, FE `https://app.agrimate.site` main `f184669`. **공개 응답으로 커밋을 확인하지는 못했다.**

명령 형태: `curl -sS --max-time 20 <URL>`, CORS는 `-X OPTIONS -H 'Origin: …' -H 'Access-Control-Request-Method: …'`. `api` = `https://api.agrimate.site`.

| 요청 | 결과 |
| --- | --- |
| `GET api/actuator/health` | 200, `status=UP` |
| `GET api/v3/api-docs` | 404 |
| `GET api/api/v1/posts` | 200, `page=1`·`size=20`·`totalElements=1`. 제목·닉네임은 옮기지 않음. 상세 GET은 조회수를 올리므로 호출하지 않음 |
| `GET api/api/v1/members/me` (토큰 없음) | 401 `AUTH_UNAUTHORIZED` |
| I-0 `/price-regions` | 503 `PRICE_API_UNAVAILABLE` |
| I-1 `/items` | 503 `PRICE_API_UNAVAILABLE` |
| I-2 `/prices/latest?region=3311` | 503 `PRICE_API_UNAVAILABLE` |
| I-3 `/prices?itemId=1&region=3311&from=2026-11-28&to=2026-12-03` | 503 `PRICE_API_UNAVAILABLE` |
| I-4 `/price-predictions?itemId=1&region=3311` | 503 `PRICE_API_UNAVAILABLE` |
| `OPTIONS /api/v1/posts`, FE origin, `GET` | 200, `Allow-Origin`=FE origin 정확 일치, `Allow-Credentials: true` |
| `OPTIONS /api/v1/posts`, `https://evil.example.invalid` | 403, CORS 허용 헤더 없음 |
| `OPTIONS /api/v1/auth/refresh`, FE origin, `POST`+`content-type` | 200, `Allow-Origin` 정확 일치, credentials `true` |
| `GET app/`, `/login`, `/signup`, `/prices`, `/legal/v1/terms`, `/legal/v1/privacy` | 모두 200. SPA 셸 응답일 수 있어 화면 동작의 증거는 아님 |

**FE 번들(정적 읽기):** `assets/index-BkrLM0OC.js` SHA-256 `590df0548fb578673505ef6ed617fbd4a1932443f56a9e01c6bba55746caaca0`. 빌드 값은 API `https://api.agrimate.site/api/v1`, `VITE_SIGNUP_DOCUMENT_VERSION=v1`, 시행일 `2026-12-04`, 약관·처리방침 URL `/legal/v1/*`, `priceApiLive=false`. 가입 요청은 문서 설정이 `ready`일 때 `agreements.documentVersion`을 싣는다(`signup-yQa8Qoq_.js`).

**Codex 독립 확인(오케스트레이션 메시지로 전달받음, 이 작업의 실행과 별개):** health 200 `UP`, 비회원 게시글 목록 200, `/members/me` 401 `AUTH_UNAUTHORIZED`, I-0~I-4 각각 503 `PRICE_API_UNAVAILABLE`, refresh preflight 200(FE origin 정확 일치, credentials `true`). Orca 브라우저의 배포 FE에서 가입 입력란과 필수 약관·개인정보 항목, 로그인 이메일·비밀번호 폼이 표시됨. 운영 제출은 없음.

## 2. 가입 문서 버전

| 구분 | 상태 |
| --- | --- |
| 승인 버전 | `v1`, 시행일 2026-12-04. Notion D02 및 [D02 블로커](https://app.notion.com/p/42a790e5641881788849c61f556a5934) "2026-12-04 운영 적용 및 검증" |
| 운영 BE 설정 | 같은 기록: BE `632a69d`에서 `v1` 저장 대조 후 **버전 필수**, 버전 없는 가입 400 `TERMS_VERSION_MISMATCH`. **현재 `93f65f1`에서는 재확인하지 않음**(가입 POST가 필요) |
| 배포 FE | `v1` 전송 설정(1장 번들) |
| 소스 기본값 | `SIGNUP_DOCUMENT_VERSION` 비어 있음, `…_REQUIRED=false`(`application.yml`) |

버전 필수 환경에서는 `agreements.documentVersion`이 없는 기존 명령이 가입 단계에서 400이 된다: `SCRUM-77-be-demo-rehearsal.md` 2절 스크립트와 `deploy/smoke.sh`(71행의 `signup.json`). 운영에서 다시 돌리기 전에 `documentVersion='v1'`을 넣어야 한다(`docs/db/member-auth.md` 이행 순서 6단계). 이 작업은 두 파일을 바꾸지 않았다.

## 3. loopback 실제 HTTP 흐름

기존 `PriceDemoServer`(합성 자료)를 그대로 썼고 하네스 코드는 커밋하지 않았다. 요청 구동 스크립트는 세션 임시 폴더에만 있다.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot'
$env:PRICE_DEMO_PORT = '18277'
$env:APP_SIGNUPCONSENT_DOCUMENTVERSION = 'v1'
$env:APP_SIGNUPCONSENT_DOCUMENTVERSIONREQUIRED = 'true'
# 표본 경로 변수(PRICE_ACCEPTANCE_*)는 두지 않는다 → 합성 자료, source=SYNTHETIC
.\mvnw.cmd -B spring-boot:test-run "-Dspring-boot.run.main-class=com.agrihungry.price.acceptance.PriceDemoServer"
```

컨테이너는 `mysql:8.4`·`redis:7.4`, 호스트 포트는 `127.0.0.1`만. 계정은 실행 때 만든 `…@example.invalid`와 임의 비밀번호이며 비밀번호·토큰은 출력하지 않았다.

| 요청 | 결과 |
| --- | --- |
| health | 200 |
| I-0 / I-1 | 200, 지역 2 / 첫 지역 품목 2 |
| I-2 | 200, `source=SYNTHETIC`, `priceType=RETAIL`(고정 상수), `collectedAt=null`, `baseDate=2026-11-05` |
| I-3 | 200, `source=SYNTHETIC`, 3행(`TRADED`·`MISSING`). 없는 지역 404 `REGION_NOT_FOUND` |
| I-4 (`prediction-interval` 미설정) | 503 `PRICE_API_UNAVAILABLE` |
| 가입: 버전 없음 / `v0` | 400 / 400 `TERMS_VERSION_MISMATCH` |
| 가입 `v1` | 201, `Location` 있음, 쿠키 없음 |
| 같은 이메일 재가입 | 409 `EMAIL_DUPLICATED` |
| 틀린 비밀번호 / 별도 로그인 | 401 `AUTH_INVALID_CREDENTIALS` / 200, `Bearer`, HttpOnly·SameSite=Lax refresh 쿠키, `no-store` |
| `GET /members/me` | 200 |
| 토큰 없는 작성 / 작성 | 401 `AUTH_UNAUTHORIZED` / 201, `isMine=true`, `Location` |
| 상세 / 목록 | 200 제목·본문 일치 / 200 `totalElements=1` |
| PATCH / 재조회 | 200 / 200 새 제목, `edited=true` |
| DELETE / 삭제 후 상세 / 목록 | 204 / 404 `POST_NOT_FOUND` / 200 `totalElements=0` |
| 일회용 DB 조회 | 동의 `terms=1, privacy=1, marketing=0, document_version=v1`, 동의 시각 있음. 회원 1, 게시글 soft delete |
| 정리: 비밀번호 탈퇴 M-6 | 204, 이후 `me` 401, 로그인 401 |
| preflight: `http://localhost:5173` / 다른 origin | 200 / 403 |
| 서버 종료 | 프로세스 강제 종료 뒤 이 실행 라벨의 컨테이너 0개(sandbox 폐기) |

첫 시도는 구동 스크립트가 `mvnw.cmd`를 상대 이름으로 불러 서버를 띄우기 전에 실패했고, 절대 경로로 고쳐 위 결과를 얻었다.

**`a082714`와 운영 `93f65f1`의 차이:** PR #61(비밀번호 탈퇴)·#62(OAuth 콜백)가 로컬에만 있다. `post`·`price`·`db/migration`·`member/controller`에는 diff가 없지만 `ErrorCode`, `AuthRateLimiter`, 탈퇴 서비스, 문자열 역직렬화기, 설정에는 있다. 따라서 이 결과는 `93f65f1` 실행 결과가 아니다. 탈퇴 API M-6은 이 diff에서 추가돼 운영에는 아직 없으므로, 운영에 만든 시연 계정은 이 경로로 지울 수 없다.

## 4. 대상 테스트 (Windows, JDK 25.0.4.1, Docker 29.9.3)

```powershell
.\mvnw.cmd -B test "-Dtest=SignupDocumentVersionContractTest,SignupDocumentVersionIntegrationTest,MemberSignupIntegrationTest,AuthIntegrationTest,PostApiIntegrationTest,PriceReadApiGateTest,PriceApiDefaultOffIntegrationTest,PriceDemoServerDataTest,PriceDemoServerIntegrationTest" "-Dspring.test.context.cache.maxSize=1"
```

`BUILD SUCCESS`, **131건, 실패 0·오류 0·skip 0**.

| 클래스 | 수 | 클래스 | 수 |
| --- | --- | --- | --- |
| `AuthIntegrationTest` | 34 | `PostApiIntegrationTest` | 29 |
| `MemberSignupIntegrationTest` | 14 | `PriceReadApiGateTest` | 29 |
| `SignupDocumentVersionContractTest` | 14 | `PriceApiDefaultOffIntegrationTest` | 1 |
| `SignupDocumentVersionIntegrationTest` | 2 | `PriceDemoServerDataTest` / `…IntegrationTest` | 7 / 1 |

실행하지 않은 것: 전체 `mvnw verify`(로컬 Docker 제약), spotless·coverage, 그 밖의 테스트, 실제 표본 인수 테스트, GitHub CI(커밋·푸시 없음).

### 4.1 Codex 독립 확인 (별도 증거, 오케스트레이션 메시지로 전달받음)

아래는 Codex의 scratch 검증 보고이며 이 작업에서 실행·재현하지 않았다. 3장(`v1` 필수)·4장(131건)의 수치와 합치지 않는다.

| 확인 | Codex 보고 |
| --- | --- |
| 기존 테스트 | 74건 통과: `MemberSignupIntegrationTest` 14, `PostApiIntegrationTest` 29, `PriceReadApiGateTest` 29, `SignupDocumentVersionIntegrationTest` 2 |
| 실제 HTTP 테스트 1건 | `PriceDemoServer`, 격리 MySQL·Redis, **테스트 기본 문서 설정**(승인 버전 없음, 필수 아님. 3장의 `v1` 필수 설정이 아님) |
| 인증 | 가입 201, 로그인 200, Origin과 빈 JSON 본문의 refresh 200, 회원 조회, 비회원 작성 401 |
| 게시글 | 작성 → 조회 → PATCH → 조회 → DELETE → 삭제 후 404 |
| 가격 | I-0~I-3 200 `source=SYNTHETIC`, 비활성 I-4 503 |

refresh(A-5)의 실제 HTTP 호출은 이 Codex 확인에 있고 3장의 흐름에는 없다.

## 5. 검증 상태

| 항목 | 상태 |
| --- | --- |
| 대상 build·test | PASS (4장 범위) |
| loopback 인증·게시글·합성 가격·게이트 | VERIFIED (로컬 `a082714`, 3장) |
| 운영 health·공개 목록·가격 꺼짐·CORS | VERIFIED (공개 읽기, 1장) |
| 운영 가입·로그인·게시글 CRUD | **NOT PERFORMED** |
| 배포 UI 인증 리허설 | **NOT PERFORMED** (Codex의 폼 표시 확인은 제출 전 화면까지) |
| 실제 소매가 통합 시연 | **NOT PERFORMED**. 운영 I-0~I-4가 503 |

블로커 기록에는 2026-12-05 운영 브라우저의 로그인·세션 복원·갱신·알림 확인이 있고 근거는 SCRUM-23·50 댓글이라고 적혀 있다. 이 작업에서 재현하지 않았다. 같은 기록은 운영 가입 흐름·탭 간 로그아웃 전파·게시글 CRUD 브라우저 리허설을 미확인으로 둔다.

## 6. 남은 선행과 담당

Jira 상태는 2026-12-05 조회값이다. 담당은 Jira 담당자 또는 블로커 기록 기준이다.

| 선행 | 담당 | 상태·근거 |
| --- | --- | --- |
| 1단계 품목 목록 승인, 숫자 `itemId` 회신, 허용 목록 적용일 | 고경민 (권장안 제출: 이영후) | [공통 품목 ID 요청](https://app.notion.com/p/42c790e5641881e38d62e759197b4cdd): 양파·사과 후지 × 5지역 권장, 승인·회신 대기 |
| 서비스 가격 카탈로그·제공 목록·`prod` 활성화 조건 구현과 병합 (SCRUM-41, 진행 중) | 고경민 | 원격 `feat/SCRUM-41-service-price-catalog` = `b164cc4`, `dev` `a082714`에 **미포함**. 이 작업은 그 브랜치를 검토·실행하지 않음 |
| 운영 DB 실측 적재 경로, 운영 가격 API 활성화, HTTPS 리허설 | 블로커 기록상 BE 구현 쪽(고경민) 보고, 적재 경로는 미정 | 현재 적재기는 local·test 전용 |
| FE 가격 화면 live 연결 (SCRUM-47, 진행 중) | 고경민 | 배포 번들 `priceApiLive=false` |
| 가입·로그인 FE 인수 (SCRUM-23, 진행 중) | 고경민 | 위 블로커 기록 |
| 통합 배포·쿠키·콜백 (SCRUM-52, 진행 중), 중간 시연 점검 (SCRUM-53, 해야 할 일) | 고경민 | Jira |
| 배포 UI의 가입(`v1`)→로그인→게시글 CRUD 리허설과 시연 계정 사용·정리 방식 | 이영후 (SCRUM-77). 운영 쓰기 승인 필요 | 미수행. 운영에 M-6이 없어 계정이 남음 |
| `deploy/smoke.sh`·기존 리허설 명령에 문서 버전 반영 | 미배정 | 2장 |

SCRUM-21은 `완료`, SCRUM-77은 `진행 중`이다. 이 작업은 Jira·Notion을 읽기만 했다.
