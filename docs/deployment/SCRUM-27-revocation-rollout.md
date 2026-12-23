# SCRUM-27 4단계: 소셜 탈퇴 재인증의 운영 opt-in 가드 (2026-12-08)

`SCRUM-27-social-withdrawal.md` §10.7의 4단계다. 1단계 `SCRUM-27-revocation-adapter.md`, 2단계 `SCRUM-27-revocation-worker.md`, 3단계 `SCRUM-27-revocation-withdrawal.md`. 결정 근거는 Notion 15 기록(기본 꺼짐, prod 재인증은 실제 폐기 작업자·검증된 공유 암호화·제공자·https 주소를 갖출 때만).

**이 단계가 한 것:** prod에서 `app.oauth.withdrawal-reauth.enabled=true`를 받아들이는 **기동 조건**과 env 예시·문서. **하지 않은 것:** 운영에서 켜기, 실제 Google·네이버 호출, 제공자 콘솔 등록, 운영 SMTP 확인, 배포, 운영 env 파일 변경. API·오류 코드·M-6 원자성·outbox·마이그레이션·재가입(D01)은 바꾸지 않았다.

> **기동 성공 ≠ 운영 검증.** 가드는 설정이 틀린 채로 뜨는 것만 막는다. 실제 제공자 응답(§10.8), 콘솔 등록, FE 화면, 메일 발송은 §3 점검표로 따로 확인해야 한다. `NEEDS_REAUTH`·`TERMINAL(UNCONFIRMED·EXPIRED_UNCONFIRMED)`는 폐기 완료가 아니다. 즉시 재가입(D01)과 남는 지연 폐기 경합(§10.5 A)은 그대로이며 해소되지 않았다.

> 후속 결과 (2026-12-23 기준): 이 문서와 §3 점검표는 2026-12-08 기록이며 점검표 상태는 갱신하지 않았다. 이후 운영 BE에서 소셜 로그인이 2026-12-10에 켜졌고([Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글), SCRUM-27은 2026-12-10에 완료됐으며, 2026-12-17 운영 QA에서 Google 소셜 가입자의 본인 확인 → 이메일 코드 → 탈퇴 완료가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 3-7, [소셜 탈퇴 문서의 후속 결과](SCRUM-27-social-withdrawal.md)). 점검표 항목별 결과(실제 제공자 응답, 콘솔 등록, 로그 확인)는 기록을 찾지 못했다.

## 1. 기동 조건 (`WithdrawalReauthSettings`)

| 활성 프로필 | 재인증 꺼짐(기본) | 재인증 켬 |
| --- | --- | --- |
| 아무거나 | 기동. 키·프로필·작업자를 보지 않는다(이전과 같음) | — |
| `local`·`test`만 (하나 이상) | — | 켠 제공자 ≥1, FE 주소 규칙(https, 로컬은 loopback http). 작업자·키 없이도 기동(이전과 같음) |
| `prod` 포함 (`prod,local`·`prod,test`도 같음) | — | 위 조건 + **아래 운영 조건 전부** |
| 없음(빈 값)·그 밖의 프로필 포함(`staging`, `prod,staging` 등) | — | 기동 거부 |

운영 조건(prod 포함 시):

1. **폐기 작업자가 실제로 켜져 있다.** 스위치 값이 아니라 `ProviderRevocationWorkerConfig`가 만든 빈으로 판단한다(`OAuthConfig`의 `ObjectProvider`): 검증된 키 묶음의 유일한 `ProviderTokenCipher`와 `ProviderRevocationWorkerScheduler`가 모두 있어야 한다. 키 검증은 기존 그대로(`ProviderRevocationProperties`·`ProviderTokenCipher`: Base64 32바이트, JWT 키와 다른 바이트, 활성 버전이 키 묶음에 있음, 작업자 값 범위)이며 새 검증을 더하지 않았다. M-16 캡처·M-6 기록·작업자는 같은 암호화 빈 하나를 쓴다.
2. **https 주소, loopback 금지:** `app.oauth.fe-callback-url`(로그인 FE 콜백), `app.oauth.callback-base-url`(로그인·재인증 redirect URI 접두어), `app.oauth.withdrawal-reauth.fe-callback-url`(탈퇴 FE 콜백). `localhost`·`*.localhost`·`127.*`·`[::1]`·`0.0.0.0`은 https여도 거부한다. 일반 OAuth 설정이 허용하는 loopback http는 prod 재인증에서 받지 않는다.
3. 켠 제공자 ≥1(기존 규칙).

오류 메시지에는 설정 이름과 고정 문구만 있고 키·비밀·주소 값은 없다.

## 2. 환경 변수 (예시는 `.env.example`, `deploy/prod.env.example`)

| env | 설정 키 | 기본 | 비고 |
| --- | --- | --- | --- |
| `OAUTH_WITHDRAWAL_REAUTH_ENABLED` | `app.oauth.withdrawal-reauth.enabled` | `false` | `application.yml` 자리표시자 |
| `OAUTH_WITHDRAWAL_REAUTH_FE_CALLBACK_URL` | `app.oauth.withdrawal-reauth.fe-callback-url` | 빈 값 | FE 탈퇴 재인증 콜백(예: `https://<FE>/auth/oauth/reauth`). 로그인 콜백과 별도 |
| `OAUTH_REVOCATION_WORKER_ENABLED` | `app.oauth.revocation.worker.enabled` | `false` | 작업자·캡처·outbox 기록의 단일 스위치 |
| `APP_OAUTH_REVOCATION_ACTIVEKEYVERSION` | `app.oauth.revocation.active-key-version` | 없음 | relaxed binding(자리표시자 없음) |
| `APP_OAUTH_REVOCATION_KEYS_<버전>` | `app.oauth.revocation.keys.<버전>` | 없음 | 비밀 값. 버전은 1~999999 숫자 |

- `deploy/compose.prod.yaml`의 app 서비스는 `env_file: ./prod.env` 전체를 컨테이너 환경으로 넣는다. 위 이름을 `prod.env`에 적으면 앱에 그대로 들어간다(compose 변경 없음). `compose.https.yaml`의 `environment`는 네트워크 값만 덮어쓴다.
- 키 생성(버전마다 새로, 호스트에서 직접): `openssl rand -base64 32`. `JWT_SECRET`과 다른 값이어야 하며 같으면 기동 거부. 생성한 값은 대화·Jira·Notion·커밋에 붙이지 않는다.
- 회전 순서(이전 버전 N → 새 버전 M):
  1. 모든 인스턴스에 키 M을 **추가**(N 유지)하고 `ACTIVEKEYVERSION=M`으로 바꿔 배포한다. 이전 설정으로 떠 있는 인스턴스·진행 중인 M-16 요청이 없어질 때까지 기다린다(모든 인스턴스가 M으로 암호화하는 시점 = N의 마지막 발급 시점).
  2. **Redis 보관분이 끝날 때까지 기다린다.** N으로 암호화한 봉투는 확인 기록(`pending`, 10분)과 증명(`proof`, 5분)에 남아 있다가 회전 **뒤에** M-17·M-6에서 소비되어 새 DB 행(`key_version=N`)을 만들 수 있다(`WithdrawalReauthStore`). 그래서 DB가 0행이어도 N은 아직 쓰일 수 있다. N의 마지막 발급(또는 마지막 진행 중 요청 종료)부터 **최소 15분 + 시계·배포 여유**를 둔다. Redis 내용·token을 조회하거나 로그로 남기지 않는다.
  3. 그 뒤 `SELECT key_version, COUNT(*) FROM provider_revocation_outbox WHERE token_ciphertext IS NOT NULL GROUP BY key_version;`에 N이 없음을 확인한다. N 행은 token 수령 + 50분이 지난 뒤 실행에서 정리 대상이 되며, 실제 삭제 시점은 bounded `SKIP LOCKED` 처리·실행 주기·잠금/적체에 따라 달라진다(마감 시각 아님). 작업자가 멈췄으면 남는다.
  4. 2·3을 모두 만족하고 N으로 암호화하는 인스턴스가 없을 때만 N을 제거한다. 이른 제거는 남은 기록·행을 `TERMINAL(KEY_UNAVAILABLE)`로 만든다(폐기 못 함).

## 3. 켜기 전 점검표 (모두 미완료, 운영 승인 아님)

- [ ] 제공자 콘솔에 로그인 콜백과 **별도로** 재인증 redirect URI 등록: Google `<callback-base-url>/api/v1/auth/oauth2/google/reauth/callback`, 네이버 `<callback-base-url>/api/v1/auth/oauth2/naver/reauth/callback`(글자 그대로 일치).
- [ ] FE 운영 경로 확정: 로그인 콜백, 탈퇴 재인증 콜백 `/auth/oauth/reauth`. FE 제품 화면은 [agrihungry-front PR #89](https://github.com/AgriHungry/agrihungry-front/pull/89), BE 쪽 브라우저 탈퇴·가짜 폐기 확인은 [agrihungry-back-spring PR #102](https://github.com/AgriHungry/agrihungry-back-spring/pull/102)이며 둘 다 로컬 검증뿐이다(운영 FE·실제 제공자 미확인).
- [ ] 재인증 판단은 [Jira SCRUM-24](https://rhrudals312.atlassian.net/browse/SCRUM-24) 최신 결정(2026-12-04)을 기준으로 한다:
  - **Google:** 지금은 `auth_time`이 오지 않는 것을 전제로, 현재 승인된 경로는 `NEED_EMAIL_CODE` → 검증된 회원 주소(`email_verified_at`이 있거나, 가입 때 제공자가 검증해 준 주소가 `member.email`과 같음, 2026-12-17 결정)로 메일 확인(M-18)이다. 이 단계에서 Google 앱 게시·인증 신청이나 `auth_time` 활성화는 **필요 없다**. 유효한 `auth_time`이 오면 쓰는 기존 빠른 경로 코드는 그대로다(바꾸지 않음).
  - **네이버:** `auth_type=reauthenticate` + state + 같은 식별자 일치.
  - **보낼 수 있는 검증 주소가 없는 회원**(`email_verified_at`이 없고 가입 때 제공자가 검증한 주소도 `member.email`과 같지 않음): 탈퇴를 미루고 기존 문의 주소 `agrimate.admin@gmail.com`로 안내한다.
- [ ] 실제 계정으로 위 경로(Google 메일 대체, 네이버 재인증)와 폐기 응답(Google 200·400, 네이버 200·`invalid_client`) 확인(§10.8). 실행 환경 확보는 기존 Notion 요청 [430790e5-6418-815e-b61b-dec27d275df6](https://www.notion.so/430790e56418815eb61bdec27d275df6)이 SCRUM-24·52 환경 가용성만 추적한다.
- [ ] 운영 SMTP(`PASSWORD_RESET_MAIL_*`)와 M-18 메일 대체 확인(Google의 현재 경로이므로 필수). 꺼져 있으면 M-18은 503.
- [ ] 키 생성·주입 담당과 회전 절차 합의. `prod.env` 권한 600.
- [ ] 첫 배포에서 작업자만 켜 기동·로그(`provider revocation worker run`)를 확인한 뒤 재인증을 켠다.
- [ ] 운영 지표: `NEEDS_REAUTH`·`TERMINAL`·`HELD_REJOINED` 건수 확인 쿼리와 담당. 이 상태들은 폐기 완료로 집계하지 않는다.
- [ ] D01 즉시 재가입의 남는 경합(§10.5 A)을 수용한다는 팀 확인.

## 4. 되돌리기

1. `OAUTH_WITHDRAWAL_REAUTH_ENABLED=false`로 바꾸고 재시작 → M-15·M-18 503 `REAUTH_UNAVAILABLE`, M-6 `reauthToken` 400 `REAUTH_TOKEN_INVALID`(발급된 증명도 쓸 수 없다). 비밀번호 탈퇴는 그대로.
2. 작업자는 **켠 채로** 둔다. 남은 `PENDING`·`IN_FLIGHT`·`HELD_REJOINED` 행의 암호문은 token 수령 + 50분이 지난 뒤 실행에서 정리 대상이 되며, 실제 삭제 시점은 bounded `SKIP LOCKED` 처리·실행 주기·잠금/적체에 따라 달라진다. 보장된 보관 기한이 아니다. §2 쿼리로 암호문 0을 확인한다. Redis에 남은 확인 기록·증명은 TTL(최대 15분)로 사라진다.
3. 제공자 호출을 즉시 멈춰야 하면 `OAUTH_REVOCATION_WORKER_ENABLED=false`(재인증이 켜진 prod에서는 기동 거부되므로 1과 함께). **꺼진 동안에는 아무도 암호문을 지우지 않는다**(DB 행은 50분이 지나도 남는다). 작업자를 다시 켜면 첫 실행부터 상한이 지난 행을 `TERMINAL(EXPIRED_UNCONFIRMED)`로 바꾸며 지운다.
4. Redis나 DB에 그 버전의 암호문이 남아 있을 수 있는 동안에는 키를 지우지 않는다(§2 회전 2·3단계와 같은 확인).

## 5. 검증

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthProductionGuardTest` | `ApplicationContextRunner`로 `OAuthConfig`·`ProviderRevocationWorkerConfig`를 실제 기동한다. 진짜 시스템 환경 대신 합성 `systemEnvironment` + `application.yml` 공통 문서로 env 이름(`OAUTH_*` 자리표시자, `APP_OAUTH_REVOCATION_*` relaxed binding)을 그대로 쓴다. 예시 두 파일의 기본값은 prod에서 키 없이 기동·빈 없음; `.env.example` 이름에 값을 채운 prod 허용 조합(이전 키 버전 복호화, 작업자·스케줄러·캡처가 같은 암호화 빈); 네이버만 켠 prod 허용(네이버 재인증 클라이언트·redirect URI만 있음); local·test는 작업자 없이 기동; 작업자 꺼짐·스위치만 true(설정 빈 없음)·암호화 빈만 있음 거부; 키 없음·형식·길이·JWT 같음·활성 버전 없음/불일치 거부(값 비노출); `prod,local`·`test,prod` 우회 불가; 빈·모르는 프로필 거부; loopback·http 주소 거부; 제공자 없음 거부. DB 매퍼·트랜잭션은 가짜, 제공자 HTTP 없음 |
| `WithdrawalReauthSettingsTest` | 프로필 규칙 단위 확인(꺼짐·local·test에서는 작업자 준비를 묻지 않음) |
| `ProviderRevocationWorkerConfigTest` (기존) | 키·작업자 값 검증 |

**실행 결과 (2026-12-08, 로컬 JDK 25, Maven Wrapper):**

- 집중 테스트: `.\mvnw.cmd -Dtest=WithdrawalReauthSettingsTest,ProviderRevocationWorkerConfigTest,WithdrawalReauthProductionGuardTest,WithdrawalReauthIntegrationTest,ProviderRevocationWorkerIntegrationTest verify` → 61개 통과, 실패·오류·건너뜀 0 (`WithdrawalReauthSettingsTest` 4, `ProviderRevocationWorkerConfigTest` 4, `WithdrawalReauthProductionGuardTest` 10, `WithdrawalReauthIntegrationTest` 26, `ProviderRevocationWorkerIntegrationTest` 17). 이 실행의 테스트 단계는 통과했지만 Spotless 검사가 두 파일에서 실패했다.
- 서식: `.\mvnw.cmd spotless:apply` → `WithdrawalReauthSettings.java`·`WithdrawalReauthProductionGuardTest.java`의 서식·줄바꿈만 바뀌었다(의미 diff 동일).
- 서식 뒤 빌드: `.\mvnw.cmd -B -DskipTests verify` → BUILD SUCCESS(JAR repackage, Spotless 449개 파일 clean). 서식만 바뀌었으므로 테스트는 다시 돌리지 않았다. 즉 61개 테스트 통과와 서식 뒤 빌드·Spotless 통과는 **별도 실행**이다.

**실행하지 않은 것:** 실제 제공자·콘솔·SMTP·운영 환경, 다중 인스턴스, 전체 테스트.
