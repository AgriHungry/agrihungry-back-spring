# 소셜 로그인 A-7·A-8 롤아웃 (SCRUM-25, W11)

SCRUM-52의 OAuth 콜백 검증을 위해 A-7·A-8을 SCRUM-27과 독립으로 구현했다. **기본은 꺼짐**이며, 실제 Google·네이버 접속, 콘솔 등록, 운영 배포는 하지 않았다. 검증은 loopback 가짜 제공자와 Testcontainers만 썼다.

## 1. 범위

| 항목 | 상태 |
| --- | --- |
| A-7 `GET /api/v1/auth/oauth2/{google\|naver}` | 구현 |
| A-8 `GET /api/v1/auth/oauth2/{google\|naver}/callback` | 구현 |
| A-9 가입 HTTP, A-13·A-14 이메일 확인, M-15~M-18 재인증 | 없음 |
| FE 콜백 화면 | BE 저장소 범위 밖. 2026-12-05 확인한 FE `origin/dev` 라우터에는 없다 |

## 2. 동작

- A-7: 302로 제공자 인가 화면에 보낸다. 시도마다 state·nonce·PKCE verifier·브라우저 값(각 256비트)을 새로 만든다. 지원하지 않는 제공자는 400 `UNSUPPORTED_PROVIDER`.
- A-8: 302로 **설정한 FE URL 하나**에 `?status=SUCCESS|NEED_PROFILE|NEED_EMAIL_VERIFICATION|EMAIL_CONFLICT|FAILED`만 붙여 보낸다. 요청 값으로 이동 주소를 바꿀 수 없다.
  - `SUCCESS`: W08 refresh 쿠키. FE는 A-5를 호출한다.
  - `NEED_PROFILE`: 가입 증명 쿠키(10분). 이를 쓰는 A-9 HTTP는 아직 없다.
  - `FAILED`: state 불일치·누락·만료·재사용, 중복 query 파라미터, 취소·제공자 오류, 교환·검증 실패, 저장소 장애.
- state 기록은 Redis `auth:oauth:state:<해시>`, 10분, 일회용이다. 제공자와 브라우저 쿠키가 모두 맞아야 소비하고, 그 뒤에만 코드를 교환한다. 맞지 않는 요청은 진행 중인 시도와 쿠키를 건드리지 않는다.
- 쿠키: `oauth_state_<provider>`, `signup_proof`. `HttpOnly; SameSite=Lax; Path=/`, `Domain` 없음. `app.auth.cookie.secure=true`(운영)면 `Secure`와 `__Host-` 접두어가 붙는다.
- 콜백 응답은 `Cache-Control: no-store`, `Referrer-Policy: no-referrer`. 앱 로그에는 제공자 이름과 고정 사유·예외 종류만 남긴다. Caddy 접근 로그는 query를 지운다(`deploy/Caddyfile`).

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

꺼진 제공자의 A-7·A-8은 503 `OAUTH_UNAVAILABLE`이다. 켰는데 값이 없거나 URL이 규칙에 맞지 않으면 기동을 거부한다. secret은 호스트의 `prod.env`에만 넣는다(커밋·대화·Jira·Notion 금지).

로컬 FE 개발 프록시를 쓰면 두 URL 모두 FE origin(예: `http://localhost:5173`)을 기준으로 하고 `AUTH_COOKIE_SECURE=false`다.

## 5. 롤아웃 순서

**대기 중:** FE 콜백 화면 경로(미정, FE에 없음)와 실제 제공자 계정 시험(미실행). 둘 다 끝나기 전에는 운영에서 켜지 않는다.

1. FE 콜백 화면 경로를 정하고 배포한다(상태 5개 처리, `SUCCESS`면 A-5).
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

- 신규 가입은 끝까지 갈 수 없다. Google 신규는 `NEED_PROFILE`까지(A-9 HTTP 없음), 네이버 신규는 항상 `NEED_EMAIL_VERIFICATION`(A-13·A-14 없음, 대기 상태 저장도 없음). 기존 소셜 연결이 없으면 `SUCCESS`도 나올 수 없다.
- A-9를 만들 때: 가입 증명 쿠키는 이름이 위와 같고 값만으로 쓰는 bearer다. Origin·JSON 검사를 붙이고 성공 시 쿠키를 지운다.
- SCRUM-52의 배포 환경 확인(콘솔 등록, 실제 로그인)은 하지 않았다.
