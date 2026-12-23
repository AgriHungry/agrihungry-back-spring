# SCRUM-23 Redis 장애 시 재발급 응답 확인 (2026-12-04)

BE `dev` `58fdcb9`에서 시작했다. FE SCRUM-23 인수의 보고(전용 Redis를 멈추면 A-5의 503 `AUTH_STATE_UNAVAILABLE`이 60,014ms 뒤에 와서 FE의 8초 제한이 먼저 끝남)를 확인하고 고쳤다. Jira·Notion(API v2)은 읽기만 했다. 운영 환경은 접속·배포·설정 변경하지 않았고 이 문서는 인수 판정이 아니다.

> 후속 결과 (2026-12-23 기준): 이 수정은 PR #45(`3fb6d15`, 2026-12-04)로 `dev`에 병합됐고, 현재 `application.yml`에 `spring.data.redis.timeout`·`connect-timeout` 2초가 그대로 있다. `application-prod.yml`과 `deploy/prod.env.example`에는 이 키를 덮어쓰는 항목이 없어 운영에서도 기본값 2초가 적용되는 구조다. Jira SCRUM-23(FE)은 2026-12-06에 완료됐다. 요약은 [README §9.1](../../README.md#91-redis-장애가-인증-재발급과-정상-세션에-미친-영향)에 있다. 이 문서의 "배포 HTTPS 확인은 하지 않았다"와 §8의 병합 CI 미확인은 그 날짜의 기록이며, 운영에서 Redis를 멈춰 재확인한 기록은 찾지 못했다.

## 1. 원인과 수정

| 문제 | 원인 | 수정 |
| --- | --- | --- |
| 장애 응답이 약 60초 | Redis 명령 제한 시간 미지정 → Lettuce 기본 60초 | `application.yml`에 `spring.data.redis.timeout: 2s`, `connect-timeout: 2s` |
| 회전 직후 연결이 끊기면 정상 세션이 401 `AUTH_REFRESH_REUSED`로 삭제됨 | Lettuce가 응답을 못 받은 명령을 재연결 뒤 다시 보낸다. 두 번째 실행이 방금 소비한 해시를 재사용으로 판정 | 회전 Lua: 현재 해시가 **이 호출의 새 해시**면 성공(1). 새 해시는 호출마다 새 난수라 클라이언트의 이전 토큰 재제시는 계속 재사용이다(유예시간 0 유지) |

응답 코드의 구분(회전 명령 전 실패 `AUTH_STATE_UNAVAILABLE`, 회전 명령 이후 `AUTH_REFRESH_OUTCOME_UNKNOWN`)은 바꾸지 않았다.

## 2. 측정

`RefreshRedisOutageIntegrationTest`: Testcontainers MySQL 8.4 + Redis 7.4, 앱과 Redis 사이에 테스트용 TCP 중계(`RedisFaultProxy`), MockMvc로 A-5 호출. 시간은 서버 처리 시간이며 실제 네트워크·브라우저 시간이 아니다. 장애는 중계가 만든 것이고 컨테이너 stop/pause가 아니다.

| 상황 | 응답 | 수정 전 | 수정 후 |
| --- | --- | --- | --- |
| Redis 무응답(연결 유지), 조회에서 대기 | `AUTH_STATE_UNAVAILABLE` | 60,010ms | 2,009ms |
| Redis 중단(연결 끊김·새 연결 즉시 닫힘) | `AUTH_STATE_UNAVAILABLE` | 60,007ms | 2,008ms |
| 앱에 Redis 연결이 없을 때 무응답 | `AUTH_STATE_UNAVAILABLE` | 60,105ms | 2,124ms |
| 회전은 실행됐고 응답이 없음 | `AUTH_REFRESH_OUTCOME_UNKNOWN` | 60,014ms | 2,016ms |
| 회전 요청이 늦게 도착 | `AUTH_REFRESH_OUTCOME_UNKNOWN` | 60,016ms | 2,017ms |
| 조회 성공 뒤 회전 전달 전에 중단 | `AUTH_REFRESH_OUTCOME_UNKNOWN` | 60,015ms | 2,019ms |
| 조회 1.5초 지연 + 회전 응답 없음 | `AUTH_REFRESH_OUTCOME_UNKNOWN` | 61,520ms | 3,523ms |
| 회전 실행 뒤 응답을 버리고 연결 끊음 | 수정 전 401 `AUTH_REFRESH_REUSED` → 수정 후 200 | 실패 | 통과 |

테스트가 함께 확인한 것:

- 503 응답에는 `Set-Cookie`가 없다.
- 회전 응답이 없던 경우 Redis에는 회전이 적용돼 있고, 이전 쿠키를 다시 내면 `AUTH_REFRESH_REUSED`다.
- 응답 시점에 미적용이던 회전이 뒤늦게 적용된다. **시간 초과는 회전이 없었다는 증거가 아니다.**
- 전달 전에 중단된 경우 포기한(시간 초과) 명령은 재연결 뒤 실행되지 않았다. 그래도 BE는 이를 구분하지 않고 결과 불명으로 답한다.

## 3. FE가 503에서 세션을 유지할 수 있는 조건

- 코드가 `AUTH_STATE_UNAVAILABLE`이면 그 **요청**은 회전 명령을 보내지 않았다(`AuthService#refresh`: 조회·회원 확인 실패만 이 코드). 같은 쿠키로 나중에 다시 시도할 수 있다.
- `AUTH_REFRESH_OUTCOME_UNKNOWN`, FE 자체 타임아웃, 연결 끊김, 코드 없는 503은 유지·자동 재시도 대상이 아니다.
- 따라서 FE의 8초 제한과 명시 재로그인 동작은 그대로 필요하다. BE의 2초는 8초를 보장하지 않는다(아래 4장).

## 4. 시간의 총합

| 구간 | 상한 | 근거 |
| --- | --- | --- |
| 연결이 있는 상태의 Redis 명령 하나 | 2초 | 측정. 재연결 대기·재전송은 호출자의 대기 안에 들어간다 |
| 재발급의 Redis 대기 합 | 약 4초(조회 2 + 회전 2) | 1.5초 + 2초 경로만 측정 |
| 새 연결 수립 | TCP 연결 2초 + 연결 초기화(명령 제한 2초) | 무응답 초기화만 측정(2.1초). TCP 연결 자체가 응답 없는 경우는 측정하지 않았다 |
| Redis 재시작 직후 스크립트 미적재 | 스크립트당 명령 두 번(`EVALSHA` → `EVAL`) | 코드 구조. 매번 2초에 가깝게 늦는 극단에서는 합이 8초에 이를 수 있다. 측정하지 않았다 |
| MySQL 회원 확인 | 설정 없음(Hikari 기본 연결 획득 30초) | 이 작업에서 바꾸지 않았다. **MySQL 장애의 재발급은 FE의 8초를 넘을 수 있다** |

## 5. 전역 값의 영향

이 저장소의 Redis 사용처는 인증 세션(A-4~A-6, 모든 Bearer 인증), 요청 제한(A-1·A-2·A-4·A-10·M-5), 비밀번호 재설정(A-10~A-12), M-5 세션 승격, SSE 인증 재확인, actuator health다.

- 2초를 넘는 Redis 지연(예: 느린 디스크의 AOF 지연, 메모리 압박)은 이제 실패다. 재발급 회전에서 나면 사용자는 재로그인해야 한다. FE는 8초에 이미 포기하므로 새로 잃는 구간은 2~8초 지연이다. 다른 API는 2~60초 지연이 503이 된다.
- 시간 초과 뒤에도 보낸 명령은 적용될 수 있다: 로그인 세션이 남을 수 있고(TTL), 로그아웃은 503이어도 폐기됐을 수 있고, 요청 제한 횟수가 올라가 있을 수 있고, A-12 증명이 소비됐을 수 있다. 기존에도 같은 성질이며 빈도만 늘 수 있다.
- SSE: Redis가 멈추면 15초 확인 지연 상한보다 먼저 확인 오류로 닫힌다.
- 값을 바꾸려면 환경 변수 `SPRING_DATA_REDIS_TIMEOUT`·`SPRING_DATA_REDIS_CONNECTTIMEOUT`(Spring 기본 바인딩)으로 덮을 수 있다. 운영 env 파일에 이미 같은 이름이 있는지는 확인하지 않았다.

## 6. 남은 것

- **재전송의 다른 영향(코드 판독만, 재현·수정하지 않음).** 응답 전 연결 끊김 뒤 재전송이면: A-11 검증은 성공 직후 `RESET_CODE_INVALID`(불일치는 실패 횟수 2회)로, A-12 증명 소비는 `RESET_TOKEN_INVALID`로 보일 수 있다. 요청 제한 예약은 두 번 세고 환급은 두 번 빠질 수 있다. M-5 승격은 거짓(재로그인 필요)으로, 재사용 판정은 401 `AUTH_UNAUTHORIZED`로 바뀔 수 있다. 라이브러리 재전송을 전역으로 끌지는 별도 결정이다.
- 긴 중단 뒤에는 Lettuce의 재연결 간격(지수 증가) 때문에 Redis 복구 직후에도 잠시 `AUTH_STATE_UNAVAILABLE`이 이어질 수 있다. 긴 중단의 복구 시간은 측정하지 않았다.
- 첫 연결 전에 여러 요청이 동시에 무응답 Redis를 기다리는 경우의 누적 지연은 측정하지 않았다.
- 실제 컨테이너 stop/pause + 실행 jar, FE 브라우저 시나리오 7 재실행, 배포 HTTPS 확인은 하지 않았다.

## 7. 검증 명령과 결과

| 명령 | 결과 |
| --- | --- |
| `./mvnw -B -ntp test -Dtest=RefreshRedisOutageIntegrationTest` (운영 코드 수정 전) | 8개 중 8개 실패(위 ‘수정 전’) |
| `./mvnw -B -ntp spotless:apply test -Dtest=RefreshRedisOutageIntegrationTest` (수정 후) | 8개 통과, 실패·건너뜀 0 |
| `./mvnw -B -ntp verify` (수정 후 전체, 로컬) | **결과 없음.** 시스템 메모리 부족으로 실행 환경이 중단했다. 코디네이터 결정으로 로컬 컨테이너 검증은 더 하지 않았다 |
| CI `ci` 실행 47245373989 (PR #45 head `8b025c7`를 당시 `dev` `0debaff`에 병합한 `4d24bf9`, `./mvnw -B verify`) | 성공. 726개 실행, 실패·오류 0, 건너뜀 1(`RealSamplePriceAcceptanceIntegrationTest`, 실제 표본 파일 없음). `RefreshRedisOutageIntegrationTest` 8개 통과(무응답 2,004ms·중단 2,004ms·연결 전 무응답 2,046ms·두 번 대기 3,506ms), `AuthIntegrationTest`·`NotificationStream*`·`PasswordContractAcceptanceIntegrationTest` 등 기존 인증·SSE 회귀 통과 |

## 8. 최신 `dev` 반영 (2026-12-04)

- `origin/dev` `7dbb310`(SCRUM-36 #46 프로필 이미지 삭제 재시도, SCRUM-37 #47 팔로우 인수 문서)을 충돌 없이 병합했다. `application.yml`은 서로 다른 구역(`spring.data.redis` / `app.profile-image`·`app.price`)이라 자동 병합됐다.
- 새로 들어온 운영 코드(`ProfileImageCleanup*`, `PriceDataOrigin` 등)는 Redis를 쓰지 않는다. 운영 코드의 Redis 사용처는 여전히 `AuthSessionStore`·`AuthRateLimiter`·`PasswordResetStore` 셋뿐이고 블로킹 명령·pub/sub은 없어 2초 명령 제한과 충돌하는 장기 대기 명령은 없다. 앱 컨테이너 healthcheck는 없어 actuator health의 Redis 지연이 재시작으로 이어지지 않는다.
- 2초를 넘는 Redis 지연의 운영 영향(5장 재확인): Bearer 인증이 필요한 모든 API(`AccessAuthenticator`의 세션 조회, 팔로우·프로필 이미지·게시글 쓰기 포함)와 A-1·A-2·A-4~A-6·A-10~A-12·M-5가 503 `AUTH_STATE_UNAVAILABLE`(재발급 회전 이후는 `AUTH_REFRESH_OUTCOME_UNKNOWN`)이 된다. 이전에는 60초 안에 끝나면 성공이었다. 시간 초과 뒤에도 명령은 적용될 수 있다(로그인 세션 생성, 로그아웃 폐기, 요청 제한 계수, A-12 증명 소비, M-5 승격).
- 병합 결과(`7dbb310` 포함)는 CI로 다시 확인하지 않았다. 푸시하면 PR #45의 `ci`가 새 병합 기준으로 다시 돈다. 2초 값을 운영에서 그대로 쓸지, 운영 env에 같은 키가 있는지는 확인·결정하지 않았다.
