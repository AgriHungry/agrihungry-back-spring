# SCRUM-107 실제 GMS 확인: 사진 + JSON 스키마, `detail` low·high

- 일시: 2026-12-08, 로컬 PC에서 `GmsLiveCropCoachingTest` 1회 실행. **GMS 호출은 이 2번뿐이다**(재시도 끔).
- 대상: 기본 주소(SSAFY GMS), 요청 모델 `gpt-4o-mini`, 응답 모델 `gpt-4o-mini-2024-07-18`.
- 입력: 코드로 그린 512×512 JPEG(흰 바탕의 갈색 둥근 도형과 초록 막대, 양파 모양), 서비스의 프롬프트 `crop-coaching.v1`, 사진 단계의 strict JSON 스키마, 최대 출력 1,000토큰. 두 호출은 `detail`만 다르다.
- 키와 응답 원문은 출력·기록하지 않았다.

| `detail` | HTTP | finish | 입력 토큰 | 출력 토큰 | 시간 | 서버 검증 |
| --- | --- | --- | --- | --- | --- | --- |
| `low` | 200 | STOP | 3,589 | 14 | 1.6초 | 통과(`isCrop=false`) |
| `high` | 200 | STOP | 9,256 | 14 | 1.6초 | 통과(`isCrop=false`) |

## 알게 된 것

- GMS는 사진 입력과 strict `json_schema` 응답 형식의 조합을 받았고 답은 서버 검증을 통과했다.
- 이 조건에서 `low`는 `high`보다 입력 토큰이 5,667개 적었다(약 61% 감소). 그래서 사진 코칭의 기본은 `low`다.
- `low`의 3,589에는 프롬프트·스키마의 글 토큰이 포함된다. [SCRUM-106 확인](SCRUM-106-gms-live-check.md)에서 128×128 사진 한 장이 약 8,500토큰이었던 것과 이번 차이 5,667은, `gpt-4o-mini`가 사진 토큰을 크게 세는 방식(기본분 + 512px 조각당 가산)으로 설명되는 것으로 **추정**한다. 제공처 문서로 대조하지 않았다.

## 확인하지 못한 것

- 모델은 단순 도형 그림을 두 번 모두 작물이 아니라고 답했다. 따라서 **후보·확신 등급·체크리스트가 채워진 답은 실제 모델에서 확인하지 못했다.**
- 실제 작물 사진의 인식 정확도, `low`에서의 인식 품질, 768px 사진의 토큰 수, 확인 단계(글 + 스키마) 호출, 한국어 체크리스트의 품질.

다시 실행하는 방법(**과금 가능**, 2번 호출):

```bash
AI_LIVE_SMOKE=true AI_API_KEY="$(sed -n 's/^AI_API_KEY=//p' ~/.agrihungry/gms.env | tr -d '\r')" \
  ./mvnw test -Dtest=GmsLiveCropCoachingTest
```
