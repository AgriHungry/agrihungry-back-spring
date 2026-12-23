# SCRUM-64 (W19-B) 좋아요·일별 조회 독립 교차 검증 보고

- 대상: SCRUM-33 인수 조건 "좋아요 중복·취소, KST 일 기준 회원/게스트 조회 중복, 공개 집계와 정렬 일치"
- 검증 기준 코드: `origin/dev` = `11ebe5c` (2026-12-02 fetch로 확인). SCRUM-63 구현 `9dc2dcc`, PR #14 병합 `3db2797`
- 근거 문서(공식 Notion MCP로 읽음, 쓰기 없음): 35 API 명세 v2(P-1·P-2·P-7·P-8, §3 카운트), 15 설계 결정 D10·D32, 41-5 Backend 규칙. Jira SCRUM-64·SCRUM-33 읽기만 함
- 1차 커밋 `abac093`은 테스트 2개와 이 보고서만 추가했다. CI가 F1을 관찰한 뒤 2차 작업 `318eb65`에서 `PostLikeService`에 교착 재시도를 넣었다(§6). `318eb65`의 CI 실행 결과는 §6.7에 적었다.
- 3차 작업(마스터 검토 반영)은 테스트 3의 단언만 문서화된 조회 기록 계약에 맞췄다(§6.8). 운영 코드·정책·테스트 1·2·4·5는 바꾸지 않았다. 3차 테스트는 CI에서 아직 실행되지 않았다.

> 후속 결과 (2026-12-23 기준): 이 문서는 2026-12-02 기록이며 SCRUM-64와 SCRUM-33은 같은 날 Jira 완료됐다. §4 F6의 "탈퇴 회원의 좋아요 행은 W13 탈퇴 처리 전까지 집계된다"는 이후 바뀌었다. 실제 탈퇴 `MemberWithdrawalService`(M-6, PR #53, 2026-12-04 병합)가 본인 좋아요를 삭제한다. 3차 테스트 3(`detail_concurrentSameViewerOverHttp_noDuplicateRowsAndConvergesAfterSequentialRead`)은 지금도 `PostEngagementCrossCheckIntegrationTest`에 있고, 조회 기록의 잠금 실패 건너뛰기(`PostViewService`)도 그대로다. 운영 QA(2026-12-17~18)에서 좋아요 누르기·취소·연타가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 6-9). 조회수 KST 경계와 동시성의 운영 재확인은 기록을 찾지 못했다.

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
| `@Testcontainers` 클래스 14개(팀 `PostEngagementIntegrationTest`, 새 `PostEngagementCrossCheckIntegrationTest` 포함) | 로컬 **NOT RUN**. 컨테이너 기동 가능성을 피하려고 `-Dtest`로 제외했다. CI(ubuntu-latest, Docker) 결과는 §6.1(`abac093`, 실패 1건)과 §6.7(`318eb65`, 전부 통과)에 적었다 |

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
3. 같은 비회원 쿠키, 같은 회원 토큰으로 상세를 HTTP로 동시에 8건씩 보낸다. 모든 응답이 200이고(비회원은 Set-Cookie 없음) 응답 viewCount는 가능한 범위(비회원 단계 0~1, 회원 단계 1~2) 안이며, 각 단계 직후 식별자별 행은 0~1개다(중복 없음). 이어서 경합 없는 순차 조회를 한 번씩 보내면 식별자별 정확히 1행, 합계 2행이 되고 순차 응답 viewCount(1, 2)가 DB 행 수와 같다. `PostViewService`는 잠금 실패 시 기록을 건너뛰는 것이 문서화된 계약이므로 동시 응답 각각에 이번 조회가 포함된다고는 단언하지 않는다(F4, §6.8)
4. KST 23:59:59.999999와 00:00:00.000000에서 회원·비회원 모두 날짜가 다른 2행이 생기고, 자정 이후 반복 조회는 새 행을 만들지 않는다. created_at의 마이크로초도 확인한다
5. 삭제 글(조회·좋아요 최다)이 섞여도 조회순·좋아요순이 개수 내림차순, 동률은 최신순이다. 페이지를 나눠도 순서가 같고, P-1·M-8 개수는 DB 행 수와 같다. M-7 receivedLikeCount=7, postCount=3

## 4. 발견 사항(마스터 검토 요청)

| ID | 분류 | 내용 | 상태 |
| --- | --- | --- | --- |
| F1 | 결함(CI 관찰) | `PostLikeService`가 InnoDB 교착을 처리하지 않아 `GlobalExceptionHandler(Exception)`이 500 `INTERNAL_ERROR`로 응답했다. 관찰 근거와 해석은 §6에 나눠 적었다 | **CI에서 관찰됨, 2차 작업에서 수정**(§6). 수정 후 CI 실행 `46788500740`에서 테스트 1 포함 전부 통과(§6.7). 1회 실행 결과이며 경합이 사라졌다는 증명은 아니다 |
| F2 | 테스트 공백 | `MutableClock.withZone()`이 시간대를 무시해 KST 변환 회귀를 통합 테스트가 잡지 못한다 | 단위 테스트로 보완했고 PASS |
| F3 | 관찰 | P-7 응답 likeCount는 커밋 전 시점의 개수라 동시 요청끼리 중복되거나 순서가 뒤바뀔 수 있다(1~N). 최종 공개 집계는 일치한다. 명세의 "조회 시 계산"과 모순되지 않는다 | 테스트 2가 범위만 확인한다 |
| F4 | 관찰 | 조회 기록은 잠금 실패를 건너뛰므로 드물게 응답 viewCount에 이번 조회가 빠질 수 있다. 클래스 주석에 기록된 의도된 절충이다. 1·2차의 테스트 3은 "모든 응답에 그 행이 포함"을 단언해 문서화된 계약보다 강했다 | 3차에서 테스트 3을 계약에 맞췄다: 200 응답, 식별자별 중복 행 없음, 순차 조회 뒤 개수 일치(§6.8). 이전 강한 단언은 CI `46786585749`·`46788500740`에서 PASS였지만 새 단언은 **CI 미실행·로컬 NOT RUN** |
| F5 | 정책 미결(D10) | 작성자 본인 조회도 센다. 같은 날 비회원 조회 뒤 로그인하면 2행이 된다. 쿠키 수명 24h는 KST 날짜와 독립이다(23:59 발급 쿠키는 다음 날에도 유효하고, 쿠키를 지우면 같은 날 추가 집계). 보관 기간도 정하지 않았다 | 새 테스트는 이 동작을 고정하지 않는다 |
| F6 | 범위 밖 | 탈퇴 회원의 좋아요 행은 W13 탈퇴 처리 전까지 P-1·M-7에 계속 집계된다(팀 문서화) | 해당 없음 |

## 5. 제약과 미해결 조건

- Testcontainers 테스트(팀 15건, 1차의 새 5건, 2차의 새 4건)는 로컬에서 실행하지 않았다(Docker 미사용). 통과 근거는 `318eb65`에 대한 CI 실행 `46788500740` 1회뿐이다(§6.7). 3차에서 바뀐 테스트 3은 로컬·CI 모두 아직 실행되지 않았다(§6.8).
- 새 테스트 1은 비결정적 경합 테스트다. 실패만으로는 교착의 증명이 아니다(다른 원인의 500, 행 수 불일치도 같은 방식으로 실패한다). 교착이라는 판단은 §6.1의 CI 로그 문구에 근거한다. 통과해도 결함이 없다는 증명은 아니다.
- 테스트 3은 동시 요청 단계에서 기록이 건너뛰어졌는지 구분하지 않는다. 순차 조회 뒤 수렴만 확인하므로 동시 단계에서 건너뛰기가 있었는지는 로그 WARN `post view was not recorded`로만 알 수 있다.
- 테스트 3(HTTP 동시 요청)은 MockMvc를 여러 스레드에서 쓴다. 요청·응답 객체가 호출마다 새로 만들어지므로 일반적으로 안전하다.
- push·PR·Jira/Notion 쓰기는 하지 않았다. 기존 DB·서버·KAMIS·OAuth에는 접근하지 않았다.

## 6. F1 후속: 관찰 근거, 원인 해석, 수정 (2차 작업)

### 6.1 관찰된 사실 (CI 실행 `46786585749`, `gh run view --log-failed`로 직접 확인)

- `Tests run: 334, Failures: 1, Errors: 0, Skipped: 0`. 실패는 `PostEngagementCrossCheckIntegrationTest.like_concurrentUnlikeAndRelikeSameMember_noServerErrorAndRowsMatchOutcomes` 1건이다. 같은 클래스의 나머지 4건과 팀 `PostEngagementIntegrationTest`(13건)는 통과했다.
- 실패 메시지: round 1에서 500 1건, round 2에서 500 2건. 본문은 모두 `INTERNAL_ERROR`다.
- 같은 시각 로그에 `CannotAcquireLockException: PreparedStatementCallback; SQL [INSERT INTO post_like ...]; Deadlock found when trying to get lock` 3건이 있다. 원인은 `MySQLTransactionRollbackException`이다.
- 따라서 "같은 회원의 취소·재좋아요 경합에서 `INSERT post_like`가 InnoDB 교착 희생이 되어 500이 났다"는 로그로 관찰된 사실이다. 테스트 실패만으로 교착이라고 판단한 것이 아니다.

### 6.2 해석 (관찰이 아님)

교착 경로는 InnoDB 상태 출력(`SHOW ENGINE INNODB STATUS`)으로 확인하지 않았다. 알려진 패턴으로 추정하면 다음과 같다. P-8 DELETE가 키 레코드를 X 잠금한다. 이때 P-7 INSERT 여러 건은 중복 검사 S 잠금을 기다린다. DELETE가 커밋하면 대기자들이 S 잠금을 함께 얻고 서로의 S(gap 포함) 잠금 때문에 삽입 의도 잠금을 얻지 못해 순환이 생긴다. 회원·게시글 `FOR SHARE`는 서로 호환이라 이 경합을 막지 못한다.

### 6.3 수정과 선택 이유

- `global/transaction/DeadlockRetryTransaction`: 작업을 `TransactionTemplate`의 새 트랜잭션에서 실행한다. 작업 SQL에서 MySQL 오류 **1213**이 날 때만, 그 시도의 롤백이 끝난 뒤 **새 트랜잭션**에서 처음부터 다시 실행한다. 최대 3회이며 5~20ms×시도 지터를 둔다.
  - 롤백된 트랜잭션 안에서 예외를 잡고 결과를 꾸며 돌려주지 않는다. 재시도는 잠금 순서(회원 → 게시글 → `post_like`)부터 다시 하고, 커밋된 현재 상태로 201/409/204/404를 정한다. 예: 다른 요청이 먼저 좋아요했으면 재시도는 409다.
  - 재시도 대상이 아닌 것: 잠금 대기 초과 1205(Connector/J가 SQLSTATE 40001로 보고하므로 SQLSTATE가 아니라 벤더 코드로 판별), 비즈니스 예외, 커밋 중 예외(결과를 알 수 없음), 롤백 실패, 바깥 트랜잭션이 이미 있는 호출(참여해 1회만 실행), 대기 중 인터럽트.
  - 3회 모두 교착이면 마지막 교착 예외를 던진다. 응답은 기존과 같은 500 `INTERNAL_ERROR`이고 커밋된 쓰기는 없다. 201/204를 주장하지 않는다.
- `PostLikeService.like/unlike`: `@Transactional`을 위 실행기로 바꿨다. 잠금 순서, 401/404/409 판정, UNIQUE, 한 트랜잭션 원자성은 그대로다.
- 택하지 않은 대안: 회원 행 `FOR UPDATE`로 같은 회원의 P-7·P-8을 직렬화하는 방법. 댓글 작성은 알림 수신자 회원 행을 `FOR SHARE`로 잠그고, 게시글 수정·삭제는 요청 회원 `FOR SHARE` 뒤 게시글 `FOR UPDATE`를 잡는다. 이 경로들과 대기 중인 X 요청이 섞이면 지금은 없는 3자 순환(삭제 → 댓글 → 좋아요 → 삭제)이 생길 수 있다. 그러면 희생자가 댓글·삭제 요청이 될 수 있어 다른 API에 500을 옮긴다. `post_like` 선행 `SELECT … FOR UPDATE`는 행이 없을 때 gap 잠금끼리 호환이라 같은 교착을 다시 만든다.
- 경합 비용: 정상 경로에서는 추가 잠금이 없다. 교착 시에만 같은 요청이 최대 2회 더 실행된다.

### 6.4 F4(조회 응답 포함 단언) 불안정성 평가

> 3차 작업에서 이 평가를 근거로 유지했던 강한 단언을 제거했다(§6.8). 아래는 2차 시점의 판단 기록이다.

`recordOncePerDay`는 자동 커밋 단일 `INSERT … SELECT … ON DUPLICATE KEY UPDATE`다. 같은 키 동시 요청에서 먼저 넣은 쪽은 다른 대기자를 기다리지 않는다. 그래서 잠금 실패로 건너뛰는 쪽은 대기자이고, 그 시점에는 첫 행이 이미 커밋되어 상세 응답에 포함될 것으로 본다. 다만 이는 분석이지 증명이 아니다. 잠금 대기 초과(50s, 테스트 future 제한 60s)나 테스트 밖 잠금 보유자가 있으면 문서화된 건너뛰기 때문에 응답에서 빠질 수 있다. 위험은 낮다고 판단해 단언을 약화하지 않았다. 실패하면 먼저 로그의 `post view was not recorded` WARN을 확인한다. WARN이 있으면 계약상 허용된 건너뛰기이고 테스트 단언을 재검토해야 한다. WARN이 없으면 결함이다.

### 6.5 추가 테스트

| 테스트 | 종류 | 로컬 |
| --- | --- | --- |
| `global/transaction/DeadlockRetryTransactionTest` 9건: 1회 교착 뒤 새 트랜잭션 재시도(시작·롤백·시작·커밋 순서, 상태 객체 2개), 3회 소진 시 원래 예외·커밋 0, 1205·원인 없는 잠금 실패·비즈니스 예외 비재시도, 1213만 교착으로 판별(40001 단독은 아님), 커밋 예외·롤백 실패 비재시도, 바깥 트랜잭션 1회, 인터럽트 중단, 시도 횟수 검증 | 단위 | PASS |
| `post/service/PostLikeServiceDeadlockRetryTest` 5건: 재시도마다 회원 → 게시글 잠금부터 다시 실행, 교착 뒤 중복이면 409·없음이면 404, 취소 소진 시 커밋 없음, 401/404/409 비재시도 | 단위(Mockito) | PASS |
| `post/PostLikeDeadlockRetryIntegrationTest` 4건: 실제 INSERT/DELETE 실행 **뒤** 합성 교착 예외(원인 1213)를 주입. 재시도가 201·likeCount 1·1행, 204·0행인지 본다. 같은 트랜잭션을 재사용하거나 롤백이 없었다면 409/404가 된다. 소진 시 500이며 행이 생기지 않거나 그대로 남는다. 주입 예외는 실제 InnoDB 교착이 아니고, 롤백은 Spring이 수행한다 | Testcontainers | **NOT RUN** |
| 기존 회귀 테스트 1(15라운드 경합) | Testcontainers | 수정 없이 유지. **NOT RUN** |

### 6.6 2차 로컬 검증 (2026-12-02, 같은 환경)

| 검사 | 결과 |
| --- | --- |
| `mvnw -B spotless:check test -Dtest=<Docker 불필요 17개 클래스>` | exit 0. 102 run, 0 failures, 0 errors, 0 skipped. 전체 테스트 소스 컴파일 포함 |
| `python scripts/hooks/test_hooks.py` | exit 0. 15건 OK |
| Testcontainers 클래스 전부 | **로컬 미검증**(Docker 미사용). CI 결과는 §6.7. 경합 테스트가 통과해도 교착이 사라졌다는 증명은 아니다. 수정 후에도 교착은 날 수 있고, 재시도로 흡수되면 WARN `deadlock, retrying`으로 남는다 |

### 6.7 CI 결과 (GitHub Actions, ubuntu-latest·Docker)

| 실행 | 커밋 | 결과 |
| --- | --- | --- |
| [`46786585749`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46786585749) | `abac093` (1차) | 334 run, 1 failure. 겹치는 좋아요·취소에서 MySQL 1213 `INSERT post_like` 교착과 HTTP 500 관찰(§6.1) |
| [`46788500740`](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46788500740) | `318eb65` (2차) | 352 run, 0 failures, 0 errors, 0 skipped. 그중 `PostEngagementCrossCheckIntegrationTest` 5건, `PostLikeDeadlockRetryIntegrationTest` 4건, `PostViewKstBoundaryTest` 9건 PASS |

해석과 한계:

- 2차 실행은 **CI 1회** 결과다. 경합 테스트 1은 비결정적이므로 이번 통과가 모든 경합에서 교착이나 500이 나지 않는다는 증명은 아니다. 재시도로 흡수된 교착이 있었는지는 WARN `deadlock, retrying` 로그로만 알 수 있으며 여기서는 집계하지 않았다.
- 재시도는 최대 3회로 제한된다. 교착이 연속 3회 나면 재시도가 소진되어 여전히 500 `INTERNAL_ERROR`가 난다(커밋 없음).
- 잠금 대기 초과(1205)는 재시도하지 않으므로 잠금 대기 초과에 의한 500은 여전히 가능하다.
- Testcontainers 테스트는 여전히 로컬에서 실행하지 않았다. CI 원본 로그는 이 문서에 싣지 않았다.

### 6.8 3차: 테스트 3을 문서화된 조회 기록 계약에 맞춤 (마스터 검토 반영)

- 지적: `detail_concurrentSameViewerOverHttp_oneRowAndEveryResponseCountsIt`가 모든 동시 응답 viewCount에 이번 조회 포함을 요구했다. `PostViewService`는 같은 키 동시 INSERT가 잠금 실패하면 기록을 건너뛰고 상세는 성공시킨다고 명시한다. 따라서 그 단언은 계약 위반이 아닌 동작에서도 실패할 수 있었다.
- 변경: 테스트를 `detail_concurrentSameViewerOverHttp_noDuplicateRowsAndConvergesAfterSequentialRead`로 바꿨다. 동시 요청 8건×2(비회원·회원)는 그대로 보낸다. 단언은 (1) 모든 응답 200, 비회원 Set-Cookie 없음, (2) 응답 viewCount가 가능한 범위 안, (3) 각 동시 단계 직후 식별자별 행 0~1개(중복 없음), (4) 경합 없는 순차 조회 뒤 식별자별 정확히 1행·합계 2행이고 순차 응답 viewCount가 DB 행 수와 같음이다.
- 바꾸지 않은 것: 운영 코드(`PostViewService` 포함), D10 등 정책, 좋아요 경합 회귀 테스트 1, 테스트 2·4·5.
- 한계: 새 단언은 "동시 요청 중 적어도 한 건은 기록된다"를 요구하지 않는다(계약이 보장하지 않으므로). 중복 행 방지는 UNIQUE 키와 `ON DUPLICATE KEY UPDATE`에 기대며 이 테스트는 그 결과를 행 수로 확인한다.

| 검사 (3차, 로컬 2026-12-02, 같은 환경) | 결과 |
| --- | --- |
| `mvnw -B spotless:check test -Dtest=<Docker 불필요 17개 클래스>` | exit 0. 102 run, 0 failures, 0 errors, 0 skipped. 바뀐 테스트 3을 포함한 전체 테스트 소스 컴파일 포함 |
| `python scripts/hooks/test_hooks.py` | exit 0. 15건 OK |
| `git diff --check` | exit 0 |
| 바뀐 테스트 3 (`PostEngagementCrossCheckIntegrationTest`, Testcontainers) | **로컬 NOT RUN**(Docker 미사용), **CI 미실행**(push하지 않음). §6.7의 CI 통과는 이전 커밋 `318eb65`의 강한 단언에 대한 결과이며 3차 변경의 근거가 아니다 |
