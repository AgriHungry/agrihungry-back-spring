# Agrimate

**농산물 시세부터 출하 준비까지, 농업인을 위한 데이터 기반 서비스**

- **서비스 바로가기** [https://app.agrimate.site](https://app.agrimate.site) (2026년 12월 31일까지 운영)
- **팀 Notion** [Agrimate 관통 프로젝트](https://app.notion.com/p/414790e56418802b8cf0f315f3cb362b) (기획·설계·작업 관리·QA 기록)
- **API 상태 확인** [https://api.agrimate.site/actuator/health](https://api.agrimate.site/actuator/health) · **기술 문서** [14. 상세 기술 문서](#14-상세-기술-문서)

SSAFY 16기 1학기 관통 프로젝트 | 2인 팀 AgriHungry

2026년 12월 23일 기준 프로젝트 기록과 운영 결과를 정리했다. 기준 저장소는 BE `ae4fe33`, FE `3dbea28`, ML `702912b`이다.

| 서비스 데이터 | ML 검증 | 운영 부하 시험 | BE CI 개선 |
| --- | --- | --- | --- |
| **14지역 · 12품목 · 166조합** | **0.968** (persistence 대비 오차 비율) | **200명** 점진적 부하 기준 통과 | **15~18분 → 3분 8초** (dev 실행) |

## 1. 프로젝트 소개

### 개발 배경

농가가 출하를 준비할 때 필요한 농산물 시세, 가격 흐름, 작물 관리 경험을 한 서비스에서 확인할 수 있도록 Agrimate를 기획했다. 농업·유통 도메인에 대한 이해와 데이터 수집·전처리·저장·시계열 예측을 함께 경험하는 것이 프로젝트의 출발점이었다.

기획 과정에서 농가마다 실제 판매 가격과 출하 시점을 결정할 수 있는 범위가 다르다는 점을 고려했다. 이에 공공 소매가격을 출하 준비에 참고할 수 있는 정보로 제공하고, 관찰 그룹에 작물을 담아 등록 당시와 최신 시세를 비교하도록 설계했다.

### 서비스 목표

- KAMIS 일별 소매가격을 수집해 지역·품목별 시세와 과거 가격 흐름을 제공한다.
- 시계열 모델의 단기 가격 예측과 예측 범위를 함께 제시한다.
- 농업인이 출하 예정 작물을 관리하고, 농사 경험을 공유하며, AI 농사 도우미에게 시세와 출하 준비에 관한 도움을 받을 수 있도록 한다.

KAMIS 소매가격은 농가의 실제 판매대금과 차이가 있을 수 있다. 가격 예측과 AI 코칭은 의사결정용 참고 정보로 제공한다.

## 2. 서비스 화면 및 시연

<table>
  <tr>
    <td width="50%" valign="top"><b>홈</b><br><sub>오늘의 시세와 출하 지켜보기·AI 도우미 바로가기</sub><br><img src="docs/assets/readme/home.jpg" alt="Agrimate 홈 화면" width="100%"></td>
    <td width="50%" valign="top"><b>가격 조회·예측</b><br><sub>지역·품목별 실측 차트와 1·7·14·28일 예측 범위</sub><br><img src="docs/assets/readme/price.jpg" alt="춘천 양파 소매가격 차트와 예측 범위를 표시한 가격 화면" width="100%"></td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>출하 지켜보기</b><br><sub>등록 당시 기준가와 최신가, 출하일 예측가 비교</sub><br><img src="docs/assets/readme/watch-group.jpg" alt="관찰 그룹에 담은 대파·사과의 기준가, 최신가, 출하일 예측가 화면" width="100%"></td>
    <td width="50%" valign="top"><b>AI 시세 질문</b><br><sub>서버 도구로 조회한 가격 근거와 함께 답변</sub><br><img src="docs/assets/readme/ai-chat.jpg" alt="안동과 춘천 사과 소매가를 비교한 AI 답변과 지역별 가격 근거" width="100%"></td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>AI 사진 코칭</b><br><sub>작물 사진으로 출하 준비 점검표와 시세 참고 정보 제공</sub><br><img src="docs/assets/readme/ai-coaching.jpg" alt="사과 상자 사진에 대한 보관·선별·포장 점검표와 시세 참고 정보" width="100%"></td>
    <td width="50%" valign="top"><b>게시판</b><br><sub>말머리·품목·정렬 필터와 사진 첨부 글 목록</sub><br><img src="docs/assets/readme/board.jpg" alt="말머리와 품목 필터가 있는 게시판 목록" width="100%"></td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>게시글·댓글</b><br><sub>좋아요·댓글, 작성자 팔로우, 같은 품목의 다른 글</sub><br><img src="docs/assets/readme/post.jpg" alt="게시글 본문과 댓글, 작성자 카드가 있는 게시글 상세 화면" width="100%"></td>
    <td width="50%" valign="top"><b>프로필·팔로우</b><br><sub>작성 글·받은 좋아요, 팔로워·팔로잉 목록</sub><br><img src="docs/assets/readme/member.jpg" alt="작성 글과 팔로워·팔로잉 탭이 있는 회원 프로필" width="100%"></td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>챌린지</b><br><sub>진행 중·예정·종료 챌린지와 참여자 수</sub><br><img src="docs/assets/readme/challenges.jpg" alt="농사 챌린지 목록" width="100%"></td>
    <td width="50%" valign="top"><b>챌린지 인증</b><br><sub>하루 한 번 메모·사진 인증과 목표 달성도</sub><br><img src="docs/assets/readme/challenge.jpg" alt="챌린지 상세의 내 진행과 인증 기록" width="100%"></td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>agrimate 플러스</b><br><sub>월 990원 테스트 결제 구독과 등급별 AI 한도</sub><br><img src="docs/assets/readme/subscription.jpg" alt="무료와 플러스의 AI 한도를 비교한 구독 화면" width="100%"></td>
    <td width="50%" valign="top"><b>로그인</b><br><sub>이메일·Google·네이버 로그인</sub><br><img src="docs/assets/readme/login.jpg" alt="이메일과 소셜 로그인 화면" width="100%"></td>
  </tr>
</table>

*2026년 12월 23일 운영 웹 서비스의 PC 화면을 캡처했다. 출하 지켜보기·AI·챌린지 인증 화면의 데이터는 시연 계정으로 입력했다.*

| 시연 항목 | 진입 경로 | 주요 흐름 |
| --- | --- | --- |
| [홈](https://app.agrimate.site/) · [가격](https://app.agrimate.site/prices) | 공개 | 지역·품목 선택 → 기간별 실측 차트·표 → 1·7·14·28일 예측 |
| [출하 지켜보기](https://app.agrimate.site/watch) | 회원 | 가격 화면에서 작물 담기 → 그룹별 기준가와 최신가 비교 |
| [게시판](https://app.agrimate.site/board) · [챌린지](https://app.agrimate.site/challenges) | 공개 조회, 회원 참여 | 게시글·댓글·좋아요 → 팔로우·알림, 챌린지 참여·인증 |
| [AI 농사 도우미](https://app.agrimate.site/ai) | 회원 | 시세 질문 → 근거 확인, 작물 사진 업로드 → 출하 준비 체크리스트 |
| [agrimate 플러스](https://app.agrimate.site/subscription) | 공개 요금제, 회원 구독 | 요금제 확인 → 테스트 카드 등록 → 구독 관리 |

## 3. 개발 기간 및 팀원 소개

- 기획 기록은 2026년 11월 11일부터, 개발 착수 계획은 11월 27일부터다. 12월 17일 기능 동결을 목표로 진행했고 12월 24일까지 디버깅과 제출물 정리를 계획했다.
- 두 사람이 BE·FE·ML을 나누어 개발했다. 초기 계획은 이영후·고경민의 BE 7:3, FE 3:7, ML 5:5 분담이었다. 실제 담당 작업은 [팀원별 기여](#12-팀원별-기여)에 정리했다.

| 팀원 | 주요 담당 |
| --- | --- |
| 이영후 | 백엔드 기반·인증·커뮤니티, 데이터 계약·ML 기준 모델 검증, 출하 지켜보기 |
| 고경민 | 프론트엔드·UI, 가격 조회·적재·예측 운영, AI·구독·챌린지·알림, 통합 배포·QA·부하 시험 |

### 저장소

| 저장소 | 역할 |
| --- | --- |
| [agrihungry-back-spring](https://github.com/AgriHungry/agrihungry-back-spring) | REST API, DB 스키마, 배치 적재, 배포 및 설계 문서 |
| [agrihungry-front](https://github.com/AgriHungry/agrihungry-front) | Vue 3 SPA, 사용자 화면과 API 연동 |
| [agrihungry-ml](https://github.com/AgriHungry/agrihungry-ml) | 가격 수집·정규화, 모델 실험 및 예측 산출물 생성 |

## 4. 주요 기능

| 기능 | 구현 내용 |
| --- | --- |
| 가격 조회·예측 | 14개 지역, 12개 품목의 승인된 166개 조합을 제공한다. 최신 소매가격, 기간별 실측 차트·표, 기준일 이후 1·7·14·28일 예측과 10~90% 분위수 범위를 표시한다. |
| 출하 지켜보기 | 출하 예정 작물을 그룹으로 관리한다. 등록 당시 기준가와 최신 관측가의 변화량·변화율을 확인하고, 출하일과 일치하는 예측이 없으면 가까운 예측일의 참고값을 날짜와 함께 보여 준다. |
| 커뮤니티 | 자유·병충해·작물 게시글의 작성·수정·삭제, 검색·정렬, 이미지 첨부, 댓글과 `@닉네임` 언급, 좋아요를 제공한다. |
| 프로필·팔로우·알림 | 프로필 사진·소개·작성 글·좋아요한 글, 팔로우·팔로워 목록을 제공한다. 팔로워·새 글·댓글·언급 알림을 SSE로 갱신한다. |
| 농사 챌린지 | 관리자가 챌린지를 등록하고 일반 회원이 참여한다. 하루 한 번 메모·사진 인증을 남기고 목표 달성도를 확인할 수 있다. |
| AI 농사 도우미 | DB에 저장된 가격을 도구 호출로 조회해 시세 질문에 답한다. 작물 사진을 분석해 출하 준비 체크리스트와 제공 품목의 시세 참고 정보를 제공한다. |
| agrimate 플러스 | 토스페이먼츠 자동결제 테스트 환경을 활용해 월 990원 요금제, 카드 변경, 해지 예약·취소, 환불 및 결제 내역을 제공한다. AI 하루 질문 한도는 30회에서 100회, 사진 코칭은 10회에서 30회로 늘어난다. 실제 결제는 청구되지 않는다. |
| 회원 인증·탈퇴 | 이메일·Google·네이버 가입 및 로그인, 이메일 코드 기반 비밀번호 재설정, JWT 재발급·로그아웃, 소셜 계정 본인 확인 및 탈퇴를 지원한다. 탈퇴한 계정의 개인정보 정리 작업은 30일 보관 정책을 따른다. |

## 5. 기술 스택

| 영역 | 기술 |
| --- | --- |
| Frontend | Vue 3.5.46, JavaScript, Vue Router 5.5.3, Pinia 4.1.0, Axios 1.22.0, Vite 8.4.0, Node.js 24 이상 |
| Backend | Java 25 (Temurin), Spring Boot 4.2.0, Spring Security, MyBatis 4.1.0, Flyway, Springdoc OpenAPI 3.2.1, Maven Wrapper |
| Data & ML | Python 3.13, LightGBM 4.6 이상, NumPy, PyMySQL, uv |
| Database & Storage | MySQL 8.4, Redis 7.4, Cloudflare R2 (S3 호환) |
| Infra | AWS EC2, Docker Compose, Caddy, Vercel |
| External API | KAMIS, Google OAuth, 네이버 OAuth, SSAFY GMS, 토스페이먼츠 테스트 API, SMTP |
| CI & Test | GitHub Actions, JUnit, Testcontainers, Spotless, Node Test Runner, pytest, Ruff, k6 |
| Collaboration | Jira, Notion, Make (Jira → Notion 동기화), Figma, GitHub |
| AI 개발 도구 | Claude Code, Codex, Orca |

### 주요 기술 선정 이유

| 기술·구성 | 선택 배경 |
| --- | --- |
| JWT + Redis | FE와 API의 Origin이 분리된 구조에서 Bearer 토큰을 사용하고, Redis 유효 세션을 확인해 로그아웃·탈퇴 시 즉시 접근을 차단한다. 매 보호 요청에 세션 확인 비용이 발생한다. |
| MySQL + MyBatis + Flyway | 회원·게시글·결제·가격 데이터의 관계와 제약을 DB에서 관리한다. JdbcTemplate과 JPA로 혼재하던 데이터 접근을 MyBatis로 단계별 전환해 기존 호출 계약과 트랜잭션 경계를 유지하고, Flyway로 스키마를 버전 관리한다. |
| Vercel + EC2 + Docker Compose | 프론트엔드 Git 연동 배포의 편의성을 활용하고, API·DB·배치를 EC2 한 대에 배치해 2인 프로젝트의 운영 비용과 구성을 관리한다. |
| SSE | 새 알림이 생겼음을 서버에서 브라우저로 전달하고 HTTP API로 상태를 다시 조회하는 구조에 사용한다. 연결 실패 시 폴링으로 복구한다. |
| LightGBM | 여러 기준 모델과 학습 후보를 시간순 교차검증으로 비교한 뒤 선정했다. 품목·지역을 함께 학습하는 가격 변화 비율 모델을 운영에 적용했다. |

기술 버전 근거는 [BE pom.xml](pom.xml), [Compose 설정](compose.yaml), [FE package.json](https://github.com/AgriHungry/agrihungry-front/blob/main/package.json), [ML pyproject.toml](https://github.com/AgriHungry/agrihungry-ml/blob/main/pyproject.toml)이다.

## 6. 시스템 아키텍처

```mermaid
flowchart LR
    User[사용자 브라우저] --> FE[Vercel<br/>Vue SPA]
    User -->|HTTPS API| Caddy
    subgraph EC2["AWS EC2 · Docker Compose"]
        Caddy[Caddy HTTPS] --> BE[Spring Boot API]
        BE --> DB[(MySQL 8.4)]
        BE --> Redis[(Redis 7.4)]
        subgraph Batch["일일 가격 배치 · cron"]
            Collector[KAMIS 수집기] -->|고정 표본| Actual[실측 적재 컨테이너]
            Actual --> DB
            DB -->|가격 이력 CSV| Model[LightGBM 예측]
            Model -->|검증된 예측 파일| Forecast[예측 적재 컨테이너]
            Forecast --> DB
        end
    end
    KAMIS[KAMIS Open API] --> Collector
    BE --> R2[Cloudflare R2]
    BE --> GMS[SSAFY GMS]
    BE --> OAuth[Google · 네이버 OAuth]
    BE --> Toss[토스페이먼츠 테스트 API]
    BE --> Mail[SMTP 메일]
```

- FE는 `app.agrimate.site`, BE는 `api.agrimate.site`에 배포한다. 두 주소를 같은 사이트의 HTTPS 하위 도메인으로 구성해 Refresh 쿠키와 CORS의 허용 Origin을 관리한다.
- Caddy가 HTTPS 공개 진입점이며 API와 헬스 체크 경로를 전달한다. MySQL·Redis의 포트는 외부에 공개하지 않는다.
- 매일 배치가 실측을 적재한 뒤 이력 CSV로 모델을 학습하고 예측 파일을 만든다. BE 적재기는 API 서버와 같은 이미지에서 일회성 컨테이너로 실행하므로 적재 중 서비스 컨테이너를 교체할 필요가 없다.
- 일일 배치 스크립트와 설명은 [`deploy/batch/`](deploy/batch/README.md)에 있다.
- 이미지 원본은 R2 비공개 버킷에 저장하고 접근 권한에 따라 API 경로를 통해 전달한다. 외부 API의 비밀 키는 서버 환경에서 관리한다. OAuth 인증 화면과 결제사의 카드 등록창은 브라우저에서 이용한다.

관련 문서 [HTTPS 배포 절차](docs/deployment/SCRUM-76-ec2-https-deployment.md) · [비공개 이미지 전달](docs/deployment/SCRUM-32-private-bucket-delivery.md) · [실측 배치 적재](docs/verification/SCRUM-72-be-batch-load.md) · [예측 배치 적재](docs/verification/SCRUM-122-service-forecast-load.md)

## 7. 핵심 기술 구현 및 선정 이유

### 7.1 JWT 인증과 세션 수명 주기

```mermaid
sequenceDiagram
    autonumber
    participant C as Vue Client
    participant B as Spring Boot
    participant D as MySQL
    participant R as Redis
    C->>B: 로그인
    B->>D: 회원 및 비밀번호 확인
    B->>R: 세션 ID + Refresh 해시 저장
    B-->>C: Access Token + HttpOnly Refresh Cookie
    C->>B: Authorization Bearer 요청
    B->>R: 유효 세션 및 버전 확인
    B->>D: 활성 회원 상태 확인
    B-->>C: API 응답
    C->>B: Access Token 만료 시 재발급
    B->>R: Lua로 Refresh 해시 원자적 회전
    B-->>C: 새 Access Token + Refresh Cookie
```

- Access Token은 30분 동안 클라이언트 메모리에 보관한다. Refresh Token은 14일 만료의 HttpOnly 쿠키로 전달하고 서버에는 해시를 저장한다.
- Redis Lua 스크립트로 Refresh Token 회전과 재사용 감지를 처리한다. 이미 소비된 토큰이 다시 제출되면 해당 세션을 폐기한다. FE의 공통 재발급 처리와 탭 간 직렬화로 정상적인 중복 갱신을 줄인다.
- 로그아웃은 Redis 유효 세션을 폐기한다. 회원 탈퇴는 MySQL 회원 비활성화로 모든 기기 접근을 차단하고, 후속 정리 작업으로 남은 세션을 삭제한다. Redis 장애 시에는 인증 상태를 확인할 수 없으므로 503으로 응답한다.
- Google·네이버 로그인은 OAuth 왕복의 `state`와 PKCE를 검증하고 ID Token의 `nonce`도 확인한다. 동일 이메일로 가입된 계정과는 회원의 별도 확인 없이 자동 연결하지 않는다.

관련 문서 [회원·인증 저장 설계](docs/db/member-auth.md) · [OAuth 롤아웃](docs/deployment/SCRUM-25-oauth-rollout.md) · [FE 인증 인수](https://github.com/AgriHungry/agrihungry-front/blob/main/docs/scrum23-auth-acceptance.md)

### 7.2 데이터 정합성과 실시간 알림

게시글·댓글·팔로우 이벤트에 대응하는 알림 행을 원천 데이터와 같은 MySQL 트랜잭션에서 저장한 뒤, 커밋 이후에 SSE 신호를 보낸다. 브라우저는 신호를 받으면 미읽음 수와 알림 목록을 다시 조회한다. 이 구조로 롤백된 쓰기에서 잘못된 알림이 노출되는 것을 방지한다.

- 알림 연결이 끊겼을 때 백오프·지터를 적용해 재연결하고, 연결이 없는 동안 60초 주기의 미읽음 수 폴링을 사용한다.
- 서버 연결 상한은 회원당 5개, 인스턴스당 200개이며 15초 heartbeat를 사용한다. 다중 인스턴스로 확장할 경우 서버 간 이벤트 전달이 필요하다.
- 이미지 첨부·교체·삭제는 DB 트랜잭션과 정리 작업자를 결합해 객체 저장소의 실패를 재시도할 수 있도록 구성했다.

관련 문서 [알림 DB 및 SSE](docs/db/notification.md) · [FE SSE 검증](https://github.com/AgriHungry/agrihungry-front/blob/main/docs/scrum74-notification-sse.md) · [게시글 이미지 수명주기](docs/db/post-image.md)

### 7.3 AI 도구 호출과 사용량 제어

시세 질문은 SSAFY GMS의 `gpt-4o-mini`가 사용자 문맥에 따라 서버 도구를 선택하는 방식으로 구성했다.

| 도구 | 역할 |
| --- | --- |
| `get_latest_price` | 품목·지역별 최신 소매가격 조회 |
| `get_price_change` | 요청 기간의 유효한 관측가 비교 |
| `compare_regions` | 동일 품목의 지역별 가격 비교 |

모델의 답변과 함께 서버가 실제 도구 결과에서 생성한 가격 근거와 관련 가격 화면 링크를 반환한다. 모델의 자유 응답 문장에는 부정확한 숫자가 포함될 가능성이 있어 구조화된 근거를 별도로 제공한다.

사진 코칭은 GMS의 `gpt-4o`로 작물 후보와 확신도, 보관·선별·포장 체크리스트를 생성하고 필요하면 사용자에게 품목 확인을 요청한다. 서버에서 시세 참고 정보를 조합한다. 프롬프트 버전은 시세 질문 `price-chat.v3`, 사진 코칭 `crop-coaching.v3`로 관리한다.

- 시세 질문은 도구 왕복 최대 3번, 제공처 호출당 20초, 질문 전체 최대 45초로 제한한다.
- Redis에서 무료·플러스 등급에 따른 하루 사용량을 검사하고 일시적인 제공처 장애로 실패한 요청의 횟수를 돌려준다. 사용 이력은 MySQL에 기록한다.

관련 문서 [공통 AI 모듈](docs/ai/README.md) · [시세 질문 API](docs/ai/chat-api.md) · [작물 사진 코칭 API](docs/ai/crop-coaching-api.md) · [프롬프트 및 외부 API](docs/design/external-api-and-ai-usage.md)

### 7.4 구독 결제의 상태 전이와 실패 처리

```mermaid
stateDiagram-v2
    [*] --> PENDING: 구독 시작
    PENDING --> ACTIVE: 결제 승인
    PENDING --> FAILED: 결제 거절
    ACTIVE --> ACTIVE: 갱신 성공 / 해지 예약 취소
    ACTIVE --> PAST_DUE: 갱신 결제 거절
    PAST_DUE --> ACTIVE: 재시도 승인
    PAST_DUE --> EXPIRED: 유예 종료 / 해지
    ACTIVE --> EXPIRED: 해지 예약 만료 / 탈퇴
    ACTIVE --> REFUNDING: 환불 요청
    REFUNDING --> ACTIVE: 환불 거절
    REFUNDING --> EXPIRED: 환불 완료
```

- 회원당 살아 있는 구독은 하나만 허용한다. 결제 내역과 구독 혜택의 상태를 명시적으로 관리하며, AI 한도는 요청 시점의 혜택 종료 시각으로 계산한다.
- 카드 등록으로 발급받은 빌링키는 AES-256-GCM으로 암호화해 저장한다. 결제사 API는 DB 트랜잭션 밖에서 호출하며 주기 처리에서는 `FOR UPDATE SKIP LOCKED`와 임대 시각으로 실행 대상을 선점한다.
- 승인 응답을 받지 못한 경우 결제 결과를 다시 조회하고, 멱등키로 후속 처리를 구성한다. 갱신 거절에는 3일의 유예와 재시도 정책을 적용한다. 환불은 결제 후 7일 이내이면서 유료분을 사용하지 않은 경우 요청할 수 있다.

토스 테스트 환경과 가짜 결제사를 활용한 통합 검증 결과를 [유료 구독 API 계약](docs/subscription/subscription-contract.md)에 기록했다. 실제 청구가 발생하는 운영 결제는 제공하지 않는다.

## 8. 농산물 가격 예측 모델 개발 및 검증

### 8.1 수집·전처리 및 배치

| 항목 | 내용 |
| --- | --- |
| 데이터 원천 | KAMIS 일별 품목별 소매가격 API (`periodRetailProductList`) |
| 초기 탐색 | 5지역 × 4품목·품종 조합, 2022-11-30~2026-11-29 요청 구간, 120개 요청 완료. 원천 40,420행에서 유효한 시장 가격 관측 16,213건을 확보했다. |
| 서비스 범위 | 14개 지역, 12개 품목, 166개 지역·품목 조합 (`service-actual-v3`, 성남 바나나·춘천 시금치 제외) |
| 제공 품목 | 양파, 사과, 바나나, 깐마늘, 당근, 토마토, 고구마, 대파, 시금치, 청양고추, 상추, 팽이버섯 |
| 배치 주기 | 매일 10:00 KST 수집·적재 후 모델 실행 및 예측 적재 |

수집기의 checkpoint에 진행 상태를 기록해 중단 후 이어서 실행할 수 있도록 했다. 원천 응답, 정규화 데이터, 품질 리포트, 고정 표본을 분리하고 해시로 입력과 산출물 무결성을 검증한다.

지역 대표가격은 유효한 시장 가격의 중앙값으로 집계한다. 유효 거래(`TRADED`), 결측(`MISSING`), 수집 실패(`COLLECTION_FAILED`)를 구분하며, 결측·0 이하 가격은 유효한 학습 관측에서 제외한다. 품종·등급·단위를 보존해 비교 가능한 시계열을 구성한다.

관련 기록 [수집·품질 검증](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/scrum39-sample-findings.md) · [품목 선정과 166조합 검증](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/scrum121-item-expansion.md) · [가격 데이터 계약](docs/db/price.md)

### 8.2 모델 선정 및 평가 설계

단순히 마지막 유효 가격을 사용하는 persistence를 기준으로, 이동평균·계절 naive·평균회귀·릿지 후보와 LightGBM, 외부 특징을 추가한 후보군을 비교했다.

운영 모델 `lgbm-price-v1`은 마지막 관측가 대비 목표일 가격의 로그 변화율을 LightGBM으로 예측한다. 품목·지역의 가격 크기 차이를 완화하고, 1·7·14·28일 horizon별 점 예측과 0.1·0.9 분위수 모델을 학습한다. 예측 시점에 이용할 수 있는 날짜까지 입력을 자르고, 학습·모델 선택·평가에는 시간순 rolling-origin 분할을 적용했다. 매일 전체 이용 가능 이력으로 모델을 다시 학습한다.

| 실험 | 평가 결과 | 결정 |
| --- | --- | --- |
| 가격 전용 LightGBM L1 | 12품목·166조합, rolling-origin 9개 구간 종합 점수 **0.9680**, 구간 포함률 **78.7%** | 운영 적용 |
| 소매·도매 가격 차 추가 | 양파·사과만 스프레드 사용 시 종합 점수 0.9669, 가격 전용 0.9680과 통계적으로 구별되지 않음 | 코드 구현 후 운영 전환 보류 |
| 예년 변화율 특징 + 예측 폭 축소 | 봉인 구간 기준 기존 0.9646 → 후보 0.9672 | 채택 보류 |
| 10~90% 구간 보정 | 후보별 포함률과 폭을 비교한 결과 기존 방식이 선택됨 | 기존 분위수 범위 유지 |

종합 점수는 품목·예측 거리별 MAE를 persistence와 비교해 집계한 오차 비율(`persistence = 1`, 낮을수록 양호)이다. 0.968은 동일 평가 방식에서 기준 대비 평균 상대오차가 약 3.2% 작았다는 결과다. 오차 비율과 예측구간 포함률은 과거 구간을 평가한 수치이며 운영에서는 예측을 참고값으로 제공한다. 봉인 구간의 일부(양파·사과)는 선행 연구에서도 사용되어 추가 독립 평가에는 새로운 데이터가 필요하다.

### 8.3 운영 연동

예측기는 점 예측과 구간을 `forecast_artifact.json`에 기록하고 버전·기준일·해시를 `forecast-batch.json`에 남긴다. BE가 카탈로그 식별자, 해시, 예측 거리, 양수 가격·구간 순서 등을 검증한 뒤 DB에 적재한다. 동일 산출물 재적재는 멱등 처리하고 내용이 다른 동일 배치 키는 거부한다.

서비스는 기준일마다 최대 **664개 예측값(166조합 × 4개 시점)** 을 생성할 수 있다. 12월 16일 운영 확인에서는 166개 조합의 예측 API 응답이 모두 200이었고, 12월 22일 공개 API에서도 `lgbm-price-v1`의 춘천 양파 예측 4건과 기준일을 확인했다. 모델이 오래된 관측이나 부족한 자료로 예측할 수 없는 조합은 제외할 수 있으며, 조회 API는 7일 신선도 기준을 적용한다.

관련 기록 [모델 탐색](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/scrum115-model-search.md) · [도매 스프레드 실험](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/scrum125-wholesale-spread-model.md) · [추가 개선 실험](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/scrum127-forecast-improvements.md) · [예측 산출물 계약](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/service-forecast-contract.md) · [BE 운영 예측 적재](docs/verification/SCRUM-122-service-forecast-load.md)

## 9. 트러블슈팅

### 9.1 Redis 장애가 인증 재발급과 정상 세션에 미친 영향

- **문제** — Redis 중단 시 Refresh API가 약 60초 뒤 실패해 FE의 8초 요청 제한을 초과했다. 연결 복구 중 명령이 재전송되면 방금 회전한 Refresh Token을 재사용으로 판단해 정상 세션을 폐기하는 경합도 확인했다.
- **원인과 해결** — Lettuce의 기본 명령 제한 시간과 재전송 동작을 분석했다. 연결·명령 타임아웃을 2초로 설정하고, Lua 스크립트에서 같은 회전 명령의 재실행을 판별하도록 수정했다. 재발급 결과 불명과 회전 전 상태 확인 장애의 오류 코드도 구분했다.
- **검증** — 장애 재현 통합 테스트 8개가 통과했다. PR CI에서 단일 Redis 장애 경로 약 2초, 두 번 대기하는 경로 약 3.5초를 기록했다. 모든 종류의 장애에서 FE 제한 시간 이내에 응답한다고 보장할 수는 없다.

[Redis 장애 검증 기록](docs/verification/SCRUM-23-redis-outage.md) · [BE PR #45](https://github.com/AgriHungry/agrihungry-back-spring/pull/45)

### 9.2 Google 소셜 가입자의 탈퇴 실패

- **문제** — Google 재인증 이후 이메일 코드 확인이 필요해진 회원이 탈퇴를 마칠 수 없었다.
- **원인과 해결** — 일반 소셜 가입에서 `email_verified_at`이 비어 있고, 이메일 코드 발송 자격이 그 필드에만 의존했다. 재인증으로 확인한 제공자·식별자와 활성 소셜 연결을 대조하고 제공자가 검증한 가입 이메일이 회원 이메일과 일치할 때 발송할 수 있도록 변경했다.
- **검증** — 2026년 12월 17일 운영에서 Google 본인 확인 → 이메일 코드 인증 → 탈퇴 완료와 동일 Google 계정의 신규 가입 흐름을 확인했다. 네이버 계정의 전체 탈퇴 왕복은 추가 확인이 필요하다.

[BE PR #130](https://github.com/AgriHungry/agrihungry-back-spring/pull/130) · [소셜 탈퇴 계약](docs/deployment/SCRUM-27-social-withdrawal.md)

### 9.3 가격 0원 관측으로 인한 일일 적재 실패

- **문제** — 수집기에서 일부 0원 가격을 유효한 관측으로 내보내 BE의 가격 검증에서 전체 적재가 거부됐다.
- **해결** — 수집·정규화 경계에서 0 이하 MARKET 가격을 격리하고, 유효 관측의 고정 표본에 포함하지 않도록 수정했다. 원천 자료와 격리된 행은 추적할 수 있게 관리한다.
- **결과** — 원천값을 임의 보간하지 않으면서 ML 산출물의 유효 가격 조건을 BE 계약과 맞췄다.

[ML PR #43](https://github.com/AgriHungry/agrihungry-ml/pull/43) · [수집 규칙](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/kamis-source-contract.md)

### 9.4 CI 실행 시간 및 테스트 리소스

- **문제** — BE 통합 테스트가 늘며 직렬 검증에 15~18분이 소요됐고, MySQL·Redis 테스트 컨테이너가 누적돼 CI 실행이 중단되는 문제가 있었다.
- **해결** — 테스트 컨테이너 자원 관리와 MySQL 테스트 데이터의 tmpfs 사용을 개선한 뒤, 기록한 실행 시간을 기준으로 테스트 클래스를 14개 shard로 나눠 병렬 검증하도록 구성했다. 집계 작업에서 클래스 실행 누락과 실패를 확인한다.
- **결과** — 2026년 12월 17일 PR 검증이 3분 10초~3분 44초, dev 병합 후 3분 8초로 단축됐다. 당시 214개 클래스·2,159개 테스트의 실행 건수는 분할 전과 같았다.

[BE PR #125](https://github.com/AgriHungry/agrihungry-back-spring/pull/125) · [PR #127](https://github.com/AgriHungry/agrihungry-back-spring/pull/127) · [PR #128](https://github.com/AgriHungry/agrihungry-back-spring/pull/128) · [CI 구성](.github/workflows/ci.yml) · [측정 기록 SCRUM-147](https://rhrudals312.atlassian.net/browse/SCRUM-147) (팀 워크스페이스)

## 10. 성능 테스트 및 운영 결과

### 10.1 운영 API 부하 시험 (k6)

2026년 12월 21일 AWS EC2 한 대(CPU 2코어, 메모리 3.8GB)에서 조회·쓰기 혼합 시나리오를 측정했다. 비로그인 둘러보기 60%, 로그인 조회 30%, 쓰기 10%로 구성하고 팀 기준을 조회 p95 500ms 미만, 쓰기 p95 1초 미만, 실패율 1% 미만으로 설정했다.

| 부하 | 조회 p95 | 쓰기 p95 | 실패율 | 결과 |
| --- | ---: | ---: | ---: | --- |
| 100명 기준 부하 1차 | 75ms | 60.1ms | 0% | 통과 |
| 100명 지속 25분 | 74.8ms | 60.9ms | 0% | 통과 |
| 100명 기준 부하 2차 | 86ms | 81.8ms | 0% | 통과 |
| 200명 단계 부하 (2차) | 431.6ms | 531.9ms | 0% | 통과 |
| 300명 단계 부하 (2차) | 2,050.5ms | 2,509.4ms | 0% | 응답 시간 미달 |
| 400명 단계 부하 (2차) | 3,387.8ms | 3,795.3ms | 0% | 응답 시간 미달 |
| 10초 동안 200명 급증 (1분 유지) | 2,042.3ms | 2,792.6ms | 0% | 응답 시간 미달 |

**병목 분석 및 장애 대응**

- 두 번의 점진적 부하에서 200명까지 팀 기준을 충족했다. 300명 구간부터 CPU 유휴율이 0~2%로 떨어지고 load average가 17~19로 올라 응답 시간이 급증했다. CPU가 우선적인 병목이었다.
- 1차 400명 구간 끝에서 앱 컨테이너가 768MiB 메모리 한도에 도달해 cgroup OOM(exit 137)으로 종료됐고 약 25초 후 자동 복구됐다. 해당 단계 실패율은 12.37%였다.
- 앱 메모리 한도 768MiB → 1GiB, JVM 최대 힙 비율 75% → 60%로 변경한 후 2차 400명 구간까지 재시작 없이 완료했고 실패율은 0%였다. 300명 이상에서의 응답 시간 병목은 그대로 남았다.

부하용 계정 3개, 제한된 게시글 데이터, 프로필별 1~2회 측정의 결과다. 이미지 요청, AI·결제 변경·가입 등 외부 서비스 호출과 SSE 이벤트 수신은 조회·쓰기 합격선에서 제외했다. 실제 지속 가능한 동시 사용자 수의 일반화에는 추가 측정이 필요하다.

[부하 시험 설계·운영 실측 전체 기록](docs/verification/SCRUM-160-load-test.md) · [k6 시나리오 및 실행 방법](loadtest/README.md)

### 10.2 품질 및 통합 QA

| 검증 영역 | 확인 기록 |
| --- | --- |
| 데이터·API 계약 | 실제 KAMIS 표본 격리 적재와 API 응답 대조, 예측 산출물 검증, 입력·권한·실패 응답 회귀 검사 |
| OpenAPI | 12월 18일 공통 오류·보안·성공 상태 계약 보강 대상 테스트 19개 통과(실패·오류·스킵 0). 전체 2,173개 테스트 중 가격 적재 테스트의 시각 의존 단언 1건이 실패했으며 해당 테스트의 단독 재실행 3회는 모두 통과했다. |
| 운영 사용자 흐름 | 12월 17~18일 가입·인증·탈퇴, 시세·출하 지켜보기, 게시판·팔로우·알림, 일반 회원 챌린지 참여·인증, AI 질문·구독 흐름을 브라우저와 API로 점검했다. |
| 구독 | 운영 테스트 결제 시작·해지 예약·해지 취소·환불·재구독·카드 변경·구독 중 탈퇴를 확인했다. 결제 실패·유예·재시도·만료 상태 전이는 로컬 가짜 결제사에서 확인했다. |
| 장애·복구 | Redis 장애 재현, 테스트 환경에서 DB 복원과 이전 이미지 교체 점검 절차를 구성했다. 12월 11일 배포 시 점검 조건이 정상 버전을 실패로 판단하여 자동 복원이 동작했고 조건 수정 후 재배포했다. |

[실측 적재 검증](docs/verification/SCRUM-94-real-sample-load-evidence.md) · [OpenAPI 검증](docs/verification/SCRUM-81-openapi-remaining-2026-12-14.md) · [격리 복원](docs/verification/SCRUM-79-isolated-restore.md) · [앱 롤백 점검](docs/verification/SCRUM-79-isolated-app-rollback.md)

운영 QA 상세는 팀 Notion의 [51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668), 배포 확인은 [52 발표용 기술 다이어그램](https://app.notion.com/p/43e790e5641881d4b762e6e7d9340b99)에 기록했다.

## 11. 협업 및 개발 프로세스

### Jira · Notion 연동

작업은 Jira SCRUM 프로젝트에서 에픽·스토리·작업·하위 작업 이슈로 관리했다. 이슈 상태는 `해야 할 일 → 진행 중 → 완료` 3단계로 두고, 막힌 작업은 플래그로 표시했다. 인수 조건 충족, PR 병합, CI 통과를 모두 만족해야 `완료`로 옮겼다.

기획·설계 문서와 작업 현황을 한 곳에서 보기 위해 서드파티 자동화 도구 [Make](https://www.make.com)로 Jira와 Notion을 연동했다. Make 시나리오가 Jira 이슈의 제목·키·상태·링크를 Notion의 `Jira 이슈 미러` 데이터베이스에 동기화하고, 팀은 Notion에서 요구사항·API 명세·WBS·QA 기록과 이슈 진행 상황을 함께 확인했다. 이슈의 생성·수정은 Jira에서만 하고 Notion 미러는 조회·링크용으로 사용했다.

### 작업 관리 · Git

1. Notion에서 요구사항·API·데이터 계약을 정리하고 Jira SCRUM 이슈에 구현 범위와 인수 조건을 기록한다.
2. `dev`에서 `<prefix>/SCRUM-<n>-<description>` 브랜치를 만들고 변경을 PR로 검토한다. `dev`에 squash merge하고 `dev → main` 릴리스는 merge commit으로 통합한다.
3. GitHub ruleset의 필수 CI를 통과한 변경을 병합한다. BE는 Spotless 및 Maven verify, FE는 계약 테스트·빌드·mock 격리 검사, ML은 lint·포맷·pytest·빌드를 수행한다.
4. FE는 Vercel에서 배포하고 BE·ML은 컨테이너 이미지와 운영 스크립트로 갱신한다. 통합 QA 기록 및 실제 배치·헬스 체크 결과를 확인한다.

### AI 개발 도구 활용

팀은 Claude Code와 Codex 등의 개발 도구를 활용했다. 개발자들이 기능 범위·계약·기술 결정을 정하고, 작업별 지시서에 변경 범위와 테스트 조건을 명시했다. 별도 worktree에서 생성된 코드와 테스트를 검토하고, 필요한 수정과 CI 검증을 거쳐 병합했다. 운영 환경에서 직접 확인한 결과와 로컬·합성 테스트 결과를 구분해 기록했다.

두 개발자 모두 [Orca](https://github.com/stablyai/orca)에서 여러 AI 코딩 세션을 관리했다.

[작업 분해(WBS)](docs/design/wbs.md) · [개발 일정](docs/design/gantt.md) · [생성형 AI 활용 및 검증 방식](docs/design/external-api-and-ai-usage.md) · [ML 개발·검증 흐름](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/development-workflow.md)

## 12. 팀원별 기여

Jira 담당 이슈와 병합된 구현·검증 기록에 근거해 주요 작업을 정리했다. 공동 작업은 범위를 함께 검토하고 결과를 통합했다.

| 팀원 | 주요 기여 및 근거 |
| --- | --- |
| **이영후** | BE 초기 구성·공통 API·회원 DB 설계, JWT·Redis 인증과 Google·네이버 OAuth, 탈퇴 재인증·비밀번호 변경 및 재설정 (SCRUM-16, 18, 20~22, 25~27, 61) |
| | 게시글 CRUD·이미지 수명 주기·좋아요 및 일별 조회수 API, 게시판·이미지·프로필 FE 연동 (SCRUM-29~33, 35, 38) |
| | ML 가격 데이터 계약·시계열 기준 모델·시간순 평가·품목 선정·실측 및 예측 산출물 기술 검증 (SCRUM-40, 43~44, 65, 67, 69, 71) |
| | 출하 지켜보기 기획·BE·FE 구현, SSE BE 연결 수명 주기 및 운영 복구 검토, OpenAPI 회귀 계약 보강 (SCRUM-73, 79, 81, 117~119) |
| **고경민** | FE 기반·공통 HTTP·인증 화면·가격 차트·전역 상태·라우터 가드·디자인 v5.1 및 반응형 화면 구현, 실제 BE 연동 (SCRUM-17, 19, 23, 28, 42, 47~48, 60, 86, 90~92, 95, 128~140) |
| | 댓글·프로필·팔로우 API, 알림 DB·FE SSE 연동, 가격 카탈로그 및 실측·예측 적재·조회 (SCRUM-34, 36~37, 41, 45~46, 49~51, 72, 74, 122~124) |
| | KAMIS 수집·정규화·품질 검사, 데이터·평가 교차 검토, 운영 LightGBM 모델·품목 확장·도매 및 개선 후보 실험 (SCRUM-39, 66, 68, 70, 94, 115~116, 121, 125~127) |
| | AI 도구 호출·프롬프트·사진 코칭·챌린지·구독 BE/FE, FE·BE·ML 운영 연계, 통합 QA·부하 시험·CI 및 개인정보 정리 (SCRUM-76, 80, 82, 106~114, 129~130, 143~147, 160) |

상세 작업은 [WBS](docs/design/wbs.md)와 각 저장소 PR 이력에서 확인할 수 있다. 기여 범위는 AI 개발 도구 활용과 공동 작업을 포함한 담당 이슈 기준으로 정리했다.

## 13. 실행 방법

### 사전 준비

Java 25(Temurin), Docker, Node.js 24 이상 및 npm 10 이상, Python 3.13, uv가 필요하다. Java 빌드에는 저장소의 Maven Wrapper를 사용한다.

```bash
git clone https://github.com/AgriHungry/agrihungry-back-spring.git
git clone https://github.com/AgriHungry/agrihungry-front.git
git clone https://github.com/AgriHungry/agrihungry-ml.git
```

### Backend

BE 저장소에서 실행한다(macOS/Linux).

```bash
cd agrihungry-back-spring
cp .env.example .env
cp src/main/resources/application-local.example.yml src/main/resources/application-local.yml
docker compose up -d
export JWT_SECRET="$(openssl rand -base64 32)"
./mvnw spring-boot:run
```

Windows PowerShell에서는 파일을 `Copy-Item`으로 복사하고, `$env:JWT_SECRET = (openssl rand -base64 32)`로 서명 키를 지정한 뒤 Maven Wrapper 명령에 `.\mvnw.cmd`를 사용한다. PowerShell에서 `openssl`을 찾지 못하면 Git Bash에서 같은 명령으로 값을 만든다. `JAVA_HOME`이 JDK 25를 가리키는지 `./mvnw -v`로 확인한다.

- 헬스 체크 `http://localhost:8080/actuator/health`
- Swagger UI `http://localhost:8080/swagger-ui.html`
- `JWT_SECRET`은 필수 값이다. 기본값이 없어 설정하지 않으면 앱이 기동하지 않는다. Base64로 디코딩했을 때 32바이트 이상이어야 하며, `.env.example`의 예시 값은 `-`가 들어 있어 Base64 디코딩에 실패하므로 위 생성 명령으로 만든 값을 쓴다.
- Compose는 `.env`를 읽지만 Spring Boot는 자동으로 읽지 않는다. `JWT_SECRET`은 앱을 실행하는 셸의 환경 변수로 지정하고, `.env`에서 DB 비밀번호나 포트를 변경했으면 앱 실행 환경에도 동일한 값을 설정한다.
- 애플리케이션 실행 시 스키마는 Flyway가 초기화한다. 가격 카탈로그는 초기화되지만 운영 관측·예측 데이터는 포함되지 않는다.

### Frontend

별도 터미널에서 FE 저장소를 실행한다.

```bash
cd agrihungry-front
npm ci
cp .env.example .env
VITE_USE_MOCK=false AGRIHUNGRY_DEV_API_PROXY_TARGET=http://localhost:8080 npm run dev
```

개발 서버는 `http://localhost:5173`에서 실행된다. Windows PowerShell에서는 `$env:VITE_USE_MOCK='false'`, `$env:AGRIHUNGRY_DEV_API_PROXY_TARGET='http://localhost:8080'` 환경 변수를 지정하고 `npm.cmd run dev`를 실행한다.

화면을 독립적으로 확인하려면 로컬 프록시 없이 `VITE_USE_MOCK=true`로 개발 서버를 실행한다. 챌린지·출하 지켜보기·AI·구독은 각 스위치를 설정해야 한다. 기능에 따라 대응되는 BE 설정이 필요하다. 실제 가격 데이터 연동과 합성 가격 시연은 [FE 실행 가이드](https://github.com/AgriHungry/agrihungry-front/blob/main/README.md#로컬-be-연결-개발-프록시-scrum-76-선택) 및 [합성 가격 시연 문서](https://github.com/AgriHungry/agrihungry-front/blob/main/docs/synthetic-price-local-demo.md)를 따른다.

### ML

```bash
cd agrihungry-ml
uv sync --locked
uv run agrihungry-ml --help
uv run agrihungry-ml service-forecast --help
```

KAMIS 인증 정보가 있다면 ML 저장소의 `.env.example`을 `.env.local`로 복사해 본인 키를 설정한다. 로컬에 이용 가능한 가격 이력 CSV가 있는 경우 아래 명령으로 운영과 동일한 가격 전용 모델의 예측 산출물을 생성할 수 있다.

```bash
uv run agrihungry-ml service-forecast --model lgbm-price-v1 \
  --history-csv price_history.csv --base-date 2026-12-22 --out-dir out/20261222
```

`price_history.csv`에는 해당 기준일의 충분한 과거 가격 이력이 필요하다. [입력 CSV·산출물 계약](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/service-forecast-contract.md)과 [ML 설치·수집 가이드](https://github.com/AgriHungry/agrihungry-ml/blob/main/README.md)에 재현 절차가 있다. 실측·예측의 격리 적재 절차는 [BE 적재 가이드](docs/verification/SCRUM-72-be-batch-load.md)를 따른다.

### 테스트 및 품질 검사

```bash
# Backend — Docker가 실행 중이어야 통합 테스트 포함
./mvnw verify

# Frontend
npm test
npm run build
npm run check:build

# ML
uv run ruff check .
uv run ruff format --check .
uv run pytest
uv build --wheel
```

각 명령은 해당 저장소 디렉터리에서 실행한다. Testcontainers를 쓰는 BE 통합 테스트는 Docker가 꺼지면 건너뛸 수 있으므로 테스트 리포트의 skipped 수도 확인한다. 운영 Swagger UI와 `/v3/api-docs`는 외부에 공개하지 않는다. 실제 기능의 키와 운영 데이터는 각 저장소의 환경 변수 예시 및 계약에 맞게 별도 준비한다.

## 14. 상세 기술 문서

| 문서 | 경로 |
| --- | --- |
| 요구사항 정의서 및 과제 명세 대응표 | [requirements.md](docs/design/requirements.md) |
| Use-Case Diagram | [use-case.md](docs/design/use-case.md) |
| 화면 설계서 | [screen-design.md](docs/design/screen-design.md) |
| 통합 ERD | [erd.md](docs/db/erd.md) |
| DB Schema.sql 및 마이그레이션 원본 | [schema.sql](docs/db/schema.sql) · [Flyway migration](src/main/resources/db/migration) |
| WBS · Gantt Chart | [wbs.md](docs/design/wbs.md) · [gantt.md](docs/design/gantt.md) |
| 외부 API 및 생성형 AI 활용 | [external-api-and-ai-usage.md](docs/design/external-api-and-ai-usage.md) |
| 통합 REST API 명세 | [rest-api.md](docs/api/rest-api.md) |
| 도메인별 상세 API | [가격](docs/price/price-read-api.md) · [출하 지켜보기](docs/watch/watch-group-api.md) · [AI 시세](docs/ai/chat-api.md) · [AI 사진 코칭](docs/ai/crop-coaching-api.md) · [구독](docs/subscription/subscription-contract.md) |
| MyBatis·DB 설계 | [DB 문서](docs/db) · [MyBatis 관례](docs/db/mybatis.md) |
| 운영 배포·복구 | [배포 준비](docs/deployment/SCRUM-52-deployment-preparation.md) · [HTTPS 배포](docs/deployment/SCRUM-76-ec2-https-deployment.md) · [검증 기록](docs/verification) |
| 데이터 수집·모델 실험 | [ML docs](https://github.com/AgriHungry/agrihungry-ml/tree/main/docs) |
| 활용 데이터셋 | [dataset.md](https://github.com/AgriHungry/agrihungry-ml/blob/main/docs/dataset.md) |
| 발표 자료 | [agrimate-presentation.pptx](docs/presentation/agrimate-presentation.pptx) (GitHub에서는 미리보기가 되지 않아 내려받아 PowerPoint로 본다) |
| 발표용 기술 다이어그램 | [Notion 52 발표용 기술 다이어그램](https://app.notion.com/p/43e790e5641881d4b762e6e7d9340b99) |

**DB Schema.sql**은 27개 Flyway SQL 마이그레이션을 기반으로 34개 애플리케이션 테이블과 14지역·12품목의 카탈로그 초기 데이터를 포함한다. 변경 시 `bash scripts/docs/build-schema-sql.sh`로 다시 생성할 수 있다. 통합 ERD의 규모는 마이그레이션 27개 기준 테이블 34개, 컬럼 321개, 외래 키 44개다(2026년 12월 23일 빈 MySQL 8.4 대조. 마지막 마이그레이션의 열 2개는 DDL에서 더해 계산했다). 이후 스키마가 바뀌면 마이그레이션 파일을 기준으로 한다.

과제의 회원·팔로우·챌린지·게시판·댓글 요구사항을 구현했고, 식단 관련 F1301~F1305는 출하 지켜보기로 대응했다. F1305(분석)의 충족 범위는 확인이 필요하다. AI 운동 코칭(F1317)은 작물 사진 출하 준비 코칭으로 대응했으며 F1316의 출하 관찰 AI 분석 기능은 구현하지 않았다. 이 서비스 도메인의 생성형 AI 기능으로 시세 질문 도우미를 제공한다. 상세 대응은 [요구사항 정의서 6장](docs/design/requirements.md#6-과제-명세-대응표)에 있다.

## 15. 회고 및 개선 방향

### 프로젝트 회고

- **데이터 품질과 모델 검증** — 초기 두 품목에서 서비스 범위를 확장하는 과정에서 계절 공백과 품종·등급·단위 정합성을 고려해야 했다. 예측 후보의 교차검증 이득이 이후 구간에서 재현되는지 평가하고 모델 채택을 판단하는 과정을 경험했다.
- **서비스 운영** — 실제 배포·사용자 흐름을 검증하면서 소셜 탈퇴, 인증 장애 응답, 구독 상태 전이처럼 여러 시스템 경계를 넘는 문제를 발견하고 보완했다. 부하 시험으로 초기 인프라의 성능 한계를 수치화했다.
- **협업과 검증** — 두 개발자가 API·데이터 계약과 인수 조건을 공유하고 코드 리뷰·CI·운영 확인을 통해 각 저장소의 변경을 통합했다. 업무 추적과 증거 기록을 개발 과정에 함께 남겼다.

### 팀원별 느낀점

| 팀원 | 느낀점 |
| --- | --- |
| **이영후** | 백엔드의 전체 구조와 개발 과정과 협업 도구의 활용법을 이해하는 데 어려움이 있었지만, 팀원에게 배우고 직접 적용하며 프로젝트의 설계와 운영 방식을 익힐 수 있었습니다. 또한 AI를 구조 설계, 명세서 작성, 작업 분리 등에 활용하면서 개발 방향을 설정하고 결과물을 검토하는 것이 개발자의 중요한 역할임을 깨달았습니다. |
| **고경민** | 여러 AI 에이전트에게 작업을 나눠 맡기고 결과를 검토해 통합하는 방식으로 프론트엔드, 가격 예측, 배포와 운영까지 넓은 범위를 개발했습니다. 이 과정에서 AI를 잘 쓰는 능력은 무엇을 만들지 명확히 정의하고, 결과를 테스트와 운영 화면으로 직접 검증하는 데서 나온다는 것을 배웠습니다. 또한 팀원과 API 형식과 완료 기준을 먼저 합의하고 Jira와 코드 리뷰로 진행 상황을 공유하면서, 사람과 AI가 함께 일하는 협업 구조를 설계하는 경험을 쌓을 수 있었습니다. |

### 알려진 한계 및 후속 과제

| 영역 | 남은 과제 |
| --- | --- |
| 가격 예측·데이터 | 1년 장기 예측의 수용 기준은 충족하지 못했고, 단기 예측의 서비스 정확도 수용 기준과 실제 사용자 효용은 추가 평가가 필요하다. 새 독립 검증 기간의 자료 축적, 품목별 예측구간 평가를 계속한다. 활용 데이터셋은 출처·범위·재수집 방법을 문서로 제출하고 가격 원값은 저장소에 두지 않는다. KAMIS 이용·재배포 조건 확인이 남아 있다. |
| 운영 성능 | 300명 이상 및 급증 시 응답 시간이 기준을 초과했다. CPU 병목 분석, Caddy 메모리 여유, SSE 끊긴 연결 정리 지연을 후속 이슈(SCRUM-162~164)로 관리한다. |
| 인증·개인정보 | 탈퇴 30일 경과 개인정보 정리 작업은 12월 15일 활성화했으나 실제 삭제 대상 발생 후의 처리 결과는 아직 확인하지 못했다. 알림 90일 만료 정리, 로그·백업 순환 보관 및 복원 후 재적용 절차의 운영 검증이 남아 있다. |
| AI·구독 | 자유 형식 AI 답변에는 오류 가능성이 있고, 실기기 및 다양한 시세·코칭 사례 점검이 더 필요하다. 운영에서의 실제 갱신 결제·재시도·만료와 안내 메일 발송을 추가 확인해야 한다. |
| 인프라·QA | 단일 서버 재배포 시 짧은 중단이 발생할 수 있다. 가동률 목표, 백업 주기·RPO·RTO, 실기기 및 접근성 평가를 추가로 정의하고 검증할 필요가 있다. |

### 확장 방향

서비스를 확장한다면 농업인(생산자)과 소비자를 직접 연결하는 직거래 플랫폼으로 발전시키는 방향을 구상했다. 현재 기능은 다음과 같이 이어서 활용할 수 있다.

| 현재 기능 | 직거래 플랫폼에서의 역할 |
| --- | --- |
| 가격 조회·예측 | 생산자는 지역 시세와 예측 범위를 참고해 판매 가격을 정하고, 소비자는 판매 가격이 시세 대비 어느 수준인지 확인한다. |
| 출하 지켜보기 | 출하 예정 작물과 출하일을 판매 예정 상품으로 공개해 예약 주문을 받는다. |
| 커뮤니티·팔로우·알림 | 소비자가 생산자를 팔로우하고 재배 과정과 출하 소식을 알림으로 받는다. |
| 구독 결제 | 정기 결제 구조를 제철 농산물 정기 배송 구독으로 확장한다. |

유통 단계를 줄이면 생산자는 판매 가격을 직접 정할 수 있고, 소비자는 산지와 재배 과정을 확인하고 구매할 수 있다. 실제 거래를 제공하려면 주문·배송·정산 기능, 통신판매 관련 법적 요건, 상품 품질과 분쟁 처리 기준을 새로 설계해야 한다.

WBS 및 Gantt의 시간과 일정은 계획값이며 실제 투입 시간을 측정한 수치는 아니다.
