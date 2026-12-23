# SCRUM-106 실제 GMS 로컬 확인 (2026-12-08)

> 후속 결과 (2026-12-23 기준): 아래 "확인하지 않은 것" 중 도구 결과를 돌려보내는 두 번째 호출은 같은 날 [SCRUM-107 도구 결과 확인](SCRUM-107-gms-tool-result-check.md)에서, 사진과 JSON 응답 형식의 조합은 [SCRUM-107 사진 + JSON 스키마 확인](SCRUM-107-gms-crop-coaching-check.md)에서 실제 GMS로 확인했다. 사진 코칭은 2026-12-09 운영에서 켜졌고 운영 모델은 시세 질문 `gpt-4o-mini`, 사진 코칭 `gpt-4o`다. [근거](../ai/crop-coaching-api.md)

`GmsLiveSmokeTest`를 로컬(Windows, JDK 25)에서 한 번 실행했다. 재시도를 끄고 아래 3번만 호출했다. 키는 저장소 밖 파일에서 환경 변수로만 읽었고,
키와 응답 원문은 기록하지 않았다. 실행 뒤 `target/`과 실행 로그에서 키 문자열을 찾아 0건임을 확인했다.

- 주소: 기본값 `https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions`
- 요청 모델: `gpt-4o-mini` → 응답 모델: `gpt-4o-mini-2024-07-18`
- 결과: 3개 실행, 실패·건너뜀 0

| 호출 | 확인한 것 | HTTP | 결과 | 입력 토큰 | 출력 토큰 |
| --- | --- | --- | --- | --- | --- |
| 글 | `developer`·`user` 메시지, `max_completion_tokens`, `response_format`(strict `json_schema`) | 200 | 스키마대로의 JSON을 받음 | 48 | 5 |
| 도구 호출 | `tools` 전달, `tool_calls` 응답(`finish_reason=tool_calls`) | 200 | 지정한 도구를 JSON 인자로 호출함 | 62 | 15 |
| 사진 | `image_url` data URL(128×128 PNG, 빨간 원) | 200 | 색을 맞게 답함 | 8527 | 1 |

## 확인하지 않은 것

- **도구 결과를 돌려보내는 두 번째 호출**(`role: tool` 메시지)은 실제 GMS로 부르지 않았다(호출 3번 제한). 가짜 서버로만 확인했다.
- 사진과 JSON 응답 형식을 한 요청에 함께 쓰는 경우, 도구와 JSON 응답 형식을 함께 쓰는 경우.
- GMS의 사용 한도와 오류 응답(429·5xx·인증 실패)의 모양. 구현은 상태 코드만 보고 오류 본문을 읽지 않는다.
- 실제 사진 크기에서의 지연과 토큰 수. 위의 작은 그림도 입력 8,527토큰으로 집계됐으므로 `crop-coaching`을 켜기 전에 실제 크기로 비용을 확인한다.
- `gpt-4o-mini` 밖의 모델.
