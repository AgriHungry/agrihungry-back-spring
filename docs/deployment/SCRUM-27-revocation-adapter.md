# 제공자 연결 폐기 1단계: 독립 어댑터 (SCRUM-27)

`SCRUM-27-social-withdrawal.md` §10.7의 1단계다. **탈퇴·작업자·저장소 어디에도 연결하지 않았다.** 새 빈·설정·환경 변수·마이그레이션이 없고 기동 동작과 운영 가드(M-6 포함)는 그대로다. 실제 Google·네이버 호출, 제공자 콘솔 변경은 하지 않았다.

> 후속 결과 (2026-12-23 기준): "어디에도 연결하지 않았다"는 1단계(PR #94, 2026-12-07) 시점의 기록이다. 2단계 작업자(PR #95)·3단계 탈퇴 연결(PR #97)·4단계 운영 가드(PR #104)가 2026-12-08에 병합돼 이 어댑터는 지금 `ProviderRevocationWorker`가 쓴다. 운영에서는 2026-12-17에 Google 소셜 가입자의 탈퇴가 끝까지 확인됐지만([SCRUM-27 소셜 탈퇴 문서의 후속 결과](SCRUM-27-social-withdrawal.md)), 실제 제공자 폐기 응답을 확인한 기록은 찾지 못했다.

## 1. 호출 API

| 클래스 (`com.agrihungry.auth.oauth`) | 생성 | 호출 |
| --- | --- | --- |
| `ProviderRevocationClient` | `new ProviderRevocationClient(OAuthProperties.Client naver)` — 기존 `app.oauth.naver` 자격 증명. Google은 자격 증명 불필요 | `ProviderRevocationOutcome revoke(SocialProvider, String accessToken)` |
| `ProviderTokenCipher` | `new ProviderTokenCipher(Map<Integer, byte[]> keys, int activeKeyVersion, byte[] jwtSecret)` | `String encrypt(provider, memberId, token)`, `String decrypt(provider, memberId, envelope)` |

**폐기 요청.** 주소는 클래스 안 고정값이며 env로 바꿀 수 없다. 테스트만 package-private 생성자로 loopback 주소·짧은 읽기 제한을 넣는다. 기존 `ProviderEndpoints`·`OAuthConfig.Endpoints` 생성자는 바꾸지 않았다.

- Google `POST https://oauth2.googleapis.com/revoke`, form `token`
- 네이버(OIDC) `POST https://nid.naver.com/oauth2/revoke`, form `client_id`·`client_secret`·`token`·`token_type_hint=access_token` (`/oauth2.0/` 아님)
- redirect 따라가지 않음, 연결 3초·읽기 5초. 자격 증명은 form 본문에만 싣는다(query·GET 없음). form은 직접 인코딩한 byte 배열로 넘겨 RestClient DEBUG 로그에 값이 찍히지 않게 한다.

| `ProviderRevocationOutcome` | 조건 |
| --- | --- |
| `REVOKED` | **HTTP 200만**, 본문이 비었거나(공백·탭·CR·LF만) `error` 키가 없는 올바른 JSON 객체(Google `{}` 등). 요청 수락이지 연결 해제 확인이 아니다 |
| `RETRYABLE` | 시간 초과·연결 실패·429·5xx(본문 무관) |
| `TERMINAL_UNCONFIRMED` | Google **400**이고 JSON 객체의 `error`가 문자열 `invalid_token`. 폐기 증거가 아니다 |
| `TERMINAL_CONFIG` | 그 밖의 모든 응답: 200이라도 `error` 키가 있음(값이 null·객체여도)·JSON 아님(HTML 등)·객체가 아닌 JSON·뒤에 남는 내용·4096바이트 초과, 200이 아닌 2xx(201·202·204), 3xx, 그 밖의 4xx(네이버 `invalid_client` 포함), 네이버 자격 증명 비어 있음(호출 안 함) |

본문은 최대 4096 + 1바이트만 읽어 상한 초과를 판별하고, 고정 분류(`BodyKind`: `EMPTY`·`OBJECT_WITHOUT_ERROR`·`INVALID_TOKEN`·`OTHER_ERROR`·`UNREADABLE`)로만 남긴다. 제공자 오류 문자열 원문은 보관하지 않는다. 로그는 제공자·HTTP 상태·분류만 남긴다. token·secret·응답 본문·원인 예외는 남기지 않는다. 빈 token·null 제공자는 호출 없이 `IllegalArgumentException`(값 없는 고정 문구).

**암호화.** AES-256-GCM, 호출마다 96비트 난수 nonce, 형식 `v<keyVersion>:<nonce>:<ciphertext+tag>`(패딩 없는 Base64url), AAD `provider-revocation|<PROVIDER>|<memberId>|<keyVersion>`. 생성자 요구 사항:

- `keys`: 버전 1~999999 → 정확히 32바이트. 비어 있으면 거부. 이전 버전은 복호화에만 쓴다(회전 스케줄러 없음).
- `activeKeyVersion`: `keys`에 있어야 한다.
- `jwtSecret`: `AuthProperties.Jwt#secretBytes()`를 넘긴다. 어떤 키와도 같은 바이트면 거부. JWT 동작은 바꾸지 않는다.
- 입력 배열은 복사해 쓰고 호출자 배열은 바꾸지 않는다. token은 1~4096자 보이는 ASCII, `memberId`는 양수.
- 복호화 실패는 `ProviderTokenCipherException`(`reason()` = `MALFORMED`·`KEY_UNAVAILABLE`·`AUTHENTICATION_FAILED`, 고정 메시지, 원인 없음). 후속 작업자는 모두 `TERMINAL(KEY_UNAVAILABLE)`로 다룬다.

## 2. 테스트 (로컬, loopback만)

- `ProviderRevocationClientTest`: Google·네이버 정확한 POST·form 본문·query/Authorization 없음, 200 빈·공백·`{}`·정확히 4096바이트 객체만 성공, 200 HTML·깨진 JSON·배열·`null`·뒤에 남는 내용·`error`(null·객체·배열·문자열)·4097바이트는 성공 아님, 201·202·204 성공 아님, 429·5xx·읽기 시간 초과·연결 거부 → 재시도, Google 400 `invalid_token`(문자열만) vs 그 밖의 4xx, 네이버 `invalid_client`(4xx·200 본문), 3xx redirect 대상 호출 0회, 네이버 자격 증명 없음 → 호출 0회, 고정 운영 주소, 로그·`toString`에 token·secret·client id·응답 본문 없음.
- `ProviderTokenCipherTest`: 왕복, nonce 매번 새 값, 다른 회원·제공자·버전 AAD 실패, 이전 키 복호화·키 없음, 다른 키, nonce·암호문 변조, 형식 오류, 키 길이·버전·활성 버전·JWT 같은 바이트 거부, 방어 복사, 입력 검증, 메시지·`toString` 비노출.

## 3. 남은 일

- 2단계(outbox·작업자, 키 설정 `app.oauth.revocation.*`·기본 꺼짐 빈 연결)는 `SCRUM-27-revocation-worker.md`. 3단계(token 캡처·탈퇴 트랜잭션 연결)·4단계(운영 스위치·`.env.example`)는 계획 문서 §10.7을 따른다.
- 실제 제공자 응답(Google 400 의미, 네이버 200·`invalid_client` 형식)은 실제 계정으로 확인하지 않았다.
