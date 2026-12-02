# SCRUM-79 이전 앱 버전 격리 재배포 점검

- 기준: 원격 `dev` `8f76b21`(PR #31), 브랜치 `ci/SCRUM-79-isolated-app-rollback`, 작성 2026-12-03
- 근거: [격리 복원 점검](SCRUM-79-isolated-restore.md) §4의 검증안. 그 문서와 기존 `deploy-stack-check`·`restore-check`의 스크립트·워크플로는 바꾸지 않았다.
- **상태: 작성과 로컬 정적 검사까지다. GitHub Actions에서 아직 한 번도 실행하지 않았으므로 이전 버전 재배포가 된다는 증거는 없다.**

## 1. 대상 버전

| 구분 | 소스 | 이미지 태그(실행마다) |
| --- | --- | --- |
| 현재 | PR head SHA(병합 커밋이 아니라 head를 체크아웃) | `agrihungry-be:rollback-<run>-<attempt>-current` |
| 이전 | `f55bc9d2e2ad566ad503b151f4ae2167b9510b9c`(PR #28 병합, 고정) | `agrihungry-be:rollback-<run>-<attempt>-previous` |

- 두 이미지에 `org.opencontainers.image.revision=<소스 SHA>` 라벨을 붙이고, SHA·태그·이미지 ID를 로그와 job summary에 남긴다. 이전 소스는 `git archive`로 러너 임시 디렉터리에 꺼낸다.
- 이전 이미지는 보관본이 아니라 **이번 실행에서 다시 빌드한 것**이다. 베이스 이미지·Maven 의존성은 실행 시점의 것이다.
- 정적 비교(`f55bc9d` ↔ `8f76b21`): `src/main/resources`(마이그레이션 9개 포함, 마이그레이션 tree `5155bf7`), `pom.xml`, `Dockerfile`, `.dockerignore`, `deploy/`, `mvnw`, `.mvn`의 git 객체 ID가 같다. 다른 것은 `src/main/java`(M-5)이며 그 밖의 차이는 테스트·문서·점검 파일이다.
- 점검은 두 커밋의 마이그레이션 tree가 다르면 빌드 단계에서 실패한다. 현재 이미지에 `PasswordController` 클래스가 있고 이전 이미지에 없는지도 확인한다(대조: 양쪽의 `AuthController`).

## 2. 추가한 파일

| 파일 | 내용 |
| --- | --- |
| `.github/workflows/app-rollback-check.yml` | `pull_request`(`main`·`dev`, 아래 paths)만. 워크플로 `app-rollback-check`, job `app-rollback`. 필수 체크 아님, `contents: read`, Secrets·아티팩트·레지스트리 게시 없음 |
| `scripts/ci/app-rollback-check.sh` | GitHub-hosted 러너의 `pull_request`가 아니면 시작하지 않는다. `deploy-stack-check.sh`의 함수를 `source`해 재사용 |

`paths`: `Dockerfile`, `.dockerignore`, `deploy/**`, `scripts/ci/deploy-stack-check.sh`, 위 두 파일. `src/**`는 넣지 않았으므로 앱 코드나 마이그레이션만 바꾼 PR에서는 이 점검이 돌지 않는다.

## 3. 점검이 확인하도록 만든 것 (실행 전)

FAIL이 하나라도 있으면 실패하고, UNKNOWN(확인하지 못함)도 성공으로 처리하지 않는다. 앞 단계가 실패하면 뒤 단계는 실행하지 않는다.

| 단계 | 확인 |
| --- | --- |
| build | PR head 체크아웃, 이전 커밋이 조상, 마이그레이션 동일, 두 이미지 빌드·식별 |
| deploy (8) | 게시 포트는 app의 `127.0.0.1:8080`뿐, 네트워크 배치, 외부 TCP 불가, 실행 이미지 = 현재, Flyway = 저장소 마이그레이션, db·redis UP |
| exercise (21) | 합성 계정 가입, 세션 A·B·C 로그인. A에서 M-5 변경 → DB `auth_version` 1, A 세션 승격·새 자격 증명. 변경 전 access 거부, B 재발급 거부·삭제, C는 옛 버전으로 남김. 옛 비밀번호 거부, 새 비밀번호로 세션 D |
| rollback (9) | app 정지 → 상태 기록 → `APP_IMAGE`만 바꿔 `up --no-deps app`. 헬스 UP, 새 app 컨테이너·이전 이미지. MySQL·Redis의 컨테이너 ID·시작 시각·볼륨·`server_uuid`·`run_id` 동일, Flyway 이력 전체 열·테이블 정의·회원/동의 행·Redis 인증 키/값 불변 |
| verify (29) | 현재 버전이 승격한 A와 로그인한 D의 재발급 성공, 옛 access 거부, 옛 버전 C 재발급 거부·삭제, 새 비밀번호 로그인 성공·옛 비밀번호 거부, M-5 경로 404, 변경 전 A refresh는 `AUTH_REFRESH_REUSED`로 거부되고 A 세션만 닫힘. 끝에서 같은 MySQL·Redis·Flyway 이력·테이블 정의·회원 행 재확인 |
| cleanup | 이 실행의 compose 프로젝트, 두 앱 이미지 태그, 작업 디렉터리만 삭제하고 잔여 0개 확인 |

## 4. 격리와 비밀 취급

- 프로젝트 이름은 `agrihungry-rollback-<run id>-<attempt>`. 계정은 `…@example.invalid`, DB·Redis·JWT 비밀과 계정 비밀번호는 실행마다 만든다.
- MySQL·Redis는 `internal` 네트워크에만 붙는다. app은 loopback 게시를 위해 IP masquerade를 끈 브리지에 하나 더 붙는다. 이 브리지는 방화벽이 아니다. 응답이 돌아올 경로를 없앨 뿐이고, app 컨테이너에서 러너 호스트(게이트웨이)에는 닿는다.
- 외부 접속 불가 확인은 세 컨테이너에서 `1.1.1.1:443` TCP 연결을 시도해 실패를 보는 것이다(대조: 러너의 같은 접속 성공, 컨테이너의 내부 접속 성공). 이미지 빌드·pull 단계는 인터넷을 쓴다.
- 비밀번호·access token·refresh 쿠키는 `::add-mask::` 후 권한 700 디렉터리의 파일로만 두고, `curl`에도 파일로 넘긴다. 응답 본문·헤더는 출력하지 않는다. 회원 행과 Redis 값은 sha256만 파일에 남긴다. 덤프는 만들지 않고 아티팩트를 올리지 않는다. 실패 시 진단 단계가 마스킹된 컨테이너 로그 끝부분을 출력한다.

## 5. 이전 버전의 한계와 실제 운영 복구 범위

- **이전 버전은 M-5(비밀번호 변경)를 지원하지 않는다.** 되돌린 동안 사용자는 비밀번호를 바꿀 수 없다. 이전 버전에 비밀번호 재설정 API도 없다.
- 현재 버전에서 바꾼 비밀번호와 올라간 `auth_version`은 DB에 남고, 앱을 되돌려도 옛 비밀번호는 돌아오지 않는다(점검이 확인하려는 것).
- 이전 버전은 M-5 시도 제한 키(`auth:rl:password:*`)를 읽지 않는다. 키는 TTL로 만료된다.
- 통과해도 **이 두 커밋 사이, 합성 계정의 인증 상태, 한 번의 앱 교체**에 대한 결과다. 다음은 보여 주지 않는다.
  - 운영 환경·EC2(보류 상태)의 롤백 절차, 담당자, 중단 시간, 무중단·혼합 버전 동시 실행, 처리 중이던 요청
  - 레지스트리에 보관한 이전 이미지의 존재·무결성(아직 레지스트리가 없다)
  - 마이그레이션이 다른 버전으로의 롤백, DB 되돌리기·백업 복원(복원은 `restore-check`의 별도 범위)
  - 게시글·댓글·이미지·알림·시세 등 인증 밖 데이터를 두 버전이 읽고 쓰는 호환성, R2·OAuth·KAMIS, 소셜 계정

## 6. 로컬 검증

Docker 데몬·MySQL·Redis·서버·운영 서비스에 접속하지 않았고 점검 단계를 실행하지 않았다.

| 검사 | 결과 |
| --- | --- |
| `bash -n` (LF 사본) | 통과 |
| ShellCheck 0.11.0 `-x` (LF 사본) | 새 스크립트 통과(사유를 적은 SC2016·SC2034 제외) |
| actionlint 1.7.12 (ShellCheck 연동, 전체 워크플로) | 통과 |
| `check_sources`를 실제 git 객체로 실행(기준 `8f76b21`) | 통과. 이전 SHA를 현재로 주면 실패 |
| 셸 함수 오프라인 시험(임시 스크립트, `docker`·`curl`은 호출되면 실패하도록 대체) | 요청 본문 JSON, 세션·쿠키 파싱, 응답 판정, FAIL·UNKNOWN 관문 23건 통과 |
| 러너 밖에서 스크립트 실행 | 시작 전에 종료 코드 2로 거부 |
| 두 버전 정적 비교 | §1 |

## 7. 아직 확인하지 못한 조건

첫 CI 실행에서 확인해야 한다.

- 두 이미지 빌드와 순차 배포가 30분 안에 끝나는지
- `internal` + masquerade 끈 브리지 구성에서 `127.0.0.1:8080` 게시가 동작하고 외부 접속이 실패하는지
- 이전 앱이 현재 버전이 쓴 DB·Redis 상태로 기동(`validate`)하고 §3의 응답이 나오는지. 특히 M-5 경로의 404 `RESOURCE_NOT_FOUND`는 정적 추론이다
- Redis 상태 해시용 Lua, 컨테이너 식별·스냅숏 명령이 실제 이미지에서 동작하는지

실패가 저장 상태 비호환(승격 세션 재발급, 옛 버전 세션 거부, 자격 증명 판정, Flyway·`validate`)에서 나오면 점검 기대값을 낮추지 말고 비호환으로 기록한다.

`f55bc9d`는 고정값이다. 이후 마이그레이션이 추가된 head에서 이 점검이 돌면 의도적으로 실패하며, 그때는 롤백 대상과 범위를 다시 정해야 한다.
