# SCRUM-79 이전 앱 버전 격리 재배포 점검

- 기준: 원격 `dev` `8f76b21`(PR #31), 브랜치 `ci/SCRUM-79-isolated-app-rollback`, 작성 2026-12-03
- 근거: [격리 복원 점검](SCRUM-79-isolated-restore.md) §4의 검증안. 그 문서, `restore-check`의 스크립트, 기존 두 워크플로는 바꾸지 않았다. `deploy-stack-check.sh`는 헬스 조회를 `fetch_health()` 함수로 뺀 것만 바꿨다(기본 주소·`curl` 인자는 같다).
- 2026-12-03 독립 검토 반영: 앱이 붙던 게시용 브리지(IP masquerade 끔)와 공용 IP에 접속해 보던 확인을 없애고, §4의 구성으로 바꿨다.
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

기존 `scripts/ci/deploy-stack-check.sh`에는 `fetch_health()`를 추가했다. 이 파일이 바뀌었으므로 같은 PR에서 `deploy-stack-check`와 `restore-check`도 paths 조건으로 함께 돈다.

`paths`: `Dockerfile`, `.dockerignore`, `deploy/**`, `scripts/ci/deploy-stack-check.sh`, 위 두 파일. `src/**`는 넣지 않았으므로 앱 코드나 마이그레이션만 바꾼 PR에서는 이 점검이 돌지 않는다.

## 3. 점검이 확인하도록 만든 것 (실행 전)

FAIL이 하나라도 있으면 실패하고, UNKNOWN(확인하지 못함)도 성공으로 처리하지 않는다. 앞 단계가 실패하면 뒤 단계는 실행하지 않는다.

| 단계 | 확인 |
| --- | --- |
| build | PR head 체크아웃, 이전 커밋이 조상, 마이그레이션 동일, 두 이미지 빌드·식별 |
| deploy (11) | 기동 전: compose 해석의 네트워크·게시 포트, Docker Engine 26 이상(실패하면 스택을 띄우지 않음). 기동 후: §4의 격리 확인 5개, 실행 이미지 = 현재, Flyway = 저장소 마이그레이션, db·redis UP |
| exercise (21) | 합성 계정 가입, 세션 A·B·C 로그인. A에서 M-5 변경 → DB `auth_version` 1, A 세션 승격·새 자격 증명. 변경 전 access 거부, B 재발급 거부·삭제, C는 옛 버전으로 남김. 옛 비밀번호 거부, 새 비밀번호로 세션 D |
| rollback (9) | app 정지 → 상태 기록 → `APP_IMAGE`만 바꿔 `up --no-deps app`. 헬스 UP, 새 app 컨테이너·이전 이미지. MySQL·Redis의 컨테이너 ID·시작 시각·볼륨·`server_uuid`·`run_id` 동일, Flyway 이력 전체 열·테이블 정의·회원/동의 행·Redis 인증 키/값 불변 |
| verify (33) | 새 app 컨테이너에 §4의 격리 확인 5개 반복. 현재 버전이 승격한 A와 로그인한 D의 재발급 성공, 옛 access 거부, 옛 버전 C 재발급 거부·삭제, 새 비밀번호 로그인 성공·옛 비밀번호 거부, M-5 경로 404, 변경 전 A refresh는 `AUTH_REFRESH_REUSED`로 거부되고 A 세션만 닫힘. 끝에서 같은 MySQL·Redis·Flyway 이력·테이블 정의·회원 행 재확인 |
| cleanup | 이 실행의 compose 프로젝트, 두 앱 이미지 태그, 작업 디렉터리만 삭제하고 잔여 0개 확인 |

## 4. 격리와 비밀 취급

- 프로젝트 이름은 `agrihungry-rollback-<run id>-<attempt>`. 계정은 `…@example.invalid`, DB·Redis·JWT 비밀과 계정 비밀번호는 실행마다 만든다.
- app·MySQL·Redis는 이 실행의 Docker `internal` 브리지 `<프로젝트>_backend` 하나에만 붙는다. `compose.isolation.yaml`(실행 중에 생성)이 app의 `127.0.0.1:8080` 게시를 `ports: !reset []`로 없애므로 어떤 컨테이너도 호스트 포트를 게시하지 않는다. 운영용 `deploy/compose.prod.yaml`은 바꾸지 않았다.
- 러너의 헬스·API 요청은 app 컨테이너의 그 네트워크 주소(`http://<사설 IPv4>:8080`)로 직접 간다. 주소는 요청할 때마다 `docker inspect`로 읽고 RFC 1918이 아니면 요청하지 않으며, `curl --noproxy '*'`를 쓴다.
- 격리 확인(deploy에서 기동 후, verify에서 새 app 컨테이너에 대해 다시):

  | 확인 | 보는 것 |
  | --- | --- |
  | 네트워크 | 프로젝트의 네트워크가 하나, `bridge`·`Internal=true`·IPv6 끔·프로젝트 라벨. 세 컨테이너의 소속이 그것뿐이고, 붙은 컨테이너도 그 셋뿐 |
  | 게시 포트 | 세 컨테이너의 `HostConfig.PortBindings`·`NetworkSettings.Ports`에 호스트 바인딩 없음, `PublishAllPorts=false` |
  | 컨테이너 경로 | 각 컨테이너의 `/proc/net/route`에 직결 경로만 있고 기본 경로·게이트웨이 경로가 없음 |
  | 러너 경로 | `ip -4 route get <app 주소>`가 `br-<네트워크 ID 앞 12자>`에 직결 |
  | 내부 접속 | app→`mysql:3306`, app→`redis:6379` TCP 성공 |

- internal 네트워크에는 기본 경로가 설정되지 않고, 호스트는 컨테이너 IP에 직접 접속할 수 있다는 것은 [Docker 문서](https://docs.docker.com/reference/cli/docker/network/create/)의 설명이다. 이 러너에서의 동작은 위 확인이 CI에서 판정한다.
- 외부 송신이 막혔다는 판단은 위 구성(internal 네트워크 하나, 컨테이너에 외부로 가는 IPv4 경로 없음, IPv6 끔, 게시 포트 없음)에 근거한다. **공용 주소나 외부 서비스에 접속을 시도하지 않으므로 패킷 수준의 차단을 실측한 것은 아니다.** 러너의 방화벽 규칙은 읽거나 바꾸지 않는다.
- internal 네트워크의 컨테이너는 같은 브리지에 있는 러너 호스트의 주소에는 닿을 수 있다(러너→app 접속에 쓰는 경로다). 러너에서 모든 주소로 열린 서비스가 있으면 컨테이너가 접속할 수 있고, 그 서비스가 중계(프록시 등)를 하면 그 경로는 막지 못한다. 컨테이너 DNS는 Docker 내장 이름 서버를 쓰며, internal 네트워크의 질의를 외부로 전달하던 결함(CVE-2024-29018) 때문에 Engine 26 미만이면 실패한다.
- 외부 경로가 필요한 단계는 러너 자체에서 하는 이미지 빌드와 MySQL·Redis 이미지 pull이고, 검증 스택의 컨테이너가 뜨기 전이다.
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

Docker 데몬·MySQL·Redis·서버·운영 서비스에 접속하지 않았고 점검 단계를 실행하지 않았다. `docker compose config`도 실행하지 않았다.

| 검사 | 결과 |
| --- | --- |
| `bash -n` (LF 사본, `scripts/ci/*.sh`) | 통과 |
| ShellCheck 0.11.0 (LF 사본) | `app-rollback-check.sh`는 `-x`로 통과(사유를 적은 SC2016·SC2034 제외). `deploy-stack-check.sh` 단독 검사의 SC2016 안내 3건은 변경 전과 같음 |
| actionlint 1.7.12 (ShellCheck 연동, 전체 워크플로) | 통과 |
| 셸 함수 오프라인 시험(임시 스크립트, `docker`·`dc`·`curl`·`ip`는 셸 함수로 대체) 76건 | 통과. compose 해석·게시 포트·경로표·사설 주소·러너 경로 판정의 정상/거부/판정 불가, 네트워크 구성 확인의 거부 사례, `wait_app_ready`·`request`가 app 내부 주소를 쓰고 사설이 아닌 주소에는 `curl`을 부르지 않음, 덮어쓰기 파일 생성, `deploy-stack-check.sh`의 기본 헬스 주소 유지 |
| 러너 밖에서 스크립트 실행 | 시작 전에 종료 코드 2로 거부 |
| 두 버전 정적 비교 | §1 |

대체 함수의 출력은 Docker·`ip`의 형식을 가정해 만든 것이다. 실제 출력 형식은 CI에서만 확인된다. `check_sources`는 이번에 바꾸지 않았고 다시 실행하지 않았다(첫 작성 때 `8f76b21` 기준으로 통과, 이전 SHA를 현재로 주면 실패).

## 7. 아직 확인하지 못한 조건

첫 CI 실행에서 확인해야 한다.

- 두 이미지 빌드와 순차 배포가 30분 안에 끝나는지
- 러너에서 `internal` 브리지의 app 내부 주소로 접속되는지, `!reset`을 포함한 compose 해석이 §4의 jq 판정을 통과하는지
- 실제 세 컨테이너의 네트워크 소속·포트 상태·`/proc/net/route`, 러너의 `ip route get` 출력이 §4의 기대와 같은지
- 외부 경로가 전혀 없는 상태에서 현재·이전 앱이 `prod` 프로필로 기동하는지
- `fetch_health()`를 뺀 뒤에도 `deploy-stack-check`·`restore-check`가 이전처럼 통과하는지
- 이전 앱이 현재 버전이 쓴 DB·Redis 상태로 기동(`validate`)하고 §3의 응답이 나오는지. 특히 M-5 경로의 404 `RESOURCE_NOT_FOUND`는 정적 추론이다
- Redis 상태 해시용 Lua, 컨테이너 식별·스냅숏 명령이 실제 이미지에서 동작하는지

실패가 저장 상태 비호환(승격 세션 재발급, 옛 버전 세션 거부, 자격 증명 판정, Flyway·`validate`)에서 나오면 점검 기대값을 낮추지 말고 비호환으로 기록한다.

`f55bc9d`는 고정값이다. 이후 마이그레이션이 추가된 head에서 이 점검이 돌면 의도적으로 실패하며, 그때는 롤백 대상과 범위를 다시 정해야 한다.
