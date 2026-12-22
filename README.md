# agrimate (AgriHungry) 최종 보고서

agrimate는 농산물 소매가격을 보고 농사 경험과 질문을 나누는 웹 서비스다. 농사를 짓거나 출하를 준비하는 사람이 지역·품목별 가격과 예측 참고값을 보고, 같은 관심을 가진 사람과 글·댓글로 이야기하고, AI 농사 도우미에게 시세를 묻거나 작물 사진의 출하 준비 코칭을 받을 수 있다. 과제는 자율 주제다. 냠냠코치(식단·운동 코칭) 구조를 유지하고 데이터셋을 농산물 소매가격으로 바꿨다. 서비스 이름은 agrimate이고, 저장소·조직·패키지 이름은 AgriHungry다.

이 문서는 과제 제출용 최종 보고서(초안)다. 팀원별 느낀점은 [작성 전](#팀원별-느낀점)이다. 상태 서술은 2026-12-16 기준이며, 운영에서 확인하지 않은 것은 확인하지 않았다고 적었다.

- 화면: <https://app.agrimate.site>
- API: <https://api.agrimate.site>

| 저장소 | 역할 | 링크 |
| --- | --- | --- |
| `agrihungry-back-spring` | 백엔드 API, DB 스키마, 배포 구성, 설계 문서 (이 저장소) | <https://github.com/AgriHungry/agrihungry-back-spring> |
| `agrihungry-front` | 프론트엔드 (Vue 3 단일 페이지 앱) | <https://github.com/AgriHungry/agrihungry-front> |
| `agrihungry-ml` | KAMIS 가격 수집기와 가격 예측 | <https://github.com/AgriHungry/agrihungry-ml> |

## 목차

- [주요 기능](#주요-기능)
- [과제 명세와의 대응](#과제-명세와의-대응)
- [아키텍처](#아키텍처)
- [기술 스택](#기술-스택)
- [실행 방법](#실행-방법)
- [제출물 목록](#제출물-목록)
- [개발 방식과 검증 기록](#개발-방식과-검증-기록)
- [알려진 한계와 확인하지 않은 것](#알려진-한계와-확인하지-않은-것)
- [팀원별 느낀점](#팀원별-느낀점)
- [개발 안내](#개발-안내)

## 주요 기능

기능별 요구사항 번호와 구현 상태는 [요구사항 정의서](docs/design/requirements.md)에 있다. 아래 "운영"은 2026-12-16(챌린지·AI는 2026-12-09) 운영 확인 기준이다.

| 기능 | 내용 | 문서 |
| --- | --- | --- |
| 가격 조회·예측 | KAMIS 일별 소매가격을 지역·품목별 최신 가격, 기간 차트·표로 본다. 14개 지역, 12개 품목 가운데 승인한 166개 조합만 제공한다(운영은 지역별 11~12개 품목). 예측은 모델 `lgbm-price-v1`의 참고값이며 10~90% 범위를 함께 낸다. 정확도를 보증하지 않는다. 운영에서 제공 중이다. | [가격 조회 API](docs/price/price-read-api.md), [가격 DB](docs/db/price.md) |
| 커뮤니티 | 게시글(자유·병충해·작물)과 댓글, 좋아요, 검색·정렬, `@닉네임` 언급, 이미지 첨부를 지원한다. 게시글 사진 첨부와 표시는 운영에서 확인했다(2026-12-09). 품목 태그는 코드가 있으나 운영에서 켠 기록을 확인하지 못했다. | [커뮤니티 DB](docs/db/community.md), [게시글 이미지](docs/db/post-image.md) |
| 프로필·팔로우 | 공개 프로필, 프로필 사진, 팔로우·팔로워 목록, 좋아요한 글을 본다. | [팔로우](docs/db/follow.md), [프로필 통계](docs/db/profile.md) |
| 알림(SSE) | 새 팔로워, 팔로우한 회원의 새 글, 내 글의 댓글, 댓글 언급을 알린다. 서버가 보내는 이벤트(SSE)로 새 알림을 알리고, 연결이 안 되면 폴링한다. 90일 지난 알림을 지우는 정리는 운영에서 꺼져 있다(2026-12-08 기록). | [알림](docs/db/notification.md), [알림 인수 기록](docs/verification/SCRUM-49-notification-acceptance.md) |
| 챌린지 | 관리자가 등록한 챌린지에 참여하고 하루 한 번 메모·사진으로 인증한다. 운영에서 관리자 계정으로 확인했다(2026-12-09). 일반 회원 계정, 실기기는 확인하지 않았다. | [챌린지](docs/db/challenge.md), [화면 설계서](docs/design/screen-design.md#111-챌린지-화면-시안-ch-m) |
| AI 농사 도우미 | 시세 질문(서버의 가격 도구를 불러 답함)과 작물 사진 출하 준비 코칭을 한다. 생성형 AI는 SSAFY GMS를 BE 서버만 호출한다. 운영에서 켜져 있다(2026-12-09 확인). | [AI 공통 모듈](docs/ai/README.md), [시세 질문 API](docs/ai/chat-api.md), [사진 코칭 API](docs/ai/crop-coaching-api.md) |
| 출하 지켜보기 | 출하 예정 작물을 그룹으로 모아 등록 때 정한 기준 가격 대비 최신 가격 변화를 본다. 운영에서 제공 중이다(2026-12-16). 과제의 식단 기능(F1301~F1305)에 대응하지만 F1305(분석)의 충족 범위는 확인이 필요하다. | [출하 관찰 API](docs/watch/watch-group-api.md), [계약](docs/watch/shipment-watch-contract.md) |
| 유료 구독(agrimate 플러스) | 구독하면 AI 하루 한도가 늘어난다. 계획에 없던 기능이다. 토스페이먼츠 테스트 키로 제공하며 실제 청구는 없다. 카드 변경, 결제 실패·재시도·만료, 갱신 결제는 운영에서 확인하지 않았다. | [유료 구독 API 계약](docs/subscription/subscription-contract.md), [유료 구독 DB](docs/db/subscription.md) |
| 가입·인증·탈퇴 | 이메일 가입·로그인(JWT, 로그아웃·탈퇴 즉시 차단), 비밀번호 변경·재설정(메일 코드), Google·네이버 소셜 로그인(2026-12-10부터)을 지원한다. 탈퇴하면 계정을 비활성화하고 30일 뒤 개인정보를 지운다. 이 정리는 2026-12-15에 켰으나 대상 회원이 아직 없어 실제 삭제는 확인하지 못했다. | [회원·인증 DB](docs/db/member-auth.md), [탈퇴 회원 개인정보 정리](docs/db/member-withdrawal-purge.md), [OAuth 롤아웃](docs/deployment/SCRUM-25-oauth-rollout.md) |

## 과제 명세와의 대응

과제 명세의 요구사항 표는 식단·운동 코칭 서비스(냠냠코치)를 예시로 한다. 필수 기능은 바꾸지 않고, 자율 주제에 맞게 대응을 정했다. 항목별 대응과 사유는 [요구사항 정의서 6장](docs/design/requirements.md#6-과제-명세-대응표)에 있다.

| 명세 | 이 서비스의 대응 | 상태 |
| --- | --- | --- |
| 식단 작성·조회·수정·삭제·분석 (F1301~F1305) | 출하 전 시세 지켜보기(출하 관찰 그룹과 작물 항목) | 구현, 운영 제공. F1305 분석 범위는 확인 필요 |
| 회원 작성·조회·수정·삭제, 로그인·로그아웃 (F1306~F1310) | 이메일·소셜 가입, 프로필, 탈퇴, 로그인 | 구현, 운영 제공 |
| 팔로우·팔로잉 (F1311) | 팔로우, 팔로워·팔로잉 목록 | 구현, 운영 제공 |
| 챌린지 정보 관리·사용자 참여 (F1312·F1313) | 영농 인증 챌린지 | 구현, 운영 제공 |
| 게시판·댓글 (F1314·F1315) | 게시판(자유·병충해·작물)과 댓글 | 구현, 운영 제공 |
| AI 식단 분석 (F1316) | 해당 기능 없음. 이 서비스 영역의 생성형 AI로 시세 질문 챗봇을 만들었다 | 명세 항목은 구현하지 않음 |
| AI 운동 코칭 (F1317) | 작물 사진 출하 준비 코칭 | 구현, 운영 제공 |

가격 조회·예측, 알림, 유료 구독은 명세에 대응이 없는 이 서비스의 기능이다.
## 아키텍처

브라우저는 Vercel의 프런트엔드와 API 서버를 호출한다. API 서버는 MySQL, Redis, 객체 저장소와 외부 서비스를 쓴다. KAMIS는 사용자 요청마다 부르지 않고, 일일 배치가 수집·적재해 DB에 넣는다. 그래서 KAMIS 키는 브라우저에 전달되지 않는다.

```mermaid
flowchart LR
  user["브라우저"]
  fe["프런트엔드<br/>Vercel (app.agrimate.site)"]
  proxy["리버스 프록시 Caddy<br/>HTTPS (api.agrimate.site)"]

  subgraph server["클라우드 서버 한 대 (Docker Compose)"]
    app["API 서버<br/>Spring Boot"]
    mysql[("MySQL 8.4")]
    redis[("Redis 7.4")]
    loader["가격 적재기<br/>같은 이미지의 일회성 컨테이너"]
  end

  subgraph batch["일일 배치 (서버 cron, agrihungry-ml)"]
    collector["KAMIS 수집기"]
    forecast["가격 예측<br/>LightGBM"]
  end

  kamis["KAMIS"]
  r2["객체 저장소<br/>Cloudflare R2"]
  gms["생성형 AI<br/>SSAFY GMS"]
  oauth["OAuth 제공자<br/>Google · 네이버"]
  toss["결제사<br/>토스페이먼츠 (테스트 키)"]
  mail["메일 서버 (SMTP)"]

  user --> fe
  user --> proxy
  proxy --> app
  app --> mysql
  app --> redis
  app --> r2
  app --> gms
  app --> oauth
  app --> toss
  app --> mail
  collector --> kamis
  collector -->|"표본 파일"| loader
  forecast -->|"예측 산출물"| loader
  loader --> mysql
```

| 구성 요소 | 역할 | 근거 |
| --- | --- | --- |
| 프런트엔드 | Vue 3 단일 페이지 앱. Vercel에 배포한다. 화면은 BE의 `/api/v1`만 부른다. | FE `README.md`(Vercel 배포 설정 절) |
| 리버스 프록시 | Caddy. HTTPS 인증서 발급·갱신, 공개 경로 제한(`/api/v1/*`와 `/actuator/health`), 전달 헤더 덮어쓰기 | [`deploy/compose.https.yaml`](deploy/compose.https.yaml), [`deploy/Caddyfile`](deploy/Caddyfile), [HTTPS 배포](docs/deployment/SCRUM-76-ec2-https-deployment.md) |
| API 서버 | Spring Boot 애플리케이션. 인증, 커뮤니티, 가격 조회, 알림(SSE), 챌린지, AI, 구독, 출하 관찰, 정리 작업(`@Scheduled`)을 맡는다. 운영 이미지는 [`Dockerfile`](Dockerfile)로 만든다. | [`src/main/java/com/agrihungry`](src/main/java/com/agrihungry), [`deploy/compose.prod.yaml`](deploy/compose.prod.yaml) |
| MySQL | 모든 데이터. 스키마는 Flyway로만 바꾼다. | [`deploy/compose.prod.yaml`](deploy/compose.prod.yaml), [ERD](docs/db/erd.md) |
| Redis | 인증 세션, 요청 횟수 제한, AI 하루 한도. 세션이 지워지지 않도록 `noeviction`으로 둔다. | [`compose.yaml`](compose.yaml), [AI 공통 모듈](docs/ai/README.md) |
| 객체 저장소 | Cloudflare R2(S3 호환). 프로필 사진·게시글 이미지·챌린지 인증 사진. 버킷은 비공개이고 이미지는 앱 경로로 전달한다. | [비공개 버킷 전달](docs/deployment/SCRUM-32-private-bucket-delivery.md), [외부 API 정리 1.1](docs/design/external-api-and-ai-usage.md) |
| KAMIS | 가격의 원천. ML 저장소의 수집기만 호출한다. BE 코드는 KAMIS를 호출하지 않는다. | [외부 API 정리 1.2](docs/design/external-api-and-ai-usage.md#12-백엔드가-중계한다는-요구와의-대응) |
| 가격 적재기 | 수집기가 만든 표본 파일과 예측 산출물을 읽어 DB에 넣고 끝나는 일회성 컨테이너. API 서버와 같은 이미지를 쓴다. 실측 적재 뒤에 예측을 적재한다. | [`deploy/compose.price-load-once.yaml`](deploy/compose.price-load-once.yaml), [적재 경로](docs/verification/SCRUM-72-be-batch-load.md), [예측 적재](docs/verification/SCRUM-122-service-forecast-load.md) |
| 가격 예측 | ML 저장소의 `service-forecast`. 매일 실측 적재 뒤에 실행한다(2026-12-16 기준). | [SCRUM-122 기록](docs/verification/SCRUM-122-service-forecast-load.md) |
| 생성형 AI | SSAFY GMS(OpenAI 호환 중계). BE 서버만 호출한다. | [AI 공통 모듈](docs/ai/README.md) |
| OAuth 제공자 | Google, 네이버. 소셜 로그인과 탈퇴 본인 확인 | [OAuth 롤아웃](docs/deployment/SCRUM-25-oauth-rollout.md) |
| 결제사 | 토스페이먼츠. 테스트 키만 쓴다. | [유료 구독 API 계약](docs/subscription/subscription-contract.md) |
| 메일 | SMTP. 비밀번호 재설정·이메일 확인 코드, 결제 실패 안내 | [외부 API 정리 1.1](docs/design/external-api-and-ai-usage.md) |

일일 배치는 서버의 cron이 하루 한 번 실행한다. 가격 수집·적재 뒤에 예측 생성·적재가 이어진다(2026-12-16 운영 확인: 12-11~12-16 실행 기록이 모두 정상). 수집기와 적재기는 파일(표본, 예측 산출물)로 이어진다.

## 기술 스택

| 영역 | 구성 | 근거 |
| --- | --- | --- |
| BE | Java 25(Temurin), Spring Boot 4.2.0, Spring Security(JWT), MyBatis 4.1.0(JPA 없음), Flyway, springdoc-openapi 3.2.1(Swagger UI), AWS SDK for Java 2.31.0(S3, R2 접속), Angus Mail, Maven Wrapper, Spotless(palantir-java-format) | [`pom.xml`](pom.xml) |
| DB·캐시 | MySQL 8.4, Redis 7.4 | [`compose.yaml`](compose.yaml) |
| FE | Vue 3.5.46, Vue Router 5.5.3, Pinia 4.1.0, Axios 1.22.0, Vite 8.4.0, Node.js 24 이상 | FE `package.json`, `.nvmrc`(`origin/dev`) |
| ML | Python 3.13, uv, LightGBM 4.6 이상, NumPy 2.1 이상, PyMySQL, 개발용 pytest·ruff | ML `pyproject.toml`(`origin/dev`) |
| 운영 | Docker Compose, Caddy 2.11.9, Vercel(FE), 클라우드 서버 한 대(AWS EC2) | [`deploy/`](deploy), [HTTPS 배포](docs/deployment/SCRUM-76-ec2-https-deployment.md) |
| CI | GitHub Actions(`checks`: 커밋 훅·검사 스크립트 테스트와 Spotless 검사, `test`: 테스트 클래스를 여러 묶음으로 나눠 동시에 `./mvnw verify`, `ci`: 둘의 결과를 모은 필수 체크. 묶음 나누기는 `scripts/ci/test_shards.py`) | [`.github/workflows/ci.yml`](.github/workflows/ci.yml) |

## 실행 방법

BE를 로컬에서 실행하는 방법이다. FE와 ML의 실행은 각 저장소 README를 따른다.

- FE: [agrihungry-front README의 "빠른 시작"](https://github.com/AgriHungry/agrihungry-front/blob/dev/README.md#빠른-시작)
- ML: [agrihungry-ml README의 "설치"](https://github.com/AgriHungry/agrihungry-ml/blob/dev/README.md#설치-powershell)

운영 배포 구성은 [배포 준비](docs/deployment/SCRUM-52-deployment-preparation.md)와 [HTTPS 배포](docs/deployment/SCRUM-76-ec2-https-deployment.md)에 있다. 로컬 실행에는 필요 없다.

### 사전 준비

| 도구 | 버전 | 비고 |
| --- | --- | --- |
| JDK | 25 (Temurin) | `JAVA_HOME`이 JDK 25를 가리켜야 한다 |
| Python | 3.13 | 커밋 훅(pre-commit) 실행용 |
| Docker | 최신 | 로컬 MySQL·Redis, 통합 테스트(Testcontainers) |

Maven은 저장소의 Wrapper(`mvnw`, `mvnw.cmd`)를 사용하므로 따로 설치하지 않는다.

#### Windows: JDK 25 확인 (PowerShell)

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

### 로컬 실행

#### macOS/Linux (bash)

```bash
cp .env.example .env                       # 값 수정
cp src/main/resources/application-local.example.yml src/main/resources/application-local.yml
docker compose up -d                       # MySQL 8.4 + Redis 7.4 (noeviction)
./mvnw spring-boot:run                     # Windows는 아래 PowerShell 절 참고
```

#### Windows (PowerShell)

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

#### 공통 참고

- 헬스 체크: `http://localhost:8080/actuator/health`
- 로컬에 MySQL이 이미 3306 포트를 쓰고 있으면 `.env`에서 `MYSQL_PORT=3307`로 바꾸고 `DB_URL`의 포트도 3307로 맞춘다.
- Spring Boot는 `.env`를 직접 읽지 않는다. IDE Run Configuration의 환경 변수(또는 EnvFile)로 주입한다. 주입하지 않으면 `application-local.yml`의 기본값(`localhost:3306`, `agrihungry`/`change-me`, Redis `localhost:6379`, 서버 포트 8080)이 쓰이므로, `.env`에서 포트·비밀번호를 바꿨다면 앱에도 같은 값을 주입해야 compose 컨테이너와 맞는다.
- 프로필: `local`(기본) · `test` · `prod`. `SPRING_PROFILES_ACTIVE`로 지정한다.
- 환경 변수 목록은 `.env.example`을 따른다. 실제 비밀 값은 커밋하지 않는다(공개 저장소).
- DB 접근은 모두 MyBatis 매퍼(인터페이스 + XML)이며 JPA는 쓰지 않는다. 새 매퍼는 [MyBatis 관례](docs/db/mybatis.md)를 따른다.
- DB 스키마는 Flyway(`src/main/resources/db/migration`)로만 관리한다. 파일명: `V<yyyyMMddHHmm>__<snake_desc>.sql`
- 로컬 시드 데이터는 `src/main/resources/db/seed`에 두며 `local` 프로필에서만 적용된다.

### 빌드·테스트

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


## 제출물 목록

| 과제 제출 항목 | 위치 | 상태 |
| --- | --- | --- |
| 최종 보고서(README) | 이 문서 | 초안(팀원별 느낀점 작성 전) |
| 요구사항 정의서 | [docs/design/requirements.md](docs/design/requirements.md) | 작성됨 |
| Use-Case Diagram | [docs/design/use-case.md](docs/design/use-case.md) | 작성됨 |
| ER Diagram | [docs/db/erd.md](docs/db/erd.md) (도메인별 설명은 `docs/db/`) | 작성됨 |
| WBS | [docs/design/wbs.md](docs/design/wbs.md) | 작성됨. 시간·일정은 계획값이다 |
| Gantt Chart | [docs/design/gantt.md](docs/design/gantt.md) | 작성됨. 일정은 계획값이다 |
| 화면 설계서 | [docs/design/screen-design.md](docs/design/screen-design.md) | 작성됨 |
| DB Schema.sql | [docs/db/schema.sql](docs/db/schema.sql) | 작성됨. 원본은 Flyway 마이그레이션이다 |
| 외부 API 및 생성형 AI 활용 내용 정리 | [docs/design/external-api-and-ai-usage.md](docs/design/external-api-and-ai-usage.md) | 작성됨. 팀원 한 명의 활용 방식은 작성 예정이다 |
| API 문서 | 실행 중인 BE의 Swagger UI(`/swagger-ui.html`, 로컬 실행 시 `http://localhost:8080/swagger-ui.html`)와 도메인별 명세: [가격](docs/price/price-read-api.md) · [AI 시세 질문](docs/ai/chat-api.md) · [AI 사진 코칭](docs/ai/crop-coaching-api.md) · [출하 관찰](docs/watch/watch-group-api.md) · [유료 구독](docs/subscription/subscription-contract.md) · [챌린지](docs/db/challenge.md) | 운영에서는 Swagger UI와 `/v3/api-docs`를 열지 않는다(2026-12-16 운영 확인, 둘 다 404). 로컬 실행으로 본다. |
| 발표 자료 | — | 준비 중 |
| 활용 데이터셋 | — | 준비 중(저장소에 올릴지 결정 대기). 원천은 KAMIS 일별 소매가격이다 |

문서 6종의 기준일과 출처는 [설계 문서 목록](docs/design/README.md)에 있다. 계획과 실제가 다른 곳도 그 문서 맨 위에 모아 두었다.

## 개발 방식과 검증 기록

- 작업은 Jira `SCRUM` 프로젝트의 이슈 단위로 나누고, 브랜치 이름과 커밋 제목에 이슈 키를 붙인다.
- 병합 전에 CI(`ci`)가 포맷 검사와 빌드·테스트를 한다. 규칙은 아래 "브랜치·PR"에 있다.
- 사람이 정한 지점과 AI 코딩 도구를 쓴 방식, 산출물을 검증한 방법과 한계는 [외부 API 및 생성형 AI 활용 내용 정리 2.2](docs/design/external-api-and-ai-usage.md#22-개발-과정의-활용-방식)와 [2.5](docs/design/external-api-and-ai-usage.md#25-ai-산출물을-검증한-방법과-한계)에 있다.
- 기능별 인수·부하·장애·복구 검증은 [docs/verification/](docs/verification)에 날짜와 함께 기록했다. 예: [Redis 장애](docs/verification/SCRUM-23-redis-outage.md), [운영·복구 검토](docs/verification/SCRUM-79-be-operations-recovery.md), [격리 복원 점검](docs/verification/SCRUM-79-isolated-restore.md), [ERD 대조](docs/verification/SCRUM-85-erd-crosscheck.md), [가격 예측 적재](docs/verification/SCRUM-122-service-forecast-load.md).

### 브랜치·PR

- 작업 브랜치: `dev`에서 `<prefix>/SCRUM-<n>-<kebab-english>`로 분기 → `dev`에 squash 병합
- 긴급 수정: `main`에서 `hotfix/*` → `main`에 squash 병합 후 `main → dev` merge commit
- `dev → main`, `main → dev`는 merge commit
- CI(`ci`) 통과 필수, 승인 불필요. `main` 대상 PR은 `source-branch-guard`가 출발 브랜치를 검사한다.
- 브랜치 보호는 GitHub ruleset으로 별도 관리된다(워크플로 파일만으로는 적용되지 않음). 현재 활성 규칙: `dev`는 `ci` 필수, `main`은 `ci`·`source-branch-guard` 필수이며 두 브랜치 모두 rebase merge는 비활성화되어 있다. 설정: [Protect main](https://github.com/AgriHungry/agrihungry-back-spring/rules/28373220) · [Protect dev](https://github.com/AgriHungry/agrihungry-back-spring/rules/28373219)

## 알려진 한계와 확인하지 않은 것

[설계 문서 목록의 "계획과 실제가 다른 곳"](docs/design/README.md#계획과-실제가-다른-곳)과 [요구사항 정의서](docs/design/requirements.md)에 자세한 내용이 있다.

- 가격 예측은 정확도를 보증하지 않는 참고값이다. 승인된 수용 기준이 없고 구간은 보정되지 않았다.
- 식단 대응인 출하 지켜보기에서 F1305(분석)의 충족 범위는 확인이 필요하다. F1316(AI 식단 분석)에 해당하는 기능은 구현하지 않았다.
- 유료 구독은 테스트 키로만 제공하며 실제 청구는 없다. 카드 변경, 결제 실패·재시도·만료, 갱신 결제, 결제 실패 안내 메일, 실제 기기는 운영에서 확인하지 않았다.
- 탈퇴 회원 개인정보 정리는 켰으나 정리 대상 회원이 없어 실제 삭제를 확인하지 못했다. 로그·백업 순환 보관도 확인하지 못했다.
- 챌린지는 관리자 계정으로 운영에서 확인했다. 일반 회원 계정, 실기기, 스크린리더는 확인하지 않았다. 인증 사진의 위치정보 제거와 탈퇴 시 삭제는 운영 확인에 없다.
- AI 농사 도우미의 조언은 일반적인 문장이 많고 품목 판정이 흔들릴 때가 있다. 서버는 숫자와 근거를 도구 결과로만 만든다. 실기기와 시세 질문의 여러 사례는 확인하지 않았다.
- 게시글 품목 태그는 코드가 있으나 운영에서 켠 기록을 확인하지 못했다. 알림 90일 보관 정리는 운영에서 꺼져 있다(2026-12-08 기록).
- 응답 시간은 팀이 정한 시험 기준(명세의 요구 수치는 아니다)으로 2026-12-21 운영 부하 시험에서 측정했다. 서버 한 대에서 동시 사용자 200명까지 기준을 지켰고 300명부터 응답 시간이 기준을 넘었다. 프로필마다 1~2회 측정했다. 먼저 막힌 자원은 CPU(2코어)다. 자세한 값과 한계는 [부하 시험 결과](docs/verification/SCRUM-160-load-test.md)에 있다. 가동률 목표, 백업 주기·복구 목표 시간은 정하지 못했다. 접근성 평가와 사용성 시험 기록도 없다.
- WBS와 Gantt의 시간·일정은 계획값이며 실제 투입 시간 기록은 없다.
## 팀원별 느낀점

팀은 2명이다. 느낀점은 각자 직접 쓴다.

### 팀원 1

> 작성 예정

### 팀원 2

> 작성 예정

## 개발 안내

"실행 방법"에 없는 개발자용 안내다.

### 커밋 훅 설치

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
