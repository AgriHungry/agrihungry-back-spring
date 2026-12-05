# 소셜 로그인 A-7·A-8·A-9 롤아웃 (SCRUM-25, W11)

SCRUM-52의 OAuth 콜백 검증을 위해 A-7·A-8을 SCRUM-27과 독립으로 구현했고, 이어서 A-9 가입 HTTP를 붙였다(SCRUM-24 진행 중이라 로컬 가짜 제공자로만 검증). **기본은 꺼짐**이며, 실제 Google·네이버 접속, 콘솔 등록, 운영 배포는 하지 않았다. 검증은 loopback 가짜 제공자와 Testcontainers만 썼다.

## 1. 범위

| 항목 | 상태 |
| --- | --- |
| A-7 `GET /api/v1/auth/oauth2/{google\|naver}` | 구현 |
| A-8 `GET /api/v1/auth/oauth2/{google\|naver}/callback` | 구현 |
| A-9 `POST /api/v1/auth/oauth2/signup` | 구현 |
| A-13 `POST /api/v1/auth/oauth2/signup-email/codes`, A-14 `POST .../signup-email/verifications` | 구현, **기본 꺼짐**(§2.1) |
| M-15~M-18 재인증 | 없음 |
| FE 콜백 화면 | BE 저장소 범위 밖. 2026-12-05 확인한 FE `origin/dev` 라우터에는 없다 |

## 2. 동작

- A-7: 302로 제공자 인가 화면에 보낸다. 시도마다 state·nonce·PKCE verifier·브라우저 값(각 256비트)을 새로 만든다. 지원하지 않는 제공자는 400 `UNSUPPORTED_PROVIDER`.
- A-8: 302로 **설정한 FE URL 하나**에 `?status=SUCCESS|NEED_PROFILE|NEED_EMAIL_VERIFICATION|EMAIL_CONFLICT|FAILED`만 붙여 보낸다. 요청 값으로 이동 주소를 바꿀 수 없다.
  - `SUCCESS`: W08 refresh 쿠키. FE는 A-5를 호출한다.
  - `NEED_PROFILE`: 가입 증명 쿠키(10분). FE는 닉네임·약관 화면을 보여 주고 A-9를 호출한다.
  - `NEED_EMAIL_VERIFICATION`(제공자 이메일 없음·미검증·형식 아님. 네이버는 항상): A-13·A-14가 켜져 있으면 같은 가입 증명 쿠키(10분)에 **확인 대기 증명**을 담는다. 제공자가 준 이메일은 저장하지 않는다. 꺼져 있으면 증명 없이 끝난다(쿠키 삭제). FE는 이메일 입력 → A-13 → 코드 입력 → A-14 → 닉네임·약관 → A-9 순서로 진행한다.
  - `FAILED`: state 불일치·누락·만료·재사용, 중복 query 파라미터, 취소·제공자 오류, 교환·검증 실패, 저장소 장애.
- state 기록은 Redis `auth:oauth:state:<해시>`, 10분, 일회용이다. 제공자와 브라우저 쿠키가 모두 맞아야 소비하고, 그 뒤에만 코드를 교환한다. 맞지 않는 요청은 진행 중인 시도와 쿠키를 건드리지 않는다.
- 쿠키: `oauth_state_<provider>`, `signup_proof`. `HttpOnly; SameSite=Lax; Path=/`, `Domain` 없음. `app.auth.cookie.secure=true`(운영)면 `Secure`와 `__Host-` 접두어가 붙는다.
- A-9 `POST /api/v1/auth/oauth2/signup`, 본문 `{nickname, agreements:{terms, privacy, marketing?, documentVersion?}}`(`application/json`만, 그 밖은 415).
  - 증명은 위 가입 증명 쿠키에서만 읽는다. 본문의 이메일·제공자·subject는 받지 않고 무시한다. 같은 이름의 쿠키가 여럿이면 어느 것도 쓰지 않는다(`SIGNUP_TOKEN_INVALID`).
  - `Origin`이 설정값(`app.cors.allowed-origins`)과 정확히 같아야 한다. 없음·불일치·중복은 403 `AUTH_FORBIDDEN`(A-5와 같은 필터, 증명을 읽기 전). FE는 `credentials: 'include'`로 보낸다.
  - 성공: 201, A-3과 같은 `{memberId, email, nickname, createdAt}`, `Location: /api/v1/members/{id}`, 증명 쿠키 삭제(같은 이름·속성, `Max-Age=0`), `Cache-Control: no-store`. **토큰·refresh 쿠키·세션은 없다.** FE는 로그인 화면으로 이동하고, 사용자는 같은 제공자로 다시 로그인한다(A-7→A-8 `SUCCESS`).
  - 오류(공통 ProblemDetail): 400 `SIGNUP_TOKEN_INVALID`(쿠키 없음·중복·형식 오류·만료·사용됨, 이미 연결된 식별자), 400 `INVALID_INPUT`(닉네임 형식·본문)·`TERMS_REQUIRED`·`TERMS_VERSION_MISMATCH`, 409 `NICKNAME_DUPLICATED`·`SOCIAL_EMAIL_CONFLICT`(자동 연결 없음), 503 `AUTH_STATE_UNAVAILABLE`·`OAUTH_UNAVAILABLE`, 500.
  - **쿠키는 201에서만 지운다.** 오류 응답은 `Set-Cookie`가 없다. 없음·중복·사용된 증명으로 거부할 때 지우면 같은 브라우저에서 다른 로그인 흐름이 새로 받은 증명까지 지울 수 있다. 남은 쿠키는 브라우저에서 10분 뒤 만료된다. **쿠키가 남아 있다고 증명이 유효하다는 뜻은 아니다.**
  - 단계 경계(`SocialSignupService`):
    1. 소비 전 검사: 증명 확인(읽기만) → 제공자 활성화 → 닉네임·약관·문서 버전(W07·D02 규칙) → 식별자·이메일·닉네임 중복 확인. 여기서 거부되면 증명은 소비되지 않았고 만료 전까지 입력을 고쳐 다시 보낼 수 있다.
    2. 증명 소비(Redis 원자 삭제) → 회원·소셜 연결·동의를 한 트랜잭션으로 저장. 소비 뒤 실패(검사 뒤 경합으로 UNIQUE 위반 → `NICKNAME_DUPLICATED`·`SOCIAL_EMAIL_CONFLICT`·`SIGNUP_TOKEN_INVALID`, 그 밖의 DB 오류 → 500)에도 증명은 되살리지 않는다.
    3. 소비·커밋 결과를 알 수 없는 경우: 소비 단계의 Redis 장애·시간 초과(503 `AUTH_STATE_UNAVAILABLE`, 스크립트가 실행됐을 수 있다), DB 커밋 결과 불명(500), 응답 유실. 계정이 이미 만들어졌을 수도 있다.
  - FE 처리: 같은 오류 코드가 1단계와 2단계 양쪽에서 나올 수 있어 응답만으로 증명 상태를 구분할 수 없다. 400 `INVALID_INPUT`·`TERMS_*`와 409는 사용자가 고쳐 다시 보내게 할 수 있지만, 다시 보낸 결과가 `SIGNUP_TOKEN_INVALID`이면 제공자 로그인부터 다시 한다. 503·500·네트워크 오류는 **자동으로 다시 보내지 않고** 제공자 로그인부터 다시 하게 한다(계정이 만들어졌으면 그 로그인이 `SUCCESS`다).
  - 활성화: 제공자가 모두 꺼져 있으면 503 `OAUTH_UNAVAILABLE`(증명 저장소를 읽지 않는다). 증명의 제공자만 꺼져 있으면 증명을 소비하지 않고 503 `OAUTH_UNAVAILABLE`. 따라서 `OAUTH_*_ENABLED=false` 되돌리기는 남은 증명(최대 10분)의 가입도 막는다.
- 콜백 응답은 `Cache-Control: no-store`, `Referrer-Policy: no-referrer`. 앱 로그에는 제공자 이름과 고정 사유·예외 종류만 남긴다. Caddy 접근 로그는 query를 지운다(`deploy/Caddyfile`).

### 2.1 A-13·A-14 소셜 가입 이메일 확인 (기본 꺼짐)

`app.oauth.signup-email.enabled`(`OAUTH_SIGNUP_EMAIL_ENABLED`, 기본 `false`). 켜려면 재설정 메일과 같은 발송 수단(`app.password-reset.mail.*`, SMTP)이 켜져 있어야 하며 아니면 기동을 거부한다. 꺼져 있으면 A-13·A-14는 증명 저장소를 읽기 전에 503 `SIGNUP_EMAIL_UNAVAILABLE`(BE 보호용 잠정 코드)이다. 운영에서는 켜지 않았다.

- 공통: 증명은 A-9와 같은 가입 증명 쿠키에서만 읽는다(없음·중복·형식 오류·만료 → 400 `SIGNUP_TOKEN_INVALID`). Origin 검사·415·400 처리는 A-9와 같다(`CredentialedRequestFilter`). 확인 대기 증명이 아닌 증명(검증 이메일의 `NEED_PROFILE`)에는 쓸 수 없다(`SIGNUP_TOKEN_INVALID`). 증명의 제공자가 꺼져 있으면 503 `OAUTH_UNAVAILABLE`. 쿠키는 바꾸지 않는다. `Cache-Control: no-store`.
- A-13 `{email}` → 202 `{expiresIn}`. `expiresIn`은 코드가 실제로 유효한 남은 초로, 최대 300이며 증명의 남은 수명을 넘지 않는다(예: 증명 발급 9분째 요청이면 60). 코드 만료 시각은 저장 스크립트 안에서 증명 만료로 잘리고 증명 TTL은 바뀌지 않는다. 이메일은 A-3과 같은 규칙·정규화(trim+소문자). 6자리 코드(`Locale.ROOT` ASCII 숫자)와 발급 식별자(`codeId`, 128비트 난수)를 만들어 증명에 저장하고(이전 발급 무효·실패 횟수 0) 메일은 응답 뒤 별도 스레드로 보낸다. 메일은 **가입 전용 제목·본문**이며 재설정 문구를 쓰지 않는다(“최대 5분, 가입 진행 시간 10분이 먼저 끝나면 함께 만료”). 같은 이메일의 활성 계정이 있어도 A-13은 같은 응답이다(계정 존재 비노출). 오류: 400 `INVALID_INPUT`·`SIGNUP_TOKEN_INVALID`(이미 확인된 증명 포함), 429 `TOO_MANY_REQUESTS`+`Retry-After`, 503.
- A-14 `{code}` → **204**, 새 증명·토큰·쿠키 없음. 같은 가입 시도(증명)에 코드를 보낸 주소를 확인된 가입 이메일로 기록한다. 오류: 400 `INVALID_INPUT`(형식 오류, 실패로 세지 않음)·`SIGNUP_TOKEN_INVALID`·`EMAIL_CODE_INVALID`(틀림·무효·발급 없음·이미 확인됨)·`EMAIL_CODE_EXPIRED`, 429 `TOO_MANY_REQUESTS`(실패 한도 소진), 503.
  - **실패 한도 기준:** 한 발급에서 틀린 시도 1~4번째는 400 `EMAIL_CODE_INVALID`, **5번째 틀린 시도부터** 그 발급은 잠기고 429다(맞는 코드를 보내도 429). `Retry-After`는 다음 A-13이 가능한 시각까지의 초이며 그 시각이 이미 지났으면 1이다. A-13으로 새 발급을 받으면 다시 확인할 수 있다. 만료한 코드는 잠기기 전까지 400 `EMAIL_CODE_EXPIRED`이며 실패로 세지 않는다.
  - 확인·잠금·미전달 무효화는 모두 발급 식별자가 지금 발급과 같을 때만 상태를 바꾼다. A-14가 증명을 읽은 뒤 새 발급이 생겼거나, 이전 발급의 늦은 미전달 콜백이 오면 새 발급과 실패 횟수를 건드리지 않는다(앞의 경우 400 `EMAIL_CODE_INVALID`). 확인 뒤에는 A-13·A-14를 다시 받지 않으므로 가입 이메일이 바뀌지 않는다.
- A-9: 확인 대기 증명이 A-14 전이면 400 `EMAIL_VERIFICATION_REQUIRED`(증명 소비 없음, 쿠키 유지). 확인 뒤에는 기존 A-9와 같다(201·Location·한 번만 소비, 확인한 주소의 활성 계정이 있으면 409 `SOCIAL_EMAIL_CONFLICT`, 자동 연결 없음). 이 경로의 `social_account.provider_email`은 `NULL`이다(제공자가 준 값이 아니므로). `email_verified_at`은 채우지 않는다(§3.8-13 미결).
- 저장(`SocialSignupProofStore`, 같은 HASH): `emailCheck=1`, 확인 전 `email`은 빈 값, 진행 중 발급은 `codeId`, `codeMac`(HMAC-SHA256, JWT 비밀에서 용도 분리한 하위 키, 입력은 증명 해시·정규화 이메일·코드. 미전달이면 `revoked`, 실패 한도 소진이면 `locked`), `codeEmail`, `codeExpiresAt`(증명 만료 이하), `failCount`, `resendAt`. 코드 원문은 URL·DB·로그·Redis 어디에도 두지 않는다. 발급·확인·무효화·소비는 각각 Lua 한 번이며, 증명 TTL을 연장하지 않고 없는 키를 되살리지 않는다. 동시에 맞는 코드를 두 번 보내면 하나만 204, A-9 두 번은 하나만 201이다.
- 발송 실패: 확실한 미전달(대기열 거절·SMTP 거절)은 그 발급 코드만 무효화하고 재발송 간격을 푼다. 증명은 남는다. 그 사이 새로 발급된 코드는 건드리지 않는다. 결과 불명(타임아웃 등)이면 코드가 남아 5분 뒤 만료한다. 202 응답은 바뀌지 않는다.

**잠정 값(팀 확인 전, D07 재설정 값을 바꾸지 않고 로컬 기본값으로만 씀)**

| 항목 | 값 |
| --- | --- |
| 코드 | 6자리 숫자, 최대 5분(증명 만료로 잘림) |
| 실패 한도 | 발급 하나당 틀린 시도 5번째부터 429로 잠김(새 발급 필요) |
| 재발송 간격 | 같은 가입 시도에서 60초(간격 안 재요청은 아래 한도를 쓰지 않는다) |
| 발송 한도 | 수신 주소 5회/시간, IP 20회/시간(`auth:rl:signup-email:*`, 재설정 한도와 별도 키) |
| 증명 | 10분, 연장 없음(A-13·A-14가 수명을 늘리지 않는다) |
| 상태 코드 | `EMAIL_CODE_*`·`EMAIL_VERIFICATION_REQUIRED` 400, 실패 한도 소진 429 `TOO_MANY_REQUESTS`, `SIGNUP_EMAIL_UNAVAILABLE` 503 |

**알려진 한계(팀 확인 대상)**

- 실패 횟수는 발급마다 0으로 돌아간다. 대신 수신 주소 5회/시간이 발급 수를 묶으므로 한 주소에 대한 추측은 시간당 약 25회(코드 공간 10^6)다.
- 수신 주소·IP 카운터는 저장 스크립트보다 먼저 예약하고 되돌리지 않는다(A-10과 같은 방식, 현재 설계 그대로 둔다). 동시에 들어온 요청은 들어온 그대로 센다: 같은 증명의 동시 A-13은 저장 스크립트에서 진 쪽(429)도 한도를 쓰며, 확인 대기 증명을 반복해서 받는 사용자는 남의 주소에 대한 시간당 발송 5회를 소진시켜 그 주소의 가입 확인을 최대 1시간 막을 수 있다. 바꾸려면 거부 시 환급 또는 한 스크립트 통합이 필요하다.

### 접근 로그·프록시 (필수 조건)

들어오는 콜백 URL의 query에는 제공자의 `code`와 `state`가 있다. FE로 나가는 URL에 `status`만 넣어도 이 값은 API 앞의 모든 계층을 지나간다. **콜백 경로를 기록하는 접근 로그·오류 로그·프록시·CDN·로드밸런서·APM은 query를 남기지 않아야 한다.** `Set-Cookie`와 `Cookie` 헤더도 남기지 않는다.

- 현재 저장소의 `deploy/Caddyfile`은 전역 로그 필터로 query와 헤더를 지운다. 이 설정을 바꾸거나 앞에 계층을 더할 때 같은 조건을 확인한다.
- 앱의 Tomcat 접근 로그는 켜지 않았다. 켜면 query를 빼는 형식을 써야 한다. `org.springframework.web`·`org.springframework.security`의 DEBUG/TRACE 로그도 운영에서 켜지 않는다.
- 롤아웃 확인 때 호스트의 실제 로그에서 `code=`·`state=`가 없는지 본다. 이 확인은 아직 하지 않았다.

## 3. 제공자 (2026-12-05 공식 문서·discovery 확인)

| | Google | 네이버 |
| --- | --- | --- |
| 흐름 | OIDC authorization code | 네이버 로그인 OIDC 경로(`/oauth2/*`) authorization code |
| PKCE S256·nonce | 사용(discovery에 S256) | 사용(개발가이드 3.5) |
| client 인증 | `client_secret_post` | `client_secret_post` |
| scope | `openid email` | `openid` |
| ID 토큰 | RS256 JWKS 서명, `iss`, `aud`/`azp`, `exp`, `nonce`, `sub` | 같음 |
| 식별자 | ID 토큰 `sub` | 프로필 API `https://openapi.naver.com/v1/nid/me`의 `response.id`(Bearer) |
| 이메일 검증 | `email_verified`가 참일 때만 | **항상 미검증**(명세에 검증 여부가 없고 외부 메일로 바꿀 수 있다) |

근거: [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect), [Google discovery](https://accounts.google.com/.well-known/openid-configuration), [네이버 로그인 개발가이드](https://developers.naver.com/docs/login/devguide/devguide.md), [네이버 프로필 API](https://developers.naver.com/docs/login/profile/profile.md), [네이버 discovery](https://nid.naver.com/.well-known/openid-configuration).

**실제 계정으로 확인해야 하는 것**

1. 네이버 앱 설정에서 OIDC 경로가 추가 설정 없이 되는지.
2. `scope=openid`로 받은 access token의 프로필 응답에 `response.id`(와 이메일)가 오는지. 개발가이드는 이 프로필 API를 쓰라고 적었지만 scope별 반환 항목은 적지 않았다.
3. 네이버 ID 토큰 `sub`와 프로필 `response.id`의 관계는 문서에 없다(discovery는 `sub`가 pairwise라고만 적는다). 두 값이 같다고 가정하지 않고 비교하지 않으며 계정 식별에는 `response.id`만 쓴다. 따라서 ID 토큰과 프로필 응답이 같은 사용자라는 근거는 같은 코드 교환에서 받은 access token이라는 점뿐이다. 실제 계정에서 두 값을 확인한다. **계정이 쌓인 뒤에는 식별자를 바꿀 수 없다.**
4. 네이버 ID 토큰 헤더 `typ` 등 실제 형식이 Nimbus 기본 검사를 통과하는지.
5. 취소 콜백(SCRUM-62에서도 미실측). `error`가 오고 state가 맞으면 `FAILED`다.
6. Google 콜백의 `iss` 파라미터: discovery는 지원한다고 적는다. 오면 비교하고, 없다고 거부하지는 않는다(RFC 9207보다 느슨하다. 제공자별 redirect URI가 달라 mix-up을 막는다).

## 4. 설정

| 환경 변수 | 설명 |
| --- | --- |
| `OAUTH_FE_CALLBACK_URL` | FE 콜백 화면 절대 URL. query·fragment 없음. https(HTTP는 loopback만) |
| `OAUTH_CALLBACK_BASE_URL` | 브라우저가 보는 API origin(경로 없음). 운영 예정: `https://api.agrimate.site` |
| `OAUTH_GOOGLE_ENABLED`, `OAUTH_GOOGLE_CLIENT_ID`, `OAUTH_GOOGLE_CLIENT_SECRET` | 기본 `false`·빈 값 |
| `OAUTH_NAVER_ENABLED`, `OAUTH_NAVER_CLIENT_ID`, `OAUTH_NAVER_CLIENT_SECRET` | 기본 `false`·빈 값 |
| `OAUTH_SIGNUP_EMAIL_ENABLED` | A-13·A-14. 기본 `false`. 켜면 `PASSWORD_RESET_MAIL_*`(SMTP)도 필요 |

꺼진 제공자의 A-7·A-8과 그 제공자의 증명으로 하는 A-9는 503 `OAUTH_UNAVAILABLE`이다. 켰는데 값이 없거나 URL이 규칙에 맞지 않으면 기동을 거부한다. secret은 호스트의 `prod.env`에만 넣는다(커밋·대화·Jira·Notion 금지).

로컬 FE 개발 프록시를 쓰면 두 URL 모두 FE origin(예: `http://localhost:5173`)을 기준으로 하고 `AUTH_COOKIE_SECURE=false`다.

## 5. 롤아웃 순서

**대기 중:** FE 콜백 화면 경로(미정, FE에 없음)와 실제 제공자 계정 시험(미실행). 둘 다 끝나기 전에는 운영에서 켜지 않는다.

1. FE 콜백 화면 경로를 정하고 배포한다(상태 5개 처리, `SUCCESS`면 A-5, `NEED_PROFILE`이면 가입 화면 → A-9 → 로그인 화면).
2. 콘솔에 redirect URI를 글자 그대로 등록한다: `https://api.agrimate.site/api/v1/auth/oauth2/google/callback`, `.../naver/callback`. 개발 중 상태의 앱은 등록한 테스터만 로그인할 수 있다.
3. 호스트 `prod.env`에 위 값을 넣고 app 컨테이너를 다시 만든다.
4. 제공자별로 시작 → 콜백 → 상태를 확인하고(§3의 확인 항목 포함), 앱·프록시 로그와 FE URL에 code·state·토큰이 없는지 본다.
5. 되돌리기: `OAUTH_*_ENABLED=false` 후 app을 다시 만든다. DB 마이그레이션은 없다.

## 6. 결정(잠정)과 남은 일

| 항목 | 값 | 비고 |
| --- | --- | --- |
| state 수명 | 10분 | API v2에 값 없음 |
| A-7 요청 제한 | IP당 30회/분, 429 | API v2에 없음. 인증 없는 경로가 `noeviction` Redis에 기록을 만들어 추가했다 |
| 503 `OAUTH_UNAVAILABLE` | 꺼짐 응답 | API v2 §7에 없는 BE 보호용 코드 |
| A-7의 429·503 | ProblemDetail | 브라우저 이동 중이면 JSON이 그대로 보인다 |
| 같은 제공자를 여러 탭에서 시작 | 마지막 시도만 완료 가능 | 앞 시도는 `FAILED` |

**아직 막힌 것**

- Google 신규(검증 이메일)는 `NEED_PROFILE` → A-9 → 다시 로그인 `SUCCESS`까지 로컬 가짜 제공자로 확인했다(`OAuthCallbackIntegrationTest`). 네이버 신규·Google 미검증은 A-13·A-14를 켠 경우에만 `NEED_EMAIL_VERIFICATION` → A-13 → A-14 → A-9 → 다시 로그인 `SUCCESS`까지 로컬 가짜 제공자·메모리 발송 대역으로 확인했다(`SocialSignupEmailIntegrationTest`). 기본(꺼짐)에서는 여전히 가입할 수 없다.
- A-13·A-14 운영 활성화 전 필요: 메일 공급자·팀 발신 주소(SCRUM-26과 같음), §2.1 잠정 값과 상태 코드의 팀 확인, FE 이메일 확인 화면.
- A-9 요청 제한은 두지 않았다. 유효한 일회용 증명 없이는 DB에 쓰지 않으며, 증명은 A-7 요청 제한을 거친 콜백에서만 나온다.
- FE 가입 화면과 A-9 호출은 FE 범위이고 아직 없다.
- SCRUM-52의 배포 환경 확인(콘솔 등록, 실제 로그인)은 하지 않았다.
