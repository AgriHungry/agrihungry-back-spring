# SCRUM-28 소셜 가입·소셜 탈퇴의 로컬 격리 확인 (BE + FE, 2026-12-08)

FE 화면을 개발 프록시로 **로컬의 실제 BE**에 붙여 눌러 본 기록이다. 제공자와 메일은 **로컬 가짜**다. 실제 Google·네이버, 운영 서버·DB, 실제 메일, HTTPS는 확인하지 않았다. 이 기록은 SCRUM-28 완료 판단의 근거 일부이며 운영 활성화의 근거가 아니다. 제품 코드(`src/main`, FE `src`)는 바꾸지 않았다.

> 후속 결과 (2026-12-23 기준): 위 "실제 Google·네이버, 운영 서버, 실제 메일, HTTPS는 확인하지 않았다"는 2026-12-08 로컬 리허설의 범위다. 이후 운영 메일은 2026-12-04부터 켜져 있다고 기록됐고([Jira SCRUM-28](https://rhrudals312.atlassian.net/browse/SCRUM-28) 2026-12-06 댓글), 소셜 로그인은 2026-12-10에 운영에서 켜져 같은 날 Google·네이버 로그인이 확인됐다([Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글). 2026-12-17 운영 QA에서 Google 가입·로그인·탈퇴가 확인됐고 네이버 가입은 실행하지 않았다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 3-1~3-9). SCRUM-28은 2026-12-16에 완료됐다.

## 1. 환경

| 항목 | 값 |
| --- | --- |
| BE | `origin/dev` `00d789d` + 이 브랜치의 테스트 코드 |
| FE | `origin/dev` `f9d6947`(제품 코드 변경 없음) |
| OS·도구 | Windows 10, Docker 28.0.1, Temurin 25.0.5, Node 26.13.1, Chrome 158 headless |
| 컨테이너 | 로컬에 있던 `mysql:8.4`, `redis:7.4`, `testcontainers/ryuk:0.14.0`. 포트는 `127.0.0.1`만 |
| 브라우저 | 모바일 에뮬레이션 390×844, CDP 스크립트로 버튼·입력 조작(스크립트는 저장소에 넣지 않았다) |
| 프로필·설정 | `test` 프로필, `app.auth.cookie.secure=false`, 소셜 로그인(google·naver)·가입 이메일 확인·탈퇴 재인증 켬 |
| FE 설정 | `VITE_USE_MOCK=false`, `VITE_OAUTH_PROVIDERS=google`(네이버 확인 때만 `google,naver`), `VITE_SOCIAL_WITHDRAWAL=true`, 프록시 대상 `http://127.0.0.1:18080`, 가입 문서 설정 없음 |

## 2. 시연 서버 띄우는 법

`src/test/java/com/agrihungry/auth/acceptance/`(테스트 코드 전용, `PriceDemoServer`와 같은 방식).

```powershell
.\mvnw.cmd -B spring-boot:test-run "-Dspring-boot.run.main-class=com.agrihungry.auth.acceptance.OAuthDemoServer"
```

FE worktree에서:

```powershell
$env:VITE_USE_MOCK='false'; $env:VITE_OAUTH_PROVIDERS='google'; $env:VITE_SOCIAL_WITHDRAWAL='true'
$env:AGRIHUNGRY_DEV_API_PROXY_TARGET='http://127.0.0.1:18080'
npm.cmd run dev -- --port 5173 --strictPort
```

브라우저는 반드시 `http://localhost:5173`으로 연다. `http://127.0.0.1:5173`은 허용 Origin이 아니라 쿠키를 쓰는 요청이 403이다.

| 환경 변수 | 기본 | 뜻 |
| --- | --- | --- |
| `OAUTH_DEMO_PORT` | 18080 | BE 포트 |
| `OAUTH_DEMO_CONTROL_PORT` | 18081 | 가짜 인가 화면·진단 포트 |
| `OAUTH_DEMO_FE_ORIGIN` | `http://localhost:5173` | 허용 Origin, 콜백 base, FE 복귀 주소(`/auth/oauth/callback`, `/auth/oauth/reauth`) |
| `OAUTH_DEMO_REVOCATION` | `false` | 폐기 캡처·outbox 켬. 작업자 첫 실행은 24시간 뒤라 시연 중 제공자를 부르지 않는다 |

> 후속(SCRUM-27): 이 기록 뒤 하네스에 선택 기능이 더해졌다. 폐기 켬이면 작업자가 loopback 가짜 폐기 endpoint만 부르며 `POST /revocation/run`으로 `PENDING → DONE`을 볼 수 있다. 절차·확인 목록은 [SCRUM-27-social-browser.md](SCRUM-27-social-browser.md). 아래 §3의 결과는 그 기능 이전의 관찰이다.

| 진단(loopback `127.0.0.1:18081`) | 내용 |
| --- | --- |
| `GET /mail?kind=signup\|withdrawal\|reset` | 메모리 메일 대역의 발송 수와 마지막 수신 주소·코드. 콘솔 로그에는 남기지 않는다 |
| `POST /clock?advanceSeconds=n`, `POST /clock?reset=true` | 서버 시계 이동(코드·확인 기록 만료 확인용). Redis TTL은 실제 시간이다 |
| `GET /db` | 회원 상태·연결·폐기 outbox 행(식별자·이메일 값 없음) |
| `POST /shutdown` | 앱·컨테이너 종료. Ctrl+C도 된다 |

- 가짜 인가 화면에서 계정 식별자, 이메일, 검증 여부, `auth_time`(방금/1시간 전/없음), 취소를 고른다.
- 가짜 제공자의 token 응답은 하나라서 **한 번에 한 흐름**만 진행한다.
- 기동은 이 PC에서 약 4분이 걸렸다(MySQL 첫 기동 2분 13초 포함).

## 3. 결과

"확인함"은 아래 환경에서 화면·응답을 관찰했다는 뜻이다. 쿠키·토큰·코드 값은 기록하지 않았다.

### 3.1 가입

| 항목 | 요청·응답 | 화면 | 결과 |
| --- | --- | --- | --- |
| Google 검증 이메일 최초 로그인 → 가입 → 재로그인 | A-7 302 → A-8 302 `NEED_PROFILE` → A-9 201 → A-8 `SUCCESS` → A-5 200 | "별명 설정" → "가입이 끝났습니다. 가입에 쓴 소셜 로그인으로 다시 로그인해 주세요." → 홈 | 확인함 |
| 미검증 이메일 → A-13 → A-14 → A-9 → 재로그인 | `NEED_EMAIL_VERIFICATION` → A-13 202 → A-14 204 → A-9 201 → `SUCCESS` | "이메일 확인이 끝났습니다…" | 확인함 |
| 틀린 코드 | A-14 400 `EMAIL_CODE_INVALID` | "코드가 맞지 않습니다…" | 확인함 |
| 만료(서버 시계 +330초) | A-14 400 `EMAIL_CODE_EXPIRED` | "코드 사용 시간이 지났습니다…" | 확인함 |
| 재전송 간격 | 화면: 버튼 비활성 + 남은 시간. 서버: A-13 429 `TOO_MANY_REQUESTS`, `Retry-After: 60` | "1분 뒤에 다시 보낼 수 있습니다." | 확인함(429는 화면에서 누를 수 없어 같은 페이지의 직접 fetch로 확인) |
| 60초 뒤 재전송 → 새 코드로 확인 | A-13 202 → A-14 204 | | 확인함 |
| 이미 가입한 이메일(제공자 검증) | A-8 `EMAIL_CONFLICT` | "같은 이메일로 가입한 계정이 있어 소셜 로그인으로는 들어올 수 없습니다." + "이메일로 로그인" | 확인함 |
| 이미 가입한 이메일(코드 확인 경로) | A-14 204 → A-9 409 `SOCIAL_EMAIL_CONFLICT` | "…이 소셜 계정으로는 가입할 수 없습니다. 그 이메일의 기존 계정으로 로그인해 주세요." | 확인함 |
| 제공자 화면에서 취소 | A-8 `FAILED` | "소셜 로그인을 완료하지 못했습니다." + "로그인 화면에서 다시 시도" | 확인함 |
| 네이버 최초 가입(가짜) | `NEED_EMAIL_VERIFICATION` → A-13 202 → A-14 204 → A-9 201 → `SUCCESS` | | 확인함(가짜 userinfo) |

### 3.2 소셜 탈퇴

| 항목 | 요청·응답 | 화면 | 결과 |
| --- | --- | --- | --- |
| 동의 없이 제공자 버튼 | 요청 없음 | "탈퇴하려면 위 내용을 확인하고 동의해 주세요." | 확인함 |
| `SUCCESS` 끝까지 | M-15 200(`max_age=0`) → M-16 302 `SUCCESS` → A-5 200 → M-17 `{}` 200 → M-6 204 | "본인 확인이 끝났습니다. 아직 탈퇴하지 않았습니다." → "네, 탈퇴합니다" → 홈 + "탈퇴가 완료되었습니다…", DB `WITHDRAWN`·연결 해제 | 확인함 |
| `NEED_EMAIL_CODE` 끝까지(1시간 전 `auth_time`) | M-16 `NEED_EMAIL_CODE` → M-18 202 → M-17 `{code}` 200 → M-6 204 | 홈 + 완료 안내. 코드는 가입 때 확인한 주소로 갔고 제공자가 주장한 주소가 아니었다 | 확인함 |
| `FAILED`: 다른 계정 | M-16 `FAILED` | "본인 확인을 완료하지 못했습니다…" + "처음부터 다시" | 확인함 |
| `FAILED`: 취소 | M-16 `FAILED` | 같은 문구. 새로고침해도 같다 | 확인함 |
| 검증 이메일 없는 계정의 M-18 | **503** `REAUTH_UNAVAILABLE` | "확인할 수 있는 이메일이 없거나 지금은 메일을 보낼 수 없어, 이 화면에서 탈퇴를 끝낼 수 없습니다. 탈퇴는 처리되지 않았습니다." | 확인함. 고객 지원 안내는 없다(§4-4) |
| 코드 형식 오류 | 요청 없음 | "인증 코드는 숫자 6자리입니다." | 확인함 |
| 틀린 코드 1~4번 / 5번째 | M-17 400 `EMAIL_CODE_INVALID` / 429 `Retry-After` | "코드가 맞지 않습니다…" / "…이 코드는 쓸 수 없습니다. 52초 뒤에…", 입력칸 비활성 | 확인함 |
| 코드 만료(서버 시계 +330초) | M-17 400 `EMAIL_CODE_EXPIRED` | "코드 사용 시간이 지났습니다. 코드를 다시 받아 주세요." | 확인함 |
| 재전송 제한 | 60초 안: 버튼 비활성. 브라우저 시계만 앞당겨 누름: M-18 429 `Retry-After: 57` | "방금 코드를 보냈거나 요청이 많습니다. 57초 뒤에…" | 확인함 |
| 복귀 화면 새로고침(마지막 확인·코드 입력 단계) | A-5만. M-17·M-6 재전송 없음 | "본인 확인을 완료하지 못했습니다…" + "처음부터 다시" | 확인함(FE README의 "새로고침하면 처음부터"와 같다, §4-3) |
| 제공자 화면에 있는 동안 다른 탭이 로그아웃 후 재로그인 | M-16 `FAILED` | 위 `FAILED` 문구 | 확인함 |
| 복귀 전에 다른 탭이 새 세션으로 로그인(주소창 A-7), `SUCCESS` | M-17 400 `REAUTH_TOKEN_INVALID` | "본인 확인이 만료됐거나 다른 로그인에서 시작된 것입니다. 탈퇴는 처리되지 않았습니다…" | 확인함 |
| 같은 방법, `NEED_EMAIL_CODE` | M-18 400 `REAUTH_REQUIRED` | 같은 문구 | 확인함 |
| 확인 기록 10분 만료(서버 시계 +660초) | M-18 400 `REAUTH_REQUIRED` | 같은 문구 | 확인함 |
| 마지막 확인 대기 중 다른 탭이 **화면에서** 로그아웃 후 재로그인 | 이 탭의 M-6 없음 | "다시 로그인해 주세요 / 로그인 상태가 아닙니다…" (§4-5) | 확인함 |
| 마지막 확인 대기 중 다른 탭이 **주소창 A-7**로 새 로그인(같은 회원) | M-6 204 | 홈. 이 탭은 처음 세션의 access token·증명을 그대로 썼고 서버의 처음 세션도 살아 있다 | 관찰(§4-7) |
| 네이버 취소 / 다른 계정 / 성공(가짜) | M-15 200(`auth_type=reauthenticate`), M-16 `FAILED`·`FAILED`·`SUCCESS` → M-17 → M-6 204 | 위와 같은 문구, 완료 안내 | 확인함(가짜) |
| 폐기 캡처 켬, Google `SUCCESS` 탈퇴 | M-6 204 | outbox 1행 `GOOGLE`·`PENDING`·암호문 있음·`attempts=0`. 10초 뒤에도 같다 | 행 생성까지 확인함. 폐기 호출은 하지 않았다 |
| 폐기 캡처 끔(기본)의 모든 탈퇴 | | outbox 0행 | 확인함 |
| 비밀번호 계정 탈퇴 | 로그인 200 → M-1 `hasPassword=true`, `socialProviders=[]` → M-6 204 | 비밀번호 폼 → "네, 탈퇴합니다" → 완료 안내 | 확인함 |

### 3.3 탈퇴 뒤 다른 탭(알림 스트림)

M-6 204 뒤 60초 동안 두 탭을 관찰했다. 한 번의 측정이다.

| 탭 | 스트림 | 60초 동안의 새 API 요청 | 화면 |
| --- | --- | --- | --- |
| 같은 브라우저의 두 번째 탭(세션 공유) | M-6 직후 FE가 끊음 | **0** | 로그인 화면 + "다른 탭에서 회원 탈퇴를 완료해 이 탭도 로그아웃되었습니다." |
| 다른 브라우저 컨텍스트(다른 세션) | 서버가 약 4.6초 뒤 닫음 | **1**: 약 0.8초 뒤 N-5 재연결 → 401 `AUTH_UNAUTHORIZED`. A-5 없음 | 로그인 화면 + "로그인이 종료되었습니다. 다시 로그인해 주세요." |

재연결·재발급 반복은 없었다. 이후 두 탭에서 프로필로 가려 해도 로그인 화면이었다.

### 3.4 계약 대조

| 항목 | 실제 |
| --- | --- |
| FE 복귀 경로 | BE `fe-callback-url`을 `<FE>/auth/oauth/reauth`, 로그인 콜백을 `<FE>/auth/oauth/callback`로 주면 맞물린다. BE에는 기본값이 없다(§4-2) |
| `REAUTH_UNAVAILABLE` 상태 코드 | M-18에서 **503**. FE는 code로 갈라 안내가 맞게 나왔다. Notion의 400과의 차이는 문서 결정이 남아 있다(이번에 Notion은 다시 읽지 않았다) |
| M-1 `socialProviders` | 대문자 배열 `["GOOGLE"]`, `["NAVER"]`, 없으면 `[]`. FE는 소문자로 바꿔 비교한다 |
| 쿠키 | 아래 표. Google 흐름에서 관찰한 것은 모두 `HttpOnly; SameSite=Lax`, `Domain` 없음, 로컬 설정이라 `Secure` 없음. 네이버의 시도 쿠키는 따로 기록하지 않았다 |
| 프록시의 Origin 검사 | `Origin: http://localhost:5173`은 통과. `http://127.0.0.1:5173`, 다른 origin, `Origin` 없음은 A-5·A-9·M-17 경로에서 403 `AUTH_FORBIDDEN` |
| CORS | 브라우저는 FE origin만 부르므로 프록시 구성에서는 preflight가 없었다. 수동 preflight는 Vite가 직접 204(`Access-Control-Allow-Origin` 없음)로 답한다. BE에 직접 보내면 허용 origin 200 + `Allow-Origin`·`Allow-Credentials`, 다른 origin 403 |
| 가짜 제공자로 가는 최상위 이동 | `127.0.0.1`(FE와 다른 사이트)에서 `localhost` 콜백으로 돌아올 때 Lax 쿠키가 실렸다 |

| 쿠키 | Path | Max-Age |
| --- | --- | --- |
| `refresh_token` | `/api/v1/auth` | 1209600 |
| `oauth_state_google` | `/` | 600 |
| `signup_proof` | `/` | 600 |
| `withdrawal_reauth_state_google` | `/` | 600 |
| `withdrawal_reauth` | `/` | 600 |

## 4. 찾은 불일치·한계(심각도 순)

기능을 막는 결함은 위 확인 범위에서 찾지 못했다. 아래는 모두 낮음 또는 관찰이다.

1. **(낮음, BE 기존 동작) 새로고침·전체 이동이 잦으면 N-5가 429.**
   - 재현: 로그인한 탭에서 수 초 안에 전체 페이지 이동을 여러 번 한다(탈퇴 재인증을 거듭 시도해도 같다). 또는 N-5를 1초씩 8번 연달아 연다.
   - 기대: 닫힌 연결은 회원당 상한에서 바로 빠진다. 실제: 6번째부터 429 `Retry-After: 5`. 45초 뒤에는 다시 200.
   - 프록시를 거치든 BE에 직접 보내든 같았다. 추정 원인: 끊긴 연결을 다음 heartbeat(15초) 쓰기에서야 알고, `app.notification.stream.max-per-member` 기본 5(`NotificationStreams`, `NotificationStreamProperties`). 화면 동작은 계속됐다.
2. **(낮음, 설정 문서) BE `.env.example`에 `OAUTH_WITHDRAWAL_REAUTH_ENABLED`·`OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL`이 없다.** 값의 경로가 `/auth/oauth/reauth`여야 한다는 것은 FE README에만 있다. 기본 꺼짐이라 지금 동작에는 영향이 없다.
3. **(관찰, FE 문구) 새로고침 뒤 안내가 실패처럼 보인다.** 마지막 확인·코드 입력 단계에서 새로고침하면 "취소했거나, 다른 계정을 골랐거나…"가 나오며 새로고침은 원인에 없다. 처음부터 다시 하는 동작 자체는 문서대로다(`WithdrawalReauthView.vue`, `SOCIAL_TEXT.failed`).
4. **(관찰, 계약 대조) 복구 안내.** BE 문서 SCRUM-27 §4는 `REAUTH_UNAVAILABLE`에서 "고객 지원으로 문의" 안내를 적었지만 FE 문구에는 문의 경로가 없다. 지원 절차 자체가 미정이다.
5. **(관찰, FE) 다른 탭이 로그아웃 후 다시 로그인해도** 마지막 확인 탭은 "로그인 상태가 아닙니다"에 머문다. 탈퇴는 보내지 않으므로 안전한 쪽이다.
6. **(남은 결정) `REAUTH_UNAVAILABLE` 503(BE) 대 400(Notion).** 화면 동작에는 차이가 없었다.
7. **(관찰, 인위적 조건) 주소창으로 A-7을 열어 새 세션을 만든 경우**, 처음 탭의 마지막 확인은 처음 세션으로 M-6 204가 된다. 같은 회원이었고 화면의 버튼으로는 만들 수 없는 경로다. 다른 회원으로 바꾼 경우는 확인하지 않았다.

서버 시계나 브라우저 시계를 인위로 옮긴 단계에서는 화면의 남은 시간이 서버 판정과 어긋나게 보였다. 시험 조작의 결과라 결함으로 세지 않았다.

## 5. 확인하지 못한 것

| 항목 | 이유 |
| --- | --- |
| 실제 Google·네이버(`max_age=0`·`auth_time`, `auth_type=reauthenticate`, 취소 콜백, 동의 화면) | 외부 접속 범위 밖 |
| HTTPS, `Secure`·`__Host-` 쿠키, FE와 API가 다른 origin인 배포 구성의 CORS·SameSite | 로컬 HTTP + 개발 프록시만 |
| 실제 SMTP 전달·메일 표시 | 메모리 대역 |
| 제공자 폐기 호출 | 앱 작업자는 실제 주소가 고정돼 있어 돌리지 않았다(outbox 행까지). 가짜 endpoint 실행은 후속 [SCRUM-27-social-browser.md](SCRUM-27-social-browser.md) |
| 가입 문서를 연결한 상태(`VITE_SIGNUP_*`)의 A-9 | 설정하지 않았다 |
| 실패 응답: A-9 503·네트워크 오류, M-6 503·결과 불명, M-15 429·503 | 이번에 장애를 주입하지 않았다 |
| A-14의 5번째 실패 잠금, 가입 중·M-16 전의 뒤로 가기(bfcache), 콜백 URL 재사용 | 이번 범위에서 누르지 않았다 |
| 실제 모바일 기기·다른 브라우저 | Chrome 에뮬레이션만 |

## 6. 검증 기록

| 무엇 | 결과 |
| --- | --- |
| `OAuthDemoServerIntegrationTest`(1건) | 통과, 실패·오류·건너뜀 0. 마지막 실행 뒤에는 서식 정리(`spotless:apply`)만 있었다 |
| `./mvnw -o spotless:check`, `./mvnw -o -q test-compile` | 통과 |
| 시연 서버 두 번(폐기 끔·켬) `POST /shutdown` 뒤 `docker ps -a` | 만든 컨테이너 없음. 기존 4개(`trustmaple-*` 3, `sts2-test-db`)의 ID·상태가 시작 전과 같다 |
| 전체 `./mvnw verify`, FE `npm test`, GitHub CI | **실행하지 않았다** |

첫 시연 실행에서는 시작 안내문 출력 코드의 오류로 `main` 스레드가 끝났다(앱은 계속 동작). 고친 뒤 테스트에 안내문 단언을 더했고, 폐기 켬 실행에서 안내문이 정상 출력됐다.
