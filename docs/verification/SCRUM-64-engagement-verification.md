# SCRUM-64 (W19-B) 좋아요·일별 조회 독립 교차 검증 보고

- 대상: SCRUM-33 인수 조건 "좋아요 중복·취소, KST 일 기준 회원/게스트 조회 중복, 공개 집계와 정렬 일치"
- 검증 기준 코드: `origin/dev` = `11ebe5c` (2026-12-02 fetch로 확인). SCRUM-63 구현 `9dc2dcc`, PR #14 병합 `3db2797`
- 근거 문서(공식 Notion MCP로 읽음, 쓰기 없음): 35 API 명세 v2(P-1·P-2·P-7·P-8, §3 카운트), 15 설계 결정 D10·D32, 41-5 Backend 규칙. Jira SCRUM-64·SCRUM-33 읽기만 함
- 팀 구현 코드는 수정하지 않았다. 추가한 것은 테스트 2개와 이 보고서뿐이다.

## 1. 실행 환경과 결과

| 항목 | 값 |
| --- | --- |
| OS | Windows 10 Pro 10.0.19045 |
| JDK | Temurin 25.0.5.1+2 |
| Maven | Wrapper 3.3.4 → Apache Maven 3.10.2 |
| Spring Boot | 4.2.0 (pom) |
| Python | 3.12.10 (README 기준 3.13과 다름) |
| Docker | 사용하지 않음(과제 제약). Testcontainers 테스트는 **로컬에서 실행하지 않았다** |

| 검사 | 결과 |
| --- | --- |
| `mvnw spotless:check test-compile` | PASS (새 테스트 포함 전체 테스트 소스 컴파일) |
| `mvnw test -Dtest=<Docker 불필요 15개 클래스>` | PASS: 88 run, 0 failures, 0 errors, 0 skipped. 그중 새 `PostViewKstBoundaryTest` 9건 PASS |
| `python scripts/hooks/test_hooks.py` | PASS: 15건 |
| `@Testcontainers` 클래스 14개(팀 `PostEngagementIntegrationTest`, 새 `PostEngagementCrossCheckIntegrationTest` 포함) | **NOT RUN**. 컨테이너 기동 가능성을 피하려고 `-Dtest`로 제외했다. 통과 여부는 CI(ubuntu-latest, Docker)에서만 판단할 수 있다 |

전체 `mvnw verify`는 실행하지 않았다. 실행하면 Docker 데몬이 있을 때 컨테이너가 뜰 수 있어서다.

## 2. 기존 커버리지(SCRUM-63 `PostEngagementIntegrationTest`, 15건)

중복 좋아요 409, 취소 204·없는 좋아요 404·재좋아요, 인증 401·잘못된 ID 400, 삭제·없는 글 404, 자기 글 허용(가안), 같은 회원 동시 좋아요 6건(서비스 직접 호출), 좋아요와 글 삭제 경합, 회원 KST 일별 1행(자정 +1초), 비회원 쿠키 발급·해시만 저장·대문자 정규화·자정 이후 새 행, 형식 오류 쿠키 교체, 회원은 쿠키 무시, 실패 응답은 기록 없음, 같은 회원·비회원 동시 기록 각 1행(서비스 직접 호출). 정렬 동률과 D32 통계는 `PostApiIntegrationTest`·`ProfileApiIntegrationTest`가 다룬다.

## 3. 추가한 독립 테스트

### `post/view/PostViewKstBoundaryTest` (단위, Docker 불필요, 로컬 PASS 9/9)

- UTC 시계에서 KST 23:59:59.999999(UTC 14:59:59.999999)는 D, 00:00:00(UTC 15:00)은 D+1
- UTC 자정(KST 09:00)에는 날짜가 바뀌지 않는다. 시계가 UTC·LA·KST 어느 쪽이어도 같은 순간은 같은 KST 날짜다
- 마이크로초 미만은 버림이라 23:59:59.999999999가 다음 날로 넘어가지 않는다
- 회원·비회원 열은 서로 배타적이고 비회원은 정규화 식별자의 SHA-256 32바이트만 넘긴다
- 잠금 실패(`PessimisticLockingFailureException` 계열)만 건너뛰고 다른 DB 오류는 전파한다
- 쿠키: 여러 개면 첫 번째 유효 값, v1·nil·앞뒤 공백·개행이 있는 UUID는 거부, 속성(24h·HttpOnly·Lax·Path)과 Secure 설정 반영

이유: 통합 테스트의 `MutableClock.withZone()`은 `this`(항상 KST)를 돌려준다. 그래서 `PostViewService`의 `clock.withZone(KST)` 변환이 빠지거나 바뀌어도 기존 통합 테스트로는 드러나지 않는다(F2).

### `post/PostEngagementCrossCheckIntegrationTest` (Testcontainers, 로컬 NOT RUN)

1. 같은 회원의 좋아요 취소 1건과 좋아요 3건을 HTTP로 동시에 보내는 라운드를 15번 반복한다. 응답은 201/204/409/404 중 하나여야 하고, 남은 행 수는 `1 - 204 수 + 201 수`(0~1)와 같아야 한다 → F1 검출용
2. 서로 다른 회원 8명이 동시에 좋아요한다. 모두 201이고 응답 likeCount는 1~8이며, P-2·P-1·M-8 likeCount와 M-7 receivedLikeCount가 모두 8이다
3. 같은 비회원 쿠키, 같은 회원 토큰으로 상세를 HTTP로 동시에 8건씩 보낸다. 각각 1행이고 모든 응답 viewCount에 그 행이 포함된다(Set-Cookie 없음)
4. KST 23:59:59.999999와 00:00:00.000000에서 회원·비회원 모두 날짜가 다른 2행이 생기고, 자정 이후 반복 조회는 새 행을 만들지 않는다. created_at의 마이크로초도 확인한다
5. 삭제 글(조회·좋아요 최다)이 섞여도 조회순·좋아요순이 개수 내림차순, 동률은 최신순이다. 페이지를 나눠도 순서가 같고, P-1·M-8 개수는 DB 행 수와 같다. M-7 receivedLikeCount=7, postCount=3

## 4. 발견 사항(마스터 검토 요청)

| ID | 분류 | 내용 | 상태 |
| --- | --- | --- | --- |
| F1 | 결함 가능성 | `PostLikeService`가 `PessimisticLockingFailureException`(교착·잠금 대기 초과)을 처리하지 않는다. 그래서 `GlobalExceptionHandler(Exception)`이 500 `INTERNAL_ERROR`로 응답한다. 같은 회원의 P-8(DELETE가 행 X 잠금) 진행 중에 P-7 INSERT가 여러 건 중복 키 대기(S 잠금)에 들어가면, DELETE 커밋 뒤 대기자들이 동시에 삽입을 시도하면서 InnoDB 교착이 생길 수 있다(알려진 중복 키 삽입 교착 패턴). 명세상 기대 응답은 201/409/404다. | **미검증**. Docker가 없어 재현하지 못했다. 새 테스트 1이 CI에서 실패하면 확인된 것이다. 코드 수정(예: 교착 시 재시도 또는 409/404 변환)은 새 작업으로 결정해야 한다 |
| F2 | 테스트 공백 | `MutableClock.withZone()`이 시간대를 무시해 KST 변환 회귀를 통합 테스트가 잡지 못한다 | 단위 테스트로 보완했고 PASS |
| F3 | 관찰 | P-7 응답 likeCount는 커밋 전 시점의 개수라 동시 요청끼리 중복되거나 순서가 뒤바뀔 수 있다(1~N). 최종 공개 집계는 일치한다. 명세의 "조회 시 계산"과 모순되지 않는다 | 테스트 2가 범위만 확인한다 |
| F4 | 관찰 | 조회 기록은 잠금 실패를 건너뛰므로 드물게 응답 viewCount에 이번 조회가 빠질 수 있다. 클래스 주석에 기록된 의도된 절충이다. 테스트 3이 이 경우를 드러낼 수 있다 | CI 결과 대기 |
| F5 | 정책 미결(D10) | 작성자 본인 조회도 센다. 같은 날 비회원 조회 뒤 로그인하면 2행이 된다. 쿠키 수명 24h는 KST 날짜와 독립이다(23:59 발급 쿠키는 다음 날에도 유효하고, 쿠키를 지우면 같은 날 추가 집계). 보관 기간도 정하지 않았다 | 새 테스트는 이 동작을 고정하지 않는다 |
| F6 | 범위 밖 | 탈퇴 회원의 좋아요 행은 W13 탈퇴 처리 전까지 P-1·M-7에 계속 집계된다(팀 문서화) | 해당 없음 |

## 5. 제약과 미해결 조건

- Testcontainers 테스트(팀 15건과 새 5건)는 로컬에서 실행하지 않았다. CI 결과 전까지 통과로 간주하지 않는다.
- 새 테스트 1은 교착을 재현하려는 비결정적 경합 테스트다. CI에서 실패하면 F1이 확인된 것이고, 통과해도 결함이 없다는 증명은 아니다.
- 테스트 3(HTTP 동시 요청)은 MockMvc를 여러 스레드에서 쓴다. 요청·응답 객체가 호출마다 새로 만들어지므로 일반적으로 안전하다.
- push·PR·Jira/Notion 쓰기는 하지 않았다. 기존 DB·서버·KAMIS·OAuth에는 접근하지 않았다.
