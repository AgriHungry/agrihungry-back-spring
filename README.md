# agrihungry-back-spring

AgriHungry 백엔드. 농산물 가격 조회·예측, 커뮤니티, 영농 인증 챌린지, 생성형 AI 농사 도우미(시세 질문·사진 출하 준비 코칭) 기능을 제공한다.

- 기술 스택: Java 25 (Temurin) · Spring Boot 4.2 · Maven Wrapper · MySQL 8.4 · Redis 7.4 · Flyway
- 설계·규칙 문서: Notion `AgriHungry 관통 프로젝트` (35 API 명세 v2, 41 팀 컨벤션)
- DB 스키마: [통합 ERD](docs/db/erd.md) (원본은 Flyway 마이그레이션)
- 생성형 AI(SSAFY GMS) 공통 모듈과 AI 농사 도우미(운영에서 켜짐): [사용 방법·설정](docs/ai/README.md), [시세 질문 API](docs/ai/chat-api.md), [사진 코칭 API](docs/ai/crop-coaching-api.md)
- 챌린지(관리자 등록, 참여, 하루 1회 인증): [규칙·DB](docs/db/challenge.md), 화면은 [화면 설계서](docs/design/screen-design.md#111-챌린지-화면-시안-ch-m)
- 작업 관리: Jira `SCRUM` 프로젝트

## 설계 문서

요구사항 정의서, Use-Case Diagram, ER Diagram, WBS, Gantt Chart, 화면 설계서는 [설계 문서 목록](docs/design/README.md)에서 확인한다.

## 사전 준비

| 도구 | 버전 | 비고 |
| --- | --- | --- |
| JDK | 25 (Temurin) | `JAVA_HOME`이 JDK 25를 가리켜야 한다 |
| Python | 3.13 | 커밋 훅(pre-commit) 실행용 |
| Docker | 최신 | 로컬 MySQL·Redis, 통합 테스트(Testcontainers) |

Maven은 저장소의 Wrapper(`mvnw`, `mvnw.cmd`)를 사용하므로 따로 설치하지 않는다.

### Windows: JDK 25 확인 (PowerShell)

Maven Wrapper는 `JAVA_HOME`이 있으면 그 JDK를, 없으면 `Path`의 `java`를 쓴다. 다른 JDK가 잡혀 있으면 둘을 JDK 25로 맞춘다.

```powershell
java -version                 # 25.x 여야 한다
$env:JAVA_HOME                # JDK 25 설치 경로여야 한다
Get-Command java              # Path에서 먼저 잡히는 java 위치
.\mvnw.cmd -v                 # "Java version: 25..." 확인 (Maven이 실제로 쓰는 JDK)

# 현재 PowerShell 세션에서만 맞추기 (경로는 실제 설치 위치로 바꾼다)
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25<버전>-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
```

영구 설정은 Windows "시스템 환경 변수 편집"에서 `JAVA_HOME`을 바꾸고 `Path`의 `%JAVA_HOME%\bin`을 다른 JDK 항목보다 위로 올린 뒤 새 터미널을 연다.

## 로컬 실행

### macOS/Linux (bash)

```bash
cp .env.example .env                       # 값 수정
cp src/main/resources/application-local.example.yml src/main/resources/application-local.yml
docker compose up -d                       # MySQL 8.4 + Redis 7.4 (noeviction)
./mvnw spring-boot:run                     # Windows는 아래 PowerShell 절 참고
```

### Windows (PowerShell)

Docker Desktop을 먼저 실행해 둔다. PowerShell에서는 현재 폴더의 스크립트를 `.\mvnw.cmd`처럼 `.\`를 붙여 실행해야 한다.

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }   # 값 수정
if (-not (Test-Path src\main\resources\application-local.yml)) {
  Copy-Item src\main\resources\application-local.example.yml src\main\resources\application-local.yml
}
docker info                    # Docker Desktop 엔진이 응답하는지 확인 (실패하면 Docker Desktop 실행)
docker compose up -d           # MySQL 8.4 + Redis 7.4 (noeviction)
docker compose ps              # mysql·redis가 healthy인지 확인
.\mvnw.cmd spring-boot:run
```

헬스 체크 (다른 PowerShell 창에서):

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health   # status : UP
```

### 공통 참고

- 헬스 체크: `http://localhost:8080/actuator/health`
- 로컬에 MySQL이 이미 3306 포트를 쓰고 있으면 `.env`에서 `MYSQL_PORT=3307`로 바꾸고 `DB_URL`의 포트도 3307로 맞춘다.
- Spring Boot는 `.env`를 직접 읽지 않는다. IDE Run Configuration의 환경 변수(또는 EnvFile)로 주입한다. 주입하지 않으면 `application-local.yml`의 기본값(`localhost:3306`, `agrihungry`/`change-me`, Redis `localhost:6379`, 서버 포트 8080)이 쓰이므로, `.env`에서 포트·비밀번호를 바꿨다면 앱에도 같은 값을 주입해야 compose 컨테이너와 맞는다.
- 프로필: `local`(기본) · `test` · `prod`. `SPRING_PROFILES_ACTIVE`로 지정한다.
- 환경 변수 목록은 `.env.example`을 따른다. 실제 비밀 값은 커밋하지 않는다(공개 저장소).
- DB 접근은 모두 MyBatis 매퍼(인터페이스 + XML)이며 JPA는 쓰지 않는다. 새 매퍼는 [MyBatis 관례](docs/db/mybatis.md)를 따른다.
- DB 스키마는 Flyway(`src/main/resources/db/migration`)로만 관리한다. 파일명: `V<yyyyMMddHHmm>__<snake_desc>.sql`
- 로컬 시드 데이터는 `src/main/resources/db/seed`에 두며 `local` 프로필에서만 적용된다.

## 빌드·테스트

```bash
./mvnw verify            # 컴파일 + 테스트 + Spotless 포맷 검사
./mvnw spotless:apply    # 포맷 자동 정리 (적용 후 git diff로 확인)
python scripts/hooks/test_hooks.py   # 커밋 훅 규칙 테스트
```

Windows (PowerShell):

```powershell
.\mvnw.cmd verify                     # 컴파일 + 테스트 + Spotless 포맷 검사
.\mvnw.cmd spotless:apply             # 포맷 자동 정리 (적용 후 git diff로 확인)
python scripts\hooks\test_hooks.py    # 커밋 훅 규칙 테스트
```

통합 테스트(`AgrihungryApplicationTests`)는 Testcontainers(MySQL·Redis)를 사용하며 `@Testcontainers(disabledWithoutDocker = true)`로 설정되어 있다. Docker(Windows는 Docker Desktop)가 실행 중이 아니면 이 테스트는 실패가 아니라 **건너뛴 것(skipped)** 으로 처리되므로, 로컬 `verify` 성공이 곧 통합 테스트 통과를 뜻하지는 않는다. 테스트 리포트에서 skipped 수를 확인한다. CI 워크플로(`.github/workflows/ci.yml`)는 Docker가 있는 `ubuntu-latest`에서 이 테스트를 돌리도록 구성되어 있지만, 실제 통과 여부는 워크플로 파일이 아니라 해당 PR·커밋의 `ci` 체크 결과로만 판단한다.

## 커밋 훅 설치

```bash
python -m pip install pre-commit
pre-commit install          # pre-commit · prepare-commit-msg · commit-msg 훅이 함께 설치된다
```

Windows에서도 같은 명령을 PowerShell에서 실행한다. 훅은 `python` 명령으로 실행되므로 `python --version`이 3.13을 가리켜야 하며, Spotless 훅은 Windows에서 자동으로 `mvnw.cmd`를 사용한다.

| 훅 | 동작 |
| --- | --- |
| pre-commit | Java·pom 변경 시 `spotless:check` 실행 |
| prepare-commit-msg | 브랜치의 Jira 키를 제목 앞에 추가 (`feat/SCRUM-12-login` → `[SCRUM-12] feat: ...`) |
| commit-msg | `[SCRUM-n] type: English description` 형식 검사, feat·fix·refactor는 키 필수 |

## 브랜치·PR

- 작업 브랜치: `dev`에서 `<prefix>/SCRUM-<n>-<kebab-english>`로 분기 → `dev`에 squash 병합
- 긴급 수정: `main`에서 `hotfix/*` → `main`에 squash 병합 후 `main → dev` merge commit
- `dev → main`, `main → dev`는 merge commit
- CI(`ci`) 통과 필수, 승인 불필요. `main` 대상 PR은 `source-branch-guard`가 출발 브랜치를 검사한다.
- 브랜치 보호는 GitHub ruleset으로 별도 관리된다(워크플로 파일만으로는 적용되지 않음). 현재 활성 규칙: `dev`는 `ci` 필수, `main`은 `ci`·`source-branch-guard` 필수이며 두 브랜치 모두 rebase merge는 비활성화되어 있다. 설정: [Protect main](https://github.com/AgriHungry/agrihungry-back-spring/rules/28373220) · [Protect dev](https://github.com/AgriHungry/agrihungry-back-spring/rules/28373219)
