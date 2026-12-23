# SCRUM-27 소셜 탈퇴 브라우저 확인과 가짜 폐기 실행 (로컬 격리, 2026-12-08)

> **실행 상태: 일부 실행함.** 아래 표의 "결과"는 2026-12-08 Codex 독립 실행의 관찰이다. 모든 항목이 통과한 것은 아니다(§4의 "다시 하지 않음"·"자동 테스트만" 참고). 메일 코드·token·subject·이메일 값은 기록하지 않았다.

> 후속 결과 (2026-12-23 기준): "실제 Google·네이버, 운영 SMTP, 운영 활성화는 확인하지 않았다"는 2026-12-08 로컬 격리의 범위다. 이후 운영 BE에서 소셜 로그인이 2026-12-10에 켜졌고([Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글), 2026-12-17 운영 QA에서 Google 본인 확인 → 이메일 코드 → 탈퇴 완료가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 3-7, [소셜 탈퇴 문서의 후속 결과](../deployment/SCRUM-27-social-withdrawal.md)). 네이버 전체 탈퇴 왕복과 실제 제공자 폐기 응답은 확인한 기록이 없다.

## 1. 범위

- SCRUM-28 시연 서버(`OAuthDemoServer`, 테스트 코드)를 다시 쓴다. 새 하네스를 만들지 않았다.
- 3단계(PR #97) 검증에서 비어 있던 부분을 채운다: 폐기 켬(`OAUTH_DEMO_REVOCATION=true`)에서 지금까지는 outbox `PENDING` 행까지만 봤다. 이제 **loopback 가짜 폐기 endpoint**(`FakeRevocationServer`)로 작업자를 실제로 돌려 `PENDING → DONE`까지 본다.
- 바꾼 것은 테스트 코드뿐이다(`src/test/.../auth/acceptance/`). 제품 코드(`src/main`)·FE 제품 코드·운영 설정·환경 변수는 바꾸지 않았다.
- 실제 Google·네이버, 운영 SMTP, 운영 활성화는 범위 밖이며 **확인하지 않았다**.

## 2. 폐기 켬에서 하네스가 하는 일

| 항목 | 동작 |
| --- | --- |
| 암호화·outbox·트랜잭션·시계 | 앱 설정이 만든 `ProviderTokenCipher`·`ProviderRevocationOutboxMapper`·`TransactionTemplate`, 하네스 `OffsetClock`를 그대로 쓴다. 키는 실행마다 임의 생성한다 |
| 작업자 | 같은 부품에 폐기 클라이언트만 `FakeRevocationServer.client(...)`로 바꾼 `ProviderRevocationWorker`를 `@Primary` 빈(`oauthDemoRevocationWorker`)으로 넣는다 |
| 안전 확인 | 기동 직후 스케줄러가 쥔 작업자와 기본 주입 작업자가 이 가짜 작업자인지 확인한다. 아니면 기동을 실패시키고 컨테이너까지 정리한다. 실제 주소를 쥔 앱 작업자 빈은 남아 있지만 아무도 부르지 않는다 |
| 스케줄러 | 간격 `PT24H`는 그대로다(시연 중 자동 실행을 피하려는 것). 자동 실행이 일어나도 가짜 endpoint만 부른다 |
| 폐기 끔(기본) | 가짜 폐기 서버·암호화·작업자 빈이 없다. outbox 행도 생기지 않는다 |
| 종료 | 정상 종료(`POST /shutdown`, try-with-resources)와 기동 실패 모두 앱 컨텍스트(컨테이너) → 가짜 폐기 서버 → 제어 HTTP → 가짜 OIDC 순으로 닫는다. 앞 단계가 실패해도 다음 단계를 닫는다 |

### 제어 endpoint (`127.0.0.1:<control>`만)

| 요청 | 응답 |
| --- | --- |
| `GET /revocation` | `{enabled, requestCount, paths}`. token·form·암호문·subject는 없다 |
| `POST /revocation/run` | 켬: 기한이 된 행을 최대 20개 처리, `{claimed, requestCount}`. 끔: 호출 없이 `503 {"error":"revocation unavailable"}` |
| `GET /revocation/run`, `POST /revocation` | `405`. 호출 없음 |
| `GET /db` | 기존 그대로. outbox는 `member_id, provider, status, hasCiphertext, attempts`만 |

## 3. 실행 환경과 명령 (실제로 쓴 것)

| 항목 | 값 |
| --- | --- |
| BE | `origin/dev` `f03ab148eeeb2ef8c60fc2b89e55a40440bc0992` + 이 브랜치의 테스트 코드 변경 |
| FE | 최신 `dev` `d728d4e`. 실행은 제품 `f9d6947470e24c36bf46bc994e5a03a8c9d5235f`의 임시 archive. `f9d6947..d728d4e` 차이는 `docs/scrum28-real-be-verification.md`뿐이고 소스·패키지·테스트는 같다 |
| FE 테스트 | 이전 Codex 실행의 FE 테스트 1675건·build·check 통과. **이번에는 다시 돌리지 않았다** |
| 도구 | Windows, Node 24.18.0, JDK 25.0.4, Docker 29.9.3 |
| 브라우저 | Orca 내장 Chromium. 주 흐름은 데스크톱 화면. 마지막 Google 확인 화면만 390×844 모바일 viewport 스크린샷으로 따로 봤다(모바일 전체 확인 아님) |
| 런타임 | 실제 로컬 MySQL·Redis(일회용 컨테이너)·Tomcat. 가짜는 서명 OIDC·메일·폐기 endpoint뿐 |

자동 테스트:

```powershell
.\mvnw.cmd -B spotless:apply
.\mvnw.cmd -B -Dtest=OAuthDemoServerIntegrationTest,WithdrawalReauthIntegrationTest,ProviderRevocationWorkerConfigTest,ProviderRevocationWorkerIntegrationTest,WithdrawalReauthSettingsTest verify
```

결과: 53건(2 + 26 + 4 + 17 + 4), 실패·오류·건너뜀 0, package·Spotless 성공, 1분 38초. 서식 정리·테스트 뒤 테스트 코드 변경 없음. **필터 없는 전체 테스트는 실행하지 않았다.**

BE 시연 서버(`spring-boot:test-run` 대신 classpath로 직접 실행):

```powershell
.\mvnw.cmd -B dependency:build-classpath "-Dmdep.outputFile=target/browser-classpath.txt"
$deps = (Get-Content -Raw target/browser-classpath.txt).Trim()
$env:OAUTH_DEMO_PORT='27781'; $env:OAUTH_DEMO_CONTROL_PORT='27782'
$env:OAUTH_DEMO_FE_ORIGIN='http://localhost:27783'; $env:OAUTH_DEMO_REVOCATION='true'
java -cp "target/test-classes;target/classes;$deps" com.agrihungry.auth.acceptance.OAuthDemoServer
```

FE:

```powershell
$env:VITE_API_BASE_URL='/api/v1'; $env:VITE_USE_MOCK='false'; $env:VITE_OAUTH_PROVIDERS='google,naver'; $env:VITE_SOCIAL_WITHDRAWAL='true'
$env:AGRIHUNGRY_DEV_API_PROXY_TARGET='http://127.0.0.1:27781'
npm run dev -- --host 127.0.0.1 --port 27783 --strictPort
```

`OAuthDemoServerIntegrationTest`(위 53건에 포함, 2건):

1. 폐기 끔: A-7 → 가짜 인가 → A-8 `NEED_PROFILE` → A-9 201, 컨테이너 loopback·정리. 암호화·작업자 빈 없음, `GET /revocation` `enabled=false`, `POST /revocation/run` 503, `GET /revocation/run` 405, 폐기 요청 0.
2. 폐기 켬: 스케줄러가 가짜 작업자를 쥠, 간격 `PT24H` → 가입·재로그인 → A-5 → M-15 → 가짜 인가 → M-16 → M-17 → (outbox 0행, 폐기 요청 0) → M-6 204 → `WITHDRAWN`, `PENDING`·암호문 → 상태 조회·`GET` 실행은 요청 0 → 수동 실행이 `/revoke`에 M-16의 가짜 access token 정확히 1건 → `DONE`·암호문 지움 → 응답에 token 없음 → 다시 실행 `claimed=0`.

롤백·재시도·임대·재가입 등 작업자 자체의 경우는 기존 `ProviderRevocationWorkerIntegrationTest`·3단계 테스트가 맡는다.

## 4. 브라우저 확인 결과

| # | 항목 | 관찰 | 결과 |
| --- | --- | --- | --- |
| 1 | Google 검증 이메일 가입 → 재로그인 | 가입·재로그인 됨 | 통과 |
| 2 | 이메일 확인 경로(두 번째 Google 회원, 미검증 이메일) | A-13 202 → 틀린 코드 A-14 400 → 맞는 코드 204 → A-9 201 → 재로그인 | 통과 |
| 3 | 네이버(가짜) 가입·로그인 | A-13·A-14·A-9·재로그인 | 통과 |
| 4 | 소셜 탈퇴 취소 | `FAILED` 안내, 회원 `ACTIVE`, outbox 0행 | 통과 |
| 5 | 소셜 탈퇴 다른 계정(다른 subject) | `FAILED` 안내, 회원 `ACTIVE`, outbox 0행 | 통과 |
| 6 | 재인증 중 다른 탭 로그아웃·재로그인 | — | **다시 하지 않음.** 팀원 이전 관찰(SCRUM-28 §3.2) 참고만 |
| 7 | 탈퇴 뒤 같은 브라우저 두 번째 탭(첫 Google 탈퇴 전에 로그인해 둠) | M-6 뒤 홈에 머물고 계정 메뉴가 비로그인 상태, "다른 탭에서 회원 탈퇴를 완료해 이 탭도 로그아웃되었습니다." 브라우저 performance API resource로 M-6 응답 뒤 71.265초까지(기준은 M-6 23초 전부터, 총 94초) 이 탭의 새 API 요청 0 | 통과(같은 브라우저 탭만). 재발급·재연결 반복이 없음을 본 것이며 전송 종료 시점은 재지 않았다. **다른 브라우저 컨텍스트는 확인하지 않았다**(팀원의 4.6초 관찰은 별도 기록) |
| 8 | 폐기 켬 Google 일반 `SUCCESS` 탈퇴 | 방금 로그인 → M-17 200 → 명시적 최종 확인. 누르기 전 `ACTIVE`·outbox 0·폐기 요청 0. 누른 뒤 M-6 204, `WITHDRAWN`, `PENDING`·`hasCiphertext=true`·`attempts=0` | 통과 |
| 9 | 수동 실행 | `claimed=1`, `requestCount=1`, `paths=["/revoke"]`, 행 `DONE`·`hasCiphertext=false`·`attempts=1`. 다음 실행 `claimed=0`, 요청 1 그대로 | 통과 |
| 9a | `NEED_EMAIL_CODE` 대체 경로(두 번째 Google 회원) | `auth_time` 1시간 전 + 제공자 이메일 주장을 **다르게** → M-16 `NEED_EMAIL_CODE` → M-18 202, 메일은 가입 때 확인한 저장 주소로 감(제공자 주장 주소 아님) → 틀린 코드 M-17 400 → 맞는 코드 200 → 명시적 M-6 204 → `PENDING` → 수동 실행 `/revoke` → `DONE`. 누적 요청 2 | 통과 |
| 10 | 마지막 중복 실행, `GET /revocation/run` | `claimed=0`, 요청 3 그대로 / 405 | 통과 |
| 11 | 네이버(가짜) 탈퇴 후 실행 | M-15에 `auth_type=reauthenticate`, M-17 200, 최종 확인 전 `ACTIVE`·네이버 행 없음, M-6 204 → `NAVER` `PENDING` → 수동 실행 `DONE`·`hasCiphertext=false`·`attempts=1`. 누적 `paths=["/revoke","/revoke","/oauth2/revoke"]`, 요청 3 | 통과. 네이버 form 내용은 수동 진단이 경로만 내므로 읽지 않았다(정확한 form은 기존 작업자·재인증 테스트가 확인) |
| 11a | 최종 상태 | 회원 3명 모두 `WITHDRAWN`·연결 해제, outbox 3행 모두 `DONE`·`hasCiphertext=false`·`attempts=1` | 통과 |
| 12 | 폐기 끔 대조 | 위 53건 중 시연 서버 통합 테스트 2건의 자동 확인뿐 | **자동 테스트만.** 브라우저로 다시 하지 않았다 |
| 13 | 종료 | `POST /shutdown` 200 `{"stopping":true}`, JVM 종료 코드 0, 라벨 `com.agrihungry.oauth-demo.run` 컨테이너 0, 시작 전 모든 컨테이너의 ID·이름 쌍 그대로, 다른 컨테이너 정지 없음 | 통과 |

부가 관찰:

| 항목 | 관찰 | 한정 |
| --- | --- | --- |
| CORS | BE endpoint에 `Origin: http://localhost:27783` 수동 `OPTIONS` → 200, `Access-Control-Allow-Origin` 정확히 그 값, `Allow-Credentials: true` | HTTP 수동 preflight만. 브라우저는 프록시로 같은 origin을 썼다. 배포된 다른 origin 구성은 확인하지 않았다 |
| 브라우저 저장소·주소 | 첫 성공 시점에 주소에는 `status`만 남았다가 지워짐, localStorage 키는 로그인 순번 키만, sessionStorage는 라우터 스크롤만 | 그 시점의 관찰. 메모리·네트워크 전체 비밀 점검은 아니다 |

## 5. 기존 관찰과의 관계

- SCRUM-28 기록(`SCRUM-28-oauth-local-rehearsal.md`) §3.2·§3.3의 탈퇴·다른 탭 관찰은 팀원이 그 시점 하네스(폐기 작업자를 돌리지 않음)로 한 것이며 이 문서의 결과가 아니다. 그 기록은 고치지 않았다.
- 그 기록의 "폐기 캡처 켬 → outbox `PENDING`까지, 폐기 호출 안 함"은 당시 하네스의 사실이다. 이 문서의 가짜 폐기 실행은 그 뒤에 더한 선택 기능이다.
- §4의 6번(재인증 중 다른 탭 로그아웃·재로그인)과 다른 브라우저 컨텍스트의 스트림 종료(4.6초)는 팀원 기록에만 있다.
- `REAUTH_UNAVAILABLE` 503 대 Notion 400 차이는 이미 정리돼 지금은 지난 기록이다.

## 6. 한계

- 가짜 endpoint는 항상 200 빈 본문으로 답한다. 실제 제공자의 응답·오류 형식, 실제 token 수명, 네트워크 장애는 확인하지 않는다.
- 실제 Google·네이버(`max_age`·`auth_time`·`auth_type=reauthenticate`의 실제 동작), 운영 SMTP, HTTPS·`Secure` 쿠키, 배포된 다른 origin 구성(CORS·SameSite), 운영 활성화는 확인하지 않았다.
- 모바일은 Google 마지막 확인 화면 한 장만 봤다.
- §4의 6번은 다시 하지 않았고 12번은 자동 테스트만이다.
- 필터 없는 전체 테스트(`./mvnw verify`)와 이 브랜치의 CI는 실행하지 않았다. FE 테스트는 이번에 다시 돌리지 않았다.
