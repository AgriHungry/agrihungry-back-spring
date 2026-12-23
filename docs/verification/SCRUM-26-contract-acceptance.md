# SCRUM-26 인증 계약 대조 — D03·D07·D08 ↔ API v2 ↔ 구현 (2026-12-04)

[블로커 ‘SCRUM-26 비밀번호 변경·재설정 인증 계약 공동 확인 요청’](https://app.notion.com/p/42a790e56418818f8844c93a3b79441d)의 완료 조건 **“D03·D07·D08 적용 범위와 성공·실패·재시도 조건이 Notion 및 API v2에서 일치”**를 대조한 기록이다.
이 문서는 한쪽의 대조 결과이며 **두 담당자의 공동 확인 기록이 아니다.** 대조 작업에서 Notion·Jira는 읽기만 했다.
최초 대조(커밋 `793d4ac`) 뒤 사용자 지시에 따라 API v2가 §3의 X-1~X-5대로 수정됐고, 원문을 다시 읽어 반영을 확인했다(2026-12-04 재대조). 아래에서 **‘최초 대조’**는 수정 전의 발견, **‘재대조’**는 현재 상태다.
Jira SCRUM-26 전체 구현과 운영 메일 발송은 이 요청과 다른 범위다(§5).

> 후속 결과 (2026-12-23 기준): §5의 "`UnconfiguredPasswordResetMailer`뿐이어서 A-10은 503", "FE `dev`에 없다", "BE에 소셜 엔드포인트 자체가 없다", "M-5 … 운영 HTTPS 검증"은 2026-12-04 기록이다. 이후 BE에는 `SmtpPasswordResetMailer`가 있고(설정이 없으면 `UnconfiguredPasswordResetMailer`), 운영 BE의 재설정 메일은 2026-12-04부터 켜져 있다([Jira SCRUM-28](https://rhrudals312.atlassian.net/browse/SCRUM-28) 2026-12-06 댓글). FE에는 `PasswordResetView`와 비밀번호 변경 화면이 있고, 2026-12-17 운영 QA에서 재설정 코드 메일을 실제로 받고 재설정 흐름을 확인했다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 2-4~2-8). 소셜 엔드포인트(A-7~A-9·A-13·A-14·M-15~M-18)도 구현됐다([SCRUM-25](../deployment/SCRUM-25-oauth-rollout.md), [SCRUM-27](../deployment/SCRUM-27-social-withdrawal.md)). 비밀번호 변경과 이메일 계정 탈퇴는 2026-12-16 운영에서 확인됐다(Jira SCRUM-28 같은 날 댓글). Jira SCRUM-26은 2026-12-06에 완료됐다. 운영에서 Redis 장애 시 M-5의 503 응답을 재확인한 기록과 이영후 담당의 이 대조 확인 기록은 찾지 못했다.

## 1. 결론

### 현재 (재대조, API v2 12-03T19:01Z = 12-04 04:01 KST)

- **동작 계약은 일치한다.** 비밀번호 제한, 코드·증명 수명과 재전송, M-5의 두 200 응답·503 구분·쿠키·세션, A-12의 전체 무효화와 결과 불명 처리는 D 페이지·API v2·BE 구현이 같다.
- **최초 대조의 API v2 차이 X-1~X-5는 모두 반영됐다**(§3). D03·D07·D08 페이지 원문과 API v2 사이에서 성공·실패·재시도 조건의 불일치는 더 찾지 못했다. BE 코드 변경은 필요 없다.
- **명세 문서에 남은 차이가 두 가지 있다**(§3 ‘재대조에서 남은 차이’). R-1은 API v2 §7의 503 행에서 조건 설명이 추가된 코드를 다 담지 못하는 표기 문제다. S-1은 15 설계 착수 전 결정 사항의 요약 표가 낡은 것(D03 ‘가입 외 경로는 미구현’)이다. 완료 조건의 ‘Notion’을 D 페이지 원문으로 읽으면 명세 일치는 충족이고, 15 요약 표까지 포함해 읽으면 S-1이 남아 충족이 아니다.
- **공동 확인은 확보되지 않았다**(§6). 이영후 담당의 확인 기록은 없다.

### 최초 대조 (API v2 12-03T07:25Z, 수정 전)

- API v2 표기에 실제 차이가 있었다. 실패·재시도 조건에 걸린 것은 X-1(A-11의 429)과 X-2(M-5의 429)였고, 당시 원문 그대로는 완료 조건이 충족되지 않았다.

## 2. 대조 기준

| 대상 | 리비전·시점 |
| --- | --- |
| [D03](https://app.notion.com/p/42a790e5641881419060e14ff0523f66) · [D07](https://app.notion.com/p/42a790e56418815e9b4bcc450aad2f29) · [D08](https://app.notion.com/p/42a790e5641881f5bbd3c39fbb3d89e8) | 마지막 수정 12-02T11:44Z · 12-02T23:57Z · 12-03T00:17Z (모두 ‘결정완료(변경 가능)’, 12-02 승인 기록) |
| [API v2](https://app.notion.com/p/423790e5641881b79810c68cde0ee87c) | 최초 대조: 마지막 수정 12-03T07:25Z. 재대조: 마지막 수정 12-03T19:01Z |
| BE | `dev` `bfef4b4` |
| FE | `dev` `bdbe91a` ([FE PR #24](https://github.com/AgriHungry/agrihungry-front/pull/24) 병합 `225f1a3`). 소스 정적 확인만 했고 FE 테스트는 실행하지 않았다 |

재대조 때 D03·D07·D08과 15 페이지의 마지막 수정 시각, BE·FE `dev` head는 최초 대조와 같았다.

경로 약칭: `auth/…`·`member/…`는 `src/main/java/com/agrihungry/` 아래다. 테스트 약칭: **PC** `PasswordChangeIntegrationTest`, **PCS** `PasswordChangeServiceTest`, **PR** `PasswordResetIntegrationTest`, **PRU** `PasswordResetUnavailableIntegrationTest`, **CA** `PasswordContractAcceptanceIntegrationTest`(이번에 추가).

## 3. 발견한 차이와 현재 상태

### 최초 대조: API v2, 완료 조건에 직접 걸렸던 항목 (수정됨)

아래 두 표는 수정 전 발견의 기록이다. 현재 문구는 그다음 ‘재대조: 반영 확인’에 있다.

| ID | 수정 전 API v2 원문 | 근거와 실제 | 당시 제안 문구 |
| --- | --- | --- | --- |
| X-1 | §1 A-11 주요 오류: `RESET_CODE_INVALID, RESET_CODE_EXPIRED, TOO_MANY_REQUESTS` | A-11은 429를 내지 않는다. 5회째 실패가 코드를 폐기하고 이후는 400 `RESET_CODE_INVALID`다(`auth/service/PasswordResetService.java:105-120`, `auth/session/PasswordResetStore.java`, PR `failureLimit`, CA `verificationNeverRateLimits`). D07 ‘검증 실패 5회 = 발급 코드 기준’, API v2 말미의 A-11 서술과도 이 동작이 맞다. 429로 읽으면 FE가 대기 후 재시도를 만들게 된다. A-11의 IP 제한은 어느 D 항목도 요구하지 않아 추가를 제안하지 않는다([member-auth §3.11](../db/member-auth.md) 한계에 운영 전 검토로 남아 있다) | A-11 주요 오류를 `INVALID_INPUT, RESET_CODE_INVALID, RESET_CODE_EXPIRED, AUTH_STATE_UNAVAILABLE`로 |
| X-2 | §2 M-5 주요 오류에 `TOO_MANY_REQUESTS` 없음. §1 D04 문단에도 M-5 한도 없음 | BE는 현재 비밀번호 확인을 회원 5회·IP 30회/15분으로 제한해 429 + `Retry-After`를 낸다(`auth/ratelimit/AuthRateLimiter.java:110-112`, PC `currentPasswordAttemptsAreLimited`). 값은 D08 ‘구현 리뷰에서 함께 확인할 항목’의 추천값이다 | M-5 주요 오류에 `TOO_MANY_REQUESTS` 추가, “현재 비밀번호 실패는 회원당 5회·IP당 30회/15분(로그인 횟수와 분리), 초과 시 429와 `Retry-After`” |

### 최초 대조: API v2, 표기 정합성 (수정됨)

| ID | 수정 전 원문 | 당시 제안 |
| --- | --- | --- |
| X-3 | §7의 503 행: `AUTH_STATE_UNAVAILABLE, IMAGE_STORAGE_UNAVAILABLE, AUTH_REFRESH_OUTCOME_UNKNOWN` | `PASSWORD_RESET_UNAVAILABLE`, `PASSWORD_CHANGE_OUTCOME_UNKNOWN`, `PASSWORD_RESET_OUTCOME_UNKNOWN` 추가 (§1·§2 표에는 이미 있다) |
| X-4 | §2: “다른 기기 폐기는 v1의 refresh 폐기 규칙을 v2 세션 모델에 적용한 **가안**” | “M-5는 현재 기기 세션을 새 인증 버전으로 전환하고 다른 기기 세션을 무효화한다(D08, 12-02 승인)” |
| X-5 | 말미 D08 항목: “위 항목의 **미구현 여부** 및 동시성·부분 실패 설계 초안은 BE PR #24를 참고” | M-5는 BE PR #30, A-10~A-12는 BE PR #33에 구현됐다고 고치기 |

### 재대조: 반영 확인 (API v2 12-03T19:01Z)

| ID | 현재 API v2 | 판정 |
| --- | --- | --- |
| X-1 | §1 A-11 주요 오류: `INVALID_INPUT, RESET_CODE_INVALID, RESET_CODE_EXPIRED, AUTH_STATE_UNAVAILABLE` | 반영. 제안과 같다 |
| X-2 | §2 M-5 주요 오류에 `TOO_MANY_REQUESTS` 추가. §1 D04 문단: “M-5 현재 비밀번호 실패는 회원당 5회·IP당 30회/15분으로 로그인 제한과 별도로 적용하고 초과 시 429와 Retry-After를 반환한다” | 반영. 별도 키·성공 시 예약 환급(`auth/ratelimit/AuthRateLimiter.java:109-112`, `auth/service/PasswordChangeService.java:108-116`)과 맞다 |
| X-3 | §7 503 행에 `PASSWORD_RESET_UNAVAILABLE`, `PASSWORD_CHANGE_OUTCOME_UNKNOWN`, `PASSWORD_RESET_OUTCOME_UNKNOWN` 추가 | 코드 목록은 반영. 같은 행의 조건 설명은 R-1 |
| X-4 | §2: “M-5는 현재 기기 세션을 새 인증 버전으로 전환하고 다른 기기 세션을 무효화합니다(D08 승인 기준)” | 반영. ‘가안’ 표기가 없어졌다 |
| X-5 | 말미 D08 항목: “M-5는 BE PR #30, A-10~A-12는 BE PR #33에 구현됐다. 상세 공동 확인은 진행 중이다” | 반영 |
| 429 행 (X-1·X-2 관련) | §7: “요청·재전송·현재 비밀번호 확인 제한(A-11 코드 검증 실패는 발급된 코드 기준 400)” | 반영. 구현과 맞다 |

### 재대조에서 남은 차이

| ID | 현재 원문 | 차이와 영향 | 제안 (미반영) |
| --- | --- | --- | --- |
| R-1 | API v2 §7 503 행의 조건: “인증 상태 저장소 또는 이미지 저장소 일시 장애. A-5 회전 명령 이후 결과가 불명확한 경우를 포함” | 같은 행에 있는 `PASSWORD_RESET_UNAVAILABLE`(메일 전송 수단 미설정)과 M-5·A-12의 `*_OUTCOME_UNKNOWN`(DB 커밋 결과 불명)은 이 설명에 해당하지 않는다. §7만 읽으면 일시 장애로 보고 재시도 대상으로 오해할 수 있다. §1·§2·말미의 개별 설명은 구현과 맞아 완료 조건의 불일치로는 세지 않았다 | 조건에 “메일 전송 수단 미설정, 비밀번호 변경·재설정의 커밋 결과 불명(자동 재시도 금지)” 추가 |
| S-1 | [15 설계 착수 전 결정 사항](https://app.notion.com/p/41c790e5641881bc85c8da389def8533)(수정 12-02T12:23Z, 이번 API v2 수정 대상이 아니었다)의 요약 표: D03 “가입 외 경로는 미구현”, D07·D08 “세부 조건 미정”(실패 집계 범위·발송 실패 응답·정확한 HTTP 응답 등은 “공동 확인 중”) | D03 미구현은 현재 사실과 다르다(BE PR #30·#33). D07·D08의 응답은 API v2에 적혀 있어 요약 표의 ‘미정’과 어긋난다. 공동 확인이 끝나지 않았다는 부분은 지금도 맞다. 최초 대조는 완료 조건의 대상을 D 페이지 원문으로 보았지만, 블로커의 needed는 “Notion 15의 D03·D07·D08 권장안”이라고 적는다. 요약 표 포함 여부는 담당자 판단이다 | D03의 미구현 문구를 ‘가입·M-5·A-12에 구현’으로, D07·D08은 API v2의 응답 기준을 가리키고 공동 확인 대기만 남기기 |

### FE (명세 일치가 아닌 구현 잔여)

재대조 때 FE `dev` head가 같아 아래 항목은 그대로다.

| ID | 차이 | 영향 |
| --- | --- | --- |
| F-1 | 가입 화면은 10 코드포인트 하한만 검사한다(`src/auth/signup.js`의 `validatePassword`, `SignupView.vue`). 72바이트 상한 검사가 없고 “영문·한글·기호 조합 기준은 팀 확인 중” 문구·주석·테스트 제목이 남아 있다. 변경 화면(`src/auth/passwordChange.js`)은 두 경계를 모두 검사한다 | 서버가 400 `INVALID_INPUT`으로 거부하므로 저장되는 값은 D03과 같다. 사용자는 상한을 제출 뒤에야 안다. D03 권장안의 ‘FE·BE 동일 경계 예제’는 가입 화면에서 미충족 |

## 4. 확인된 일치

### 4.1 비밀번호 제한 (D03)

| 항목 | 근거 |
| --- | --- |
| 새 비밀번호 10 코드포인트 이상·UTF-8 72바이트 이하, 공백 제거·조합 강제 없음 | API v2 §0, `member/domain/MemberInputPolicy.java:17-20`, `MemberInputPolicyTest.password_boundaries` |
| 가입·M-5·A-12 공통 적용 | `member/dto/ValidPassword.java`를 `SignupRequest`·`PasswordChangeRequest`·`PasswordResetRequest`가 사용. PC `rejections`, PR `invalidPasswordKeepsProof` |
| 기존 비밀번호 확인은 새 규칙을 소급하지 않음 (D03 팀 결정) | `LoginRequest`에 길이 규칙 없음. M-5 `currentPassword`는 비어 있지 않음만 요구 |

### 4.2 코드·증명 수명, 재전송, 발송 실패 (D07)

| 항목 | 근거 |
| --- | --- |
| 6자리, 코드 5분, 발급별 실패 5회, 증명 10분 | `PasswordResetStore.java:32-34`, PR `failureLimit`·`expiry` |
| 재전송 60초, 이메일 3회/15분·IP 20회/시간, 429 + `Retry-After` | `AuthRateLimiter.java:70-74`, PR `resendIntervalAndEmailLimit`·`ipLimit` |
| 재전송은 이전 코드를 무효화. 코드·증명은 1회용 | PR `resendIntervalAndEmailLimit`·`concurrentUseIsSingle`·`success_invalidatesAllCredentials` |
| 전송 수단 미설정: 계정과 무관하게 503 `PASSWORD_RESET_UNAVAILABLE`, 코드 미발급 | `PasswordResetService.java:91`, PRU `failsClosed` |
| 전송 수단 있음: 미가입·탈퇴·비밀번호 없는 계정·발송 실패 모두 같은 202. 확정 미전달은 그 발급만 무효, 결과 불명은 만료까지 유지 | PR `requestDoesNotRevealAccounts`·`ambiguousDeliveryFailure`·`definiteDeliveryFailureRevokesCode`·`lateFailureKeepsNewerCode`, `PasswordResetDispatcherTest` |
| A-11 `RESET_CODE_INVALID`/`RESET_CODE_EXPIRED`, A-12 `RESET_TOKEN_INVALID` | PR `expiry`·`failureLimit`·`staleProofIsRejected` |

구현에서 알아 둘 것(명세와 어긋나지 않음): `RESET_CODE_EXPIRED`는 발급 5분 뒤부터 10분까지이고 그 뒤에는 `RESET_CODE_INVALID`다. A-10의 요청 한도는 이후 단계가 실패해도 돌려주지 않는다.

### 4.3 M-5·A-12의 성공·부분 실패·재시도·쿠키·세션 (D08)

| 상황 | 응답 · 쿠키 · 재시도 | 근거 |
| --- | --- | --- |
| M-5 성공 | 200 토큰 + 회전 쿠키. 현재 기기 유지, 다른 세션과 이전 자격 증명 무효 | PC `success_promotesCurrentSessionOnly` |
| M-5 커밋 후 승격 실패 | 200 `{passwordChanged:true,reauthenticationRequired:true}`, 쿠키 삭제 | PC `promotionFailure_requiresReauthentication`·`concurrentRevocation_isNotRecreated`, PCS `failureAfterCommit` |
| M-5 커밋 전 실패 | 503 `AUTH_STATE_UNAVAILABLE`, 쿠키·비밀번호 유지, 명시적 재시도 가능 | PCS `failureBeforeUpdate`·`updateFailure`, CA `changeFailureBeforeCommit_canBeRetried` |
| M-5 커밋 결과 불명 | 503 `PASSWORD_CHANGE_OUTCOME_UNKNOWN`, 쿠키 유지, 자동 재시도 금지. 적용된 경우 같은 토큰 재시도는 401 | PCS `commitOutcomeUnknown`, CA `changeOutcomeUnknownButApplied`·`changeOutcomeUnknownAndNotApplied` |
| M-5 비밀번호 로그인이 없는 계정 | 400 `PASSWORD_NOT_SET` | PC `rejections` |
| A-12 성공 | 204, 모든 기존 세션 무효, 자동 로그인 없음, 쿠키는 다루지 않음 | PR `success_invalidatesAllCredentials` |
| A-12 입력 오류 | 400 `INVALID_INPUT`, 증명 유지 | PR `invalidPasswordKeepsProof` |
| A-12 증명 소비 뒤 커밋 전 실패 | 503 `AUTH_STATE_UNAVAILABLE`, 같은 증명 재시도는 `RESET_TOKEN_INVALID`(A-10부터 다시) | PR `failureBeforeCommit` |
| A-12 커밋 결과 불명 | 503 `PASSWORD_RESET_OUTCOME_UNKNOWN`, 새 비밀번호 로그인으로 확인 | PR `ambiguousCommit` |

FE의 M-5 처리(`src/auth/session.js`의 `classifyPasswordFailure`·`performPasswordChange`·`runPasswordChange`)는 위와 맞는다: 두 200을 구분하고, `AUTH_STATE_UNAVAILABLE`은 세션 유지, `PASSWORD_CHANGE_OUTCOME_UNKNOWN`은 안내만 하고 재전송하지 않으며, 4xx(429 포함)는 세션을 유지한다. 알 수 없는 응답·타임아웃은 재로그인으로 보낸다. 재전송은 인증 단계에서 거절된 `AUTH_TOKEN_EXPIRED`를 재발급한 뒤 한 번뿐이다.

## 5. 명세에서 의도적으로 미결인 항목과 별도 구현 잔여

### 미결 (이번 완료 조건의 불일치로 세지 않음)

| 항목 | 근거·현재 상태 |
| --- | --- |
| 동시성·경합의 명세화 | D08 “DB·Redis 부분 실패 및 경쟁 처리 세부는 API·구현 검토에서 확정”. API v2에는 없고 BE 동작은 [member-auth §3.4.1·§3.7.3](../db/member-auth.md)과 테스트에 있다: 동시 M-5는 하나만 성공(PC `concurrentChanges_onlyOneWins`), M-5와 A-5가 겹치면 낡은 자격 증명은 거부되고 회전이 늦으면 세션이 닫힘(PC `refreshRotating*`·`staleRefreshCleanup_keepsPromotedSession`), 증명 발급 뒤 M-5가 우선(PR `passwordChangeAfterIssueWins`), 동시 A-11·A-12는 하나만 성공(PR `concurrentUseIsSingle`) |
| 비밀번호 없는(소셜 전용) 계정의 최초 설정 | D07 “별도 계약으로 남긴다” |
| D07 수치의 A-13·A-14·M-17·M-18 적용 | API v2에 해당 흐름의 값이 없다. BE에 소셜 엔드포인트 자체가 없다 |
| 실패 5회 ‘발급 코드 기준’ | D07 “잠정 기본값”. 현재 기준으로 채택해 대조했다 |

### 별도 구현 잔여 (블로커 완료 조건 밖)

- **이메일 발송 (A-10~A-12 구현과 별개):** BE의 재설정 로직과 `PasswordResetMailer` 인터페이스는 BE PR #33에 구현됐지만, 운영 메일 공급자·발신 주소·발송 어댑터와 실제 전송 검증은 남아 있다. `src/main`의 구현체는 `UnconfiguredPasswordResetMailer`뿐이어서 이 구성의 A-10은 503이다. 테스트의 발송 확인은 테스트용 구현체로 한 것이다. (후속 갱신: 설정 주입 시 켤 수 있는 SMTP 어댑터를 기본 꺼짐으로 준비했다 — [member-auth §3.11.1](../db/member-auth.md). 공급자·발신 주소·실제 수신함 확인은 여전히 남아 있다.)
- FE 비밀번호 재설정 화면(A-10~A-12, SCRUM-28)과 재전송 카운트다운. FE `dev`에 없다.
- F-1(가입 화면 72바이트 검사와 낡은 문구) — FE 별도 작업.
- M-5 장애 응답의 실제 환경 확인과 운영 HTTPS 검증, SCRUM-21 선행.

## 6. 공동 확인 상태

값과 방향은 D03·D07·D08에 ‘12-02 고경민 승인’으로 적혀 있다. **구현된 세부 응답·실패·경합을 두 담당자가 함께 확인했다는 기록은 찾지 못했다.**

### 최초 대조 이후의 진행 (2026-12-04)

- 사용자 지시에 따라 API v2에 X-1~X-5와 429 행 수정이 반영됐다.
- 고경민 담당 측 대조 확인: 수정된 API v2 원문을 다시 읽어 구현·D 페이지와 대조했다(§3, 에이전트 수행). 블로커의 요청 대상(`to`)은 고경민이다.
- **이영후 담당이 수정된 API v2나 이 대조를 확인한 기록은 없다.** 이 문서를 공동 확인의 근거로 쓰지 않는다.
- 블로커는 마지막 수정 12-03T07:10Z, 상태 ‘진행 중’, 완료 조건 미체크다. 이번 반영·대조는 블로커에 아직 기록되지 않았다.

### 확인 기록 조회 (최초 대조에서 조회, 재대조에서 다시 조회)

- BE PR #24·#25·#30·#33, FE PR #24: GitHub 리뷰·사람 코멘트 없음(작성자와 병합자가 같음).
- 블로커·API v2·D08 페이지의 Notion 댓글 없음(재대조는 해결된 댓글 포함. 제안 편집은 조회할 수 없었다). 블로커의 마지막 기록(12-03)은 “상세 코드·경합의 최종 공동 확인은 아직 확인되지 않았”다고 적는다.
- Jira SCRUM-26: 진행 중. 댓글 8건(마지막 12-03 09:23 KST 수정)은 이영후 담당의 구현·검증 기록이며 모두 API v2 수정 전이다. 두 담당자의 상세 확인 기록은 없다.

### 남은 일

- 블로커에 확인 기록을 남긴다. 공동 확인으로 적으려면 이영후 담당의 실제 확인이 필요하다.
- S-1을 완료 조건에 포함할지 정하고, 포함하면 15 요약 표를 고친다. R-1은 권장 수정이다.
- 운영 메일 발송은 이 요청의 완료를 위해 기다릴 필요가 없다.

## 7. 실행한 검증

2026-12-04 로컬, JDK 25.0.5, Docker 28.0.1, 일회용 MySQL 8.4·Redis 7.4 컨테이너(Testcontainers). 기존 서버·DB는 쓰지 않았고 메일은 보내지 않았다.

```
./mvnw -B -ntp test -Dtest='com/agrihungry/auth/**/*Test,MemberInputPolicyTest,MemberSignupIntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

**114개 통과, 실패 0, 건너뜀 0** (새 테스트 4개 포함).

- **실행 조건의 차이:** 이 PC에서는 저장소의 컨테이너 설정으로 MySQL 초기화가 기동 제한 시간을 넘겨, 처음 시도는 중단했다. 위 결과는 임시 복사본에서 `TestcontainersConfiguration`의 MySQL에 `/var/lib/mysql` tmpfs와 기동·접속 제한 600초만 더해 실행한 것이다. 저장소의 설정은 바꾸지 않았다. 새 테스트는 바꾸지 않은 설정으로는 실행해 보지 않았다.
- 새 테스트의 첫 실행에서 결과 불명 2건이 실패했다. 커밋 장애를 모든 트랜잭션에 주입한 테스트 작성 오류였고, 비밀번호 UPDATE 뒤의 커밋으로 좁혀 고친 뒤 전체를 다시 실행했다.
- 전체 테스트 묶음은 로컬에서 실행하지 않았다. 새 테스트를 뺀 `bfef4b4`의 [dev CI](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47173410287)는 성공이다.
- `./mvnw spotless:apply`를 적용했다.
- 재대조는 문서만 고쳤으므로 테스트를 다시 실행하지 않았다. Notion(API v2·블로커·D03·D07·D08·15)·Jira SCRUM-26·GitHub PR은 읽기만 했고, §3에 새로 인용한 코드 위치는 소스에서 확인했다.
