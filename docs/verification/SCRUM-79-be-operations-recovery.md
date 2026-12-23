# SCRUM-79 BE 운영·복구 검토

> 후속 결과 (2026-12-23 기준): 아래 "배포 절차서·Dockerfile·배포 워크플로 없음"과 "운영/통합 환경 미검증"은 2026-12-02 검토 시점의 기록이며 그대로 둔다. 이후 Dockerfile·`deploy/`(`compose.prod.yaml`은 Redis `--maxmemory`와 `noeviction`·AOF를 지정)·배포 문서([SCRUM-52](../deployment/SCRUM-52-deployment-preparation.md)·[SCRUM-76](../deployment/SCRUM-76-ec2-https-deployment.md))가 추가돼 운영 EC2가 가동 중이다. 격리 복원·앱 롤백 점검은 PR CI에서 실행돼 왔고([격리 복원](SCRUM-79-isolated-restore.md)·[앱 롤백](SCRUM-79-isolated-app-rollback.md)의 후속 결과), 2026-12-11 운영 배포에서는 점검 조건 오판으로 자동 복원이 실제로 동작해 조건을 고쳐 재배포했다([Notion 52](https://app.notion.com/p/43e790e5641881d4b762e6e7d9340b99)). Redis 장애 시 재발급 응답은 [SCRUM-23 기록](SCRUM-23-redis-outage.md)(PR #45)에서 보강했다. 운영 EC2에서의 실제 백업 복원 훈련과 백업 주기·RPO·RTO는 [README 15장](../../README.md#15-회고-및-개선-방향)에 남은 과제로 적혀 있다. §3의 "마이그레이션 9개"는 작성 시점 값이며 현재는 24개다.

- 기준: `origin/dev` `0a99ecb`, 검토일 2026-12-02, 담당 Lee
- 범위: 설정·소스·README·마이그레이션 읽기. 코드·설정은 바꾸지 않았고, 운영 환경 접속·`.env`·비밀 값 열람·실제 백업/복원은 하지 않았다. 이 문서 작성자는 build·test·앱 실행을 하지 않았다(§7의 로컬 런타임 증거는 Codex 별도 확인).
- 절차: 저장소에 `CLAUDE.md`·`AGENTS.md`는 없다. 상위 작업 공간 `CLAUDE.md`를 확인했다. ECC는 BE에 설치돼 있지 않아 `agrihungry-ml/.claude`의 고정본(revision `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`, `verification-loop/SKILL.md`)을 읽고 대상 환경 검증을 로컬 확인과 분리해 보고하는 규칙을 적용했다.

## 결론

| 항목 | 상태 |
| --- | --- |
| 운영 설정 골격(`prod`, 환경 변수 주입) | 저장소에 있음. 일부 누락은 기동 실패로 드러나지 않음(§1) |
| 배포·백업·복원·롤백 절차서 | README에 **없음**. Dockerfile·배포 워크플로도 없음 |
| 로컬 격리 런타임(health, Flyway, Redis 정책) | Codex 확인(§7) |
| 운영/통합 환경, 실제 복원 | **미검증** (SCRUM-54 통합 환경 필요, §8) |

경로 약어: `R` = `src/main/resources`, `J` = `src/main/java/com/agrihungry`.

## 1. `prod` 프로필

- `SPRING_PROFILES_ACTIVE` 미지정 시 `local`이다(`R/application.yml:6`). 운영은 `prod`를 명시해야 한다. `local`이 함께 활성화되면 시드 위치(`classpath:db/seed`, 현재 `.gitkeep`뿐)와 local 전용 저장소가 허용된다.
- `R/application-prod.yml`이 정하는 것은 로그 레벨 INFO, 쿠키 `secure: true`, 이미지 저장소 두 개의 기본 `none`이다. 비밀 값은 EC2 env 파일(`docker run --env-file`)로 주입한다고 주석에 적혀 있다.
- 기본값이 없는 `DB_URL`·`DB_USERNAME`·`DB_PASSWORD`·`JWT_SECRET`은 반드시 줘야 한다. 반면 `REDIS_HOST`(`localhost`), `REDIS_PASSWORD`(빈 값), `CORS_ALLOWED_ORIGINS`(`http://localhost:5173`)는 기본값이 있어 누락이 설정 단계에서 걸리지 않는다.
- 쿠키·CORS·프록시 위험은 [SCRUM-75 검토](SCRUM-75-auth-deployment-review.md) §4를 따른다.

## 2. 환경 변수 이름 (값은 읽지 않음, 근거 `R/application.yml`·`.env.example`)

| 구분 | 이름 | 비고 |
| --- | --- | --- |
| 실행 | `SPRING_PROFILES_ACTIVE`, `SERVER_PORT` | |
| MySQL | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | 예시 URL은 `connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true` 포함 |
| compose 전용 | `MYSQL_ROOT_PASSWORD`, `MYSQL_PORT` | |
| Redis | `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | |
| 인증·웹 | `JWT_SECRET`(비밀), `AUTH_TRUSTED_PROXIES`, `CORS_ALLOWED_ORIGINS`, `AUTH_COOKIE_SECURE`(local 전용) | |
| 외부 API | `KAMIS_API_KEY` | |
| 프로필 이미지 | `IMAGE_STORAGE`, `IMAGE_LOCAL_DIRECTORY`, `COMMUNITY_IMAGE_BASE_URL`, `R2_ACCOUNT_ID`, `R2_BUCKET`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `R2_ENDPOINT` | 키 2개는 비밀 |
| 게시글 이미지 | `POST_IMAGE_STORAGE`, `POST_IMAGE_LOCAL_DIRECTORY`, `POST_IMAGE_PUBLIC_BASE_URL`, `POST_IMAGE_R2_ACCOUNT_ID`, `POST_IMAGE_R2_BUCKET`, `POST_IMAGE_R2_ACCESS_KEY_ID`, `POST_IMAGE_R2_SECRET_ACCESS_KEY`, `POST_IMAGE_R2_ENDPOINT`, `POST_IMAGE_MAINTENANCE_ENABLED` | 키 2개는 비밀 |

## 3. MySQL·Flyway

- README·`compose.yaml`: MySQL 8.4, `utf8mb4`/`utf8mb4_0900_ai_ci`, `+09:00`. compose는 로컬 개발용이며 운영 DB 설정의 증거가 아니다.
- 스키마는 Flyway(`R/db/migration`, 9개)만 관리하고 JPA는 `ddl-auto: validate`다(`R/application.yml:13-23`). 별도 Flyway 옵션이 없어 앱 기동 시 기본 설정으로 마이그레이션한다.
- 되돌리는(undo) 스크립트는 없다. 적용된 파일은 수정하지 않고 더 높은 버전을 추가한다(`docs/db/follow.md`, 순서 주의는 `docs/db/community.md`).
- `V202612021000`은 `post_image`의 FK 해제·컬럼 변경·데이터 `UPDATE`·제약 추가·새 테이블을 여러 문장으로 수행한다. MySQL DDL은 트랜잭션으로 되돌릴 수 없으므로(일반 특성에서의 추론) 중간 실패는 부분 적용을 남길 수 있다.
- 현재 로컬은 한 계정이 Flyway와 앱을 겸한다(`docs/db/price.md`). 운영 계정 분리·권한은 미확정이다.

## 4. Redis

- `compose.yaml`: Redis 7.4, `--maxmemory-policy noeviction`, `--appendonly yes`. 인증 세션 allowlist와 요청 제한 카운터를 저장한다(`J/auth/session/AuthSessionStore.java`, `J/auth/ratelimit/AuthRateLimiter.java`).
- 앱 설정·코드에서 서버의 `noeviction`을 강제하거나 확인하는 부분은 찾지 못했다. 운영 서버에서 직접 확인해야 한다.
- 세션이 없으면 401, Redis 오류는 503이며 통과시키지 않는다. 유실된 세션은 복구하지 않고 다시 로그인한다(`docs/db/member-auth.md` §2).
- **추론(재현 안 함)**: 과거 AOF·스냅샷을 되살리면 그 뒤 로그아웃·재사용 감지로 폐기한 세션이 다시 유효해질 수 있다. 복구 때는 Redis를 비운 채 시작해 전원 재로그인하는 쪽을 권장한다. 요청 제한 카운터도 초기화된다.

## 5. Health

- 노출 endpoint는 `health`, `info`뿐이다(`R/application.yml:45-49`). README의 확인 방법은 `GET /actuator/health` → `UP`.
- 상세 표시·liveness/readiness 설정과 커스텀 indicator는 없다. 기본 구성의 DB·Redis indicator가 합산될 것으로 보지만, 의존성 중단 시 응답은 이 검토에서 확인하지 않았다.
- `UP`은 Redis `noeviction`, R2 접근, CORS·쿠키 설정을 증명하지 않는다.

## 6. 이미지 저장소

- 두 저장소 모두 기본 `none`(프로필 업로드 503, 게시글 이미지 꺼짐). 운영에서 `local`은 기동 거부, `r2`는 필수 값이 없으면 기동 거부다(`J/image/config/ImageConfig.java`, `PostImageConfig.java`). 생성 시 네트워크 호출이 없어 기동 성공이 R2 접근을 뜻하지 않는다.
- 프로필은 공개 URL 접두어 `COMMUNITY_IMAGE_BASE_URL`이 필요하다. 게시글 이미지는 별도의 **비공개** 버킷과 `POST_IMAGE_PUBLIC_BASE_URL`(API origin)을 쓰며, 같은 버킷·엔드포인트면 기동을 거부한다(`docs/db/post-image.md`).
- 객체는 MySQL 백업에 포함되지 않는다. 프로필 교체·해제는 커밋 뒤 이전 객체를 지우고, 게시글 이미지는 작업자(기본 1분)가 만료·취소·해제분을 지운다.
- **추론(재현 안 함)**: DB만 과거 시점으로 복원하면 (a) 그 뒤 삭제된 객체를 가리키는 행, (b) 그 뒤 올라온 고아 객체가 생긴다. 특히 (c) 백업 당시 임시였다가 나중에 첨부된 이미지는 복원 DB에서 만료 임시 행이 되어 작업자가 **객체를 삭제**할 수 있다. 복원본·복제본은 `POST_IMAGE_MAINTENANCE_ENABLED=false`와 `POST_IMAGE_STORAGE=none` 또는 격리 버킷으로 먼저 띄워 대조해야 한다. 프로필 저장소도 운영 버킷과 분리한다.
- 자동 DB↔객체 대조 도구는 찾지 못했다. D11의 R2/DB 복구는 마이그레이션 주석(`V202612011800`)상 미정으로 남아 있다.

## 7. 로컬 런타임 증거 (Codex 독립 확인, 작성자는 재현하지 않음)

Orca 메시지 `msg_40a6f4763225`로 전달받았다. 대상은 loopback의 기존 격리 런타임, BE `424d449`다.

| 항목 | 결과 |
| --- | --- |
| actuator health | `UP` |
| Flyway | 성공 9건, 실패 0건 |
| Redis | `PONG`, 실제 `maxmemory-policy` = `noeviction` |

`git diff --stat 424d449..0a99ecb`는 `docs/` 3개 파일뿐임을 작성자가 확인했다. 이 증거는 운영·통합 환경이나 백업 복원의 증거가 아니다.

## 8. 복구 전제와 롤백 구분

**D28/D29**(Codex 전달, Notion row `428790e5-6418-817d-82c1-fb2ad8c07809`, 작성자는 재조회하지 않음): 단일 EC2 + 외부 백업/복원 훈련 **조건부 승인**. 정확한 사양·주기·담당자는 미정이다.

복구 전제(아직 충족 확인 안 됨):

- [ ] EC2 외부에 있는 MySQL 백업과 그 시점의 앱 revision·`flyway_schema_history` 버전 기록
- [ ] R2 두 버킷의 보존·복구 방법(객체 버전 관리 또는 별도 사본)과 DB 백업 시점의 대응
- [ ] env 파일·`JWT_SECRET` 등 비밀 값의 저장소 밖 보관과 접근 권한자 (`JWT_SECRET`이 바뀌면 기존 access token은 무효)
- [ ] 격리된 복원 대상(별도 DB·Redis·버킷)과 §6의 작업자 차단
- [ ] 백업 주기·허용 유실(RPO)·복구 시간(RTO)·실행 담당자 결정

| 구분 | 되돌리는 것 | 되돌리지 못하는 것·조건 |
| --- | --- | --- |
| 앱 롤백(이전 이미지/JAR) | 코드 | DB 스키마·데이터·객체. 이전 버전이 새 스키마에서 동작하는지 확인 필요(`validate`, Flyway의 미래 버전 처리, 새 컬럼·nullable 변화) |
| 설정 롤백(env 파일) | 환경 변수, 재기동 후 반영 | 이미 저장·삭제된 데이터 |
| 스키마 수정 | 새 상위 버전 마이그레이션(forward fix) | undo 스크립트 없음. 이력·적용 파일 임의 수정 금지 |
| DB 복원 | 백업 시점의 MySQL | 이후 쓰기 유실, R2·Redis와 불일치. 탈퇴·비밀번호 상태(`authVersion`)도 과거로 돌아가므로 Redis를 비워야 함 |
| Redis 초기화 | — | 전체 로그아웃, 요청 제한 초기화 |

## 9. SCRUM-54 통합 환경에서만 검증 가능한 항목 (모두 NOT PERFORMED)

- [ ] 실제 EC2에서 활성 프로필 `prod`, 필수 환경 변수 주입, 기동 로그에 비밀 값 없음
- [ ] 운영 MySQL 버전·콜레이션·시간대, Flyway 적용 이력, 계정 권한
- [ ] 운영 Redis의 `noeviction`, 메모리 상한·감시, 인증, 영속화, 재시작·장애 시 503과 복귀
- [ ] 배포 주소의 health 응답, 의존성 중단 시 `DOWN`, 외부 노출 범위, 모니터링 연동
- [ ] 실제 R2 두 버킷의 토큰 범위·비공개 설정, 업로드·조회·삭제
- [ ] HTTPS·도메인·프록시 뒤 CORS·쿠키·클라이언트 IP(SCRUM-75 §7, SCRUM-76)
- [ ] 외부 백업에서 격리 환경으로의 **실제 복원 훈련**, DB↔객체 대조, 소요 시간 측정
- [ ] 직전 버전으로의 앱 롤백 리허설
