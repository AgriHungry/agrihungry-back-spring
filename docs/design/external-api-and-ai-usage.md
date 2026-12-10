# 외부 API 및 생성형 AI 활용 내용 정리

- 기준일: 2026-12-09 (생성형 AI 서비스 기능의 상태는 2026-12-09, 나머지와 아래 커밋 집계는 2026-12-08 기준)
- 기준 커밋(`dev`, 2.3의 집계 기준): BE `d403801`, FE `f9d6947`, ML `711562f`
- 출처: 세 저장소의 코드·문서·커밋 이력, 저장소 밖의 팀 작업 기록(작업 규칙, 지시서 틀, 지시서). 이 문서를 만들며 운영 서버·DB와 외부 API는 호출하지 않았다. 생성형 AI 서비스 기능의 운영 상태와 운영 확인(2026-12-09)은 운영에서 확인한 결과를 전달받아 옮긴 것이다.
- 이 문서의 초안도 아래 2.2의 방식으로 AI 작업자 세션이 만들었다.

## 요약

- 개발 과정에서는 생성형 AI 코딩 도구를 썼다. 먼저 볼 것은 [사람이 정하거나 승인한 지점](#22-개발-과정의-활용-방식)(2.2)과 [검증한 방법과 한계](#25-ai-산출물을-검증한-방법과-한계)(2.5)다.
- **서비스 기능의 생성형 AI "AI 농사 도우미"를 BE·FE 모두 구현해 운영에서 켰다(2026-12-09 운영 확인).** BE가 생성형 AI API를 서버 단에서 호출한다(공통 모듈, 챗봇 시세 질문, 사진 출하 준비 코칭). FE는 `/ai` 화면이다. 사진 코칭이 F1317에 대응한다. F1316(AI 식단 분석)에 해당하는 기능(식단 대응인 출하 관찰의 AI 분석)은 구현하지 않았고, 이 서비스 영역(농산물 가격)의 생성형 AI 기능으로 시세 질문 챗봇을 만들었다. 모델·프롬프트 버전·운영 확인·한계는 [2.1](#21-서비스-기능-ai-농사-도우미-운영-반영)에 있다.
- [팀원별 활용 방식](#26-팀원별-활용-방식)(2.6) 중 이영후 쪽은 작성 예정이다.

## 1. 외부 API

### 1.1 목록

| 이름 | 용도(구현 기능) | 호출하는 곳 | 인증(키 이름만) | 호출 제한·주의 | 운영 상태 | 근거 |
| --- | --- | --- | --- | --- | --- | --- |
| KAMIS 일별 품목별 소매가격 | 지역·품목별 최신 가격, 기간 차트·표의 원천 | ML 저장소의 수집기(일일 배치) | `KAMIS_CERT_ID`, `KAMIS_CERT_KEY` | 요청 1건의 조회 기간 최대 1년. 공식 쿼터·요청 간격은 미확인이며, 수집기는 자체 선택값(간격 2초, 질의당 3회 시도, 일일 실행의 요청 예산 90)을 쓴다. 이용·재배포·출처 표시 조건 미확인 | 사용 중(2026-12-07 전달 기록) | [원본 계약](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/kamis-source-contract.md), [수집 계획](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/collection-plan.md), [데이터 계약](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/price-data-contract.md), [수집기 이미지](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/scrum80-collector-image.md), [운영 적재 현황](../verification/SCRUM-94-real-sample-load-evidence.md) 10장 |
| 메일 발송(SMTP) | 비밀번호 재설정 코드, 소셜 가입·탈퇴의 이메일 확인 코드 | BE | `PASSWORD_RESET_MAIL_HOST`, `_PORT`, `_USERNAME`, `_PASSWORD`, `_FROM`(켜기 `_ENABLED`) | TLS 필수(STARTTLS 또는 SSL), 무인증 발송 없음. 발송 스레드 2개·대기열 100건. 메일 공급자는 저장소 문서에 정해 적은 것이 없다 | 재설정 메일 사용 중(2026-12-04부터 켜졌다는 기록). 소셜 가입 확인 메일은 켠 기록 없음 | [`application.yml`](../../src/main/resources/application.yml), [OAuth 롤아웃](../deployment/SCRUM-25-oauth-rollout.md) 0장 |
| Google OAuth(OpenID Connect) | 소셜 로그인·가입, 탈퇴 본인 재확인. 연결 폐기는 작업자만 있고 폐기 대상을 넣는 경로가 아직 없다 | BE(브라우저는 제공자 화면으로 이동만 한다) | `OAUTH_GOOGLE_CLIENT_ID`, `OAUTH_GOOGLE_CLIENT_SECRET`(켜기 `OAUTH_GOOGLE_ENABLED`) | 시도마다 state·nonce·PKCE 값을 새로 만든다. 탈퇴 재인증은 `prod`에서 켤 수 없다. 실제 제공자 왕복은 BE 저장소 검증에 없다(가짜 제공자) | **꺼짐** | [OAuth 롤아웃](../deployment/SCRUM-25-oauth-rollout.md), [소셜 탈퇴](../deployment/SCRUM-27-social-withdrawal.md), [폐기 작업자](../deployment/SCRUM-27-revocation-worker.md) |
| 네이버 로그인(OAuth) | 위와 같음 | BE | `OAUTH_NAVER_CLIENT_ID`, `OAUTH_NAVER_CLIENT_SECRET`(켜기 `OAUTH_NAVER_ENABLED`) | 신규 가입은 항상 이메일 코드 확인이 필요하다. 그 밖은 위와 같음 | **꺼짐** | 위와 같음 |
| Cloudflare R2(S3 호환 객체 저장소) | 프로필 사진, 게시글 이미지 저장 | BE | `R2_ACCOUNT_ID`, `R2_BUCKET`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, 게시글용 `POST_IMAGE_R2_*` | 버킷은 비공개이고 이미지는 앱 경로로 전달한다. 키가 빠지면 기동을 거부한다 | 프로필 사진: 사용 중(2026-12-06 운영 확인, 저장소 밖 작업 기록). 게시글 이미지: 2026-12-04 기록은 꺼짐, 이후 상태 미확인 | [비공개 버킷 전달](../deployment/SCRUM-32-private-bucket-delivery.md), [프로필 이미지 배포 절차](../deployment/SCRUM-38-r2-profile-image-rollout.md) |
| SSAFY GMS(생성형 AI, OpenAI 중계) | 챗봇 시세 질문, 사진 출하 준비 코칭([2.1](#21-서비스-기능-ai-농사-도우미-운영-반영)) | BE | `AI_API_KEY`(켜기 `AI_ENABLED`, `AI_PRICE_CHAT_ENABLED`, `AI_CROP_COACHING_ENABLED`) | 회원당 하루 시세 질문 30회·사진 10장, 호출당 20초·질문당 최대 45초. 제공처의 쿼터·보관 정책은 미확인 | **켜짐**(전체·시세 질문·사진 코칭 스위치 모두, 2026-12-09 운영 확인) | [공통 AI 모듈](../ai/README.md) |

- 운영 주소: FE `https://app.agrimate.site`, API `https://api.agrimate.site`.
- BE 설정에는 `KAMIS_API_KEY`가 선언돼 있지만 BE 코드는 읽지 않고 KAMIS를 호출하지 않는다([배포 준비](../deployment/SCRUM-52-deployment-preparation.md)).
- FE `dev` 소스의 URL 문자열을 검색한 범위에서 외부 API를 직접 부르는 코드는 찾지 못했다([FE 저장소](https://github.com/AgriHungry/agrihungry-front/blob/dev/README.md)).

### 1.2 "백엔드가 중계한다"는 요구와의 대응

과제 명세는 외부 데이터를 쓸 때 백엔드 서버가 중계해 보안과 데이터 정형화를 맡도록 한다. KAMIS는 사용자의 요청 때마다 부르지 않고 **배치가 중계한다.** ML 저장소의 수집기가 KAMIS를 호출해 인증값을 지운 원본과 정규화한 표본 파일을 만들고, BE 적재기가 그 파일을 읽어 지역·품목·날짜 대표값으로 DB에 넣으며, FE는 BE의 가격 API(I-0~I-3)만 부른다. 따라서 KAMIS 키는 브라우저에 전달되지 않는다. 메일, OAuth 코드 교환, 객체 저장소도 BE가 호출하고 비밀값은 서버 환경 변수로만 넣는다. 적재 경로는 [적재 기록](../verification/SCRUM-72-be-batch-load.md), 조회 계약은 [가격 조회 API](../price/price-read-api.md)에 있다.

## 2. 생성형 AI 활용

### 2.1 서비스 기능: AI 농사 도우미, 운영 반영

서비스 기능 "AI 농사 도우미"는 BE·FE 모두 구현돼 운영에서 켜져 있다(2026-12-09 운영 확인). 제공처는 SSAFY GMS이고 BE 서버만 부른다. 전체·시세 질문·사진 코칭 스위치가 모두 켜져 있다. 개발 이력은 다음과 같다.

| 구분 | 작업 | 결과 |
| --- | --- | --- |
| BE | SCRUM-106 공통 AI 모듈 | [BE PR #103](https://github.com/AgriHungry/agrihungry-back-spring/pull/103) |
| BE | SCRUM-107 챗봇 시세 질문(AI-1)·남은 횟수(AI-3) | [BE PR #105](https://github.com/AgriHungry/agrihungry-back-spring/pull/105) |
| BE | SCRUM-107 사진 출하 준비 코칭(AI-2) | [BE PR #108](https://github.com/AgriHungry/agrihungry-back-spring/pull/108) |
| BE | SCRUM-110 사진 코칭 프롬프트 v2·v3 | [BE PR #110](https://github.com/AgriHungry/agrihungry-back-spring/pull/110), [#111](https://github.com/AgriHungry/agrihungry-back-spring/pull/111) |
| FE | SCRUM-108 디자인 시안, SCRUM-109 `/ai` 화면 | FE PR #92·#93. 운영 FE 설정 `VITE_AI_CHAT=true` |

**챗봇 시세 질문(AI-1)·남은 횟수(AI-3)**

| 항목 | 내용 |
| --- | --- |
| 제공처·모델 | SSAFY GMS(OpenAI Chat Completions 중계), 운영 모델 `gpt-4o-mini`. BE 서버만 호출하며 키는 서버 환경 변수 `AI_API_KEY`다 |
| 기능 | 회원이 "춘천 양파값 지난주보다 올랐어?"처럼 묻으면 AI가 질문을 해석해 서버 도구(최신 가격, 가격 변화, 지역 비교)를 부르고 쉬운 말로 설명한다. 숫자·근거·차트 링크는 서버가 도구 결과로 만든다. 회원당 하루 30회. 남은 횟수는 AI-3으로 본다 |
| 프롬프트 | 지금 운영 버전은 `price-chat.v3`다(2026-12-09 오후 운영 확인에서 사용량 기록의 프롬프트 버전이 `price-chat.v3`였다). 사용량 기록에 프롬프트 버전을 남긴다. 이 저장소 `dev`의 설정 기본도 [`price-chat.v3`](../../src/main/resources/ai/prompts/price-chat.v3.md)(SCRUM-111, 가격 변화를 이전→최근 순서와 해요체로 말하게 함)이며 운영에 반영됐다. 이전 판 [`v1`](../../src/main/resources/ai/prompts/price-chat.v1.md)·[`v2`](../../src/main/resources/ai/prompts/price-chat.v2.md)는 남겨 둔다 |
| 외부로 가는 자료 | 회원이 쓴 질문·대화, 프롬프트, 가격 도구 결과. 회원 식별 정보는 넣지 않는다 |
| 과제 대응 | **F1316(AI 식단 분석)을 구현한 것은 아니다.** 식단은 출하 전 시세 지켜보기로 대응 중이며(SCRUM-117/118, 구현 중) 그 생성형 AI 분석은 만들지 않았고, 이 서비스 영역의 생성형 AI 기능으로 시세 질문 챗봇을 만들었다 |
| 운영 확인(2026-12-09) | 오전: 시세 질문 1회 성공(`price-chat.v2` 때). 모델이 `get_latest_price` 도구를 불렀고, 답의 가격과 관측일이 홈 화면의 값과 일치했다. 오후: 가격 변화 질문 1회에서 프롬프트 버전이 `price-chat.v3`였고, 답이 이전 가격 → 최근 가격 순서와 해요체로 나왔다(이전 v2 답은 순서가 뒤바뀌었다). 남은 횟수(AI-3): `/ai` 화면에서 질문 30/30 → 29/30으로 줄었다 |
| 아직 없는 것 | 관심 작물 브리핑(관심 작물 기능이 아직 없다), 실기기 확인, 음성 입력 |
| 확인한 기록 | 가짜 GMS를 쓴 API 테스트, 실제 GMS의 [글·도구 호출·사진](../verification/SCRUM-106-gms-live-check.md)과 [도구 결과 왕복](../verification/SCRUM-107-gms-tool-result-check.md), 지어낸 가격으로 한 [프롬프트 v2·v3 비교](../verification/SCRUM-111-price-chat-prompt-v3-check.md)(질문마다 표본 2개) |
| 명세 | [챗봇 API](../ai/chat-api.md), [공통 AI 모듈](../ai/README.md) |

**사진 출하 준비 코칭(AI-2)**

| 항목 | 내용 |
| --- | --- |
| 기능 | 회원이 작물 사진을 올리면 AI가 작물 후보와 확신 등급, 보관·선별·포장 체크리스트를 만든다. 확신이 낮거나 여러 작물이 섞였으면 후보 확인을 요청하고, 회원이 작물을 고른 뒤(확인 단계, 일회용 확인 토큰) 코칭한다. 지원 품목이면 **서버가** 가격 서비스의 값으로 지역 시세 메모를 붙인다(모델은 숫자를 만들지 않는다). 사진으로 품질을 판정하지 않고 출하를 권하지 않는다. 하루 10장(사진 단계만 센다). JPEG·PNG, 10MB 이하 |
| 과제 대응 | **F1317**에 대응한다. 생성형 AI의 이미지 입력으로 사진을 분석해 이용자에게 도움 정보를 준다 |
| 제공처·모델 | 위와 같은 GMS. 운영 모델은 `gpt-4o`다(환경 변수 `AI_VISION_MODEL`로 바꿨다. 설정 기본값은 `gpt-4o-mini`). 사진은 `detail: low`. 답은 JSON 스키마 형식이며 서버가 다시 검증한다 |
| 프롬프트 | 운영 버전은 [`crop-coaching.v3`](../../src/main/resources/ai/prompts/crop-coaching.v3.md)다(사용량 기록에 `crop-coaching.v3`를 남긴다). v3는 후보 이름에서 품종·색을 빼고, 빛 가리기를 필수에서 빼고, 눌러 확인하는 선별을 금지한다. 이전 판 [`v1`](../../src/main/resources/ai/prompts/crop-coaching.v1.md)·[`v2`](../../src/main/resources/ai/prompts/crop-coaching.v2.md)는 남겨 둔다 |
| 외부로 가는 자료 | EXIF(위치정보 등)를 지우고 긴 변 768px 이하로 줄인 사진, 회원이 고르거나 쓴 작물 이름, 프롬프트. 회원 식별 정보는 넣지 않는다. 사진 속에 찍힌 내용(사람·글자 등)은 그대로 간다 |
| 사진 보관 | **저장하지 않는다**(디스크·DB·객체 저장소·로그·사용량 기록 모두). 제공처 쪽의 보관 정책은 미확인 |
| 운영 확인(2026-12-09) | 양파 근접 사진 → 코칭과 지역 시세 메모. 여러 작물이 섞인 사진 → 후보 확인 요청 → 확인 단계 뒤 코칭. 같은 확인 토큰을 다시 쓰면 400 |
| 확인한 기록 | 가짜 GMS를 쓴 API 테스트, 실제 GMS에 [사진 + JSON 스키마 2회](../verification/SCRUM-107-gms-crop-coaching-check.md)(시험용 도형 그림), 실제 사진 7장의 [v1·v2 비교](../verification/SCRUM-110-crop-coaching-prompt-v2-check.md)와 [v3 + `gpt-4o` 확인](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md) |
| 명세 | [사진 코칭 API](../ai/crop-coaching-api.md) |

**알려진 한계**(SCRUM-110 기록과 운영 확인에 근거)

- 조언이 일반적인 문장 위주다. v3 + `gpt-4o`로 한 확인에서도 틀린 조언(가지에 "건조한 곳")과 일반 문장이 남았다.
- 품목 판정이 흔들릴 때가 있다(양파 사진 후보에 "적양파"가 한 번 나왔다). 인식 정확도는 측정하지 않았다.
- 시세 질문 AI의 문장이 도구 결과와 다를 수 있다. 서버는 `answer`를 검사하지 않으며 숫자·근거·링크만 도구 결과로 만든다.
- 실기기 확인과 음성 입력은 없다.
- 하루 사용 횟수 제한이 있다(시세 질문 30회, 사진 10장).
- 운영 확인은 위의 몇 건뿐이며 부하·장기 사용은 확인하지 않았다.

가격 예측은 생성형 AI가 아니라 통계·ML 모델이다.

- 현재 선택안은 **persistence**(마지막 유효 관측값을 그대로 예측값으로 쓰는 기준 모델, 입력은 7일 이내)다. 잠정 정책이며 팀 확정이 아니다([선택·수용 정책](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/scrum44-selection-policy.md)).
- 학습 후보로 릿지 회귀(`ridge_candidate`)를 만들어 이동 평균·계절 기준·평균 회귀와 시간순 검증으로 비교했고, persistence를 일관되게 이기지 못해 채택하지 않았다([모델 비교](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/scrum69-model-selection.md)).
- 1년 주별 예측 후보도 채택하지 않았다([장기 후보 검증](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/scrum70-year-candidate.md)).
- **운영에서는 예측을 제공하지 않는다**(예측 API I-4는 "제공되지 않음").

### 2.2 개발 과정의 활용 방식

아래는 고경민 쪽 작업 기록의 방식이다. 작업 규칙 파일은 세 저장소 밖에 있고, 규칙은 진행 중에 바뀌었으므로 모든 커밋에 똑같이 적용됐다는 뜻은 아니다.

| 단계 | 누가 | 하는 일 |
| --- | --- | --- |
| 1. 작업 정의 | 마스터(Claude Code, 작업 규칙에 적힌 모델은 `claude-fable-5-2`) | Notion 명세·Jira 완료 기준·코드를 다시 읽고, 확인한 사실과 확인하지 못한 것을 나눠 지시서를 쓴다 |
| 2. 구현 | 새 Claude Sonnet 작업자 세션 | 대상 저장소의 별도 worktree에서 구현·검증하고 로컬 커밋만 한다. 판단이 갈리면 묻는다 |
| 3. 독립 검토 | 마스터 | 본 코드와 테스트 코드의 diff를 모두 읽는다. 인증·운영 설정·DB 마이그레이션 PR은 코드 리뷰를 한 번 더 돌린다 |
| 4. 수정 | **새** 작업자 세션 | 검토 지적을 지시서로 받아 고친다. 세션을 재사용하지 않는다 |
| 5. 검증·통합 | 마스터 | PR CI를 확인해 통합하고, 화면·실시간 동작은 운영 반영 뒤 브라우저로 확인한다 |

사람(고경민)이 정하거나 승인하는 지점:

- API 계약·범위·디자인 목표 같은 결정(지시서의 "사용자 결정"으로 적힌다).
- 검토에 결함이 남았거나, 운영 DB 직접 수정·운영 설정 변경·기능 켜기가 따르는 배포. 검토와 CI가 통과한 그 밖의 변경은 건별 승인 없이 반영하도록 2026-12-06에 승인했다(개발 단계 한정).
- 운영 사이트의 비밀번호 입력, 팀원에게 메시지 보내기.

ML 저장소는 [개발·검증 흐름](https://github.com/AgriHungry/agrihungry-ml/blob/dev/docs/development-workflow.md)을 따로 둔다. 그 문서는 Codex를 조정·최종 검증자로, Claude Code를 구현 작업자(수정마다 새 세션)로 적고, `.claude/`에 외부 공개 도구 모음(ECC)의 검증 절차·리뷰 에이전트 사본을 둔다([출처 기록](https://github.com/AgriHungry/agrihungry-ml/blob/dev/.claude/ECC-PROVENANCE.md)). BE 문서에도 Codex의 확인 기록이 있다([OAuth 롤아웃](../deployment/SCRUM-25-oauth-rollout.md)). Codex는 커밋 trailer에 나오지 않아 아래 집계에 없고, 사용 범위와 모델은 **미확인**이다.

### 2.3 사용한 도구·모델: 커밋 trailer 집계

`git log --format=%b <기준 커밋> | grep -i co-authored-by`로 센 **trailer 줄 수**다. 합쳐진 커밋 하나에 같은 줄이 여러 번 있을 수 있어 커밋 수와 다르다. 이름은 trailer에 적힌 그대로이며, 대소문자만 다른 `Co-Authored-By`·`Co-authored-by`는 합쳤다.

| 저장소(기준) | `Claude Opus 5.5` 줄(커밋) | `Claude Sonnet 5.5` 줄(커밋) | Claude trailer가 있는 커밋 / 전체 커밋 |
| --- | --- | --- | --- |
| agrihungry-back-spring(`d403801`) | 59 (47) | 70 (67) | 112 / 250 |
| agrihungry-front(`f9d6947`) | 55 (16) | 61 (61) | 77 / 137 |
| agrihungry-ml(`711562f`) | 38 (21) | 12 (12) | 33 / 66 |

- 전체 커밋에는 병합 커밋이 들어 있다. 한 커밋에 두 모델이 함께 적힌 경우가 있어 모델별 커밋 수의 합이 더 클 수 있다.
- BE에는 사람 공동 작성자 trailer 1줄이 있으며 위 표에서 뺐다.
- trailer가 없는 커밋이 AI를 쓰지 않았다는 뜻은 아니고, trailer만으로 AI가 만든 분량을 알 수도 없다. 코드를 커밋하지 않는 마스터 세션의 사용은 여기에 나오지 않는다.

### 2.4 프롬프트

작업자에게 준 지시서가 곧 프롬프트다.

#### 지시서 틀(전문)

````markdown
# 작업자 지시서 틀

마스터가 작업자에게 주는 지시서는 아래 순서를 따른다. 꺾쇠 부분만 작업별로 채우고, "검증"과 "마무리"의 고정 항목은 빼지 않는다.

```
<SCRUM-번호> <BE|FE|ML>: <한 줄 목표>

대상: 이 worktree(<저장소>, 브랜치 <브랜치>, origin/dev 기준). 이 worktree 밖의 파일, 팀원 checkout, 운영 서버·DB, 기존 프로세스는 건드리지 않는다.

배경(사실)
- <확인된 사실만. 출처를 적는다: Notion 명세 페이지, Jira 완료 기준, 저장소 문서 경로와 커밋>
- <검증되지 않은 것과 운영 상태>

먼저 읽을 것(추측 금지)
- <파일·문서 목록>

구현 요구
1. <요구>
- 범위 밖: <하지 않을 것>
- 판단이 갈리면 `ask`로 묻는다. 계약에 없는 것을 지어내지 않는다.

검증(증거로 보고)
- <이 작업에만 해당하는 새 테스트와 확인 항목>
- 저장소 공통 검사(아래 표)를 실행한다.
- 실행하지 못한 검사는 이유와 함께 따로 적는다. 실행하지 않은 것을 통과했다고 쓰지 않는다.
- 이 호스트는 메모리가 빠듯하다. 메모리 부족으로 중단되면 재시도하지 말고 보고한다. 끝나면 자신이 띄운 프로세스·컨테이너를 정리한다.

마무리
- 로컬 커밋만(`[SCRUM-번호] <type>:` 접두). push·PR·Jira/Notion 쓰기·팀원 연락 금지.
- worker_done: 커밋 SHA, 변경 파일, 실행한 검사와 건수, 실행하지 못한 것, 스스로 정한 선택과 이유, 남은 위험. 테스트가 실패한 채면 Task 실패로 보고.
```

## 저장소 공통 검사

| 저장소 | 작업자가 실행 | 로컬에서 실행하지 않음 |
| --- | --- | --- |
| BE | `./mvnw spotless:check`, 바꾼 범위의 단위 테스트, Testcontainers 통합 테스트는 한 번에 한 클래스 | 전체 `./mvnw verify` (PR CI에서 확인) |
| FE | `npm test`, `npm run build`, `npm run check:build` | 개발 서버·브라우저를 오래 띄워 두기 |
| ML | `uv sync --locked`, `uv run ruff check .`, `uv run ruff format --check .`, `uv run pytest`, `uv build --wheel` | 승인 범위를 넘는 외부 호출(KAMIS 등) |

- FE의 `signupDocuments` 빌드 테스트 1건은 병렬 실행에서 Vite build 잠금 충돌로 실패할 수 있다. 단독 재실행으로 구분해 보고하게 한다.
- ML 저장소는 `.claude/`의 ECC 사본과 `docs/development-workflow.md`를 따른다. BE·FE에는 ECC를 두지 않는다(2026-12-05 사용자 결정).

## 마스터 검토에서 추가로 할 것

- 지시서를 쓰기 전에 Notion 명세와 Jira 완료 기준을 다시 읽는다. 저장소 문서만으로 쓰지 않는다.
- diff는 본 코드와 테스트 코드를 모두 읽는다.
- 인증, 운영 설정, DB 마이그레이션을 건드린 PR은 Claude Code 내장 코드 리뷰를 한 번 더 돌린다.
- 화면이나 실시간 동작이 바뀌는 작업은 운영 반영 뒤 브라우저로 확인한다.
````

#### 실제 지시서 발췌

서버·로컬 경로와 운영 절차의 세부는 `<생략>`으로 바꾸거나 뺐고, 줄인 곳은 `(중략)`으로 표시했다.

**① BE 기능 — 댓글 수정 API** · 결과: [BE PR #78](https://github.com/AgriHungry/agrihungry-back-spring/pull/78) · 만든 것: 댓글 수정 API(R-4), 댓글 응답의 `canEdit`·`edited`·`updatedAt`, 새로 언급한 회원 알림

````text
SCRUM-87 BE: 댓글 수정 API(R-4)를 추가하고 댓글 응답에 수정 관련 필드를 더한다
(중략)
배경(사실)
- "댓글 수정 기능을 보완하라"는 피드백이 있었다. 마스터 점검 결과 댓글 수정은 BE·FE에 없다. (중략)
- Notion "35 API 명세 (설계 초안 v2)"는 수정을 후속으로 미뤄 두었고, 고경민이 2026-12-06 아래 계약으로 진행을 결정했다(중략):
  - R-4 `PATCH /api/v1/posts/{postId}/comments/{commentId}`, 인증 필수. 작성자 본인만 수정한다. ADMIN은 삭제만 할 수 있고 남의 댓글을 수정할 수 없다(403 `AUTH_FORBIDDEN`).
(중략)
  - 알림: 이번 수정으로 **새로 추가된** 언급 회원에게만 MENTION 알림을 만든다(수정자 자신은 제외). (중략)
(중략)
- 스키마: `comment`에 `updated_at DATETIME(6)`이 이미 있다(중략). 수정 여부를 `updated_at > created_at`으로 판정할 수 있는지(작성 시 두 값이 같은지) 코드로 확인하고, 안 되면 마이그레이션을 임의로 더하지 말고 `ask`로 묻는다. (중략)
- 저장소 규칙: 쓰기는 R-2·R-3처럼 잠금 순서(작성 회원 → 게시글 → 댓글 → 언급 회원)를 지키고 JWT의 역할을 믿지 않는다. (중략)
(중략)
검증(증거로 보고)
- 통합 테스트(중략)를 더한다: 수정 성공(중략), 타인 403, ADMIN이 남의 댓글 수정 403(삭제는 여전히 가능), 비로그인 401, (중략)
- 고친 기존 테스트는 무엇을 왜 고쳤는지 항목별로 적는다. 단언을 약하게 만들지 않는다.
````

**② 수정 지시(fix) — 위 PR의 검토 지적** · 결과: 같은 [BE PR #78](https://github.com/AgriHungry/agrihungry-back-spring/pull/78) · 만든 것: 언급 반영의 교착 가능성 제거, CI에서 실패한 테스트와 문서 수정

````text
SCRUM-87 BE: 댓글 수정(R-4) PR #78의 검토 지적을 고친다
(중략)
배경(사실)
- `9787ba0`가 R-4 (중략)를 구현했고 draft PR #78로 올라가 있다. 계약은 <생략: 앞 지시서 경로>에 있고 바뀌지 않았다.
- 구현 작업자는 Docker가 꺼져 있어 Testcontainers 통합 테스트를 한 번도 실행하지 못했다. PR CI(중략)가 첫 실행이다. (중략)
- 독립 검토의 지적(마스터가 코드로 확인함):
  1. `CommentApiIntegrationTest`의 `update_notifications`(중략)가 실패한다. (중략) 본 코드는 맞고 기대값이 틀렸다.
  2. `CommentService.update`의 언급 교체가 교착을 만들 수 있다. (중략) 언급이 없는 서로 다른 두 댓글을 두 사람이 동시에 수정하며 언급을 하나씩 더하면 서로의 INSERT가 상대 갭 잠금을 기다려 한쪽이 교착으로 실패한다. (중략)
(중략)
구현 요구
1. CI 로그를 읽고 실패한 테스트를 전부 원인별로 고친다(중략). 단언을 약하게 만들지 않는다(중략).
(중략)
3. 지적 2에 대한 동시성 통합 테스트를 더한다(중략)
````

**③ FE 화면 — 모바일 가격·홈** · 결과: [FE PR #75](https://github.com/AgriHungry/agrihungry-front/pull/75) · 만든 것: 모바일 시안에 맞춘 가격·홈 화면, 품목 선택 시트, 가격 기록 없음 안내

````text
SCRUM-99 FE: 가격·홈 화면을 Figma v2 모바일 시안(B1~B4)에 맞춘다
(중략)
배경(사실)
- 사용자 결정(2026-12-07): FE 디자인 목표는 Figma「서비스 와이어프레임」v2 시안이고, 이 서비스는 모바일이 기준이다. 화면은 360px·390px부터 만들고 확인한다. (중략)
- 모바일 시안 B줄 그림(읽기만 한다. 저장소에 복사·커밋하지 않는다): <생략>. (중략)
- 시안과 운영의 사실이 다른 곳(운영의 사실을 따른다):
(중략)
  - 시안의 가격·날짜·글은 예시다. 문구에 숫자나 지역·품목 이름을 고정하지 않는다.
(중략)
구현 요구(767px 이하가 기준. (중략))
1. 가격 화면을 시안 B2의 순서와 밀도로 다시 배치한다. (중략)
   - 기준: 360×800과 390×844에서 `/prices`에 들어갔을 때(로그인 안내 띠 없음) 최신 가격 숫자가 스크롤 없이 하단 탭 위에 보인다.
2. 품목 선택을 시안 B3의 시트로 바꾼다(767px 이하). (중략) 대화상자 접근성을 지킨다: (중략) 새 라이브러리를 넣지 않는다.
(중략)
- 범위 밖: 게시판·로그인·프로필·알림 화면, 가격 API·계약·저장소 로직 변경, 예측 표시, 의존성 추가, (중략)
````

**④ ML 수집 — 서비스 지역 추가** · 결과: [ML PR #33](https://github.com/AgriHungry/agrihungry-ml/pull/33) · 만든 것: 일일 수집 지역을 5곳에서 14곳으로 넓힌 서비스 카탈로그

````text
SCRUM-41 ML: KAMIS 수집 카탈로그에 서비스 지역 9곳을 추가한다(기존 5곳 유지)
(중략)
배경(사실)
- 사용자 결정(2026-12-07): 서비스 지역을 기존 5곳(중략)에 더해, KAMIS 소매가가 조사되는 중소 도시로 넓힌다. (중략) 예측 대상 확대는 이번 범위가 아니다.
(중략)
  - 값이 없는 2곳(두 품목 모두 `001`): 의정부 3113, 김해 3818. 이번에 추가하지 않는다.
(중략) 조회 산출물은 <생략>(읽기만 한다. 가격 원값을 커밋·보고·문서에 옮기지 않는다).
(중략)
구현 요구
1. `kamis-daily`가 기본 실행에서 기존 5곳과 새 9곳을 모두 수집하게 한다. (중략) 대응하지 않는 이름이 있으면 지어내지 말고 보고한다.
(중략)
- 범위 밖: KAMIS 가격 API 호출(이미 마스터가 조회했다. 이 작업에서는 0건), 예측·학습 코드, BE·FE 저장소, 운영 서버, 품목 추가, 의정부·김해.
- 판단이 갈리면 `ask`로 묻는다. 코드표에 없는 것을 지어내지 않는다.
````

**⑤ 버그 수정 — 알림 이동·입력 보호·간헐 실패** · 결과: [FE PR #87](https://github.com/AgriHungry/agrihungry-front/pull/87) · 만든 것: 알림에서 게시글·프로필로 이동, 작성 중 새로고침·탭 닫기 확인, 병렬 테스트 간헐 실패 수정

````text
SCRUM-105 FE: 알림 대상 화면 연결, 작성 중 새로고침 보호, 병렬 테스트 간헐 실패 수정
(중략)
- (C) 이 호스트에서 병렬 `npm test`가 간헐 실패한다. (중략) vite 의존성 캐시를 여러 테스트 프로세스가 동시에 만드는 경합으로 추정되나 확인되지 않았다. (중략)
(중략)
C. 병렬 테스트 간헐 실패
9. 먼저 재현한다: 기준 커밋 상태에서 병렬 `npm.cmd test`를 5회 돌려 실패 횟수와 실패 파일·메시지를 기록한다. 원인을 코드로 확인한다(중략).
10. 원인에 맞는 가장 작은 수정을 한다. (중략) 전체를 직렬로 바꿔 실행 시간을 크게 늘리는 방식과, 실패를 재시도로 가리는 방식은 쓰지 않는다. CI 워크플로의 동작은 유지한다.
11. (중략) 원인을 확정하지 못하면 추정으로 고치지 말고, 확인한 사실과 남은 가설을 보고한다(이 항목만 미완으로 두어도 된다).
````

**⑥ 문서 — 제출용 설계 문서** · 결과: [BE PR #96](https://github.com/AgriHungry/agrihungry-back-spring/pull/96) · 만든 것: [설계 문서](README.md)(요구사항 정의서, Use-Case, WBS, Gantt, 화면 설계서)

````text
SCRUM-56 BE(문서): 제출용 설계 문서 4종(요구사항 정의서, Use-Case, WBS·Gantt, 화면 설계서)을 저장소에 둔다
(중략) 문서만 추가한다(제품 코드·테스트·설정·마이그레이션 변경 없음).
(중략)
2. `docs/design/requirements.md` 요구사항 정의서
(중략)
   - 과제 명세 대응표: (중략) 근거가 없으면 "대응 근거 문서를 찾지 못함"이라고 적는다(그럴듯한 대응을 지어내지 않는다).
(중략)
6. 공통: 한국어, 쉬운 문장. (중략) 확인하지 못한 것은 "미확인"이라고 적는다. 비밀값·키·토큰·가격 원값·이메일 주소를 넣지 않는다. (중략)
````

### 2.5 AI 산출물을 검증한 방법과 한계

| 방법 | 내용 |
| --- | --- |
| 자동 테스트 | 지시서마다 확인할 사례를 적고, 실행하지 않은 검사를 통과했다고 쓰지 못하게 한다 |
| CI | PR과 `main`·`dev` push마다 포맷 검사·빌드·테스트(BE는 [`ci.yml`](../../.github/workflows/ci.yml)). 배포 구성·롤백·복원 확인 워크플로가 따로 있다 |
| 독립 검토 | 구현 세션과 다른 마스터가 diff를 읽는다. 예: ②에서 구현 작업자가 통합 테스트를 돌리지 못한 변경의 틀린 기대값과 교착 가능성을 지적해 새 세션이 고쳤다 |
| 실제 자료 대조 | 실제 KAMIS 표본을 격리 DB에 적재해 가격 API 응답과 대조([SCRUM-94](../verification/SCRUM-94-real-sample-load-evidence.md)) |
| 운영 확인 | 화면·실시간 동작이 바뀌면 운영 반영 뒤 브라우저로 확인(작업 규칙. 모든 변경의 확인 기록을 이 문서에서 대조하지는 않았다) |

한계(확인하지 못한 채 남긴 것의 예):

- 실제 Google·네이버 제공자와의 왕복, 소셜 가입 메일의 실제 SMTP 전달([OAuth 롤아웃](../deployment/SCRUM-25-oauth-rollout.md)).
- 운영 DB의 가격 행 전체 값 대조([SCRUM-94](../verification/SCRUM-94-real-sample-load-evidence.md) 10장).
- KAMIS 이용·재배포·출처 표시 조건([가격 조회 API](../price/price-read-api.md) 0.1).
- 서비스 기능의 생성형 AI 답은 틀릴 수 있다. 운영 확인은 시세 질문 2회(v2 때 1회, v3 때 1회)와 사진 코칭 몇 건이며, 사진 인식 정확도와 조언의 정확성은 측정하지 않았다([2.1](#21-서비스-기능-ai-농사-도우미-운영-반영)의 한계).
- 검토 담당도 AI여서 같은 종류의 오해를 함께 놓칠 수 있다. 사람이 모든 diff를 읽었다는 기록은 없다.

### 2.6 팀원별 활용 방식

| 항목 | 고경민 | 이영후 |
| --- | --- | --- |
| 도구·모델 | [2.2](#22-개발-과정의-활용-방식) | 작성 예정 |
| 대표 프롬프트 | [2.4](#24-프롬프트) | 작성 예정 |
| 만든 기능 | [2.4](#24-프롬프트)의 발췌별 "만든 것" | 작성 예정 |
| 검증 방법 | [2.2](#22-개발-과정의-활용-방식), [2.5](#25-ai-산출물을-검증한-방법과-한계) | 작성 예정 |
