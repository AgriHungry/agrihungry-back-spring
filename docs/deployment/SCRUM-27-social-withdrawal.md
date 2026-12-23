# 소셜 계정 탈퇴 재인증 M-15~M-18·M-6 `reauthToken` (SCRUM-27, W10·W13)

비밀번호 없는 소셜 계정이 M-6으로 탈퇴하기 위한 제공자 재인증 경로다. **기본은 꺼짐이다.** `local`·`test`는 켜기만 하면 된다. **현재(2026-12-08, §10.7 4단계):** `prod`가 활성이면 폐기 작업자가 검증된 키로 실제 켜져 있고 OAuth·FE 주소가 loopback이 아닌 https일 때만 기동하며, 그 밖에는 기동을 거부한다(`SCRUM-27-revocation-rollout.md`). 기동 통과는 운영 검증이 아니며 실제 제공자·콘솔·FE·운영 활성화는 하지 않았다. (4단계 전에는 `prod`에서 켜면 무조건 기동 거부였다.) 이 작업에서는 실제 Google·네이버 접속, 제공자 콘솔 변경, 운영 설정·배포, Jira·Notion 변경을 하지 않았다. 검증은 loopback 가짜 제공자, 메모리 메일 대역, Testcontainers(MySQL 8.4·Redis 7.4)뿐이다.

FE 화면은 고경민 [SCRUM-28](https://rhrudals312.atlassian.net/browse/SCRUM-28) 범위다. 아래 §5는 FE 연동에 필요한 BE 동작만 적는다.

> 후속 결과 (2026-12-23 기준): 위 "현재(2026-12-08)"와 §6·§8·§9의 "운영 활성화·운영 확인은 하지 않았다"는 그 날짜의 기록이다. 이후 SCRUM-27의 BE 작업이 2026-12-10에 완료됐고([Jira SCRUM-27](https://rhrudals312.atlassian.net/browse/SCRUM-27)), 운영 BE에서 소셜 로그인이 2026-12-10 17:26에 켜졌다([Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글). 2026-12-17 운영 QA에서 Google 소셜 가입자의 재인증 → 이메일 코드 확인 → 탈퇴 완료와 같은 Google 계정의 신규 가입이 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 3-7). 이 흐름은 Google 가입자가 이메일 코드를 받지 못하던 결함을 고친 SCRUM-154([BE PR #130](https://github.com/AgriHungry/agrihungry-back-spring/pull/130), §4의 둘째 조건)을 포함한다. §9 끝의 "FE `dev`의 `withdrawal.js`는 소셜 전용 회원의 탈퇴 폼을 숨긴다"는 당시 상태이며, 지금 FE에는 `VITE_SOCIAL_WITHDRAWAL=true`일 때 켜지는 재인증 탈퇴 흐름(`socialWithdrawal.js`)이 있다. 네이버 가입자의 전체 탈퇴 왕복, 운영의 실제 제공자 폐기 응답, 운영 스위치(FE·BE)의 실제 값은 확인한 기록이 없다([README §9.2](../../README.md#92-google-소셜-가입자의-탈퇴-실패)).

## 1. 계약 (Notion 35 API 명세 v2 기준, 구현한 응답)

| API | 요청 | 성공 | 오류 |
| --- | --- | --- | --- |
| M-15 `POST /api/v1/auth/oauth2/{google\|naver}/reauth` | 본인(Bearer). 본문 없음 | 200 `{authorizationUrl}` + 시작 쿠키 | 400 `UNSUPPORTED_PROVIDER`, 503 `REAUTH_UNAVAILABLE`(꺼짐·제공자 꺼짐·**그 제공자 활성 연결 없음**), 429 `TOO_MANY_REQUESTS`(회원 10회/15분, 잠정), 401, 403(Origin), 503 `AUTH_STATE_UNAVAILABLE` |
| M-16 `GET /api/v1/auth/oauth2/{google\|naver}/reauth/callback` | 제공자에서 돌아오는 최상위 GET | 302 → `<fe-callback-url>?status=SUCCESS\|NEED_EMAIL_CODE\|FAILED` | 꺼짐이면 503 `REAUTH_UNAVAILABLE`(돌아갈 FE 주소가 없다). 그 밖의 실패는 모두 `FAILED` |
| M-18 `POST /api/v1/members/me/withdrawal-verifications/email-codes` | 본인 + 확인 쿠키. 본문 `{}`만 | 202 `{expiresIn}` | 400 `REAUTH_REQUIRED`(기록 없음·만료·다른 세션·메일 확인이 필요 없는 기록), 503 `REAUTH_UNAVAILABLE`(발송 수단 없음·**보낼 수 있는 회원 이메일 없음**: §4), 429(재발송 60초, 회원 5회/시간·IP 20회/시간), 400 `INVALID_INPUT`(빈 객체가 아님: 주소를 보낼 수 없다) |
| M-17 `POST /api/v1/members/me/withdrawal-verifications` | 본인 + 확인 쿠키. `{}`(OAuth로 확인) 또는 `{"code":"000000"}`(메일 확인) | 200 `{reauthToken, expiresIn}`(1회 발급, 300초) + 확인 쿠키 삭제 | 400 `REAUTH_REQUIRED`(없음·만료·사용됨), 400 `REAUTH_TOKEN_INVALID`(다른 회원·세션·인증 버전의 기록), 400 `EMAIL_CODE_INVALID`(틀림·발급 없음·무효, 메일 확인이 필요한데 `{}`·필요 없는데 코드), 400 `EMAIL_CODE_EXPIRED`, 429(발급당 5번째 실패부터, `Retry-After`는 다음 발급까지), 400 `INVALID_INPUT`(다른 키·숫자 코드·형식 오류: 실패 횟수에 넣지 않는다) |
| M-6 `POST /api/v1/members/me/withdrawal` | `{agreed:true, reauthToken}` | 204 + refresh 쿠키 삭제 | 400 `REAUTH_TOKEN_INVALID`(꺼짐·없음·만료·사용됨·다른 회원·세션·버전, 연결이 그 사이 해제됨), 401(버전 변경·이미 탈퇴), 503 `AUTH_STATE_UNAVAILABLE`. **`password` 경로는 바뀌지 않았다** |

- `REAUTH_UNAVAILABLE`(503)은 이번에 추가한 코드다. Notion 계약의 M-15·M-18 오류 목록에 있는 이름을 그대로 썼고 503은 BE 판단이다.
- API v2에 없는 해석(BE 잠정, FE·팀 확인 대상): M-17 `{}`를 메일 확인 기록에 보내면 `EMAIL_CODE_INVALID`, M-18을 OAuth로 이미 확인한 기록에 보내면 `REAUTH_REQUIRED`, 다른 세션의 확인 쿠키를 M-18에 보내면 `REAUTH_REQUIRED`(M-18 목록에 `REAUTH_TOKEN_INVALID`가 없다), M-15·M-18의 429.
- 오류 응답은 쿠키를 건드리지 않는다. M-15·M-17·M-18은 쿠키를 쓰므로 `Origin`이 `app.cors.allowed-origins`와 정확히 같아야 한다(A-9와 같은 필터).

## 2. 흐름과 바인딩

```
M-15 (Bearer: member, sid, auth_version)
  └ state 기록(10분) = provider + 브라우저 쿠키 해시 + member/sid/auth_version + nonce + PKCE + 요청 시각(초, 내림)
M-16 (브라우저 쿠키 + state, 제공자 일치)
  └ state 1회 소비 → 같은 OAuth 클라이언트로 코드 교환·ID 토큰 검증(서명·iss·aud·azp·exp·nonce·PKCE)
  └ 재확인: 시작한 세션이 Redis에 살아 있고 회원 ACTIVE·auth_version 같음, 식별자가 그 회원의 활성 (provider, subject)와 정확히 같음
  └ 확인 기록(10분) = member/sid/auth_version + provider + subject + 메일 확인 필요 여부 → HttpOnly 쿠키
M-18 (선택) 6자리 코드 → 서버 저장 member.email(email_verified_at 있음, 또는 가입 때 제공자가 검증한 provider_email과 같음)
M-17 확인 기록 소비 + reauthToken 생성(한 Lua 스크립트) → 응답 본문
M-6  reauthToken 1회 소비(member/sid/auth_version 일치) → 기존 탈퇴 트랜잭션
       회원 행 FOR UPDATE → 활성·auth_version 재확인 → 활성 연결 재확인 → WITHDRAWN·연결 해제·세션 정리 기록·관계 삭제
```

- **다른 세션을 채울 수 없다.** 확인 기록의 회원·세션은 state에서만 오고, 콜백은 쿠키·state·제공자가 모두 맞아야 소비한다. M-17·M-6은 Bearer의 회원·sid·버전이 기록과 같아야 한다. 맞지 않으면 기록을 지우지 않아 남이 태울 수 없다.
- **활성 행은 증명 소비 전에 바뀌지 않는다.** M-6은 Redis 증명 소비가 성공한 뒤에만 탈퇴 트랜잭션을 부른다. 소비 뒤 DB가 실패하면 503이고 증명은 되살리지 않는다(재인증부터 다시. 재사용 가능성보다 재인증 비용을 택한 기존 §3.8-16 방향과 같다). 커밋 결과 불명은 기존 M-6과 같다(다시 보낸 요청은 401).
- **경합·재사용.** M-17과 M-6의 소비는 각각 Lua 한 번이라 동시 요청 중 하나만 통과한다. 같은 회원의 동시 탈퇴는 기존 회원 행 잠금이 하나만 통과시킨다.
- **subject는 바이트 단위로 비교한다.** `social_account.subject`는 `utf8mb4_bin` PAD SPACE라 끝 공백이 다른 값도 같게 본다. 재인증 전용 `countActiveSocialLink`만 `CAST(subject AS BINARY) = CAST(#{subject} AS BINARY)`로 비교하고, M-16과 M-6 잠금 안 재확인이 모두 이 문장을 쓴다. 로그인 쪽 조회는 바꾸지 않았다.
- **M-15의 Bearer 인증.** `BearerAuthenticationFilter`는 `/api/v1/auth/**`를 건너뛰므로, `POST /api/v1/auth/oauth2/{provider}/reauth` 한 경로만 `PathPatternRequestMatcher`로 필터 대상에 넣었다. 다른 A-*와 M-16 콜백은 그대로 건너뛰고, `@PreAuthorize`는 바꾸지 않았다.
- 로그에는 제공자 이름과 고정 사유·예외 클래스명만 남긴다(code·state·쿠키·증명·코드·subject·이메일 없음).

### 2.1 Redis 키 (단일 노드 가정은 기존과 같다)

| 키 | 필드 | 수명 [잠정] |
| --- | --- | --- |
| `auth:withdrawal-reauth:state:<state SHA-256>` | provider, browser, member, sid, authVersion, nonce, verifier, requestedAt, expiresAt | 10분, M-16이 소비 |
| `auth:withdrawal-reauth:pending:<쿠키 SHA-256>` | member, sid, authVersion, provider, subject, email, expiresAt (+ codeId, codeMac, codeExpiresAt, failCount, resendAt) (+ 폐기 캡처 켜짐: tokenCipher, tokenReceivedAt) | 10분, M-17이 소비 |
| `auth:withdrawal-reauth:proof:<reauthToken SHA-256>` | member, sid, authVersion, provider, subject, expiresAt (+ 폐기 캡처 켜짐: tokenCipher, tokenReceivedAt) | 5분, M-6이 소비 |
| `auth:rl:withdrawal-reauth:member:*`, `auth:rl:withdrawal-email:{member,ip}:*` | 고정 창 카운터 | 창 길이 |

원문 state·쿠키·증명·코드는 저장하지 않는다(키는 해시, 코드는 확인 기록·회원·이메일에 묶인 HMAC). 저장하는 sid는 기존 세션 키 이름과 같은 값이고 서명된 access token 없이는 쓸 수 없다. 제공자 원문 access·refresh token은 저장하지 않는다. 폐기 캡처(`app.oauth.revocation.worker.enabled=true`, 기본 꺼짐)가 켜져 있을 때만 같은 회원·제공자 AAD로 암호화한 access token 봉투와 수령 시각(epoch ms)을 더한다(`SCRUM-27-revocation-withdrawal.md`). 필드가 없는 기록도 그대로 받는다. 만료는 주입한 `Clock`으로 판정하고 Redis TTL은 정리 상한이다. 성공 경로는 소비 시 키를 지우고, 버려진 기록은 TTL로 사라진다(별도 정리 작업 없음).

## 3. 승인된 판단 규칙(W10)의 구현

| 제공자 | 시작 매개변수 | `SUCCESS` 조건 | 그 밖 |
| --- | --- | --- | --- |
| Google | `max_age=0`(OIDC). `prompt`는 보내지 않는다(계정 선택·동의는 재인증이 아니다) | 서명 검증한 ID 토큰의 `auth_time`이 양의 정수 초이고 **M-15 시각(초, 내림)보다 엄격히 크며** 서버 현재 초 이하(미래 허용 오차 없음), 그리고 같은 회원의 활성 연결 subject와 바이트 단위로 일치. 이번 시도의 서명된 ID 토큰만 쓰고 A-8 로그인·동의·계정 선택은 증거가 아니다 | `auth_time` 없음·문자열·소수·요청 전·**M-15와 같은 초**·미래(이전 60초 오차 범위 포함) → `NEED_EMAIL_CODE`. 다른 subject → `FAILED` |
| 네이버 | `auth_type=reauthenticate` | 프로필 API `response.id`가 같은 회원의 활성 연결과 정확히 같음 | 다른 id(다른 회원의 연결 포함) → `FAILED`. 인증 시각은 쓰지 않는다 |

- 두 제공자 모두 로그인(A-7·A-8)과 같은 클라이언트·자격 증명·검증 코드를 쓴다. 목적·state 저장소·redirect URI(`/api/v1/auth/oauth2/{p}/reauth/callback`)·FE 주소·쿠키 이름·설정은 분리했다.
- 네이버 판단은 제공자가 `auth_type=reauthenticate`를 지킨다는 전제다. 서버가 응답만으로 재입력 여부를 확인할 수단은 없다(W10 승인 범위).

## 4. 메일 대체 확인과 복구 안내

- 수신 주소는 **서버에 저장된 활성 회원의 `member.email`**이고, 형식이 유효하며 아래 중 하나일 때만이다(2026-12-17 결정으로 둘째를 추가했다). 요청 본문 주소(M-18은 `{}`만 받는다)와 재인증 때 제공자가 준 이메일은 쓰지 않으며 `email_verified_at`을 추론·백필하지 않는다. 판단은 DB에 저장된 값으로만 하고, M-18 발송과 M-17 코드 검증이 같은 판단으로 주소를 고른다(코드 확인값에 주소가 들어간다).
  1. `email_verified_at`이 있다.
  2. `email_verified_at`이 없고, 이 확인 기록의 제공자·식별자와 같은 **활성** 연결의 `social_account.provider_email`(가입 때 제공자가 검증해 준 주소. A-14 가입 연결은 `NULL`)이 있으며 `member.email`과 같다(앞뒤 공백·대소문자를 정규화한 뒤 비교). 코드를 맞히는 것이 서비스의 소유 확인이고, 탈퇴가 성공해도 `email_verified_at`은 채우지 않는다.
- 코드: 6자리, 5분(확인 기록 만료로 잘림), 발급당 실패 5회(5번째부터 그 발급 무효, 429), 재발송 60초(이전 코드 무효), 회원 5회/시간·IP 20회/시간. D07 값을 별도 이름 공간(`withdrawal-reauth`)으로 쓴 **잠정 로컬 기본값**이다.
- 발송은 기존 SMTP 발송 수단(`app.password-reset.mail.*`)과 발송 스레드를 쓰되 탈퇴 전용 제목·본문이다. 재설정·가입 메일과 로그인 동작은 바뀌지 않았다. 전달 실패가 확실하면 그 발급만 무효화하고 재발송 간격을 푼다.
- **`email_verified_at`을 설정하는 경로는 소셜 최초 가입의 A-14 성공뿐이다**(SCRUM-25, member-auth.md ‘`email_verified_at`’). 새 이메일 가입과 제공자 이메일 주장만으로 가입한 소셜 회원(`NEED_PROFILE`)은 `NULL`이다. 기존 행은 바꾸지 않는다(백필·초기화 없음). 이 값은 수신 주소 조건 하나일 뿐이며 M-18의 적용 범위를 넓히지 않는다. M-18은 Google 재인증이 실제로 `NEED_EMAIL_CODE`에 들어간 시도에서만, 위 조건과 기존 통제(확인 기록·연결 일치·한도)를 모두 통과할 때 쓰인다. 네이버 재인증은 `NEED_EMAIL_CODE`를 내지 않으므로, SCRUM-25 테스트의 네이버 A-14 가입 픽스처는 DB 컬럼과 재인증 조회 경계만 확인한다. `email_verified_at`이 없고 위 둘째 조건도 맞지 않는 회원(연결의 `provider_email`이 없거나 `member.email`과 다르거나 연결이 해제됨)의 M-18은 503 `REAUTH_UNAVAILABLE`(의도한 fail-closed)이다. 운영 스위치는 바꾸지 않았다.
- **복구 안내(운영 절차 초안, 팀 확인 필요):** `REAUTH_UNAVAILABLE`을 받은 회원에게 FE는 "고객 지원으로 문의" 안내를 보여 준다. 지원 담당은 별도 본인 확인 뒤에만 운영 절차로 탈퇴를 처리한다. 지원 경로의 본인 확인 기준·담당·기록 방식은 정해지지 않았고 이 작업에서 만들지 않았다.

## 5. FE 연동 메모 (SCRUM-28 참고, BE 동작만)

1. 탈퇴 화면에서 연결된 제공자로 M-15를 `credentials: 'include'`와 Bearer로 호출하고, 응답의 `authorizationUrl`로 최상위 이동한다. 시작 쿠키는 이 교차 출처 fetch 응답에서 심기므로 `credentials: 'include'`가 없으면 저장되지 않는다. 서버는 `/api/v1/**`에 CORS `allowCredentials`와 허용 Origin 정확 일치(`CredentialedRequestFilter`, M-15·M-17·M-18 포함)를 요구한다. API와 FE가 같은 사이트여야 SameSite=Lax 쿠키가 콜백에 실린다. M-17·M-18도 같은 방식(`credentials: 'include'` + 허용 Origin)으로 호출해야 확인 쿠키가 실린다.
2. 제공자 → M-16 → 설정된 고정 FE 경로 `<fe-callback-url>?status=…`(요청이 바꿀 수 없다). URL에는 상태만 있고 state·확인 기록·증명은 URL·응답 어디에도 없다(증명은 M-17 응답 본문의 `reauthToken`뿐).
   - **access token 복구:** 최상위 이동으로 메모리의 access token이 사라지면 FE는 기존 A-5 `POST /api/v1/auth/refresh`(refresh 쿠키, `credentials: 'include'`)로 새 access token을 받는다. A-5는 같은 세션(sid) 안에서 회전하고 같은 auth_version으로 발급하므로 M-17·M-6의 회원·세션·버전 바인딩이 그대로 맞는다(`sameSessionRecoversAccessViaRefresh`). 다시 로그인(A-7/A-8)하면 새 세션이라 기록이 맞지 않는다.
3. `SUCCESS`: M-17 `{}`. `NEED_EMAIL_CODE`: M-18 `{}` → 코드 입력 → M-17 `{code}`. M-18이 `REAUTH_UNAVAILABLE`이면 §4 복구 안내. `FAILED`: 처음부터 다시(다른 계정·취소·만료·세션 종료 포함, 구분하지 않는다).
4. M-17의 `reauthToken`을 메모리에만 두고 바로 M-6 `{agreed:true, reauthToken}`. 5분, 한 번만 쓸 수 있다. 실패하면 자동 재전송하지 않고 M-15부터 다시 한다.
5. 같은 브라우저에서 같은 세션의 Bearer를 써야 한다(다른 탭에서 다시 로그인한 세션은 `REAUTH_TOKEN_INVALID`).

## 6. 미결·보류 (운영에서 켜기 전 필요)

| 항목 | 상태 |
| --- | --- |
| **제공자 연결 폐기(token revocation)와 재시도 기록** | **현재: §10.7 1~4단계 코드 구현(모두 기본 꺼짐). 4단계는 prod opt-in 기동 가드와 env·문서(`SCRUM-27-revocation-rollout.md`)이며 운영 활성화가 아니다. 실제 제공자 응답·콘솔 등록·FE 콜백 화면·운영 SMTP 확인은 미결이다.** (아래는 3단계 시점 서술을 유지한다.) **§10.7 1~3단계 로컬 구현(기본 꺼짐), 4단계(운영 스위치) 미구현.** 1단계 `SCRUM-27-revocation-adapter.md`, 2단계 `SCRUM-27-revocation-worker.md`, 3단계 `SCRUM-27-revocation-withdrawal.md`. 설계는 §10(M-16 같은 계정 access token만 암호화 보관 → 탈퇴 트랜잭션 안 outbox → 커밋 뒤 작업자 폐기). 즉시 재가입(D01)은 기준 계약으로 유지하고 §10.5 대안 B는 별도 후속 변경이다. **기본 설정(`app.oauth.revocation.worker.enabled=false`)에서는 제공자를 부르지 않는다**(`social_account.unlinked_at`은 DB 해제일 뿐). 켜면 M-6 커밋 **뒤** 작업자가 `PENDING` 행만 폐기 요청한다(트랜잭션 안 호출 없음, `NEEDS_REAUTH`는 호출 없음). 소셜 재인증의 prod 활성화는 기존 가드로 차단되어 있다. 폐기 작업자·outbox 기록은 그와 별개인 opt-in이다. 운영 스위치는 §10.7 4단계 뒤에만 연다 |
| 실제 제공자 동작 | Google의 `max_age=0`·`auth_time` 반환과 네이버 `auth_type=reauthenticate`를 실제 계정으로 확인하지 않았다(외부 접속 금지). 두 제공자 콘솔에 reauth redirect URI 등록도 하지 않았다 |
| `email_verified_at` 설정 시점 | 소셜 A-14 성공 시 설정만 권장 로컬 구현으로 반영(SCRUM-25). 제공자 주장 취급·그 밖의 흐름·기존 행의 확인 기록은 미결(§3.8-13)이며, `email_verified_at`이 없어도 가입 때 제공자가 검증한 주소가 `member.email`이면 메일 대체 확인이 동작한다(§4). 실제 제공자·SMTP 발송은 확인하지 않았다 |
| 잠정 값 | state·확인 기록 10분, 증명 5분, 코드 6자리·5분·5회·60초, M-15 회원 10회/15분, M-18 회원 5회/시간·IP 20회/시간. 팀 확인 전 |
| 계약 해석 | §1의 BE 잠정 해석과 `REAUTH_UNAVAILABLE` 503. FE와 확인 필요 |
| SSE 연결 즉시 종료 | 기존 M-6과 같이 없음 |
| 복구 지원 절차 | §4. 담당·본인 확인 기준 미정 |

(4단계 전 문장) 운영에서 켜려면 위 첫 행의 남은 §10.7 4단계를 구현하고 `WithdrawalReauthSettings`의 프로필 제한을 그 결정과 함께 바꾼다. **현재:** 4단계 코드 가드는 구현됐다(prod = 작업자 실제 켜짐·검증된 키·https 주소). 운영에서 실제로 켜는 판단은 위 표의 미결 항목과 `SCRUM-27-revocation-rollout.md` 점검표를 모두 확인한 뒤 따로 한다. 즉시 재가입(D01)과 남는 지연 폐기 경합(§10.5)은 그대로이며 해소되지 않았다.

## 7. 설정

| 키 (env) | 기본 | 설명 |
| --- | --- | --- |
| `app.oauth.withdrawal-reauth.enabled` (`OAUTH_WITHDRAWAL_REAUTH_ENABLED`) | `false` | `true`는 켠 제공자 1개 이상 + 활성 프로필이 `local`·`test`·`prod` 중에서만(없거나 그 밖이면 기동 실패). `prod`가 섞이면 폐기 작업자 실제 켜짐·검증된 키·loopback이 아닌 https 주소도 필요(§10.7 4단계, `SCRUM-27-revocation-rollout.md`) |
| `app.oauth.withdrawal-reauth.fe-callback-url` (`OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL`) | 빈 값 | 켜면 필수. https 절대 URL(로컬은 loopback http), query·fragment 없음 |
| 제공자 콘솔 | — | `<app.oauth.callback-base-url>/api/v1/auth/oauth2/{google\|naver}/reauth/callback`을 로그인 콜백과 별도로 등록 |
| 메일 | `app.password-reset.mail.*` | 꺼져 있으면 M-18은 503 `REAUTH_UNAVAILABLE`(기동은 막지 않는다) |

## 8. 검증

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthIntegrationTest` (Testcontainers + loopback 가짜 제공자 + 메모리 메일) | Google 새 `auth_time` 끝까지(M-15 매개변수·쿠키, 교환 redirect URI·PKCE, 콜백 쿠키, M-17, M-6 204, 기록 정리, 로그 비노출); `auth_time` 없음·요청 전·문자열·소수·M-15와 같은 초·미래(+30초 포함) → `NEED_EMAIL_CODE`; 고정 시계 경계(`googleAuthTimeExactBoundaries`: 같은 초·서버 현재보다 미래 → `NEED_EMAIL_CODE`, 다음 초 → `SUCCESS`); 성공 경로는 시계를 시작 초보다 앞당긴 뒤 발급(미래 claim 없음); subject 바이트 비교(`subjectComparedByteForByte`: 끝 공백·대소문자·다른 제공자 0건, 증명 발급 뒤 합성 subject 변경 → M-6 400·회원 유지); A-5 같은 세션 복구(`sameSessionRecoversAccessViaRefresh`); M-15 Bearer 인증과 시작 응답 200 단언(오류 연쇄 방지); 메일 대체 끝까지(검증 주소, 재발송 429, 틀린 코드, M-6 204); 검증 주소 없음 503·본문 주소 거부; 코드 실패 한도·만료; 네이버 같은 id SUCCESS·다른 id(남의 연결 포함) FAILED; 다른 제공자·다른 계정·쿠키 없음/다름/재사용; 다른 세션·다른 회원의 확인 쿠키·증명 거부와 시작 세션 종료 뒤 콜백 FAILED; state·확인 기록·증명 만료와 M-17 재사용; 증명 소비 뒤 연결 해제의 잠금 안 재확인; 증명 소비 실패 503(증명 유지)·소비 뒤 DB 실패 503(증명 소멸, 회원 유지)·콜백 저장 실패 FAILED; Origin·인증·본문 경계; 비밀번호 경로 유지 |
| `MemberWithdrawalIntegrationTest.socialReauthDisabledByDefault` | 기본 꺼짐 계약(503·400, 기록 없음, 회원 유지). 기존 비밀번호 경로 테스트는 그대로 |
| `WithdrawalReauthSettingsTest` | 기본 꺼짐, 프로필 규칙(없음·모르는 프로필 거부, prod 섞임은 작업자 준비 요구, local·test는 묻지 않음), 제공자·FE 주소 검증, `auth_time` 해석 |
| `WithdrawalReauthProductionGuardTest` (4단계) | 실제 컨텍스트 기동으로 prod opt-in 가드: 예시 env 기본값, 작업자 빈 없음·스위치만 true 거부, 키 오류 거부, 섞인·모르는 프로필, https 주소, 같은 암호화 빈 공유. `SCRUM-27-revocation-rollout.md` §4 |
| `WithdrawalReauthStoreFailureTest` | 모든 저장소 작업의 Redis 오류·결과 없음 → 503, 형식 오류 값은 Redis 미호출 |
| `MemberMapperXmlTest` | 추가한 매퍼 문장 로드 |

### 8.1 가입 확인 이메일 → 메일 대체 탈퇴 회귀 (SCRUM-25 PR #90 뒤)

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthIntegrationTest.signupVerifiedEmailEnablesWithdrawalEmailFallback` | Google 미검증 이메일 최초 로그인 A-8 `NEED_EMAIL_VERIFICATION` → 실제 A-13(대소문자·공백 정규화) → A-14 204 → A-9 201. 회원의 `email_verified_at`은 테스트가 DB에 쓰지 않고 A-14 성공 시각(KST, ms)과 같다. 로그인(A-8 `SUCCESS` → A-5) 뒤 M-15/M-16에서 오래된·없는 `auth_time` → `NEED_EMAIL_CODE`. M-18 탈퇴 메일은 가입 메일과 같은 주소이자 `member.email`이고, 제공자 주장 주소가 아니며 가입·재설정 발송으로 나가지 않는다. 받은 탈퇴 코드로 M-17 200 → M-6 204 `WITHDRAWN`, refresh 쿠키 삭제·A-5 401, `email_verified_at`은 바뀌지 않음 |

- 증거 구분: MockMvc + 실제 MySQL·Redis(Testcontainers), loopback `FakeOidcProvider`(실제 RS256·JWKS 검증, 가짜 자격 증명), 메모리 메일 대역(`CapturingPasswordResetMailer`, 목적별 발송 메서드로 가입·탈퇴·재설정 구분). 테스트 설정에서만 `app.oauth.signup-email.enabled=true`.
- 제공자 검증 가입 주소(`email_verified_at` 없음): `emailFallbackToProviderVerifiedSignupAddress`(M-18 202 → M-17 → M-6 204, 확인 시각 `NULL` 유지). 보낼 주소가 없는 회원의 M-18 503: `emailFallbackRefusedWhenProviderEmailIsNull`·`...ProviderEmailDiffers`·`...LinkWasUnlinked`·`...IgnoresProviderEmailOfOtherLink`.
- 실제 Google 재인증 동작과 운영 SMTP 발송(제목·본문 표시 포함)은 확인하지 않았다(§6).

**검증하지 않은 것:** 실제 제공자·SMTP 왕복, 다중 인스턴스·Redis 클러스터, M-17·M-6 동시 요청의 부하 경합(원자성은 Lua 단일 실행에 기댄다), FE 화면.

## 9. 소셜 탈퇴 → N-5 스트림 종료 회귀 (SCRUM-27 후속)

PR #85 머지 뒤 추가한 회귀 테스트다. 제품 코드·`WithdrawalReauthSettings`의 운영 차단은 바꾸지 않았다. N-5는 탈퇴 때 즉시 닫지 않고(§6 "SSE 연결 즉시 종료: 없음"), 기존 주기 재확인(`app.notification.stream.revalidate` 5초 + tick 1초)이 회원 `WITHDRAWN`을 보고 닫는다. 5초 + 1초는 서버가 연결을 논리적으로 닫는 목표 주기이며 TCP 전송 수준의 종료 시각을 보장하지 않는다. 이 테스트는 로컬 루프백에서 그 동작이 8초 상한 안에 관찰되는지를 실제 소셜 탈퇴 경로로 확인한다.

| 테스트 | 확인하는 것 |
| --- | --- |
| `SocialWithdrawalStreamIntegrationTest.socialWithdrawalClosesEverySessionStream` | 비밀번호 없는 Google 연결 회원이 A-7/A-8/A-5로 **서로 다른 두 세션**(access token의 `sid`가 다름)을 만들고 각각 N-5를 연다. 다른 회원(비밀번호 회원)도 N-5를 연다. 세션 A로 M-15 → M-16 `SUCCESS`(새 `auth_time`) → M-17 `{}` → M-6 `{agreed, reauthToken}` **204**, DB `WITHDRAWN`. M-6 응답 시각부터 **공통 8초 상한**(5초 + 1초 + 여유, `NotificationStreamHttpIntegrationTest`와 같은 값) 안에 두 스트림 모두 EOF(두 EOF를 받은 뒤 경과 시간이 상한 이내인지도 단언). 뒤이어 다른 회원은 새 팔로우 알림 신호를 받고, 탈퇴 회원의 두 access token으로 N-5를 다시 열면 둘 다 401 ProblemDetail `AUTH_UNAUTHORIZED` |

**증거 구분**

- **실제(로컬 BE):** Spring Boot를 임의 포트의 실제 Tomcat으로 띄우고 모든 A-*·M-*·N-5 요청을 실제 TCP HTTP(`java.net.http.HttpClient`, 쿠키·`Origin` 헤더 직접 전달)로 보낸다. MySQL 8.4·Redis 7.4는 Testcontainers 실제 컨테이너다. N-5 종료는 운영 기본 시간 설정의 실제 타이머로 잰다.
- **가짜:** Google 제공자는 loopback `FakeOidcProvider`(실제 RS256 서명·JWKS 검증, 가짜 client id·secret)다. 실제 Google·네이버, 제공자 콘솔, 배포 환경에는 접속하지 않았다. 시계는 `MutableClock`(재인증 `auth_time`을 위해 1초만 움직임)이다.
- 거부·재사용·만료 경로는 기존 `WithdrawalReauthIntegrationTest`(MockMvc)가 맡아 중복하지 않았다. 네이버는 같은 M-6 탈퇴 트랜잭션으로 이어지므로 Google 한 경로만 실제 HTTP로 돌렸다.

**FE 인계 (SCRUM-28, 고경민 담당 · 이번 작업에서 FE 변경 없음)**

- BE 동작(로컬 테스트로 관찰): 소셜 탈퇴 M-6 204 뒤 같은 회원의 다른 세션 N-5는 서버의 주기 재확인(목표 5초 + tick 1초)으로 닫히며 로컬 테스트에서는 8초 상한 안에 EOF가 관찰됐다. 실제 네트워크·프록시를 거친 전송 종료 시각은 보장하지 않는다. 같은 token으로 다시 열면 401 ProblemDetail `AUTH_UNAUTHORIZED`이다. 탈퇴 전용 SSE 이벤트는 없다.
- 현재 FE `dev`의 `src/features/profile/withdrawal.js`는 소셜 전용 회원의 탈퇴 폼을 숨긴다. 기존 연결이 끊어진 뒤 브라우저가 `401`을 처리하는 방식은 공동 검증 범위다.
- **공동 브라우저 확인 필요(미결):** 경로를 FE에 노출할 때 BE·FE가 함께, 탈퇴한 세션과 같은 회원의 다른 탭·기기에서 N-5 종료 뒤 FE가 재연결·A-5 refresh를 반복하지 않는지, 재연결이 멈추는지, 어느 화면으로 이동하는지를 브라우저에서 확인한다.
- 운영에서 켜기 전 남은 것(§6 그대로): 배포 환경의 **제공자 연결 폐기(revocation)와 재시도 기록**, `email_verified_at`으로 **검증된 주소 저장** 시점, 제공자 콘솔의 reauth redirect URI 등록과 **실제 FE 콜백 경로**(`app.oauth.withdrawal-reauth.fe-callback-url`) 확정. 모두 미결이다.

## 10. 제공자 연결 폐기 구현 계획 (2026-12-07 설계 원문, 현재 상태는 아래 먼저)

> **현재 상태(2026-12-08, 이 절의 과거 서술보다 우선):** §10.7 1~3단계가 로컬 구현됐다 — 1단계 어댑터·암호화 `SCRUM-27-revocation-adapter.md`, 2단계 outbox 테이블·작업자 `SCRUM-27-revocation-worker.md`, 3단계 M-16 캡처·M-6 outbox 기록 `SCRUM-27-revocation-withdrawal.md`. 모두 `app.oauth.revocation.worker.enabled`로 켜며 **기본 꺼짐**(꺼지면 token 보관·outbox 행·제공자 호출 없음). 켜면 §10.1 표대로 `PENDING`/`NEEDS_REAUTH` 행을 탈퇴 트랜잭션에서 만들고 커밋 뒤 작업자가 폐기한다. **4단계(2026-12-08)도 코드로 구현됐다** — `SCRUM-27-revocation-rollout.md`: prod 소셜 재인증은 작업자가 검증된 키로 실제 켜져 있고 OAuth·FE 주소가 loopback이 아닌 https일 때만 기동한다(기본 꺼짐, 운영 활성화·실제 제공자 확인은 하지 않음). 폐기 작업자·outbox 기록은 재인증 없이도 켤 수 있는 opt-in이다. 실제 구현과 계획의 차이는 각 단계 문서가 기준이다. 아래 "제품 코드를 바꾸지 않았다"·"아직 아무 행도 만들지 않는다" 같은 문장은 **설계 작성 당시(2026-12-07)** 의 상태다.

§6 첫 행의 설계다. **(설계 작성 당시) 이 단계에서는 제품 코드·테스트·스키마를 바꾸지 않았고 실제 제공자를 호출하지 않았다.** 이후 1~3단계 구현은 위 현재 상태를 본다. 권장안 채택은 사용자 승인(Notion 15 기록)을 따른다. 즉시 재가입(D01)은 기준 계약으로 유지한다(§10.5). 새 인프라(KMS·메시지 큐·분산 잠금)는 넣지 않고, 기존 MySQL·Redis·`@Scheduled` 작업자 패턴(`WithdrawnSessionCleanup`)만 쓴다.

### 10.1 범위: 무엇을 폐기하고 무엇을 못 하는가

| 경우 | 처리 |
| --- | --- |
| 소셜 재인증 M-6(M-16 → M-17 → M-6) | **대상.** M-16에서 **같은 회원의 활성 연결과 식별자가 일치한 뒤**(`WithdrawalReauthService.verified`의 `countActiveSocialLink == 1` 통과 뒤)에만, 그 시도의 코드 교환으로 받은 제공자 **access token**을 암호화해 보관한다. `SUCCESS`와 Google `NEED_EMAIL_CODE` 둘 다 같은 계정에 묶인 token이므로 보관한다. 다른 계정·`FAILED`의 token은 보관하지 않고 버린다. ID 토큰은 폐기 대상이 아니다(Google 문서). refresh token은 요청하지 않으므로 없다 |
| **비밀번호 M-6인데 소셜 연결도 있는 회원** | **미대상(후속).** 탈퇴 시점에 제공자 token이 없다. DB 연결만 해제되고 제공자 연결은 남는다 |
| **연결이 여럿인 회원**(Google·네이버 둘 다) | **재인증한 제공자 하나만 대상.** 나머지 연결은 DB 해제만 된다(후속) |
| **token이 없는 경우**(위 두 행, 기능을 흐름 중간에 켜 증명에 암호문이 없는 경우) | 폐기 의무를 조용히 잃지 않는다. 탈퇴 트랜잭션이 **token이 없는 활성 연결마다** outbox 행을 `NEEDS_REAUTH`(진단용 종결 상태, 암호문 없음)로 함께 넣는다. 제공자 호출은 할 수 없다(token을 다시 얻기 전까지 원격 실행 불가). 운영자가 미대상 건수와 대상을 DB에서 셀 수 있게 하는 기록이며, 다시 얻는 경로는 후속이다. 탈퇴는 그대로 진행한다 |

"모든 소셜 탈퇴에서 제공자 연결을 끊는다"고 주장하지 않는다. 위 미대상 행은 FE·운영 문서에 그대로 적는다. (설계 작성 당시에는 코드가 이 설계의 영향을 받지 않았고 아무 행도 만들지 않았다. **현재:** 3단계부터 폐기 기록을 켜면 위 표대로 행을 만들고, 기본 꺼짐이면 만들지 않는다 — `SCRUM-27-revocation-withdrawal.md`.)

### 10.2 token 보관 (암호화와 수명)

- **암호화:** AES-256-GCM, 호출마다 96비트 난수 nonce, 저장 형식 `v<keyVersion>:<nonce>:<ciphertext+tag>`. AAD = `provider-revocation|<provider>|<memberId>|<keyVersion>`로 다른 회원·제공자 행에 옮겨 붙인 암호문은 복호화되지 않는다.
- **키:** 새 설정 `app.oauth.revocation.keys.<version>`(Base64 32바이트, env)과 `app.oauth.revocation.active-key-version`. **JWT 키(`app.auth.jwt.secret`)와 별개**이며 같은 바이트면 기동 실패. 폐기 기능이 켜져 있는데 활성 키가 없으면 기동 실패. 이전 버전 키는 남은 행이 끝날 때까지 복호화용으로만 둔다(회전은 버전 추가 → 활성 전환 → 남은 행 0 확인 뒤 제거).
- **Redis(짧게):** M-16이 확인 기록(`pending`, 10분)에 암호문과 **token 수령 시각(`tokenIssuedAt`, M-16 서버 시각)** 필드를 더하고, M-17의 Lua가 증명(`proof`, 5분)으로 옮기며, M-6 `consumeProof`가 암호문을 돌려준다. 원문은 Redis·로그·응답 어디에도 없다. 버려진 기록은 기존 TTL로 함께 사라진다.
- **MySQL(탈퇴 트랜잭션 안):** `MemberWithdrawalService.withdrawOnce`가 `sessionCleanup.record` 옆에서 outbox 행을 넣는다. 탈퇴와 함께 커밋되거나 함께 사라진다(교착 재시도 시 전체 재실행이므로 중복 없음).

outbox 테이블 `provider_revocation_outbox`(초안): `id`, `member_id`(FK 없음, `auth_session_cleanup`과 같은 이유), `provider`, `subject`(`social_account.subject`와 같은 형식·`utf8mb4_bin`, 재가입 대조용. `social_account`가 이미 원문으로 저장하는 값이며 로그에는 남기지 않는다), `token_ciphertext`(종결·`NEEDS_REAUTH` 시 `NULL`), `key_version`, `token_issued_at`(`NEEDS_REAUTH`는 `NULL`), `status`(`PENDING`·`IN_FLIGHT`·`DONE`·`HELD_REJOINED`·`TERMINAL`·`NEEDS_REAUTH`), `attempts`, `next_attempt_at`, **`lease_until`**(임대 만료 시각, 비임대면 `NULL`), **`claim_token`**(임대마다 새 난수 `BINARY(16)`, 비임대면 `NULL`), `last_error`(고정 분류값만), `created_at`. `UNIQUE(member_id, provider)`, `INDEX(provider, subject, status)`, `INDEX(next_attempt_at)`. 작업자의 재가입 확인은 평문 subject로 기존 `uk_social_account_provider_active_subject (provider, active_subject)` 색인을 쓴다(비교는 §2와 같이 바이트 단위).

### 10.3 작업자와 제공자 응답 분류

`WithdrawnSessionCleanup`과 같은 구조에 소유 토큰을 더한다. DB 트랜잭션이나 커넥션을 쥔 채 제공자를 부르지 않는다. 커밋 직후 즉시 시도는 하지 않고 작업자만 부른다(M-6 응답 지연 없음).

1. **가져가기(짧은 트랜잭션):** `status = PENDING AND next_attempt_at <= now` 또는 `status = IN_FLIGHT AND lease_until < now`(만료 임대 회수)인 행을 `FOR UPDATE SKIP LOCKED`로 잡아 `IN_FLIGHT`, `lease_until = now + 1분`, 새 `claim_token`, `attempts + 1`로 바꾸고 커밋.
2. **트랜잭션 밖:** 복호화·HTTP 호출(기존 연결 3초·읽기 5초, redirect 없음). 임대 1분은 호출 상한(약 8초)보다 충분히 길다.
3. **결과 기록(짧은 트랜잭션):** 모든 갱신은 `WHERE id = ? AND status = 'IN_FLIGHT' AND claim_token = ?`. 갱신 0행이면 임대를 잃은 것이므로 아무것도 바꾸지 않고 로그만 남긴다. 임대가 만료돼 다른 작업자가 새 `claim_token`으로 가져간 행을 **옛 작업자가 종결시킬 수 없다.**

**전달 보장은 최소 1회(at-least-once)다.** 응답을 잃거나 임대가 끝난 뒤 회수되면 같은 token으로 HTTP 요청이 다시 갈 수 있다. 한 행의 중복 호출은 `token_issued_at` + 50분 안의 재시도 횟수(백오프상 최대 6회 안팎)로 묶이며, 제공자 네트워크를 넘는 정확히 1회는 약속하지 않는다. 두 제공자 모두 이미 없는 token의 폐기를 다시 보내도 위험한 부수 효과가 없다고 본다(네이버는 200, Google은 아래 400).

**50분은 우리가 정한 잠정 보관 상한이다**(M-16 token 수령 시각부터). 제공자 access token 수명을 보장하는 값이 아니다. 첫 어댑터는 token을 갱신하지 않는다(refresh token 없음).

| 결과 | 상태 |
| --- | --- |
| Google 200 / 네이버 200(빈 본문, 이미 없는 token 포함) | `DONE`, 암호문 `NULL`. "제공자가 요청을 받아들였다"이지 연결 상태를 따로 확인한 것은 아니다 |
| 시간 초과·연결 실패·5xx·429 | 재시도. 백오프 1·2·4·8·16분, **`token_issued_at` + 50분**을 넘기면 `TERMINAL(EXPIRED_UNCONFIRMED)`. 탈퇴 커밋 시각이 아니라 M-16 수령 시각에서 잰다(확인 기록·증명 대기로 최대 15분이 먼저 지날 수 있다). 이 상한의 암호문 삭제는 재시도와 별개로 작업자가 매 실행 먼저 처리한다 |
| Google 400 `invalid_token` | `TERMINAL(UNCONFIRMED)`. 만료·이미 폐기를 구분할 수 없다. 앞선 시도가 응답만 잃고 성공했을 수도 있다 |
| 네이버 `invalid_client` 오류(클라이언트 인증 실패), 그 밖의 4xx | `TERMINAL(CONFIG)`. 설정 수정 대상, error 로그 |
| 키 버전 없음·GCM 태그 실패 | `TERMINAL(KEY_UNAVAILABLE)`. 재시도하지 않는다(같은 결과가 반복된다) |

**`EXPIRED_UNCONFIRMED`·`UNCONFIRMED`는 제공자 연결(grant)이 폐기됐다는 증거가 아니다.** access token이 만료돼도 그 token이 대표하던 앱 동의·연동은 제공자 쪽에 남을 수 있으므로, token 만료를 연결 해제로 간주하지 않는다. 이 두 상태는 "폐기를 시도했으나 확인하지 못함"으로 집계한다.

종결 상태는 모두 암호문을 지운다. 진단은 outbox `id`·제공자·시도 횟수·분류값만 로그에 남기고 token·암호문·subject·응답 본문은 남기지 않는다.

### 10.4 M-6 계약

M-6 204는 **탈퇴 커밋 + 폐기 대기(`PENDING`) 행의 영속**을 뜻한다. 제공자 쪽 폐기 완료를 뜻하지 않으며 응답·문서에서 그렇게 주장하지 않는다. 폐기 실패는 탈퇴 결과를 바꾸지 않는다(인증 차단은 커밋된 `WITHDRAWN`). M-6 오류 목록은 바뀌지 않는다.

### 10.5 즉시 재가입과의 충돌 (D01 유지, 대안 B는 별도 후속 변경)

D01은 대기 없는 즉시 재가입을 허용한다(`docs/db/member-auth.md` ‘재가입’). 같은 사람이 탈퇴 직후 같은 Google·네이버 계정으로 다시 가입하면, 작업자가 **옛 token**을 폐기할 때 제공자가 그 사용자의 **이 앱(프로젝트) 동의 전체**를 지운다(Google 문서: 폐기는 같은 프로젝트의 모든 클라이언트 동의를 지운다). 새 회원의 제공자 동의가 함께 사라진다. 현재 BE는 로그인 뒤 제공자 token을 쓰지 않으므로 새 회원의 우리 세션은 유지되고 다음 소셜 로그인에서 동의를 다시 받을 것으로 **추정**한다(실제 확인 안 함). 제공자 호출은 우리 트랜잭션에 묶이지 않는다.

**작업자의 보수적 확인(두 안 공통):** 호출 직전 짧은 트랜잭션에서 같은 `provider` + subject로 **다른 활성 회원의 연결**이 있으면 호출하지 않고 `HELD_REJOINED`(수동 검토, 암호문은 50분 상한에서 지움)로 둔다. **이 관찰만으로는 경합을 없애지 못한다:** 확인과 호출 사이에 재가입이 커밋되거나, 재가입 사용자가 제공자 동의 화면을 이미 통과해 우리 콜백으로 오는 중일 수 있다(TOCTOU·진행 중 요청).

| 안 | 내용 | 대가 |
| --- | --- | --- |
| **A. 즉시 재가입 유지(기준 계약, 이 설계의 기본)** | 위 확인만 한다 | 남는 경합 창 = 확인 시점부터 제공자 응답까지(최대 약 8초) + 동의 화면 진행 중인 재가입. 그 창의 재가입자는 제공자 동의를 잃을 수 있다. 재가입이 확인되면 그 회원은 폐기되지 않는다 |
| **B. (별도 후속 변경) 폐기 대기 중인 같은 제공자 계정의 재가입만 잠시 거절** | `SocialSignupService`의 **가입 쓰기 트랜잭션 안**(앞선 읽기 전용 사전 확인이 아니라)에서 같은 `provider`+`subject`의 `PENDING`·`IN_FLIGHT` 행이면서 `token_issued_at` + 50분 이내인 행을 잠금 읽기로 보면 거절(새 오류). 시각 조건이 있어 작업자가 꺼져 있어도 막힘은 50분 뒤 스스로 풀린다. 작업자는 호출 전에 `IN_FLIGHT`를 커밋하므로 호출 중에도 가입이 막힌다. 잠금을 네트워크 동안 쥐지 않는다 | **D01 변경**(이메일 가입·다른 제공자는 그대로, 같은 제공자 계정만 최대 약 50분 대기). 새 오류 코드와 FE 안내 필요. **창을 좁힐 뿐 닫지는 않는다:** 사용자가 제공자 동의를 마친 뒤 폐기가 끝나고(`DONE`) 그다음에 가입 콜백이 오면 가입은 허용되지만 그 동의는 이미 지워졌다. 영향은 위 추정대로 다음 로그인의 동의 재요청 정도로 본다 |
| (기각) C. 신원 단위 DB 잠금을 제공자 호출 동안 유지 | 재가입과 작업자가 같은 잠금 | 트랜잭션·커넥션을 외부 호출 동안 쥔다. 외부 호출은 트랜잭션 밖이라는 기존 원칙(`MemberWithdrawalService` 커밋 뒤 정리, `WithdrawnSessionCleanup` 임대 뒤 호출)과 어긋난다. 채택하지 않는다 |

**기준:** D01 즉시 재가입을 그대로 두고 A로 설계한다. 남는 경합 창은 문서화해 수용한다. 어느 안도 제공자 쪽 경합을 완전히 없애지 못한다(제공자 호출은 우리 트랜잭션 밖). B는 창을 더 좁히지만 가입 계약·오류 코드·FE 안내를 함께 바꾸는 **별도 후속 설계 항목**이며, 독립 어댑터·outbox(§10.7 1·2단계)를 막는 차단 항목이 아니다.

### 10.6 수용 테스트 (구현 단계에서 추가)

| 분류 | 확인할 것 |
| --- | --- |
| 롤백 | 탈퇴 트랜잭션이 실패(교착 재시도 소진·잠금 안 연결 재확인 실패·DB 오류)하면 outbox 행 0개, 회원 `ACTIVE`, 제공자 호출 0회. 증명 소비 뒤 실패면 암호문도 함께 사라진다 |
| 커밋·204 | M-6 204 뒤 `PENDING` 행 1개, 응답 시점 제공자 호출 0회. 작업자 실행 뒤 가짜 제공자에 정확한 요청(Google `POST /revoke` form `token`, 네이버 `POST /oauth2/revoke` form `client_id`·`client_secret`·`token`·`token_type_hint=access_token`)이 간다 |
| token 없음 | 비밀번호 M-6·다중 연결의 나머지·암호문 없는 증명 → token 없는 활성 연결마다 `NEEDS_REAUTH` 행, 암호문 `NULL`, 제공자 호출 0회. 탈퇴 롤백 시 이 행도 0개 |
| 재시도·종결 | 5xx·시간 초과 → 백오프로 재시도. `token_issued_at` + 50분 초과(확인 기록·증명 대기 15분을 쓴 경우 포함) → `TERMINAL(EXPIRED_UNCONFIRMED)`, 연결 폐기 완료로 집계하지 않음. 네이버 `invalid_client`·Google 400 → 재시도 없이 종결. 종결 시 암호문 `NULL` |
| 소유·멱등·동시성 | 두 작업자 동시 실행 → 한 행은 한 소유자만(`SKIP LOCKED`). 임대 만료 회수 뒤 **옛 `claim_token`의 결과 기록은 0행 갱신**이고 새 소유자의 상태를 바꾸지 못한다. 결과 기록 실패 → 임대 만료 뒤 다시 처리. 중복 HTTP는 허용하되 한 행의 호출 수가 재시도 상한 이하이고 상태는 한 번만 종결 |
| 키 | 다른 키·없는 버전·변조 암호문·다른 회원/제공자 AAD → `TERMINAL(KEY_UNAVAILABLE)`, 호출 0회. JWT 키와 같은 바이트·활성 키 없음 → 기동 실패. 이전 버전 키로 남은 행 복호화 |
| 재가입 경합 | 탈퇴 → 같은 subject 재가입 커밋 → 작업자: 호출 0회, `HELD_REJOINED`. 작업자 `IN_FLIGHT` 중 재가입(A 기준): 재가입은 성공하고, 경합을 재현하는 테스트로 남는 창을 기록한다. (B를 후속으로 도입하면: 가입 거절, 작업자를 끈 채 `token_issued_at` + 51분 → 재가입 성공.) 다른 subject·끝 공백만 다른 subject·다른 제공자 재가입은 영향 없음 |
| 비노출 | 로그·예외·`toString`·`last_error`에 token·암호문·subject 없음 |

모두 기존 방식(Testcontainers MySQL·Redis + loopback 가짜 제공자)으로, 실제 제공자 호출 없이 검증한다.

### 10.7 구현 단계 (순서대로)

1. **독립 부품: 암호화와 제공자 폐기 어댑터** (탈퇴 흐름에 연결하지 않음)
   - 새 클래스: `auth/oauth/ProviderTokenCipher`(AES-GCM·버전·AAD), `auth/oauth/ProviderRevocationClient`(제공자별 요청·§10.3 분류).
   - 기존 파일: `auth/oauth/ProviderEndpoints.java`(폐기 URI 상수 추가, env로 바꿀 수 없음), `auth/oauth/OAuthConfig.java`(빈·테스트용 `Endpoints` 대체), `auth/oauth/OAuthProperties.java` 또는 새 properties(키), `src/main/resources/application.yml`, `.env.example`.
2. **outbox와 작업자** (아직 아무도 행을 넣지 않음)
   - 새 마이그레이션 `src/main/resources/db/migration/V<날짜>__create_provider_revocation_outbox.sql`, 매퍼·XML, `ProviderRevocationWorker`·스케줄러(`app.oauth.revocation.worker.enabled`).
   - 본뜰 기존 파일: `auth/session/WithdrawnSessionCleanup.java`, `WithdrawnSessionCleanupScheduler.java`, `resources/mapper/auth/SessionCleanupMapper.xml`, `V202612041600__create_auth_session_cleanup.sql`. `MemberMapperXmlTest`에 문장 로드 추가.
3. **캡처·전달·탈퇴 트랜잭션 연결** (A 기준, `NEEDS_REAUTH` 행 포함)
   - `auth/oauth/OidcProviderClient.java`(`Exchange.accessToken`은 이미 있음), `GoogleProviderClient.java`(지금은 access token을 버림), `NaverProviderClient.java`, `ProviderReauthentication.java`(token 필드, `toString` 비노출), `auth/service/WithdrawalReauthService.java`(`verified`에서 일치 뒤 암호화), `auth/session/WithdrawalReauthStore.java`(pending·proof 필드와 Lua, `ProvenIdentity`), `auth/service/WithdrawalService.java`, `member/service/MemberWithdrawalService.java`(`withdrawOnce`에서 행 삽입).
4. **운영 스위치와 문서 정리** — (현재: 구현됨, `SCRUM-27-revocation-rollout.md`. 아래 대안 B는 여전히 이 계획 밖이다)
   - `auth/oauth/WithdrawalReauthSettings.java`(운영 허용 조건 = 폐기 키·작업자 켜짐), `docs/db/member-auth.md`(재가입·탈퇴 트랜잭션·‘제공자 연결 폐기 보류’ 행), `MemberWithdrawalService` 클래스 주석(“제공자 연결 폐기는 여기에 없다”), 이 문서 §6·§7·§9 끝 항목.
   - (별도 후속, 이 계획 밖) 대안 B를 채택하면 `member/service/SocialSignupService.java`(가입 쓰기 트랜잭션의 잠금 읽기·거절), `global/exception/ErrorCode.java`, D01 문서·FE 안내를 함께 바꾼다.

### 10.8 차단 항목과 미확인

- **네이버 폐기 엔드포인트: 해소.** 현재 네이버 클라이언트는 OIDC 경로(`https://nid.naver.com/oauth2/authorize`·`/oauth2/token`, scope `openid`, PKCE·nonce, `ProviderEndpoints.NAVER`)이고, 같은 OIDC 계열의 `POST https://nid.naver.com/oauth2/revoke`를 쓴다(§10.9). 비OIDC `/oauth2.0/*`는 쓰지 않는다.
- 1·2단계(독립 어댑터·outbox)는 로컬 구현에 착수할 수 있다. 3·4단계 연결에서는 남는 재가입 경합을 재현하고, token 없는 연결의 복구 절차와 실제 제공자·FE 인수까지 확인한다. 문서 작성만으로 운영 활성화 조건이 충족되지는 않는다.
- 실제 제공자 동작(Google 400 의미, 폐기 뒤 재가입 회원의 동의 상태, 네이버 200·`invalid_client` 응답 형식)은 실제 계정으로 확인하지 않았다.
- `NEEDS_REAUTH` 행의 token 재획득 경로, 대안 B는 후속이다.

### 10.9 공식 근거 (Codex 공식 문서 및 코드 대조(2026-12-07))

- Google: `POST https://oauth2.googleapis.com/revoke`, form `token`(access 또는 refresh token, ID 토큰 아님). 폐기는 그 프로젝트의 모든 클라이언트에 대한 동의를 지운다. [OIDC 참조 Revocation endpoint](https://developers.google.com/identity/openid-connect/reference#revocation-endpoint), [Web server 앱 tokenrevoke](https://developers.google.com/identity/protocols/oauth2/web-server#tokenrevoke).
- 네이버(OIDC, 현재 코드 경로): `POST https://nid.naver.com/oauth2/revoke`, form `client_id`·`client_secret`(confidential 앱)·`token`·`token_type_hint=access_token`. HTTP 200 빈 본문이 성공(이미 없는 token 포함). 클라이언트 인증 실패는 `invalid_client`. 비OIDC `/oauth2.0/revoke`는 `/oauth2.0/token` 발급 token용이라 쓰지 않는다. [네이버 로그인 개발가이드 4.3.2](https://developers.naver.com/docs/login/devguide/devguide.md).
