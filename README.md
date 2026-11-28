# agrihungry-back-spring

AgriHungry 백엔드. 농산물 가격 조회·예측과 커뮤니티 기능을 제공한다.

- 기술 스택: Java 25 (Temurin) · Spring Boot 4.2 · Maven Wrapper · MySQL 8.4 · Redis 7.4 · Flyway
- 설계·규칙 문서: Notion `AgriHungry 관통 프로젝트` (35 API 명세 v2, 41 팀 컨벤션)
- 작업 관리: Jira `SCRUM` 프로젝트

## 사전 준비

| 도구 | 버전 | 비고 |
| --- | --- | --- |
| JDK | 25 (Temurin) | `JAVA_HOME`이 JDK 25를 가리켜야 한다 |
| Python | 3.13 | 커밋 훅(pre-commit) 실행용 |
| Docker | 최신 | 로컬 MySQL·Redis, 통합 테스트(Testcontainers) |

Maven은 저장소의 Wrapper(`mvnw`, `mvnw.cmd`)를 사용하므로 따로 설치하지 않는다.

## 로컬 실행

```bash
cp .env.example .env                       # 값 수정
cp src/main/resources/application-local.example.yml src/main/resources/application-local.yml
docker compose up -d                       # MySQL 8.4 + Redis 7.4 (noeviction)
./mvnw spring-boot:run                     # Windows: mvnw.cmd spring-boot:run
```

- 헬스 체크: `http://localhost:8080/actuator/health`
- 로컬에 MySQL이 이미 3306 포트를 쓰고 있으면 `.env`에서 `MYSQL_PORT=3307`로 바꾸고 `DB_URL`의 포트도 3307로 맞춘다.
- Spring Boot는 `.env`를 직접 읽지 않는다. IDE Run Configuration의 환경 변수(또는 EnvFile)로 주입한다.
- 프로필: `local`(기본) · `test` · `prod`. `SPRING_PROFILES_ACTIVE`로 지정한다.
- 환경 변수 목록은 `.env.example`을 따른다. 실제 비밀 값은 커밋하지 않는다(공개 저장소).
- DB 스키마는 Flyway(`src/main/resources/db/migration`)로만 관리한다. 파일명: `V<yyyyMMddHHmm>__<snake_desc>.sql`
- 로컬 시드 데이터는 `src/main/resources/db/seed`에 두며 `local` 프로필에서만 적용된다.

## 빌드·테스트

```bash
./mvnw verify            # 컴파일 + 테스트 + Spotless 포맷 검사
./mvnw spotless:apply    # 포맷 자동 정리 (적용 후 git diff로 확인)
python scripts/hooks/test_hooks.py   # 커밋 훅 규칙 테스트
```

통합 테스트는 Testcontainers(MySQL·Redis)를 사용한다. Docker가 없으면 해당 테스트는 건너뛰며, CI에서는 항상 실행된다.

## 커밋 훅 설치

```bash
python -m pip install pre-commit
pre-commit install          # pre-commit · prepare-commit-msg · commit-msg 훅이 함께 설치된다
```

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
