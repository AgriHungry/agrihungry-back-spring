# 제공자 연결 폐기 2단계: outbox와 작업자 (SCRUM-27)

`SCRUM-27-social-withdrawal.md` §10.7의 2단계다. 설계·상태 분류는 그 문서 §10.2·§10.3을 따르고 여기서는 구현과 차이만 적는다. 1단계 부품은 `SCRUM-27-revocation-adapter.md`.

2단계 시점에는 아무도 outbox에 행을 넣지 않았다. **3단계(`SCRUM-27-revocation-withdrawal.md`)부터 같은 스위치를 켜면 M-6 탈퇴 트랜잭션이 행을 넣는다.** `WithdrawalReauthSettings`(운영 가드)는 바꾸지 않았다. 작업자는 기본 꺼짐이다. 실제 Google·네이버 호출, 제공자 콘솔 변경은 하지 않았다.

> 후속 결과 (2026-12-23 기준): 이 문서는 2단계(PR #95, 2026-12-08) 시점 기록이다. 3단계(PR #97)부터 탈퇴 트랜잭션이 outbox 행을 넣고, 4단계(PR #104)에서 운영 기동 가드가 들어갔다. SCRUM-27 BE 작업은 2026-12-10에 완료됐고 운영에서 2026-12-17 Google 소셜 탈퇴가 확인됐다([소셜 탈퇴 문서의 후속 결과](SCRUM-27-social-withdrawal.md)). 운영 작업자의 실제 제공자 폐기 결과는 확인하지 못했다.

## 1. 구성

| 파일 | 역할 |
| --- | --- |
| `db/migration/V202612081000__create_provider_revocation_outbox.sql` | 테이블 `provider_revocation_outbox`. `UNIQUE(member_id, provider)`, 상태·암호문·임대 조합 CHECK |
| `auth/mapper/ProviderRevocationOutboxMapper` + `mapper/auth/ProviderRevocationOutboxMapper.xml` | 기록·정리·가져가기·결과 기록·재가입 확인 SQL |
| `auth/oauth/ProviderRevocationOutbox` | 기록(`recordPending`·`recordNeedsReauth`). `MANDATORY`라 호출자(3단계: 탈퇴) 트랜잭션 안에서만. 항상 있는 빈이며 키·외부 호출 불필요 |
| `auth/oauth/ProviderRevocationWorker` | 정리 → 가져가기 → 복호화·재가입 확인·호출(트랜잭션 밖) → 결과 기록. 생성자로 `ProviderRevocationClient`·`ProviderTokenCipher`를 받는다(테스트는 loopback 클라이언트) |
| `auth/oauth/ProviderRevocationWorkerConfig`·`…Scheduler`·`ProviderRevocationProperties` | 켰을 때만 설정을 읽고 빈을 만든다 |

**계획(§10.2 초안)과 다른 점**

- 색인: `INDEX(next_attempt_at)` 대신 `(status, next_attempt_at)`·`(status, lease_until)`, 보관 상한 정리용 `(token_issued_at)`를 두었다. `updated_at` 열을 더했다.
- 정리(보관 상한·시도 상한)는 조건 UPDATE로 훑지 않고, 같은 짧은 트랜잭션에서 대상 id를 `FOR UPDATE SKIP LOCKED`로 종류별 최대 100개(`SWEEP_LIMIT`) 잠근 뒤 그 id만 갱신한다. 다른 작업자가 잡은 행 때문에 실행 전체가 멈추지 않는다. 건너뛴 행·남은 적체는 다음 실행에서 지우며, 그 사이 호출은 가져가기·보내기 직전 확인의 보관 상한 조건이 막는다.
- 기록의 결과 비교는 잠금 읽기(`FOR UPDATE`)라 호출자 스냅샷 뒤에 커밋된 기존 행도 본다. 미래의 `tokenIssuedAt`(지금보다 늦음)은 거부한다(보관 상한이 밀려 암호문이 오래 남지 않게).
- `processDue`는 트랜잭션 밖에서만 돈다. 실제 트랜잭션 안에서 부르면 정리·가져가기 전에 `IllegalStateException`(짧은 트랜잭션이 호출자 트랜잭션에 합류해 HTTP 동안 DB 트랜잭션을 쥐는 것을 막는다). 스케줄러 호출은 트랜잭션이 없다.
- 보내기 직전 확인: 복호화·재가입 확인 뒤 짧은 읽기로 같은 `claim_token`·`IN_FLIGHT`·`lease_until > now`·`token_issued_at + 50분 > now`를 다시 보고, 아니면 보내지 않는다(행은 그대로, 회수·정리가 처리). **남는 경합:** 이 확인과 HTTP 요청 사이(또는 요청 중)에 임대가 끝나 회수되면 같은 token이 한 번 더 갈 수 있다. 제공자 네트워크는 트랜잭션 밖이라 막을 수 없으며(최소 1회 전달), 결과 기록은 소유 토큰 조건이라 상태는 한 번만 바뀐다.
- `key_version`은 암호문과 함께 지운다(회전 시 "남은 행 0" 확인 = `WHERE key_version = ?`).
- 재시도 상한을 시도 횟수로도 묶었다: 최대 6번 가져감(백오프 1·2·4·8·16분 합 31분 < 50분). 6번째도 `RETRYABLE`이거나, 임대가 끝난 채 6번에 이른 행은 `TERMINAL(RETRIES_EXHAUSTED)`. 폐기 증거가 아니다.
- 한 실행에서 `RETRYABLE`이나 DB 오류가 나면 그 실행을 멈춘다(장애 중 행마다 8초씩 기다리지 않는다). 남은 행은 다음 실행에서.
- `HELD_REJOINED`는 다시 가져가지 않는다(수동 검토). 암호문은 50분 상한에서 지운다.
- 기록이 이미 있으면 기존 행을 바꾸지 않는다: 같은 값 `RECORDED`, 같은 subject의 다른 암호문·종류 `ALREADY_RECORDED`, 다른 subject `SUBJECT_MISMATCH`(경고 로그, id·제공자만). 어떻게 처리할지는 3단계 호출자가 정한다.

## 2. 설정 (기본 꺼짐)

| 키 | 기본 | 설명 |
| --- | --- | --- |
| `app.oauth.revocation.worker.enabled` (`OAUTH_REVOCATION_WORKER_ENABLED`) | `false` | 꺼져 있으면 키를 읽지 않고 작업자·클라이언트·암호화 빈이 없다(제공자 호출 0) |
| `app.oauth.revocation.worker.interval` | `PT1M` | 실행 간격 |
| `app.oauth.revocation.worker.max-batch` | `20` | 한 실행에서 가져갈 행 수(1~100) |
| `app.oauth.revocation.worker.lease` | `PT1M` | 임대 길이(PT30S~PT10M) |
| `app.oauth.revocation.keys.<version>` (`APP_OAUTH_REVOCATION_KEYS_<version>`) | 없음 | 켜면 필수. Base64 32바이트, JWT 키와 다른 바이트. 이전 버전은 복호화용 |
| `app.oauth.revocation.active-key-version` (`APP_OAUTH_REVOCATION_ACTIVEKEYVERSION`) | 없음 | 켜면 필수. `keys`에 있어야 한다 |

키 값은 저장소·`application*.yml`·`.env.example`에 두지 않았다. 켰는데 키가 없거나 형식·길이가 틀리거나 JWT 키와 같으면 기동이 실패하며 오류 메시지에 키 값은 없다. 제공자 주소는 코드 고정값, 네이버 자격 증명은 기존 `app.oauth.naver`. 운영 env 목록(`.env.example`·`deploy/prod.env.example`) 반영은 4단계에서 한다.

## 3. 테스트와 실행 명령

```bash
./mvnw -B test -Dtest='ProviderRevocationWorkerIntegrationTest,ProviderRevocationOutboxIntegrationTest,ProviderRevocationOutboxMapperIntegrationTest,ProviderRevocationWorkerConfigTest,MemberMapperXmlTest'
./mvnw -B verify   # 전체 + spotless check
```

통합 테스트는 Docker(Testcontainers MySQL 8.4·Redis 7.4)가 필요하다. 제공자는 loopback `FakeRevocationServer`(실제 `ProviderRevocationClient`, 가짜 자격 증명)다.

| 테스트 | 확인하는 것 |
| --- | --- |
| `ProviderRevocationWorkerIntegrationTest` | 기본 설정에 작업자 빈 없음; 성공(Google·네이버 정확한 form) → `DONE`·암호문/키 버전/임대 지움, 재실행 호출 0; 5xx 백오프 1·2·4·8·16분(처리 시각 1초 전 호출 0)과 6번째 `RETRIES_EXHAUSTED`; 수령 + 50분 → `EXPIRED_UNCONFIRMED`; 보관 상한 정리가 대기·임대 중·`HELD_REJOINED` 모두 암호문 삭제(호출 0, 옛 임대 결과 0행); 죽은 작업자 임대 회수(같은 시각은 회수 안 함); 늦은 소유자의 200이 새 소유자 상태를 못 바꿈; 두 작업자 동시 실행 시 행마다 호출 1번; 잠긴 행 `SKIP LOCKED`; 다른 키·없는 버전·다른 회원/제공자 AAD·형식 오류 → 호출 0 `KEY_UNAVAILABLE`; 재가입 → 호출 0 `HELD_REJOINED`, 끝 공백·대소문자·다른 제공자·해제 연결은 막지 않음; `NEEDS_REAUTH` 호출 0; 로그에 token·암호문·subject·네이버 자격 증명 없음; 호출자 트랜잭션 안의 `processDue` 거부(정리·가져가기·호출 0, `rejectsCallerTransaction`); 보내기 직전 확인 — 가져간 뒤 회수된 소유(`lostClaimBeforeSendSkipsRequest`)·보관 상한 경과(`retentionExpiredBeforeSendSkipsRequest`)를 매퍼 대역(`delegatesTo`)으로 결정적으로 주입해 호출 0 |
| `ProviderRevocationOutboxIntegrationTest` | 트랜잭션 밖 호출 거부; 호출자 롤백 시 행 0·회원 `ACTIVE`, 커밋 시 PENDING·NEEDS_REAUTH 행 형태; 멱등과 기존 행 보존(`ALREADY_RECORDED`·`SUBJECT_MISMATCH`); 입력 검증; 미래 수령 시각 거부(`rejectsFutureIssuedAt`, +1µs 포함, 같은 시각 허용); `toString` 비노출 |
| `ProviderRevocationOutboxMapperIntegrationTest` | 문장 존재, 스키마 CHECK·유일성, 가져가기·정리·시도 상한 경계, 소유 토큰 조건, 보내기 직전 확인 경계(`stillOwnedBoundaries`), 정리 대상 잠금 상한·빈 목록, 정리 `SKIP LOCKED`(`sweepSkipsLockedRows`: 다른 트랜잭션이 잡은 만료·시도 상한·만료 전 행은 기다리지 않고 그대로 두고 자유 행만 처리, 풀린 뒤 다음 정리에서 처리), 재가입 확인 바이트 비교 |
| `ProviderRevocationWorkerConfigTest` | 꺼짐이면 키 없이(틀려도) 기동·빈 없음; 켜면 키·활성 버전·숫자 버전·Base64·32바이트·JWT 분리·작업자 범위 검사, 오류에 키 값 없음; 스케줄러가 실패를 삼킴 |
| `MemberMapperXmlTest` | 새 매퍼 XML 로드 |

## 4. 남은 일

- **3단계:** 구현됨 → `SCRUM-27-revocation-withdrawal.md`(암호화 빈은 이 설정이 만드는 `ProviderTokenCipher` 하나를 캡처와 작업자가 같이 쓴다).
- **4단계:** 운영 스위치(`WithdrawalReauthSettings`), env 목록·`.env.example`, 운영 문서.
- 미검증: 다중 인스턴스 실제 배포, 실제 제공자 응답, 스케줄러 스레드를 다른 정리 작업과 공유할 때의 지연(한 실행 최대 `max-batch` × 약 8초).
