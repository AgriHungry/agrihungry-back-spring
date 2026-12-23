# 생성형 AI 공통 모듈 (SCRUM-106)

BE의 기능들이 SSAFY GMS(OpenAI Chat Completions 중계)를 함께 쓰는 모듈이다. 패키지는 `com.agrihungry.ai`.
**설정 기본은 꺼짐이다.** 운영에서는 전체·시세 질문·사진 코칭 스위치를 모두 켰다(2026-12-09 운영 확인). 모듈 자체의 HTTP API는 없다. 이를 쓰는 시세 질문(AI-1)·남은 횟수(AI-3) API와 가격 도구는 [챗봇 API](chat-api.md)(SCRUM-107)에,
사진 출하 준비 코칭(AI-2)은 [사진 코칭 API](crop-coaching-api.md)에 있다. 실제 GMS 확인 결과는 [SCRUM-106 확인 기록](../verification/SCRUM-106-gms-live-check.md)과
[도구 결과 왕복 확인](../verification/SCRUM-107-gms-tool-result-check.md), [사진 + JSON 스키마 확인](../verification/SCRUM-107-gms-crop-coaching-check.md), [사진 코칭 프롬프트 v1·v2 비교](../verification/SCRUM-110-crop-coaching-prompt-v2-check.md), [v3 + `gpt-4o` 확인](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md), [시세 질문 프롬프트 v2·v3 비교](../verification/SCRUM-111-price-chat-prompt-v3-check.md).

## 1. 구조

| 구성 | 위치 | 역할 |
| --- | --- | --- |
| `AiClient` | `ai` | 모델 호출 한 번의 경계. 입출력 타입(`AiRequest`·`AiResponse`·`AiMessage`·`AiImage` 등)은 제공처 형식과 무관하다 |
| `OpenAiCompatibleAiClient` | `ai.openai` | GMS 구현(`RestClient`). 주소·키·시간 제한·재시도·오류 변환 |
| `AiTransientException` | `ai` | 일시 장애 표시(`BusinessException` 하위 타입). 하루 횟수를 돌려주는 기준 |
| `AiConversationRunner` | `ai.conversation` | **회원 요청의 입구.** 하루 한도 → 프롬프트 → 호출·도구 반복 → 사용량 기록 |
| `AiTool`·`AiToolRegistry`·`AiToolContext` | `ai.tool` | 도구 등록과 용도별 허용 |
| `AiPromptLoader` | `ai.prompt` | `resources/ai/prompts/<이름>.v<버전>.md`를 읽어 캐시 |
| `AiQuota` | `ai.quota` | 회원당 하루 한도(Redis)와 남은 횟수. 한도 값은 `AiDailyLimits`에서 읽는다 |
| `AiDailyLimits` | `ai.quota` | 회원·용도별 하루 한도를 정하는 지점. AI 모듈은 등급을 모르며, 구독의 `SubscriptionBenefits`가 구현한다([구독 계약](../subscription/subscription-contract.md)) |
| `AiUsageRecorder`·`AiUsageContentCleanup`·`AiUsageLogMapper` | `ai.usage`, `ai.mapper` | `ai_usage_log` 기록과 원문 정리 |
| `AiProperties`·`AiConfig` | `ai.config` | `app.ai.*` |

회원의 요청은 `AiConversationRunner`를 쓴다. `AiClient`를 직접 부르면 **한도·사용량 기록·도구 반복이 없다**(회원과 무관한 서버 작업에만).
다른 형식의 제공처(예: Claude API)는 `AiClient` 구현체를 더하고(일시 장애는 `AiTransientException`으로 던진다) `AiConfig`의 빈을 바꾼다. 같은 형식의 다른 제공처는 설정만 바꾼다.

## 2. 새 기능이 GMS를 쓰는 방법

**① 용도 설정**(`application.yml`)

```yaml
app:
  ai:
    profiles:
      watchlist-briefing:              # 소문자·숫자·하이픈 40자 이내
        enabled: ${AI_WATCHLIST_ENABLED:false}
        model: ${AI_CHAT_MODEL:gpt-4o-mini}
        max-output-tokens: 800
        daily-limit: 5                 # 회원당 하루
        tools: [get_watchlist]         # 이 용도에서 쓸 도구
        prompt: { name: watchlist-briefing, version: 1 }
```

**② 프롬프트 파일** `src/main/resources/ai/prompts/watchlist-briefing.v1.md`. 내용을 바꿀 때는 `v2` 파일을 새로 두고 설정의 버전을 올린다
(사용량 기록의 버전이 가리키는 내용이 바뀌지 않게). 파일이 없거나 비면 기동에 실패한다.

**③ 도구 Bean**

```java
@Component
class WatchlistTool implements AiTool {

    @Override public String name() { return "get_watchlist"; }

    @Override public String description() { return "로그인한 회원의 관심 작물 목록을 조회한다."; }

    // 회원 식별자는 입력에 두지 않는다. 누구의 데이터인지는 context가 정한다.
    @Override public String inputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }

    @Override public String execute(AiToolContext context, String argumentsJson) {
        return json.writeValueAsString(watchlist.findByMember(context.memberId()));
    }
}
```

설정의 `tools`에 있는데 등록되지 않은 이름이 있으면 **기동에 실패한다**(용도가 꺼져 있어도). 등록돼 있어도 그 용도의 `tools`에 없으면 모델에게 알려 주지 않고 실행하지 않는다.

**④ 호출**

```java
AiConversationResult result = runner.run(new AiConversationRequest(
        "watchlist-briefing",
        memberId,                                   // 인증에서 얻은 값
        List.of(new AiMessage.User(question))));
result.text();            // 답(모델이 거절하면 null일 수 있다)
result.toolExecutions();  // 실행한 도구와 결과: 화면의 근거 표시에 쓴다
```

- 사진: `new AiMessage.User(text, new AiImage(bytes, "image/jpeg"))`. JPEG·PNG·WebP·GIF.
- 사진의 해상도: `new AiImage(bytes, mime, AiImage.Detail.LOW)`(`LOW`·`HIGH`·`AUTO`)는 요청의 `image_url.detail`이 된다. 생략하면 넣지 않는다(제공처 기본).
  제공처는 `detail`에 따라 사진의 입력 토큰을 다르게 센다. 사진 코칭은 비용을 줄이려 `low`가 기본이다([측정](../verification/SCRUM-107-gms-crop-coaching-check.md)).
- 답 검증: `.validatedBy(result -> Optional.of("사유코드"))`로 거부하면 `AI_UNAVAILABLE`, 횟수 반환 없음, 기록 상태 `INVALID_RESPONSE`(답 원문은 남기지 않음)다.
  사유 코드는 로그에 남으므로 모델의 글을 담지 않는다.
- 횟수를 쓰지 않는 실행: `.withoutQuota()`. **이미 1회를 쓴 요청의 이어지는 단계에만**, 서버가 그 자격(예: 일회용 토큰)을 확인한 뒤에 쓴다. 쓰지 않았으므로 돌려주지도 않는다.
- JSON 답: 네 번째 인자 `new AiResponseFormat("name", schemaJson)`(strict). 모든 객체에 `"additionalProperties": false`와 전체 `required`가 필요하다.
  스키마가 JSON 객체가 아니면 만들 때 `IllegalArgumentException`이다. 받은 JSON은 기능 코드가 다시 검증한다. `finishReason()`이 `LENGTH`면 잘린 답이다.
- 남은 횟수: `AiQuota.remaining(용도, memberId)`.

### 기능 코드가 지킬 것

- **DB 트랜잭션 안에서 `run`을 부르지 않는다**(부르면 `IllegalStateException`).
- 클라이언트가 보낸 대화 기록은 `User`·`Assistant`로만 옮긴다. `Instruction`(developer 메시지)은 서버가 만든 글에만 쓴다. 대화 길이·글자 수 제한은 기능이 한다.
- 사진의 형식·크기 검사, 위치정보(EXIF) 제거, 축소는 **기능이 먼저 한다.** 이 모듈은 받은 바이트를 그대로 보낸다.
- 도구 인자는 모델이 만든 값이다. 검증한다. 도구 결과는 제공처로 전송된다.

## 3. 설정

| 속성 | 환경 변수 | 기본 | 설명 |
| --- | --- | --- | --- |
| `app.ai.enabled` | `AI_ENABLED` | `false` | 전체 스위치 |
| `app.ai.provider.base-url` | `AI_BASE_URL` | `https://gms.ssafy.io/gmsapi/api.openai.com/v1` | 뒤에 `/chat/completions`를 붙인다 |
| `app.ai.provider.api-key` | `AI_API_KEY` | 빈 값 | 비어 있으면 호출하지 않는다 |
| `app.ai.provider.connect-timeout` | — | `3s` | 연결 제한 |
| `app.ai.provider.timeout` | — | `20s` | **호출(시도)당** 응답 제한. 질문의 남은 시간이 더 짧으면 그만큼만 기다린다 |
| `app.ai.provider.max-retries` | — | `1` | 연결 실패·504가 아닌 5xx만. 0 또는 1 |
| `app.ai.max-tool-rounds` | — | `3` | 도구 결과를 돌려주는 최대 횟수(모델 호출은 최대 4번) |
| `app.ai.max-conversation-time` | — | `45s` | **질문당** 전체 시간 예산(모델 호출·재시도·도구 실행 합). [시간 제한](#시간-제한) |
| `app.ai.usage-log.content-retention` | — | `P30D` | 원문 보관 기간 |
| `app.ai.usage-log.cleanup-enabled` / `cleanup-interval` | — | `true` / `PT1H` | 원문 정리. 복원본·복제본 DB에서는 끈다 |
| `app.ai.profiles.<용도>.enabled` | `AI_PRICE_CHAT_ENABLED`, `AI_CROP_COACHING_ENABLED` | `false` | 용도 스위치 |
| `app.ai.profiles.<용도>.model` | `AI_CHAT_MODEL`, `AI_VISION_MODEL` | `gpt-4o-mini` | 빈 값이면 기동 실패. 운영은 `crop-coaching`만 `AI_VISION_MODEL=gpt-4o`로 바꿨다([확인](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md)) |
| `app.ai.profiles.<용도>.max-output-tokens` | — | 800(`crop-coaching` 1000) | 요청의 `max_completion_tokens` |
| `app.ai.profiles.<용도>.daily-limit` | — | `price-chat` 30, `crop-coaching` 10 | **무료** 회원의 하루 한도. 1 이상. 플러스 한도는 `app.subscription.plan.daily-limits`(`price-chat` 100, `crop-coaching` 30)이며 무료 한도보다 작으면 기동 실패([§6](#6-하루-한도)) |
| `app.ai.profiles.<용도>.tools` / `prompt` | — | `price-chat`: 가격 도구 3개 / `price-chat.v3`, `crop-coaching`: 도구 없음 / `crop-coaching.v3` | [챗봇 API](chat-api.md) |
| `app.ai.crop-coaching.*` | — | 10MB, 50,000,000픽셀, 768px, `low`, 10분, 동시 처리 2 | 사진 처리와 확인 토큰. [사진 코칭 API](crop-coaching-api.md) |

호출하려면 전체 스위치, 용도 스위치, 키가 모두 있어야 한다.

### 시간 제한

**호출당 20초, 질문당 최대 45초**(기본값).

- 다음 모델 호출 전에 질문의 예산을 넘었으면 부르지 않고 `AI_TIMEOUT`이다. 일시 장애와 같이 하루 횟수를 돌려준다.
- 각 호출(재시도 포함)의 응답 제한은 `provider.timeout`과 남은 예산 중 작은 값이다(`AiRequest.timeLimit`).
- 실행 중인 도구(DB 조회)는 끊지 않으며 한도·사용량 기록 시간은 예산 밖이다. 그만큼 응답이 45초를 넘을 수 있다.
- 45초는 앞단보다 먼저 끝내기 위한 값이다. 저장소의 [`deploy/Caddyfile`](../../deploy/Caddyfile)에는 `reverse_proxy`의 응답 시간 제한이나 서버 쓰기 제한 지시가 없다(Caddy의 기본은 응답 대기 제한 없음. 운영에서 재지 않았다). 앞단에 제한을 두거나 CDN·로드밸런서를 더하면 이 값을 그보다 짧게 맞춘다.

## 4. 오류

| 코드 | HTTP | 경우 |
| --- | --- | --- |
| `AI_UNAVAILABLE` | 503 | 꺼짐·키 없음, 제공처 5xx(504 제외)·429·4xx·redirect·읽을 수 없는 응답, 연결 실패, 도구 반복 초과, 한도 저장소(Redis) 장애 |
| `AI_TIMEOUT` | 504 | 제한 시간 안에 응답을 받지 못함, 질문당 시간 예산 초과, 제공처 504 |
| `AI_QUOTA_EXCEEDED` | 429 | 회원당 하루 한도 초과(`Retry-After`는 보내지 않는다) |

- 재시도는 **연결 실패와 504가 아닌 5xx(500·502·503 등)만 한 번**이다. 시간 초과(제공처 504 포함)는 제공처가 처리 중일 수 있어(대기·과금이 두 배) 다시 보내지 않고, 429는 다시 보내면 상황이 나빠진다.
- 도구 하나의 실패는 요청을 끝내지 않는다. 모델에게 `{"error":"TOOL_FAILED"}` 등을 돌려줘 답하게 하고, 반복은 `max-tool-rounds`가 막는다.
  예외 메시지는 보내지 않으며 4xx `BusinessException`만 코드와 사용자용 문구(없으면 코드의 기본 문구)를 보낸다.
  `Error`(메모리 부족 등)는 잡지 않는다.

## 5. 로그와 키

- 키는 환경 변수(`AI_API_KEY`)로만 준다. 저장소·설정 파일·문서·Jira·대화에 적지 않는다. 운영은 호스트의 `prod.env`에만 둔다.
- 로그에는 용도·모델·HTTP 상태(또는 실패 종류)·토큰 수·소요 시간만 남긴다. 키, 요청·응답 본문, 사진, 질문·답은 남기지 않는다.
- MyBatis의 DEBUG 로그는 바인딩 값(질문·답)을 찍는다. 운영은 `logging.level.mybatis: INFO`로 고정돼 있다([MyBatis 관례](../db/mybatis.md) §8).
- **질문·사진·도구 결과는 외부(GMS와 그 뒤의 모델 제공처)로 전송된다.** 그쪽의 보관 정책은 이 저장소에서 확인하지 않았다.

## 6. 하루 한도

- Redis 키 `ai:quota:<용도>:<Asia/Seoul 날짜>:<memberId>`. 용도·회원별로 따로 세고 KST 자정에 새로 센다.
- **한도는 회원마다 다를 수 있다.** 값은 `AiDailyLimits`가 정한다. 무료는 설정의 `daily-limit`(질문 30, 사진 10)이고, 구독이 켜져 있고 플러스 혜택 기간인 회원은 질문 100, 사진 30이다. 구독이 꺼져 있으면(기본) 모든 회원이 무료 한도이며 DB를 읽지 않는다.
  하루 중간에 구독해도 이미 쓴 횟수는 그대로 이어서 센다. 2026-12-17 운영 QA에서 무료 30번째까지 정상·31번째부터 429, 구독 뒤 한도 30→100·10→30, 환불 뒤 30·10 복귀를 확인했다([QA 8-8·8-15·8-18](https://app.notion.com/p/439790e5641881cd9883d81161428668)).
- **무료 한도를 넘는 호출(질문 31번째부터, 사진 11번째부터)은 유료분 사용으로 센다.** 실행 전에 구독 쪽이 "진행 중" 표시를 남길 수 있을 때만 통과한다. 표시를 남기지 못하면(혜택이 없거나 환불이 먼저 시작됨) 방금 쓴 횟수를 돌려놓고 429 `AI_QUOTA_EXCEEDED`다.
  그 호출이 일시 장애로 횟수를 돌려받으면 유료분 사용으로 기록하지 않는다. 환불과의 관계는 [구독 계약 3장](../subscription/subscription-contract.md#3-환불-규칙)에 있다.
- **질문 하나가 1회**다(도구 반복으로 모델을 여러 번 불러도 1회). 꺼짐·키 없음은 세지 않는다.
- **일시 장애만 1회 돌려준다.** 받아들인 질문이 응답 시간 초과(제공처 504·질문당 시간 예산 초과 포함), 연결 실패, 제공처 5xx, 제공처 429로 끝난 경우다.
  재시도했으면 마지막 시도의 결과로 정한다(500 뒤 400이면 돌려주지 않는다). 도구 반복 중 뒤의 호출이 이렇게 실패해도 돌려준다.
- 돌려주지 않는 경우: 성공, 제공처의 그 밖의 4xx·redirect·읽을 수 없는 응답, 연결 뒤의 다른 I/O 오류(응답 없이 끊김 등), 도구 반복 초과(`TOOL_LIMIT`),
  그 밖의 오류(회원이 유도해 한도를 우회할 수 있다). 오류 코드는 대부분 `AI_UNAVAILABLE`로 같아 코드만으로는 반환 여부를 알 수 없다.
  회원이 보낸 뒤 취소하거나 연결이 끊긴 질문도 서버는 끝까지 처리하며 그 결과의 규칙을 따른다(성공이면 센다).
- 돌려주는 날짜는 질문을 받은 날짜다(자정을 넘겨도 같다). 0 아래로 내려가지 않는다.
  반환 중 Redis 장애가 나면 경고만 남기고 원래 오류를 그대로 돌려주며, 그 1회는 돌아오지 않는다.
- **Redis를 쓸 수 없으면 막는다**(`AI_UNAVAILABLE`). 한도 없이 호출하면 외부 비용이 상한 없이 나갈 수 있다. 기존 요청 제한도 통과시키지 않는다.
- Redis 데이터가 지워지면 그날의 횟수도 0부터 다시 센다.

## 7. 사용량 기록과 보관

`ai_usage_log`([ERD](../db/erd.md))에 질문마다 한 행: 회원, 용도, 모델, 프롬프트 버전, 입력·출력 토큰 합, 실행한 도구, 결과 상태, 소요 시간, 시각, 질문·답 원문.

- 상태: `SUCCESS`, `TIMEOUT`, `UNAVAILABLE`, `TOOL_LIMIT`, `INVALID_RESPONSE`, `ERROR`. `INVALID_RESPONSE`는 답을 받았지만 기능이 요구한 형식이 아니어서 버린 질문이다
  (`V202612081800`이 CHECK만 바꿨다. 기존 다섯 값은 그대로 허용하므로 이전 애플리케이션 이미지로 되돌려도 그 쓰기는 막히지 않는다). 꺼짐·키 없음과 **한도 초과로 거절한 요청은 기록하지 않는다**(행이 무한히 늘지 않게).
- `TIMEOUT`은 횟수를 돌려준 결과다. `UNAVAILABLE`은 돌려준 것(일시 장애)과 돌려주지 않은 것(4xx 등, §6)이 섞여 있어 상태만으로 구분하지 않는다
  (실패 종류는 애플리케이션 로그의 `status=`). 돌려줘도 토큰은 실제로 썼을 수 있다. 한도 저장소 장애로 받지 못한 요청도 `UNAVAILABLE`이며 원문이 없다.
- 시각(`created_at`)은 질문을 받은 시각이라 한도의 날짜와 같다.
- 질문은 마지막 `User` 메시지의 글이다. 이전 대화·프롬프트·도구 인자와 결과는 저장하지 않는다. 원문은 16,000자에서 자른다.
- **사진은 어떤 형태로도 저장하지 않는다**(열이 없다).
- 원문(`question`·`answer`)은 30일이 지나면 정리 작업이 NULL로 바꾼다(1시간 간격이라 최대 그만큼 늦다). 행과 토큰 수는 남는다.
- 회원 탈퇴(soft delete)는 이 테이블을 바꾸지 않는다. 다른 회원 데이터 테이블처럼 `member` FK를 두며, 탈퇴 회원의 원문도 위의 30일 정리로 지워진다.
  그 밖에 탈퇴한 지 30일이 지난 회원은 탈퇴 회원 개인정보 정리 작업(SCRUM-143, 운영은 2026-12-15에 켬)이 그 회원의 `question`·`answer`를 NULL로 바꾼다(행·토큰 수·상태는 남기고, 위의 원문 정리가 꺼져 있어도 지운다).
  탈퇴 시점에 바로 지워야 하면 별도 결정과 탈퇴 트랜잭션 변경이 필요하다. 규칙: [탈퇴 회원 개인정보 정리](../db/member-withdrawal-purge.md).
- 기록 저장이 실패해도 답은 돌려주고 경고만 남긴다.

## 8. 테스트

- 기본 테스트는 AI가 꺼져 있고 외부를 호출하지 않는다. 가짜 GMS(`ai/support/FakeGmsServer`)를 쓴다.
- 실제 GMS 확인(`GmsLiveSmokeTest`, 3번 호출, **과금 가능**)은 기본으로 건너뛴다. 키를 저장소 밖 파일(`AI_API_KEY=...` 한 줄)에 두고 한 클래스만 실행한다(Git Bash).

```bash
AI_LIVE_SMOKE=true AI_API_KEY="$(sed -n 's/^AI_API_KEY=//p' ~/.agrihungry/gms.env | tr -d '\r')" \
  ./mvnw test -Dtest=GmsLiveSmokeTest
```

- 사진 + JSON 스키마와 `detail` low·high는 `GmsLiveCropCoachingTest`(2번 호출, [기록](../verification/SCRUM-107-gms-crop-coaching-check.md))로 확인한다. 위 명령의 클래스 이름만 바꾼다.
- 실제 사진으로 사진 코칭의 프롬프트 판을 비교할 때는 `GmsLiveCropPhotoCompareTest`를 쓴다(사진당 1번 호출, [환경 변수](../verification/SCRUM-110-crop-coaching-prompt-v2-check.md), [최근 기록](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md)).
- 시세 질문의 프롬프트 판 비교는 `GmsLivePriceChatCompareTest`(`com.agrihungry.chat.tool`)다. 실제 `PriceChatService` 흐름에 지어낸 가격을 넣고 질문 8개를 판마다 돌려 자동 판정한다. 환경 변수 `AI_PRICE_PROMPT_VERSIONS`(기본 `2,3`)·`AI_PRICE_QUESTIONS`·`AI_PRICE_REPEAT`(2)·`AI_PRICE_MAX_CALLS`(40), 결과는 `target/gms-price-compare.txt`([기록](../verification/SCRUM-111-price-chat-prompt-v3-check.md)).
- 도구 결과를 돌려보내는 두 번째 호출은 `GmsLiveToolResultTest`(2번 호출)로 따로 확인한다. 위 명령의 클래스 이름만 바꾼다.
