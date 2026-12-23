# 제공자 연결 폐기 3단계: token 캡처와 탈퇴 트랜잭션 연결 (SCRUM-27)

`SCRUM-27-social-withdrawal.md` §10.7의 3단계다. 1단계 부품은 `SCRUM-27-revocation-adapter.md`, 2단계 outbox·작업자는 `SCRUM-27-revocation-worker.md`. **기본 꺼짐이며 운영 가드(`WithdrawalReauthSettings`: `prod`에서 재인증 켜면 기동 거부)는 바꾸지 않았다(4단계).** 새 설정 키·환경 변수·마이그레이션은 없다. 실제 Google·네이버 호출, 제공자 콘솔·배포 설정 변경은 하지 않았다.

> 후속 결과 (2026-12-23 기준): 이 문서는 3단계(PR #97, 2026-12-08) 시점 기록이다. 4단계 운영 가드는 PR #104로 들어갔고([4단계 문서](SCRUM-27-revocation-rollout.md)), 운영에서는 2026-12-17에 Google 소셜 가입자의 탈퇴가 끝까지 확인됐다([소셜 탈퇴 문서의 후속 결과](SCRUM-27-social-withdrawal.md)). 운영 스위치의 실제 값과 제공자 폐기 응답은 확인하지 못했다.

## 1. 스위치 (새 키 없음)

`app.oauth.revocation.worker.enabled`(2단계 키) 하나로 켠다. 켜면 `ProviderRevocationWorkerConfig`가 키를 검증해 **`ProviderTokenCipher` 빈 하나**를 만들고, M-16 캡처(암호화)·작업자(복호화)가 같은 빈을 쓴다(키 설정 중복 없음). 캡처·기록 여부는 이 빈의 유무로 정한다.

| 상태 | M-16 | Redis pending·proof | M-6 탈퇴 트랜잭션 |
| --- | --- | --- | --- |
| 꺼짐(기본) | token을 버린다(이전과 같음) | token 필드 없음 | outbox를 부르지 않고 연결 목록도 읽지 않는다. 증명에 암호문이 있어도(흐름 중간에 끈 경우) 무시 |
| 켜짐 | 연결 일치 확인 뒤에만 암호화해 보관 | `tokenCipher`·`tokenReceivedAt` | 활성 연결마다 outbox 한 행(§3) |

## 2. 캡처와 전달

1. `GoogleProviderClient`·`NaverProviderClient`의 `reauthenticate`가 이번 코드 교환의 access token을 `ProviderReauthentication.accessToken`에 싣는다(로그인 `authenticate`는 그대로). `toString`은 token 유무만 보인다.
2. `WithdrawalReauthService.verified`가 세션·회원·`auth_version`·`countActiveSocialLink == 1`을 **모두 통과한 뒤에만** `cipher.encrypt(provider, memberId, token)`. 다른 계정·세션 종료·실패 경로에서는 token을 버린다. token이 없거나 암호화할 수 없는 값이면 token 없이 기록을 만든다(경고 로그, 값 없음).
3. `tokenReceivedAt`은 **코드 교환을 시작하기 직전 서버 시각**(epoch ms)이다. 실제 수령보다 늦지 않으므로 보관 상한(수령 + 50분)을 늘리지 않는다.
4. `WithdrawalReauthStore`의 Lua: `ISSUE_PENDING`은 두 값이 있을 때만 필드를 만든다. `ISSUE_PROOF`는 확인 기록을 지우는 같은 스크립트에서 두 필드가 **모두** 있을 때만 그대로 증명으로 옮긴다(M-18 코드 발급·실패 횟수 갱신은 이 필드를 건드리지 않는다). `CONSUME_PROOF`는 `{provider, subject, tokenCipher, tokenReceivedAt}`을 돌려주며 없는 필드는 빈 문자열(Lua 표의 nil 잘림 방지). 기존 결과의 앞 두 칸·`ISSUE_PROOF`의 결과 코드·TTL(10분/5분)은 바뀌지 않았다.
5. 증명 소비 결과를 `ProvenIdentity.custody`(`ProviderTokenCustody`: 암호문 + 수령 시각, `toString` 비노출)로 읽는다. 필드가 없으면(꺼짐·이전 기록) `null`, 봉투 형식(`ProviderTokenCipher.isEnvelope`)·시각이 틀리면 `null`로 보고 경고만 남긴다(탈퇴는 막지 않고 그 연결은 `NEEDS_REAUTH`).
6. `WithdrawalService.withdrawWithReauthToken` → `MemberWithdrawalService.withdraw(memberId, authVersion, provider, subject, custody)`. 원문 token이 메모리에 있는 구간은 1~2의 제공자 어댑터 → `WithdrawalReauthService`(M-16 한 요청 안, 암호화 전)뿐이다. Redis(pending·proof), DB(outbox), M-6 경로(`WithdrawalService`·`MemberWithdrawalService`)에는 암호문·수령 시각만 지나가고 원문은 없다. 원문은 커밋 뒤 작업자가 복호화해 제공자 요청을 보낼 때만 다시 메모리에 생긴다.

**호환.** 필드가 없는 이전 pending·proof는 그대로 통과한다(token 없음). 새 코드가 만든 기록을 이전 코드가 읽으면 추가 필드를 무시한다. 기존 `issuePending(4개 인자)`, `ProvenIdentity(provider, subject)`, `MemberWithdrawalService.withdraw(...)` 세 오버로드, `ProviderReauthentication(identity, authTime)`는 유지했다.

## 3. M-6 탈퇴 트랜잭션 (`MemberWithdrawalService.withdrawOnce`)

회원 행 `FOR UPDATE` → `auth_version` → 증명 연결 재확인(`countActiveSocialLink`) 다음, **연결을 해제하기 전에** 같은 잠금 안에서 `findActiveSocialLinks`(새 매퍼 문장)로 지금 활성인 연결을 읽고 연결마다 한 행을 넣는다.

| 연결 | 기록 |
| --- | --- |
| 증명과 같은 제공자 + 식별자 정확히 같음(`String.equals`, 잠금 안 바이트 비교를 통과한 값) + 암호문 있음 | `recordPending(…, ciphertext, tokenReceivedAt)` |
| 그 연결이지만 암호문 없음(켠 뒤 이전 증명) | `recordNeedsReauth` |
| 다른 제공자 연결, 비밀번호 M-6의 모든 소셜 연결 | `recordNeedsReauth`(암호문·수령 시각 없음, 작업자가 부르지 않는 진단 행) |

- 같은 트랜잭션이므로 탈퇴와 함께 커밋되거나 함께 사라진다. 교착 재시도는 앞 시도가 롤백된 뒤 처음부터 다시 기록하고, 수령 시각은 M-16 값 그대로라 재시도·늦은 M-6이 50분을 다시 세지 않는다.
- **불일치:** 증명 제공자 행이 `SUBJECT_MISMATCH`(같은 회원·제공자에 다른 식별자의 기존 행)면 `REAUTH_TOKEN_INVALID`(기존 오류 코드, 400)로 전체 롤백한다. 기존 행은 그대로다. 맞는 연결이 없으면(잠금 안 재확인과 같은 판단) 역시 `REAUTH_TOKEN_INVALID`. 다른 제공자의 진단 행 불일치는 기존 행을 두고 진행한다(outbox 경고 로그). `ALREADY_RECORDED`는 기존 행을 바꾸지 않고 진행한다.
- 제공자 호출은 커밋 뒤 작업자만 한다(트랜잭션 안 HTTP 없음). M-6 204는 탈퇴 커밋 + 폐기 대기 행 영속이며 폐기 완료가 아니다(§10.4). `NEEDS_REAUTH`는 원격 폐기를 하지 않은 집계 행이다.

## 4. 테스트

**실행 기록 (2026-12-08, Codex 독립 검토):** 아래 명령이 **87개 테스트 통과(failures 0, errors 0, skips 0)**, 패키징과 Spotless 확인도 통과했다.

```powershell
.\mvnw.cmd -B -Dtest=WithdrawalReauthIntegrationTest,WithdrawalReauthStoreFailureTest,ProviderRevocationWorkerConfigTest,MemberWithdrawalIntegrationTest,SocialWithdrawalStreamIntegrationTest,ProviderRevocationWorkerIntegrationTest,MemberMapperXmlTest,OAuthCallbackIntegrationTest verify
```

증거 범위: 실제 MySQL 8.4·Redis 7.4(Testcontainers), loopback 가짜 OIDC·폐기 제공자, 메모리 메일 대역. 실제 Google·네이버, 운영 환경·설정에는 접속하지 않았다. 전체 `./mvnw -B verify`는 이 기록에 포함되지 않는다.

**이전과 현재:** 3단계 전에는 M-16이 access token을 버렸고, M-6은 outbox를 쓰지 않았다(2단계 작업자는 넣는 경로 없이 존재). 현재는 `app.oauth.revocation.worker.enabled=true`일 때만 §2·§3대로 캡처·기록하고, 기본 꺼짐에서는 이전 동작과 같다. 소셜 재인증의 prod 활성화는 기존 가드(`WithdrawalReauthSettings`)로 차단되어 있다. 폐기 작업자·outbox 기록(비밀번호 탈퇴의 `NEEDS_REAUTH` 진단 행 포함)은 그 가드와 별개인 opt-in이다.

```bash
./mvnw -B test -Dtest='WithdrawalReauthIntegrationTest,WithdrawalReauthStoreFailureTest,ProviderRevocationWorkerConfigTest,MemberWithdrawalIntegrationTest,SocialWithdrawalStreamIntegrationTest,ProviderRevocationWorkerIntegrationTest,MemberMapperXmlTest'
./mvnw -B verify
```

`WithdrawalReauthIntegrationTest` 컨텍스트는 이번부터 폐기 캡처를 **켠다**(테스트 전용 키). 그래서 기존 재인증 테스트 전체가 켠 상태에서도 그대로인지 함께 확인한다. 앱의 작업자·스케줄러 빈은 만들어지지만 `app.oauth.revocation.worker.interval=PT24H`(첫 실행 = 간격)라 테스트 중 돌지 않는다. 스케줄러를 끄는 새 설정 키는 만들지 않았다. 폐기 호출은 테스트가 **같은 `ProviderTokenCipher` 빈**과 loopback `FakeRevocationServer` 클라이언트로 만든 작업자로만 확인한다. 꺼진 기본값은 기본 설정 컨텍스트(`MemberWithdrawalIntegrationTest`, `SocialWithdrawalStreamIntegrationTest`)에서 확인한다.

| 테스트 | 확인하는 것 |
| --- | --- |
| `WithdrawalReauthIntegrationTest.googleCaptureCarriesEncryptedTokenToPendingRow` | Google M-15→M-16→M-17→M-6: pending·proof의 같은 봉투·수령 시각, TTL 상한, 복호화 = 원문, M-17·M-6을 4분 늦춰도 `token_issued_at` = M-16 시각, PENDING 행(키 버전 1), 응답 시점 호출 0, 원문이 Redis 값·키·DB·로그·전달 객체 `toString`에 없음 |
| `…googleRevocationRunsOnlyAfterCommit` | M-6 트랜잭션 마지막 문장 직후 다른 스레드의 작업자가 가져간 행 0·호출 0, 커밋 뒤 loopback 작업자가 원문으로 `POST /revoke` 정확히 1회 → `DONE`·암호문·키 버전 삭제, 재실행 호출 0 |
| `…withdrawalFailureAfterOutboxWriteLeavesNoJob` | 실제 `MemberWithdrawalService`에서 outbox 기록 뒤(트랜잭션 안에서 행 1 확인) 실패 → 503, 행 0, 회원 `ACTIVE`·연결 유지·세션 정리 기록 0, 작업자 호출 0 |
| `…deadlockRetryRecordsSingleJobWithCapturedIssuedAt` | 첫 시도 outbox 기록 뒤 교착(1213) → 재시도 커밋, 행 1개, 같은 암호문, 수령 시각 = M-16 |
| `…emailFallbackKeepsCapturedTokenThroughVerify` | Google `NEED_EMAIL_CODE` → M-18 발급·틀린 코드 뒤에도 pending 필드 유지 → M-17 코드 → proof → PENDING, 복호화 = 원문 |
| `…naverCaptureRevokesWithClientCredentials` | 네이버 프로필 조회에 쓴 그 token을 보관 → PENDING → loopback `POST /oauth2/revoke`(client_id·client_secret·token·`token_type_hint=access_token`) → `DONE` |
| `…otherLinksAndPasswordWithdrawalRecordNeedsReauth` | Google+네이버 회원의 Google 재인증 탈퇴: Google PENDING·네이버 NEEDS_REAUTH. 비밀번호 탈퇴 + Google 연결: NEEDS_REAUTH. 작업자는 PENDING 1건만 호출 |
| `…legacyRecordsWithoutTokenFieldsWithdrawAsNeedsReauth` | token 필드를 지운 pending(→ proof에도 없음, 되살아나지 않음)과 proof가 그대로 204, 그 연결은 NEEDS_REAUTH, 호출 0 |
| `…mismatchFailsClosedWithoutStoringOtherToken` | 남의 연결 콜백 FAILED·확인 기록 없음, 다른 식별자 기존 행 → 400 `REAUTH_TOKEN_INVALID`·전체 롤백·기존 행 그대로, 증명 뒤 해제된 연결 → 400·행 0, 로그에 두 원문 없음 |
| 같은 클래스의 기존 테스트 | 켠 상태에서 기존 M-15~M-18·M-6 계약 그대로(스텁은 새 오버로드로 옮김) |
| `WithdrawalReauthStoreFailureTest.consumeProofReadsOptionalTokenFields` | 증명 결과 2칸(이전)·빈 필드 → token 없음, 올바른 봉투·시각만 보관, 한쪽 없음·0·음수·숫자 아님·봉투 아님·버전 0 → token 없음, `toString` 비노출 |
| `ProviderRevocationWorkerConfigTest` | 켜면 `ProviderTokenCipher` 빈 1개(활성 버전, `toString`에 키 없음), 꺼지면 없음 |
| `MemberWithdrawalIntegrationTest.withdrawsAndKeepsAuthoredContent` | 기본 꺼짐: 소셜 연결이 있는 탈퇴에서 outbox 행 0, 연결 목록 조회 0 |
| `SocialWithdrawalStreamIntegrationTest.socialWithdrawalClosesEverySessionStream` | 기본 꺼짐 + 실제 HTTP Google 재인증: pending·proof에 token 필드 없음, 암호화 빈 없음, outbox 행 0 |

## 5. 남은 일

- **4단계:** 운영 활성화 — 운영 스위치(`WithdrawalReauthSettings` 허용 조건), env 목록·`.env.example`, 운영 활성화 절차 문서.
- `NEEDS_REAUTH` 행의 token 재획득, 재가입 경합 대안 B(§10.5)는 후속.
- 미검증: 실제 제공자 응답·폐기 효과, 다중 인스턴스, M-6·작업자 동시 부하.
