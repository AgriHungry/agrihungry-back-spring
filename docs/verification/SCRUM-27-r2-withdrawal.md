# SCRUM-27 탈퇴(M-6) → 실제 Cloudflare R2 프로필 이미지 정리 확인

- 기준: `dev` `3a19aebc46ad42049470dc45c2ea7a8c7dd029ff`(2026-12-05 `ls-remote`로 원격 `dev`와 같음 확인).
- 목적: SCRUM-36 인수의 선행 조건인 "격리 환경의 M-6 → 실제 R2 객체 삭제" 확인(SCRUM-36 blocker `42c790e5-6418-81d0-bc0b-d9a5b0a04bde`). [SCRUM-36 정리 문서](SCRUM-36-profile-image-cleanup.md) 4장의 "실제 R2" 미검증 항목 중 탈퇴 정상 경로에 해당한다.
- 판정: **격리 환경 정상 경로 통과.** 배포 환경 확인과 SCRUM-36 인수 완료 판정은 아니다.
- 실행 주체: 하네스 작성·무클라우드 예행은 Claude, 실제 R2 실행·회귀·재확인은 Codex. 아래 실제 R2·회귀 결과는 Codex가 전달한 실행 결과이며 원시 보고서는 공유받지 않았다.

> 후속 결과 (2026-12-23 기준): 이 문서는 2026-12-05 격리 환경 확인이며 "운영 앱·운영 DB·소셜 계정은 확인하지 않았다"는 그 날짜의 기록이다. 이후 운영에서는 2026-12-17 QA에서 프로필 이미지 업로드·교체·삭제가 확인됐고([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 1-14), Google 소셜 가입자의 탈퇴도 완료됐다(3-7, [소셜 탈퇴 문서의 후속 결과](../deployment/SCRUM-27-social-withdrawal.md)). 운영 R2 객체가 탈퇴 뒤 실제로 지워졌는지와 스케줄러 경로의 R2 삭제를 확인한 기록은 찾지 못했다.

## 1. 구성

| 항목 | 내용 |
| --- | --- |
| 앱 | `test` 프로필의 Spring Boot 컨텍스트(MockMvc). 앱 전달(`app.image-delivery.base-url`) 켬, 정리 스케줄러 끔 |
| DB·Redis | 실행마다 새로 띄우는 Testcontainers MySQL·Redis. 접속 대상이 컨테이너인지 테스트가 확인 |
| 저장소 | 운영 코드의 `R2ImageStorage` 빈 + 실제 R2. 자격 증명은 프로세스 환경 변수로만 주입. HEAD는 같은 설정으로 만든 별도 S3 클라이언트 |
| 계정·객체 | 무작위 시험 계정 2개(탈퇴 대상·비대상)가 M-3으로 새 이미지를 올림. 하네스는 이 실행이 만든 키만 삭제하며 버킷을 나열하지 않음 |
| 하네스 | 저장소에 넣지 않은 일회성 테스트. 명시적 실행 변수(`AGRIHUNGRY_R2_LIVE_VERIFY`)가 없으면 실행되지 않음 |

전달한 하네스 SHA-256: `AbstractR2WithdrawalScenario.java` `d6710f3e8f96439e11824e344d1cdffd74414eddb51f06fef1b5cd5928876eda`, `R2WithdrawalLiveVerificationTest.java` `3a6fd7a4eb36a94aa17709e0f292f1854d98223485c6270da46d3a4f89c746d3`.

## 2. 실제 R2 결과 (1건, 실패·오류·건너뜀 0, `BUILD SUCCESS`)

| 시점 | 확인 |
| --- | --- |
| 탈퇴 전 | 대상·비대상 객체 HEAD 200, 내용 일치, 대상의 앱 전달 200, 대상 세션 2개(두 기기) |
| M-6 | 204. DB `WITHDRAWN`, 프로필 이미지 키·URL `NULL`, 이미지 삭제 대기열과 세션 정리 대기열 비움 |
| 삭제 순서 | 삭제 호출 1회. 호출 시점에 탈퇴가 커밋돼 있고 대기열 행이 있었음 |
| 인증 | 두 기기의 이전 access·refresh와 로그인 모두 401 |
| 탈퇴 후 객체 | 대상 HEAD 404, 어댑터 GET 없음, 앱 전달 404 |
| 비대상 | 객체 HEAD 200·내용 일치, 세션 유지 |
| 뒷정리 | 이 실행이 만든 객체 2개 HEAD 404. Codex가 별도의 서명된 HEAD로 두 객체 모두 404를 다시 확인 |

## 3. 그 밖의 확인

| 확인 | 결과 |
| --- | --- |
| 회귀(Codex) | 62/62 통과: `MemberWithdrawal` 18, `WithdrawnSessionCleanup` 10, `ProfileImageApi` 15, `ProfileImageCleanup` 11, `R2ImageStorage` 8 |
| 같은 시나리오의 메모리 저장소 예행(Claude) | 1건 통과, 건너뜀 0. R2의 증거는 아님 |
| 실행 변수 없이 실제 모드 요청(Claude) | 실행 스크립트가 거부 |
| 해석되지 않는 `.invalid` 엔드포인트와 가짜 값(Claude) | 업로드 전 HEAD에서 실패, 생성 객체 0. 로그·보고서에서 가짜 값 미검출 |

실제 R2 실행은 새 `git archive` 사본에 위 Java 파일 2개를 복사해 JDK 25로 `mvnw.cmd -B -ntp -o -Dtest=R2WithdrawalLiveVerificationTest -Dsurefire.failIfNoSpecifiedTests=true test`를 실행했다. 함께 전달한 실행 스크립트는 격리 프로세스에서 Windows 실행 파일을 찾지 못해 Maven 시작 전에 실패했고, `PATHEXT`를 명시한 직접 실행으로 대신했다. 직접 실행 경로에서 프로세스 출력과 테스트 보고서의 자격 증명 값을 별도로 가렸다.

## 4. 확인하지 않은 것

- 실제 R2 장애·권한 오류와 그때의 대기열 재시도·복구. 실제 R2에는 실패를 주입하지 않았다. 실패 처리는 테스트 대역을 쓰는 회귀의 범위다.
- 정리 스케줄러(작업자) 경로의 실제 R2 삭제. 이번 확인은 커밋 직후의 즉시 삭제만 지난다.
- 운영 앱·운영 DB, 배포 환경 설정, 실제 HTTP 서버·프록시·CDN 캐시.
- 소셜(OAuth) 계정과 소셜 재인증 탈퇴.
- 게시글 이미지 버킷(`app.post-image`), 이 실행 전에 남은 객체의 정리.
