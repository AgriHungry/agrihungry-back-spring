# 소셜 계정 탈퇴 재인증 M-15~M-18·M-6 `reauthToken` (SCRUM-27, W10·W13)

비밀번호 없는 소셜 계정이 M-6으로 탈퇴하기 위한 제공자 재인증 경로다. **기본은 꺼짐이고 `local`·`test` 프로필에서만 켤 수 있다.** `prod` 프로필에서 켜면 기동을 거부한다(§6 제공자 연결 폐기 미결). 이 작업에서는 실제 Google·네이버 접속, 제공자 콘솔 변경, 운영 설정·배포, Jira·Notion 변경을 하지 않았다. 검증은 loopback 가짜 제공자, 메모리 메일 대역, Testcontainers(MySQL 8.4·Redis 7.4)뿐이다.

FE 화면은 고경민 [SCRUM-28](https://rhrudals312.atlassian.net/browse/SCRUM-28) 범위다. 아래 §5는 FE 연동에 필요한 BE 동작만 적는다.

## 1. 계약 (Notion 35 API 명세 v2 기준, 구현한 응답)

| API | 요청 | 성공 | 오류 |
| --- | --- | --- | --- |
| M-15 `POST /api/v1/auth/oauth2/{google\|naver}/reauth` | 본인(Bearer). 본문 없음 | 200 `{authorizationUrl}` + 시작 쿠키 | 400 `UNSUPPORTED_PROVIDER`, 503 `REAUTH_UNAVAILABLE`(꺼짐·제공자 꺼짐·**그 제공자 활성 연결 없음**), 429 `TOO_MANY_REQUESTS`(회원 10회/15분, 잠정), 401, 403(Origin), 503 `AUTH_STATE_UNAVAILABLE` |
| M-16 `GET /api/v1/auth/oauth2/{google\|naver}/reauth/callback` | 제공자에서 돌아오는 최상위 GET | 302 → `<fe-callback-url>?status=SUCCESS\|NEED_EMAIL_CODE\|FAILED` | 꺼짐이면 503 `REAUTH_UNAVAILABLE`(돌아갈 FE 주소가 없다). 그 밖의 실패는 모두 `FAILED` |
| M-18 `POST /api/v1/members/me/withdrawal-verifications/email-codes` | 본인 + 확인 쿠키. 본문 `{}`만 | 202 `{expiresIn}` | 400 `REAUTH_REQUIRED`(기록 없음·만료·다른 세션·메일 확인이 필요 없는 기록), 503 `REAUTH_UNAVAILABLE`(발송 수단 없음·**검증된 회원 이메일 없음**), 429(재발송 60초, 회원 5회/시간·IP 20회/시간), 400 `INVALID_INPUT`(빈 객체가 아님: 주소를 보낼 수 없다) |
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
M-18 (선택) 6자리 코드 → 서버 저장 member.email(email_verified_at 있음)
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
| `auth:withdrawal-reauth:pending:<쿠키 SHA-256>` | member, sid, authVersion, provider, subject, email, expiresAt (+ codeId, codeMac, codeExpiresAt, failCount, resendAt) | 10분, M-17이 소비 |
| `auth:withdrawal-reauth:proof:<reauthToken SHA-256>` | member, sid, authVersion, provider, subject, expiresAt | 5분, M-6이 소비 |
| `auth:rl:withdrawal-reauth:member:*`, `auth:rl:withdrawal-email:{member,ip}:*` | 고정 창 카운터 | 창 길이 |

원문 state·쿠키·증명·코드는 저장하지 않는다(키는 해시, 코드는 확인 기록·회원·이메일에 묶인 HMAC). 저장하는 sid는 기존 세션 키 이름과 같은 값이고 서명된 access token 없이는 쓸 수 없다. 제공자 access·refresh token은 저장하지 않는다. 만료는 주입한 `Clock`으로 판정하고 Redis TTL은 정리 상한이다. 성공 경로는 소비 시 키를 지우고, 버려진 기록은 TTL로 사라진다(별도 정리 작업 없음).

## 3. 승인된 판단 규칙(W10)의 구현

| 제공자 | 시작 매개변수 | `SUCCESS` 조건 | 그 밖 |
| --- | --- | --- | --- |
| Google | `max_age=0`(OIDC). `prompt`는 보내지 않는다(계정 선택·동의는 재인증이 아니다) | 서명 검증한 ID 토큰의 `auth_time`이 양의 정수 초이고 **M-15 시각(초, 내림)보다 엄격히 크며** 서버 현재 초 이하(미래 허용 오차 없음), 그리고 같은 회원의 활성 연결 subject와 바이트 단위로 일치. 이번 시도의 서명된 ID 토큰만 쓰고 A-8 로그인·동의·계정 선택은 증거가 아니다 | `auth_time` 없음·문자열·소수·요청 전·**M-15와 같은 초**·미래(이전 60초 오차 범위 포함) → `NEED_EMAIL_CODE`. 다른 subject → `FAILED` |
| 네이버 | `auth_type=reauthenticate` | 프로필 API `response.id`가 같은 회원의 활성 연결과 정확히 같음 | 다른 id(다른 회원의 연결 포함) → `FAILED`. 인증 시각은 쓰지 않는다 |

- 두 제공자 모두 로그인(A-7·A-8)과 같은 클라이언트·자격 증명·검증 코드를 쓴다. 목적·state 저장소·redirect URI(`/api/v1/auth/oauth2/{p}/reauth/callback`)·FE 주소·쿠키 이름·설정은 분리했다.
- 네이버 판단은 제공자가 `auth_type=reauthenticate`를 지킨다는 전제다. 서버가 응답만으로 재입력 여부를 확인할 수단은 없다(W10 승인 범위).

## 4. 메일 대체 확인과 복구 안내

- 수신 주소는 **서버에 저장된 활성 회원의 `member.email`이고 `email_verified_at`이 있을 때만**이다. 요청 본문 주소(M-18은 `{}`만 받는다), `social_account.provider_email`, 제공자가 준 이메일은 쓰지 않으며 `email_verified_at`을 추론·백필하지 않는다.
- 코드: 6자리, 5분(확인 기록 만료로 잘림), 발급당 실패 5회(5번째부터 그 발급 무효, 429), 재발송 60초(이전 코드 무효), 회원 5회/시간·IP 20회/시간. D07 값을 별도 이름 공간(`withdrawal-reauth`)으로 쓴 **잠정 로컬 기본값**이다.
- 발송은 기존 SMTP 발송 수단(`app.password-reset.mail.*`)과 발송 스레드를 쓰되 탈퇴 전용 제목·본문이다. 재설정·가입 메일과 로그인 동작은 바뀌지 않았다. 전달 실패가 확실하면 그 발급만 무효화하고 재발송 간격을 푼다.
- **`email_verified_at`을 설정하는 경로는 소셜 최초 가입의 A-14 성공뿐이다**(SCRUM-25, member-auth.md ‘`email_verified_at`’). 새 이메일 가입과 제공자 이메일 주장만으로 가입한 소셜 회원(`NEED_PROFILE`)은 `NULL`이다. 기존 행은 바꾸지 않는다(백필·초기화 없음). 이 값은 수신 주소 조건 하나일 뿐이며 M-18의 적용 범위를 넓히지 않는다. M-18은 Google 재인증이 실제로 `NEED_EMAIL_CODE`에 들어간 시도에서만, 위 조건과 기존 통제(확인 기록·연결 일치·한도)를 모두 통과할 때 쓰인다. 네이버 재인증은 `NEED_EMAIL_CODE`를 내지 않으므로, SCRUM-25 테스트의 네이버 A-14 가입 픽스처는 DB 컬럼과 재인증 조회 경계만 확인한다. `email_verified_at`이 없는 회원의 M-18은 계속 503 `REAUTH_UNAVAILABLE`(의도한 fail-closed)이다. M-18 코드와 운영 스위치는 바꾸지 않았다.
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
| **제공자 연결 폐기(token revocation)와 재시도 기록** | **보류.** API v2 탈퇴 처리는 폐기 재시도 기록을 같은 DB 트랜잭션에 요구한다. 폐기하려면 제공자 token을 받아 두거나 탈퇴 시점에 다시 받아야 하는데, 원문 자격 증명의 보관·재시도 정책이 정해지지 않았다. 원문 token을 저장하는 방식은 만들지 않았고, **제공자 쪽 연결 해제는 일어나지 않는다**(`social_account.unlinked_at`은 DB 해제일 뿐). 이 때문에 운영 스위치를 열지 않는다 |
| 실제 제공자 동작 | Google의 `max_age=0`·`auth_time` 반환과 네이버 `auth_type=reauthenticate`를 실제 계정으로 확인하지 않았다(외부 접속 금지). 두 제공자 콘솔에 reauth redirect URI 등록도 하지 않았다 |
| `email_verified_at` 설정 시점 | 소셜 A-14 성공 시 설정만 권장 로컬 구현으로 반영(SCRUM-25). 제공자 주장 취급·그 밖의 흐름·기존 행의 확인 기록은 미결(§3.8-13)이며, 값이 없는 Google 회원의 메일 대체 확인은 동작하지 않는다(§4). 실제 제공자·SMTP 발송은 확인하지 않았다 |
| 잠정 값 | state·확인 기록 10분, 증명 5분, 코드 6자리·5분·5회·60초, M-15 회원 10회/15분, M-18 회원 5회/시간·IP 20회/시간. 팀 확인 전 |
| 계약 해석 | §1의 BE 잠정 해석과 `REAUTH_UNAVAILABLE` 503. FE와 확인 필요 |
| SSE 연결 즉시 종료 | 기존 M-6과 같이 없음 |
| 복구 지원 절차 | §4. 담당·본인 확인 기준 미정 |

운영에서 켜려면 위 첫 행을 결정·구현하고 `WithdrawalReauthSettings`의 프로필 제한을 그 결정과 함께 바꾼다.

## 7. 설정

| 키 (env) | 기본 | 설명 |
| --- | --- | --- |
| `app.oauth.withdrawal-reauth.enabled` (`OAUTH_WITHDRAWAL_REAUTH_ENABLED`) | `false` | `true`는 `local`·`test` 프로필 + 켠 제공자 1개 이상일 때만. `prod`면 기동 실패 |
| `app.oauth.withdrawal-reauth.fe-callback-url` (`OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL`) | 빈 값 | 켜면 필수. https 절대 URL(로컬은 loopback http), query·fragment 없음 |
| 제공자 콘솔 | — | `<app.oauth.callback-base-url>/api/v1/auth/oauth2/{google\|naver}/reauth/callback`을 로그인 콜백과 별도로 등록 |
| 메일 | `app.password-reset.mail.*` | 꺼져 있으면 M-18은 503 `REAUTH_UNAVAILABLE`(기동은 막지 않는다) |

## 8. 검증

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthIntegrationTest` (Testcontainers + loopback 가짜 제공자 + 메모리 메일) | Google 새 `auth_time` 끝까지(M-15 매개변수·쿠키, 교환 redirect URI·PKCE, 콜백 쿠키, M-17, M-6 204, 기록 정리, 로그 비노출); `auth_time` 없음·요청 전·문자열·소수·M-15와 같은 초·미래(+30초 포함) → `NEED_EMAIL_CODE`; 고정 시계 경계(`googleAuthTimeExactBoundaries`: 같은 초·서버 현재보다 미래 → `NEED_EMAIL_CODE`, 다음 초 → `SUCCESS`); 성공 경로는 시계를 시작 초보다 앞당긴 뒤 발급(미래 claim 없음); subject 바이트 비교(`subjectComparedByteForByte`: 끝 공백·대소문자·다른 제공자 0건, 증명 발급 뒤 합성 subject 변경 → M-6 400·회원 유지); A-5 같은 세션 복구(`sameSessionRecoversAccessViaRefresh`); M-15 Bearer 인증과 시작 응답 200 단언(오류 연쇄 방지); 메일 대체 끝까지(검증 주소, 재발송 429, 틀린 코드, M-6 204); 검증 주소 없음 503·본문 주소 거부; 코드 실패 한도·만료; 네이버 같은 id SUCCESS·다른 id(남의 연결 포함) FAILED; 다른 제공자·다른 계정·쿠키 없음/다름/재사용; 다른 세션·다른 회원의 확인 쿠키·증명 거부와 시작 세션 종료 뒤 콜백 FAILED; state·확인 기록·증명 만료와 M-17 재사용; 증명 소비 뒤 연결 해제의 잠금 안 재확인; 증명 소비 실패 503(증명 유지)·소비 뒤 DB 실패 503(증명 소멸, 회원 유지)·콜백 저장 실패 FAILED; Origin·인증·본문 경계; 비밀번호 경로 유지 |
| `MemberWithdrawalIntegrationTest.socialReauthDisabledByDefault` | 기본 꺼짐 계약(503·400, 기록 없음, 회원 유지). 기존 비밀번호 경로 테스트는 그대로 |
| `WithdrawalReauthSettingsTest` | 기본 꺼짐, prod·비허용 프로필 기동 거부, 제공자·FE 주소 검증, `auth_time` 해석 |
| `WithdrawalReauthStoreFailureTest` | 모든 저장소 작업의 Redis 오류·결과 없음 → 503, 형식 오류 값은 Redis 미호출 |
| `MemberMapperXmlTest` | 추가한 매퍼 문장 로드 |

### 8.1 가입 확인 이메일 → 메일 대체 탈퇴 회귀 (SCRUM-25 PR #90 뒤)

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthIntegrationTest.signupVerifiedEmailEnablesWithdrawalEmailFallback` | Google 미검증 이메일 최초 로그인 A-8 `NEED_EMAIL_VERIFICATION` → 실제 A-13(대소문자·공백 정규화) → A-14 204 → A-9 201. 회원의 `email_verified_at`은 테스트가 DB에 쓰지 않고 A-14 성공 시각(KST, ms)과 같다. 로그인(A-8 `SUCCESS` → A-5) 뒤 M-15/M-16에서 오래된·없는 `auth_time` → `NEED_EMAIL_CODE`. M-18 탈퇴 메일은 가입 메일과 같은 주소이자 `member.email`이고, 제공자 주장 주소가 아니며 가입·재설정 발송으로 나가지 않는다. 받은 탈퇴 코드로 M-17 200 → M-6 204 `WITHDRAWN`, refresh 쿠키 삭제·A-5 401, `email_verified_at`은 바뀌지 않음 |

- 증거 구분: MockMvc + 실제 MySQL·Redis(Testcontainers), loopback `FakeOidcProvider`(실제 RS256·JWKS 검증, 가짜 자격 증명), 메모리 메일 대역(`CapturingPasswordResetMailer`, 목적별 발송 메서드로 가입·탈퇴·재설정 구분). 테스트 설정에서만 `app.oauth.signup-email.enabled=true`.
- 검증 주소가 없는 회원의 M-18 503(`emailFallbackWithoutVerifiedAddressFailsClosed`)은 그대로다. 제품 코드는 바꾸지 않았다.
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
