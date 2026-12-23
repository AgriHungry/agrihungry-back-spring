# AI 도우미 API: 사진 출하 준비 코칭(AI-2) (SCRUM-107)

> **상태: BE·FE 구현, 운영에서 켜짐**(2026-12-09 운영 확인: 전체·사진 코칭 스위치 켜짐, 모델 `gpt-4o`, 프롬프트 `crop-coaching.v3`. 양파 근접 사진 코칭, 여러 작물이 섞인 사진의 후보 확인 뒤 코칭, 같은 확인 토큰 재사용 400). 설정 기본값은 꺼짐(`app.ai.enabled`·`app.ai.profiles.crop-coaching.enabled`가 `false`, 키 없음)이며 운영은 환경 변수로 켠다. FE 화면은 `/ai`다(FE 저장소 SCRUM-109).

- 근거: Notion "18 AI 농사 도우미(챗봇) 기획" 4.2·6장, Jira SCRUM-107, Figma `v2_ai_chat_mobile` M5~M8(모두 작업 지시로 전달). 기획 초안과 다른 점은 [7장](#7-기획-초안과-다른-점).
- 코드: `com.agrihungry.coaching`. 호출·한도·기록은 [공통 AI 모듈](README.md), 지원 품목 판정과 가격은 [챗봇 API](chat-api.md)의 것을 쓴다.
- **회원 전용**(비회원 401). 응답은 `Cache-Control: private, no-store`. 오류는 ProblemDetail + `code`.

## 1. 흐름

```
사진 단계  ──▶ COACHED              (확신이 높은 후보가 정확히 하나, 버린 HIGH 후보 없음)
           ──▶ NEEDS_CONFIRMATION   (그 밖: 후보 + confirmToken)
           │        └─ 확인 단계(confirmToken + crop) ──▶ COACHED 또는 NOT_A_CROP
           ──▶ NOT_A_CROP           (작물이 아닌 사진)
```

**하루 횟수(무료 10, 플러스 30, Asia/Seoul 날짜)는 사진 단계에서만 쓴다.** 확인 단계는 같은 사진 한 건으로 보아 쓰지 않는다. 한도 규칙은 [공통 모듈 §6](README.md#6-하루-한도).

## 2. 요청 `POST /api/v1/ai/crop-coaching`

`multipart/form-data`(다른 형식은 415). 한 경로가 두 단계를 받으며, `confirmToken`이 있으면 확인 단계다.

| 필드 | 사진 단계 | 확인 단계 | 규칙 |
| --- | --- | --- | --- |
| `image` | 필수(파일) | 보내면 400 | JPEG·PNG, 10,000,000바이트 이하 |
| `confirmToken` | — | 필수 | 사진 단계 응답의 값 |
| `crop` | 보내면 400 | 필수 | 후보 이름 또는 직접 입력. 앞뒤 공백 제거 뒤 1~30자, 글자·숫자·공백·`( ) · -`만, 글자가 하나 이상 |
| `regionCode` | 선택 | 선택 | 숫자 1~10자리(가격 API의 지역코드). FE가 보고 있던 지역. 확인 단계에도 다시 보낸다 |

**토큰 없이 `crop`만 보내는 요청은 받지 않는다**(하루 횟수 없는 글 코칭이 되지 않게).

### 확인 토큰

- 회원에 묶이고 **10분**(`app.ai.crop-coaching.confirm-token-ttl`), **한 번만** 쓴다. Redis에만 두며 원문은 저장하지 않는다(SHA-256).
- 없음·만료·사용됨·다른 회원·형식 오류는 구분 없이 400 `AI_CONFIRM_TOKEN_INVALID`다. 다른 회원이 보내도 주인의 토큰은 남는다.
- 입력(`crop`·`regionCode`) 오류와 AI 꺼짐은 토큰을 쓰지 않는다.
- 확인 단계가 **일시 장애**(응답 시간 초과, 연결 실패, 제공처 5xx·429)로 실패하면 토큰을 **남은 수명 그대로** 되살린다. 같은 토큰으로 다시 보내면 된다. 횟수는 쓰지도 돌려주지도 않는다(사진 단계에서 쓴 1회 그대로).
- **되살림은 같은 토큰에 최대 2번**이다(한 토큰의 모델 호출은 확인 요청 3번까지). 세 번째 일시 장애는 같은 오류(503·504)를 주지만 토큰을 되살리지 않으며, 다시 보내면 400 `AI_CONFIRM_TOKEN_INVALID`다. 사진부터 다시 한다.
- 그 밖의 실패(제공처 4xx, 형식에 맞지 않는 답 등)는 토큰을 쓴 것으로 둔다. 사진부터 다시 해야 하며 1회를 다시 쓴다.
- 같은 토큰의 동시 요청은 하나만 처리하고 나머지는 400이다.

## 3. 응답 200

nullable 필드는 생략하지 않고 `null`, 목록은 빈 배열이다. 예시의 가격·날짜는 지어낸 값이다.

```json
{
  "status": "COACHED",
  "candidates": [{"name": "양파", "confidence": "HIGH", "supportedItemId": 101}],
  "confirmToken": null,
  "crop": "양파",
  "supportedItemId": 101,
  "priceSupported": true,
  "checklist": [
    {"category": "STORAGE", "text": "서늘하고 바람이 통하는 곳에 둬요."},
    {"category": "SORTING", "text": "상처가 보이는 것은 따로 담아요."},
    {"category": "PACKING", "text": "눌리지 않게 담아요."}
  ],
  "marketNote": {
    "text": "춘천 양파 1kg 소매가(KAMIS 소매가)는 12월 7일에 2,300원이었어요. 11월 30일보다 300원 올랐어요. 시장 변화를 살펴볼 때 참고해 주세요. 소매가라서 농가가 받는 값과는 달라요.",
    "evidence": [{"itemId": 101, "itemName": "양파", "regionCode": "3211", "regionName": "춘천",
      "basis": "2026-12-07 관측과 2026-11-30 관측 비교(7일 전 이전의 가장 가까운 관측)", "observedAt": "2026-12-07",
      "priceType": "RETAIL", "source": "KAMIS", "priceTypeLabel": "KAMIS 소매가", "price": 2300, "unit": "1kg",
      "basePrice": 2000, "baseObservedAt": "2026-11-30", "change": 300}],
    "links": [{"label": "춘천 양파 가격 차트 보기", "route": "/prices?region=3211&item=101"}]
  },
  "notice": "AI가 만든 일반 정보예요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요.",
  "aiGenerated": true
}
```

확인이 필요한 응답:

```json
{"status": "NEEDS_CONFIRMATION",
 "candidates": [{"name": "양파", "confidence": "MEDIUM", "supportedItemId": 101},
                {"name": "마늘", "confidence": "LOW", "supportedItemId": null}],
 "confirmToken": "…43자…", "crop": null, "supportedItemId": null, "priceSupported": false,
 "checklist": [], "marketNote": null,
 "notice": "어떤 작물인지 확신이 낮아요. 맞는 작물을 골라 주세요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요.",
 "aiGenerated": true}
```

| 필드 | 뜻 |
| --- | --- |
| `status` | `COACHED`, `NEEDS_CONFIRMATION`, `NOT_A_CROP` |
| `candidates` | 사진 단계의 후보(확신 높은 순, 최대 3). 모델이 낸 이름이다. 확인 단계와 `NOT_A_CROP`은 빈 배열. 확신이 낮을 때 후보가 하나뿐일 수 있다 |
| `candidates[].confidence` | `HIGH`·`MEDIUM`·`LOW`. 모델의 판단이며 보정된 확률이 아니라서 숫자로 주지 않는다 |
| `*.supportedItemId` | 시세를 제공하는 품목이면 가격 API의 itemId. **서버가 카탈로그로 정한다** |
| `crop` | 코칭한 작물 이름(모델의 후보 이름 또는 회원이 보낸 값) |
| `priceSupported` | `COACHED`에서 지원 품목이면 `true`. 그 밖의 상태는 항상 `false` |
| `checklist` | 3~6개. `category`는 `STORAGE`·`SORTING`·`PACKING`이며 서버는 분류마다 앞의 2개까지만 남긴다(분류가 하나뿐인 답은 앞의 3개). 세 분류가 모두 있다고 보장하지 않는다. 모델이 쓴 글(항목당 100자 이내) |
| `marketNote` | 지원 품목이고 가격이 있을 때만. 4장 |
| `notice` | 서버의 고정 문구. 화면에 그대로 보인다 |
| `aiGenerated` | 항상 `true` |

`notice`:

| 경우 | 문구 |
| --- | --- |
| 지원 품목 | AI가 만든 일반 정보예요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요. |
| 미지원 작물 | AI가 만든 일반 정보이며 이 작물의 시세는 아직 제공하지 않아요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요. |
| 가격 API 꺼짐, 지원 품목 조회 실패 | AI가 만든 일반 정보이며 지금은 시세를 보여 드릴 수 없어요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요. |
| `NEEDS_CONFIRMATION` | 어떤 작물인지 확신이 낮아요. 맞는 작물을 골라 주세요. 사진만으로 품질(상처·숙도 등)은 판정하지 않아요. |
| `NOT_A_CROP` | 작물을 찾지 못했어요. 작물이 잘 보이는 사진으로 다시 올려 주세요. |

`NOT_A_CROP`도 모델을 쓴 답이라 사진 단계에서는 1회를 쓴다.

**지원 품목 판정:** AI-1과 같은 이름 해석(품목명, 품종명, "품목명 품종명", 공백 무시. 별칭·부분 일치 없음)이다. 여러 품목에 맞으면 미지원으로 본다. 모델이 "홍로"처럼 카탈로그에 없는 품종 이름을 내면 미지원이 된다.
**조회에 실패하면 미지원으로 말하지 않는다:** `priceSupported: false`, `supportedItemId: null`(후보도 `null`), `marketNote: null`이고 `notice`는 "지금은 시세를 보여 드릴 수 없어요"다. 코칭은 그대로 돌려준다.

## 4. `marketNote`

**모델을 쓰지 않는다.** 숫자는 서버가 AI-1의 가격 도구를 직접 실행한 값이고 문장은 서버의 고정 틀이다. `evidence`·`links`의 모양과 뜻은 [챗봇 API 1.2·1.3](chat-api.md#12-응답-200)과 같다(`source`가 `SYNTHETIC`이면 FE가 시험용 자료라고 표시한다).

| 조건 | 근거 |
| --- | --- |
| `regionCode`가 있고 그 지역에서 조회됨 | 최신 관측과 7일 전 이전의 가장 가까운 관측의 비교, 1건. 최신 관측에 값이 없으면 값이 없다고 알린다 |
| `regionCode`가 없거나, 그 지역을 지원하지 않거나, 그 지역에서 품목을 제공하지 않음 | 지역별 최신 관측의 **가장 높은 곳과 낮은 곳** 2건(가격 있는 지역이 하나면 1건). 관측일이 서로 다를 수 있어 문장에 날짜를 적는다 |
| 관측·가격이 없음, 가격 API 꺼짐, 가격 조회 실패 | `marketNote: null`(코칭은 그대로) |

출하·판매 시점은 말하지 않는다.

## 5. 사진 처리

사진 단계는 이 순서로 확인하며, 앞에서 거절하면 뒤는 하지 않는다.

1. AI 꺼짐·키 없음(503), `regionCode` 규칙(400).
2. **남은 횟수가 0이면 429 `AI_QUOTA_EXCEEDED`.** 사진을 읽거나 디코드하지 않는다(사진이 잘못됐어도 429). 여기서는 차감하지 않으며 차감은 모델 호출 직전에 공통 모듈이 한다. 동시에 이 확인을 지난 초과 요청은 그때 429가 된다.
3. **동시 처리 자리**(`app.ai.crop-coaching.max-concurrent-decodes`, 기본 2, 인스턴스당). 자리가 없으면 기다리지 않고 503 `AI_UNAVAILABLE`이며 횟수를 쓰지 않고 사용량도 기록하지 않는다. FE는 잠시 뒤 다시 시도하게 한다.
4. 아래의 사진 처리.

### 처리 내용

1. 크기: 10,000,000바이트 이하(`app.ai.crop-coaching.max-image-bytes`, 같은 값 허용). 넘으면 413 `IMAGE_TOO_LARGE`이며 안내 문구는 이 한도를 말한다.
2. 형식: **JPEG, PNG만.** 확장자·Content-Type이 아니라 파일 내용과 실제 디코드로 정한다. WebP·GIF·HEIC 등은 400 `INVALID_IMAGE`다(JDK에 WebP 디코더가 없고 의존성을 더하지 않았다). **FE 안내 문구: "JPEG, PNG 사진만 올릴 수 있어요. 10MB 이하로 올려 주세요."** FE의 파일 선택은 `accept="image/jpeg,image/png"`를 권한다.
3. 픽셀 수: 디코드하기 전에 머리말의 가로×세로가 50,000,000을 넘으면 400(디코드 폭탄 방어). 큰 사진은 건너뛰며 읽어 메모리를 줄인다.
4. 긴 변을 768px 이하로 줄이고(키우지 않음) JPEG의 EXIF 방향 값을 픽셀에 반영한 뒤 **새 JPEG로 인코딩**한다. EXIF(위치정보 포함) 등 메타데이터는 옮기지 않는다. PNG의 투명한 부분은 흰색이 된다.
5. 제공처에는 `data:image/jpeg;base64,…`와 `detail: low`(`app.ai.crop-coaching.image-detail`)로 보낸다.

**저장하지 않는다:** 애플리케이션은 원본·축소본을 파일·DB·객체 저장소·로그·사용량 기록에 남기지 않으며, 축소와 인코딩은 메모리에서 한다.
다만 **컨테이너가 요청 처리 중 만드는 임시 파일은 요청이 끝나면 지워지며 보관·기록하지 않는다.** `spring.servlet.multipart.file-size-threshold`는 기본값(0)이라 올린 사진은 처리 중 서버의 임시 디렉터리에 파일로 있다. Spring MVC(`DispatcherServlet`의 multipart 정리)와 Tomcat(요청 재활용)이 `Part.delete()`로 지운다(Spring 7.1.0·Tomcat 11.0.27의 코드로 확인했고 운영 서버에서 파일을 관찰하지는 않았다). 요청 도중 프로세스가 강제 종료되면 이 정리가 실행되지 않는다.

## 6. 모델 호출·오류

- 프롬프트: [`crop-coaching.v3.md`](../../src/main/resources/ai/prompts/crop-coaching.v3.md)(두 단계 공용. 이전 판 [`v1`](../../src/main/resources/ai/prompts/crop-coaching.v1.md)·[`v2`](../../src/main/resources/ai/prompts/crop-coaching.v2.md)는 남겨 둔다. v3는 후보 이름에서 품종·색을 빼고, 빛 가리기를 필수에서 빼고, 눌러 확인하는 선별을 금지한다. [확인 기록](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md)). 모델은 설정 기본값 `gpt-4o-mini`(`${AI_VISION_MODEL:gpt-4o-mini}`)이며 운영은 환경 변수 `AI_VISION_MODEL`로 `gpt-4o`로 바꿨다. 최대 출력 1,000토큰. **가격 도구를 주지 않는다.**
- JSON 스키마(strict): 사진 단계 `{isCrop, candidates:[{name, confidence}], checklist:[{category, text}]}`, 확인 단계 `{isCrop, checklist}`.
- 서버가 다시 검증한다: 속성·타입·열거값, 후보 이름 규칙, 체크리스트 3개 이상·항목 100자 이내, 잘리거나 거절한 답. 확신이 낮은 답의 체크리스트는 쓰지 않는다.
- **항목 단위:** 후보는 확신이 높은 순(알 수 없는 값은 뒤)으로 세워 3개, 체크리스트는 앞의 6개를 먼저 고르고 **고른 것만** 검증한다(그 밖은 잘못돼도 무시). 고른 것 중 잘못된 항목은 그 항목만 버린다. 후보가 하나도 없거나 체크리스트가 3개 미만이 되면 답 전체를 거부한다(사유 코드는 처음 버린 항목의 것). 최상위 속성·타입이 틀리면 바로 거부한다.
- **버린 후보 중 `HIGH`가 하나라도 있으면** 남은 `HIGH`가 하나여도 확신이 낮은 답이다(`NEEDS_CONFIRMATION`, 후보는 남은 것만). 고르지 않은(상한 밖) 후보는 보지 않는다.
- **분류별 다듬기:** 위에서 남은 항목 중 분류마다 앞의 2개만 쓴다(거부하지 않는다). 분류가 하나뿐이라 다듬으면 3개가 안 될 때는 앞의 3개를 쓴다. 말투와 글 내용은 검사하지 않는다.
- 맞지 않으면 503 `AI_UNAVAILABLE`, 횟수를 돌려주지 않고 사용량 상태 `INVALID_RESPONSE`를 남긴다. 로그에는 사유 코드(`NOT_JSON`, `FIELDS`, `TYPE`, `ENUM`, `NO_CANDIDATE`, `CANDIDATE_NAME`, `CHECKLIST_TEXT`, `CHECKLIST_TOO_SHORT`, `TRUNCATED`, `NO_ANSWER`)만 남긴다.

| 코드 | HTTP | 경우 |
| --- | --- | --- |
| `INVALID_INPUT` | 400 | `crop`·`regionCode` 규칙 위반, 토큰 없는 `crop`, 확인 단계의 `image`(`errors[].field`) |
| `INVALID_IMAGE` | 400 | 사진 없음·빈 파일·JPEG/PNG 아님·깨짐·픽셀 수 초과, 깨진 multipart |
| `IMAGE_TOO_LARGE` | 413 | 10MB 초과(컨테이너 한도 20MB 초과 포함) |
| `AI_CONFIRM_TOKEN_INVALID` | 400 | 2장의 확인 토큰. FE는 "사진을 다시 올려 주세요"로 안내한다 |
| `AUTH_*` | 401·503 | 기존 인증 규칙 |
| `AI_QUOTA_EXCEEDED` | 429 | 하루 한도(사진 단계, 무료 10·플러스 30). 사진을 처리하기 전에 거절한다. 모델 호출 직전에 무료 한도를 넘는 호출을 유료분으로 시작하지 못한 경우도 같다 |
| `AI_UNAVAILABLE` | 503 | 꺼짐·키 없음, 제공처 장애, 형식에 맞지 않는 답, Redis 장애, 동시 사진 처리 자리 없음(횟수 미차감) |
| `AI_TIMEOUT` | 504 | 응답 시간 초과 |

- 사진 단계의 횟수 반환은 [공통 모듈 §6](README.md#6-하루-한도)과 같다(일시 장애만).
- AI-3 `GET /api/v1/ai/usage`의 `crop-coaching.remaining`은 남은 **사진** 수다. 0이어도 이미 받은 토큰의 확인 단계는 된다.
- 시간 제한은 호출당 20초, 요청당 최대 45초다. FE의 요청 제한은 45초보다 길게 둔다.

## 7. 기획 초안과 다른 점

초안(6장): `multipart image(+선택 confirmedCrop) → {candidates:[{name,confidence}], supportedItemId?, checklist, marketNote?, aiGenerated:true}`.

- `confirmedCrop`을 사진과 함께 다시 보내는 대신 **사진 없는 확인 단계 + 일회용 토큰**으로 바꿨다. 사진을 두 번 보내지 않고 횟수도 한 번만 쓴다(작업 지시).
- `status`, `confirmToken`, `crop`, `priceSupported`, `notice`를 더했고 확신도는 등급이다. `marketNote`는 `{text, evidence, links}`다(작업 지시).
- 허용 형식 JPEG·PNG, 새 오류 코드 `AI_CONFIRM_TOKEN_INVALID`, 일시 장애의 토큰 되살림, 사용량 상태 `INVALID_RESPONSE`는 2026-12-08 작업 중 조정자가 정했다.

## 8. 한계

- 품질 판정 금지·출하 권유 금지·숫자 금지는 **프롬프트 지시이며 서버가 글 내용을 검사하지 않는다.** 서버가 보장하는 것은 `marketNote`·`notice`의 문장과 응답의 구조다.
- 작물 인식과 확신 등급의 정확도는 측정하지 않았다. 실제 사진 7장의 [소규모 확인](../verification/SCRUM-110-crop-coaching-prompt-v3-check.md)뿐이며, 거기서 v3 + `gpt-4o`의 답에도 **틀린 조언(가지에 "건조한 곳")과 일반 문장이 남았고**, 양파 사진 후보에 "적양파"가 한 번 나왔다(지원 품목은 이름이 정확히 같아야 한다). 설정 기본 모델 `gpt-4o-mini`로는 v3를 확인하지 않았다. 체크리스트를 정확하다고 보장하지 못한다.
- 프롬프트(v2부터)는 보관 온도를 "서늘한 곳"까지만 말하게 한다(낮은 온도가 맞는 작물에도 냉장을 안내하지 않는다). 이것도 프롬프트 지시이며 서버는 검사하지 않는다.
- 동시 처리 제한은 인스턴스 안의 값이며 회원별이 아니다. 업로드 수신(multipart 파싱)은 한도·자리 확인보다 먼저라 거절하는 요청도 네트워크와 임시 디스크를 쓴다. 별도 요청 제한은 없다.
- 일시 장애로 실패한 사진 단계는 횟수를 돌려주므로 장애 동안에는 같은 회원이 사진 처리를 반복시킬 수 있다.
- 일시 장애가 계속되면 한 토큰으로 확인 요청을 3번까지 보낼 수 있다(횟수를 쓰지 않음). 시간 초과된 호출은 제공처에서 과금됐을 수 있다.
- 토큰 발급 중 Redis가 실패하면 모델을 쓴 1회가 돌아오지 않는다.
- 뒷부분이 잘린 JPEG처럼 디코더가 일부를 읽는 파일은 받아들일 수 있다. CMYK JPEG는 읽지 못해 400이다. PNG에 담긴 방향 정보는 반영하지 않는다.
