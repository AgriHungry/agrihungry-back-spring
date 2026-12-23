# SCRUM-77 BE 로컬 데모 리허설 (Lee 범위)

> 후속 결과 (2026-12-23 기준): 이 문서의 "가격 API 없음·I-4 없음·404" 기록은 2026-12-02 시점이다. 이후 가격 조회 API(I-0~I-3)는 운영에서 `service-list`·`kamis`로 활성화됐고, I-4 예측 적재·조회는 SCRUM-122로 구현돼 운영에서 모델 `lgbm-price-v1`의 예측을 제공한다(제공 목록은 14지역×12품목 중 166조합). 12월 17~18일 운영 통합 QA에서 가입·로그인, 게시글·댓글, 가격 화면과 예측 표시가 확인됐다. [가격 조회 API](../price/price-read-api.md) · [SCRUM-122](SCRUM-122-service-forecast-load.md) · [운영 QA](https://app.notion.com/p/439790e5641881cd9883d81161428668)

- 작성: 2026-12-02. 소스 기준: BE `origin/dev` `07daafb`.
- **이 문서는 재현 절차와 소스로 읽은 기대값이다. 작성 과정에서 서버 기동·HTTP 요청·테스트·build를 실행하지 않았다.** 격리 BE의 실제 실행은 Codex가 별도로 했고, 전달받은 결과는 6절에 Codex의 것으로 구분해 적었다.
- 절차: 이 저장소에는 `CLAUDE.md`·`AGENTS.md`가 없어 `README.md`를 따랐다. ECC는 형제 저장소 `agrihungry-ml/.claude` 고정본(revision `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`, `verification-loop/SKILL.md` SHA-256이 `ECC-PROVENANCE.md`와 일치)을 읽고 diff 검토와 대상 환경 분리 보고만 적용했다.

## 1. 전제 (격리 로컬)

- 이미 떠 있는 **전용 loopback BE**와 버려도 되는 전용 MySQL·Redis만 쓴다. 공유·원격 인스턴스에는 실행하지 않는다. 기동 방법은 `README.md` "로컬 실행".
- `local` 프로필(HTTP라 refresh 쿠키 `Secure` 꺼짐), `JWT_SECRET`은 환경 변수로 필수(`application.yml`). 값은 기록·공유하지 않는다.
- 이미지·외부 저장소는 필요 없다. 아래 게시글은 `itemId`·`imageIds`를 보내지 않는다.

## 2. 절차 (PowerShell 5.1)

`$base`의 포트는 격리 BE의 실제 포트로 바꾼다. 비밀번호는 실행 때 생성하고 출력하지 않는다. 토큰도 출력하지 않는다.

```powershell
$base = 'http://127.0.0.1:<port>'
$run  = Get-Random -Minimum 100000 -Maximum 999999
$email = "demo$run@example.com"
$pw   = [guid]::NewGuid().ToString('N')

function Invoke-Step($label, $method, $path, $body, $token) {
  $p = @{ Method = $method; Uri = "$base$path"; UseBasicParsing = $true }
  if ($body)  { $p.Body = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Depth 5)); $p.ContentType = 'application/json' }
  if ($token) { $p.Headers = @{ Authorization = "Bearer $token" } }
  try {
    $r = Invoke-WebRequest @p
    Write-Host "$label -> $([int]$r.StatusCode)"
    if ($r.RawContentLength -gt 0) { [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray()) | ConvertFrom-Json }
  } catch {
    if (-not $_.Exception.Response) { throw }
    Write-Host "$label -> $([int]$_.Exception.Response.StatusCode)"
  }
}

$signup = @{ email = $email; password = $pw; nickname = "demo$run"; agreements = @{ terms = $true; privacy = $true; marketing = $false } }
$m     = Invoke-Step '1 signup'          POST   '/api/v1/members'    $signup
$login = Invoke-Step '2 login'           POST   '/api/v1/auth/login' @{ email = $email; password = $pw }
$t     = $login.accessToken
$post  = Invoke-Step '3 create'          POST   '/api/v1/posts'      @{ category = 'FREE'; title = 'demo title'; content = 'demo body' } $t
$id    = $post.postId
$null  = Invoke-Step '4 read'            GET    "/api/v1/posts/$id"  $null $t
$e     = Invoke-Step '5 edit'            PATCH  "/api/v1/posts/$id"  @{ title = 'demo title (edited)' } $t
$r     = Invoke-Step '6 read after edit' GET    "/api/v1/posts/$id"  $null $t
$null  = Invoke-Step '7 delete'          DELETE "/api/v1/posts/$id"  $null $t
$null  = Invoke-Step '8 read deleted'    GET    "/api/v1/posts/$id"  $null $t
```

## 3. 기대 상태 (소스 근거, 실행 결과 아님)

| 단계 | 기대 | 확인할 것 | 근거 (`src/main/java/com/agrihungry/`) |
| --- | --- | --- | --- |
| 1 가입 | `201` | `memberId`, `Location`. 토큰·세션 없음 | `member/controller/MemberController.java`, `member/service/MemberService.java` |
| 2 별도 로그인 | `200` | `accessToken`, `tokenType=Bearer`, refresh는 HttpOnly 쿠키, `no-store` | `auth/controller/AuthController.java` |
| 3 작성 | `201` | `postId`, `Location`, `isMine=true` | `post/controller/PostController.java` |
| 4 읽기 | `200` | 제목·본문 일치 | 같은 파일 |
| 5 수정 | `200` | 새 제목, `edited=true` | `post/service/PostCommandService.java` |
| 6 재조회 | `200` | 수정 내용 유지 | `PostController.java` |
| 7 삭제 | `204` | 본문 없음 (soft delete) | `PostCommandService.java` |
| 8 삭제 후 읽기 | `404` | `POST_NOT_FOUND` | `post/service/PostQueryService.java`, `global/exception/ErrorCode.java` |

선택 음성 확인: 같은 가입 재요청 `409 EMAIL_DUPLICATED`, 약관 미동의 `400 TERMS_REQUIRED`, 틀린 비밀번호 `401 AUTH_INVALID_CREDENTIALS`, 토큰 없는 작성 `401 AUTH_UNAUTHORIZED`. 로그인을 반복하면 rate limit에 걸릴 수 있다.

데모 회원은 DB에 남고 게시글은 soft delete다. 정리는 전용 DB를 만든 쪽이 맡는다.

## 4. 가격 API (I-0~I-4) 경계

> **이력(2026-12-02, `07daafb` 기준):** 이 절의 표·목록과 6장의 가격 404 결과는 그 커밋의 기록이며 최신 상태가 아니다. 병합 커밋 `401592f`에는 I-0~I-3 읽기 코드가 있고
> **기본 꺼짐(네 경로 503 `PRICE_API_UNAVAILABLE`)**, `local`·`test` opt-in 전용이다. I-4는 여전히 없다. `401592f`의 통합 테스트는 아직 실행하지 않았고 이 리허설도 그 커밋 기준으로 갱신하지 않았다(`docs/price/price-read-api.md` 4.1).
> **시연 주의:** 응답의 `source=KAMIS`·`priceType=RETAIL`은 코드의 고정값이라 합성 데이터에도 붙는다. 실제 가격 수집의 증거가 아니며 합성 값은 mock이라고 표시한다(같은 문서 0.3).
> **갱신(2026-12-04):** `source`는 더 이상 고정값이 아니라 자료 출처 선언(`kamis`·`synthetic`)이다. PR #16은 `dev`에 병합됐다. 현재 상태는 `docs/price/price-read-api.md` 0장·4.1과 `SCRUM-77-frozen-retail-price-acceptance.md` 6·7장을 본다.

**병합된 BE `07daafb`에는 호출 가능한 가격 API가 없다.** 가격 데모는 이 리허설 범위에 넣지 않는다.

| 항목 | 상태 | 소스 근거 |
| --- | --- | --- |
| I-0 `/price-regions`, I-1 `/items`, I-2 `/prices/latest` | 라우트·구현 **없음** | `src/main/java`의 `@RequestMapping`은 auth, members(가입·검색·프로필·팔로우), posts(댓글·좋아요), post-images, notifications뿐이고 `price` 패키지가 없다. 이 저장소에는 세 항목의 정의 문서가 없어(경로 이름은 6절의 Codex 전달 내용) 항목별 계약은 대조하지 않았다 |
| I-3 `/prices` (실측 조회) | API **없음**, 스키마만 있음 | `src/main/resources/db/migration/V202612011700__create_price.sql`(`price_daily_actual`), `docs/db/price.md` 머리말(API·적재기·스케줄러는 범위 밖) |
| I-4 `/price-predictions` (예측 조회) | API **없음**, 스키마와 기준 쿼리 문서만 있음 | 같은 마이그레이션(`price_prediction_batch`·`_result`), `docs/db/price.md` §6.3 "API 구현은 범위 밖" |
| 데이터 | 마이그레이션은 데이터를 넣지 않고 적재기 쓰기 코드도 없음 | `docs/db/price.md` §3, §9 |
| KAMIS 실시간 호출 | BE에 호출 코드 **없음** | `application.yml`의 `app.kamis.api-key` 설정 자리만 있음 |

- **원천 유형은 소매(retail):** ML `origin/dev` `2143f6e`의 `docs/collection-plan.md`·`docs/kamis-source-contract.md`가 KAMIS `periodRetailProductList`(일별 소매가격)를 원천으로 적는다. BE 가격 테이블에는 원천·가격 유형 컬럼이 없어 DB만으로 소매·도매를 구분할 수 없다(ML `docs/price-contract-reconciliation.md`, 미결).
- **mock 경계:** 병합된 BE에는 mock 가격 엔드포인트도 없다. `PriceSchemaTest`의 합성 카탈로그는 테스트 전용 스키마 검증이다. 커뮤니티의 `app.community.items`(`post/catalog/ConfigItemCatalog.java`)는 게시글 품목 설정이지 가격 데이터가 아니다. 화면이나 발표에서 가격을 mock으로 보여 주면 **mock**이라고 표시한다.
- **오프라인 기준 모델 보고서**(ML `docs/scrum68-baseline-comparison.md`, 고정 `MARKET` 표본, KAMIS 호출 0·DB 0)는 탐색 실험 기록이며 실시간 소매가격 API나 I-3/I-4 동작의 증거가 아니다.

## 5. Jira 상태 (작업 지시에 전달된 값, 이 작성에서 Jira를 조회하지 않음)

- SCRUM-31, SCRUM-43: 완료. 위 ML 문서의 머리말은 작성 시점 표현("SCRUM-43 완료가 아님")이므로 현재 Jira 상태와 다를 수 있다.
- 상위 SCRUM-53: SCRUM-23, SCRUM-47, SCRUM-52를 아직 기다린다. 이 리허설 노트는 SCRUM-53 완료 근거가 아니다.

## 6. 확인 상태

### 6.1 Codex 로컬 실행 결과 (오케스트레이션 메시지로 전달받음)

대상은 재사용한 격리 loopback BE(빌드 `424d449`)다. `git diff --stat 424d449 07daafb`는 `docs/db/price.md`와 `docs/verification/SCRUM-75-auth-deployment-review.md`만 바뀐 것을 보여 주므로(이 작성에서 확인) 이 확인 항목의 runtime은 동등하다고 본다. 아래 HTTP 결과는 Codex의 보고이며 이 작성에서 재현하지 않았고, 2절 스크립트를 실행한 결과도 아니다.

| 확인 | Codex 보고 결과 |
| --- | --- |
| 가입 | `201`, 쿠키 없음 |
| 별도 로그인 | `200` |
| 게시글 작성 | `201` |
| 상세, 목록 `page=1` | `200` |
| 작성자 PATCH | `200` |
| DELETE | `204` |
| 삭제 후 GET | `404` (샘플 게시글 삭제됨) |
| 공식 API v2 I-0 `/price-regions`, I-1 `/items`, I-2 `/prices/latest`, I-3 `/prices`, I-4 `/price-predictions` (필요한 곳은 파라미터 포함) | 모두 `404 RESOURCE_NOT_FOUND` |

### 6.2 범위

Codex 재검증에서 2절 PowerShell 스크립트를 같은 격리 BE에 실행했다. 가입부터 삭제 후 재조회까지 8단계의 상태가 3절 기대값과 일치했다.

| 구분 | 상태 |
| --- | --- |
| 소스 읽기·라우트 확인 (이 작성) | 수행 |
| build·test·lint·coverage | 이 작성에서 실행하지 않음 (문서만 변경) |
| 로컬 loopback 확인 | Codex 보고(6.1). 선택 음성 확인(3절)은 보고에 없음 |
| 통합 staging·배포 환경 | **수행하지 않음** |
| 가격 API 데모 | 해당 구현 없음 (소스 확인 + Codex의 404 보고) |
