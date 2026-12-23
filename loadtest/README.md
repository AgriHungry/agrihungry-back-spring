# 부하 시험 (k6, SCRUM-160)

동시 사용자 100명 기준으로 API가 합격선을 지키는지, 어디서부터 무너지는지 본다. 합격선은 2026-12-18에 정했다.

| 항목 | 합격선 |
| --- | --- |
| 조회(`read`) 응답 시간 | p95 500ms 미만 |
| 쓰기(`write`) 응답 시간 | p95 1초 미만 |
| 오류율 | 1% 미만(조회와 쓰기를 합쳐서) |

명세에는 성능 수치가 없다(`docs/design/requirements.md` NFR-성능-02 "명세에 목표 수치는 없다"). 위 값은 이 시험을 위해 정한 것이다. 시험 설계와 운영 결과는 [docs/verification/SCRUM-160-load-test.md](../docs/verification/SCRUM-160-load-test.md)에 있다.

**운영 서버에는 이 저장소의 작업자가 요청을 보내지 않는다.** 운영 실행은 담당자가 따로 하며, 2026-12-21 운영 결과는 위 결과 문서에 있다. 아래 안전장치가 원격 실행을 기본으로 막는다.

## 준비물

- [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/) v2.4.0(이 문서는 이 버전으로 확인했다). 확장 빌드(xk6)는 쓰지 않는다.
  Windows에서 `k6`가 PATH에 안 잡히면 `C:\Program Files\k6\k6.exe`로 실행한다.
- 부하는 **서버 밖의 PC**에서 보낸다. 서버와 같은 기계에서 보내면 시험기가 서버의 CPU·메모리를 나눠 쓴다.
- (쓰기·로그인 흐름) 부하 전용 계정 파일. 아래 "계정" 참고.

## 환경 변수

`-e 이름=값`으로 준다.

| 변수 | 필수 | 설명 |
| --- | --- | --- |
| `BASE_URL` | 예 | 대상 서버의 origin(예: `http://localhost:8080`). **기본값이 없다.** 경로·계정 정보는 붙이지 않는다. |
| `PROFILE` | 예 | `smoke` · `baseline` · `stress` · `spike` · `soak` |
| `ALLOW_REMOTE` | 원격일 때 | `1`이어야 `localhost`·`127.0.0.1`이 아닌 주소로 시작한다. |
| `LOAD_ACCOUNTS_FILE` | 아니오 | 계정 JSON 파일. 없으면 비로그인 흐름만 100%로 돈다. 값이 있는데 읽지 못하면 멈춘다(오타로 로그인 흐름이 조용히 빠지는 것을 막는다). **절대 경로를 권장한다**(상대 경로는 `loadtest/` 폴더 기준이다). |
| `WRITE_ENABLED` | 아니오 | `1`일 때만 쓰기를 한다. 없으면 쓰는 회원 몫을 로그인 조회로 돌린다. 계정이 없으면 이 값이 있어도 쓰지 않는다. |
| `IMAGES_ENABLED` | 아니오 | `1`일 때만 이미지 요청을 보낸다("이미지" 참고). |
| `FRONT_ORIGIN` | 아니오 | 비로그인의 `POST /auth/refresh`에 붙일 `Origin`(운영 화면의 origin). 서버는 `Origin`이 설정과 정확히 같아야 한다(`CredentialedRequestFilter`). 없으면 `Origin` 없이 보내고 서버는 403으로 거절한다(예상된 응답으로 센다). 화면과 같은 경로(쿠키 없음 → 401)를 타려면 이 값을 준다. |
| `LOAD_POSTS` | 아니오 | `setup()`이 만들 `[LOAD]` 글 수. 기본 5. |
| `CREATE_EVERY` | 아니오 | 쓰는 회원이 글 작성·관찰 항목 추가를 하는 빈도(N번에 한 번). 기본 10. |
| `STREAM_HOLD_SEC` | 아니오 | SSE 연결을 붙잡는 시간(±20%). 기본 45초. |
| `SSE_PER_ACCOUNT` | 아니오 | 계정 하나가 붙잡을 SSE 연결 수의 상한. 기본 2("SSE" 참고). |
| `RESULTS_DIR` | 아니오 | 요약 파일 폴더. 기본 `loadtest/results`(명령을 저장소 루트에서 실행한다고 본다). |
| `ABORT_ON_FAIL` | 아니오 | `0`이면 자동 중단을 끈다. **대상이 로컬일 때만** 듣는다(원격에서는 무시). 로컬 연습에서 기능이 꺼진 API(503) 때문에 중단되는 것을 피하는 용도다. |
| `VU_SCALE` | 아니오 | 가상 사용자 수 배율(양수, 예: `0.01`). **대상이 로컬일 때만** 듣는다. 원격 대상에서는 무시하고 시작할 때 한 줄 알린다. 사용자 수는 반올림해 최소 1이다(0은 그대로). 로컬 연습에서 `stress`를 줄여 돌리는 용도다. |
| `DURATION_SCALE` | 아니오 | 단계 시간 배율(양수, 예: `0.1`). `VU_SCALE`과 같이 **로컬일 때만** 듣고 원격에서는 무시한다. |

두 배율을 줘도 요약의 단계 이름은 원래 사용자 수(`100`, `150` …)다. 축소하면 요약 첫머리에 "축소 실행"이 적힌다. 로컬이 아닌 대상의 결과에는 배율이 들어가지 않는다.

## 프로필

| PROFILE | 부하 | 시간 |
| --- | --- | --- |
| `smoke` | 2명 | 1분 |
| `baseline` | 100명(1분 동안 올림) | 10분 유지 |
| `stress` | 100 → 150 → 200 → 300 → 400명 | 단계마다 3분(30초 올리고 2분 30초 유지) |
| `spike` | 10초 만에 0 → 200명, 1분 유지, 30초 동안 내림 | 약 2분 |
| `soak` | 100명 | 25분(access 토큰 30분 안에 끝낸다) |

## 실행 명령

저장소 루트에서 실행한다. 먼저 스크립트가 읽히는지만 본다(요청은 나가지 않는다).

```powershell
k6 inspect -e BASE_URL=http://localhost:8080 -e PROFILE=baseline loadtest/main.js
```

로컬(앱과 MySQL·Redis를 [README](../README.md#13-실행-방법)의 Backend 절차대로 띄운 뒤):

```powershell
k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=smoke loadtest/main.js
k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=smoke `
  -e LOAD_ACCOUNTS_FILE=C:\work\loadtest-accounts.json -e WRITE_ENABLED=1 loadtest/main.js
```

원격(운영 담당자가 승인한 서버와 시간에만):

```powershell
k6 run -e BASE_URL=<대상 origin> -e ALLOW_REMOTE=1 -e PROFILE=baseline `
  -e LOAD_ACCOUNTS_FILE=<계정 파일 절대 경로> -e WRITE_ENABLED=1 -e FRONT_ORIGIN=<화면 origin> loadtest/main.js
```

`smoke`로 먼저 확인하고 `baseline` → `stress` 순으로 올린다. `spike`·`soak`은 필요할 때 따로 돌린다. 시험마다 서버·DB 상태를 비교할 수 있게 **한 번에 하나만** 돌린다.

요청 이름별 응답 코드 분포가 필요하면 k6 출력을 JSON으로 함께 받는다(`--out json=<파일>`). 이 파일에는 요청 주소(경로·쿼리)와 상태 코드가 들어가고 응답 본문·토큰·이메일은 들어가지 않는다. 시험이 길면 크기가 커지니 필요할 때만 쓴다.

## 시험하는 흐름

세 가지 흐름을 비율대로 섞는다. 반복마다 흐름을 하나 고르고, 화면 사이에 1~5초 무작위로 쉰다. 화면 한 번에 나가는 요청은 운영 화면이 실제로 보내는 묶음을 따르고 `http.batch`로 함께 보낸다.

| 흐름 | 비율 | 화면 순서 |
| --- | --- | --- |
| 비로그인 둘러보기 | 60% | 처음 열기(`POST /auth/refresh` 거절 응답 + `GET /subscription/plan`) → 홈 → 가격(지역·품목·기간 1·3·6개월·1년 무작위) → 게시판 목록(쪽 무작위) → 글 상세 |
| 로그인 회원 조회 | 30% | 처음 열기(`GET /members/me`, `GET /notifications/unread-count`, `GET /subscription/plan`) → 홈 → 출하 지켜보기 목록·상세 → 알림 → 게시판 → 글 상세 → 프로필 |
| 쓰는 회원 | 10% | 글 상세 → 좋아요 누르고 취소 → 댓글 작성. 열 번에 한 번쯤 글 작성, 관찰 항목 추가 뒤 삭제 |

- 요청 묶음은 2026-12-21 운영 시험 시점의 화면을 따른다. FE는 2026-12-22에 게시판 한 쪽을 20개에서 10개로 바꿨다(FE [PR #177](https://github.com/AgriHungry/agrihungry-front/pull/177), SCRUM-170). 시나리오의 `GET /posts?size=20`은 그대로이며 이 변경을 반영하지 않았다.
- 지역·품목·글 번호는 `setup()`에서 API(`/price-regions`, `/items`, `/posts`)로 읽어 온다. 코드에 운영 값은 없다. 지역은 `GET /price-regions`가 준 것을 **모두** 쓰고, 지역마다 `GET /items?region=`를 한 번 불러 그 품목을 **모두** 조합에 넣는다(운영은 14개 지역·166개 조합). 가격 조회는 이 조합에서 무작위로 고른다. 읽을 글은 첫 50건에서 고르고 `[LOAD]` 글은 뺀다.
- 요청 이름 태그(`name`)는 주소에 번호가 들어가도 하나다(예: `GET /posts/<id>`). `kind` 태그는 `read` · `write` · `image` · `stream`이다.
- 단계가 둘 이상인 프로필(지금은 `stress`)은 `read`·`write` 요청에 `stage` 태그(그 단계의 목표 사용자 수)도 붙는다. "단계"는 목표 사용자 수가 같은 연속 구간이고, 그 수로 올라가는 구간은 올라가는 쪽 단계에, 0으로 내려가는 구간은 직전 단계에 넣는다(`stress`는 `100`·`150`·`200`·`300`·`400`). 단계는 시나리오 시작부터 흐른 시간으로 정한다(`lib/stages.js`의 `stageAt`). 경계 시각은 다음 단계이고, 끝 이후(남은 요청을 기다리는 동안)는 마지막 단계다.
- 계정이 없으면 100%가 비로그인이다. `WRITE_ENABLED`가 없거나 `[LOAD]` 글을 만들지 못하면 쓰는 회원 몫(10%)은 로그인 조회로 돈다.
- **챌린지 화면 흐름은 넣지 않았다.** 홈의 `GET /members/me/challenges`만 나간다. 챌린지 목록·상세·인증 조회는 시험 범위 밖이다.
- **글 상세 조회는 서버에 기록을 남긴다.** `GET /posts/{id}`는 조회수를 올리고 일별 조회 기록을 쌓는다(회원은 회원 기록, 비로그인은 가상 사용자마다 쿠키가 달라 방문자로 센다). 읽기 시험이어도 기존 글의 조회수가 오른다. 이것은 기존 글에 가하는 유일한 변경이다.

### 계정

`LOAD_ACCOUNTS_FILE`이 가리키는 JSON 파일을 읽는다. 형식만 [accounts.example.json](accounts.example.json)에 있다(값은 자리표시).

```json
[{ "email": "<이메일>", "password": "<비밀번호>" }]
```

- **부하 전용 계정을 쓴다.** 실제 회원 계정을 넣지 않는다. 정리(`cleanup`)는 이 계정이 쓴 `[LOAD]` 글·관찰 그룹을 지운다.
- 계정 파일 이름은 `loadtest/accounts.local.json`을 권장한다(`.gitignore`에 있다). **커밋하지 않는다.**
- 로그인은 `setup()`에서 계정당 **한 번만** 한다. 토큰은 가상 사용자들이 나눠 쓰고, 반복 중에는 로그인도 재발급도 부르지 않는다(재발급은 토큰 교체라 계정을 나눠 쓰면 세션이 깨진다). 로그인 실패는 재시도하지 않고 그 계정을 뺀다(이메일당 5회/15분, IP당 30회/15분 제한).
- access 토큰은 30분이다. 시험은 그 안에 끝난다(`soak`이 25분 + 준비·정리).
- 계정 수는 SSE 때문에 의미가 있다("SSE" 참고). 계정 수 × `SSE_PER_ACCOUNT`가 붙잡을 수 있는 연결 수의 상한이다.

### 쓰기 범위

쓰기는 `WRITE_ENABLED=1`일 때만 하고, **시험이 직접 만든 것**에만 한다.

- `setup()`이 제목이 `[LOAD]`로 시작하는 글 `LOAD_POSTS`개를 계정에 나눠 만들고, 계정마다 이름이 `[LOAD]`로 시작하는 관찰 그룹 하나를 만든다.
- 댓글·좋아요는 그 글에만, 관찰 항목은 그 그룹에만 쓴다. 반복 중에 만드는 글도 제목이 `[LOAD]`로 시작한다. 기존 글·회원에는 쓰지 않는다.
- 같은 (계정, 글) 짝이 겹치지 않게 반복 번호로 나눈다. 그래도 겹치면 좋아요 409·취소 404와 관찰 항목 409는 실패로 세지 않고 `write_conflicts`로 따로 센다.
- 시험 중에는 `[LOAD]` 글이 공개 게시판 목록에 보인다(제목으로 구분된다). 시험이 끝나면 지워진다.

## 안전장치

1. **원격 실행 잠금.** `BASE_URL`이 `localhost`·`127.0.0.1`이 아니면 `ALLOW_REMOTE=1`이 있을 때만 시작한다. 없으면 모듈을 읽는 단계(`init`)에서 설명과 함께 멈추고 요청은 한 건도 나가지 않는다. `BASE_URL`·`PROFILE`이 없을 때도 같다. 주소는 정규식으로 호스트를 뽑아 정확히 비교한다(`localhost.example.com` 같은 이름은 원격으로 보고, `127.0.0.1@example.com`처럼 계정 정보가 낀 주소는 형식 오류로 멈춘다).
2. **쓰기 잠금.** `WRITE_ENABLED=1`이 없으면 쓰기 요청이 0건이다.
3. **정리.** 쓰기를 켠 시험은 `teardown()`이 부하 계정 자신의 `[LOAD]` 글과 `[LOAD]` 관찰 그룹을 모두 지우고 남은 건수를 출력한다.

   ```
   [loadtest] 정리: 글 N건·관찰 그룹 M건 삭제, 남은 [LOAD] 글 0건·관찰 그룹 0건, 정리 중 오류 0건
   ```

   남은 건수가 0이 아니거나 오류가 있으면 아래 단독 정리를 다시 돌린다. 시험이 중간에 멈췄을 때(터미널 종료, 시험기 장애 등 `teardown()`이 못 돈 경우)도 같다.

   ```powershell
   k6 run -e BASE_URL=<대상 origin> [-e ALLOW_REMOTE=1] -e LOAD_ACCOUNTS_FILE=<계정 파일 절대 경로> loadtest/cleanup.js
   ```

   정리는 계정 파일의 계정이 **자기** 글·관찰 그룹 중 `[LOAD]`로 시작하는 것만 지운다(다른 회원의 것, `[LOAD]`가 아닌 것은 보지도 않는다). 원격 잠금은 정리 스크립트에도 같다.
4. **자동 중단.** 아래 "합격선과 중단 조건".
5. **기록 제한.** 응답 본문, 토큰, 비밀번호, 이메일은 콘솔·결과 파일에 남기지 않는다. 로그인에 실패해도 계정 번호와 상태 코드만 출력한다.

## 합격선과 중단 조건

`thresholds`로 들어 있다. 응답 시간은 `kind` 태그로 가르고, 오류율은 `read`·`write`만 합친다(`req_failed{scope:core}`).

| 이름 | 식 | 중단 |
| --- | --- | --- |
| `http_req_duration{kind:read}` | p95 < 500ms | p95 > 3초가 1분 이어지면 중단 |
| `http_req_duration{kind:write}` | p95 < 1000ms | 없음 |
| `req_failed{scope:core}` | 실패율 < 1% | 실패율 > 5%가 30초 이어지면 중단 |

- **실패**는 요청마다 정한 "예상한 응답"이 아닌 것이다. 비로그인의 `POST /auth/refresh`는 401·403이 예상 응답이다(쿠키가 없다). 쓰기의 충돌 응답은 위 "쓰기 범위"를 따른다. 응답 코드 0(연결 실패·시간 초과)은 실패다.
- 이미지(`image`)와 스트림(`stream`)은 합격선 계산에서 뺀다. 따로 집계한다.
- 한계: k6 `abortOnFail`은 **시험 시작부터의 누적 값**으로 평가한다("이어질 때"를 창으로 재지 않는다). 지연 평가 시간(30초·1분)이 지난 뒤부터 누적 값이 식을 넘으면 중단한다. 초반에 문제가 없다가 나중에 나빠지면 누적 값이 따라올 때까지 늦게 멈춘다. `stress`처럼 단계가 길면 이 점을 감안해 결과 그래프(서버 쪽)와 함께 본다.

## SSE (`GET /notifications/stream`)

별도 시나리오(`stream`)가 로그인 회원 몫(회원 30% + 쓰는 회원 10% = 40%)만큼의 가상 사용자로 연결을 붙잡는다. 각 가상 사용자는 연결을 `STREAM_HOLD_SEC`(±20%) 동안 유지하다 끊고 다시 붙인다.

- k6 기본 기능은 스트림을 읽지 못한다. 요청은 정해 둔 시간 제한(`timeout`)에서 끝나고, 응답 본문은 읽히지 않는다. 그래서 **연결을 붙잡고 있는지**(서버가 응답 머리를 보냈고 시간이 다 될 때까지 끊지 않았는지)만 본다. **이벤트(heartbeat·알림) 수신은 확인하지 못한다.**
- 정상 종료는 "응답 머리를 받은 뒤 시간 제한으로 끊김"이다. 서버가 429·5xx로 거절하거나 응답 머리 없이 붙잡고만 있으면 실패로 센다(`req_failed{kind:stream}`). k6가 끊김을 경고 로그(`Request Failed … request timeout`)로 찍는 것은 정상이다.
- 스트림의 시간은 응답 시간이 아니라 붙잡은 시간이라 합격선 계산에서 뺀다.
- 서버는 SSE 연결에 상한이 있다(`app.notification.stream`: 인스턴스 전체 200, 회원당 5. 설정을 바꿨으면 그 값). 그래서 SSE 가상 사용자는 `min(프로필 사용자의 40%, 계정 수 × SSE_PER_ACCOUNT)`명이다. 회원당 상한을 넘기지 않으려고 `SSE_PER_ACCOUNT` 기본을 2로 둔다. 처음에는 4였으나 운영 시험에서 계정 3개 × 4연결로 재연결을 반복하자 569번 중 428번이 회원당 상한 5에 걸려 거절(4xx)됐다. 서버는 끊어진 연결을 다음 heartbeat(기본 15초) 쓰기에서야 알아채므로(`NotificationStreamProperties`), 짧은 시간 안에는 끊긴 연결도 수에 포함된다. 2로 낮춘 뒤의 실행에서는 거절이 0~5건이었다([결과 문서](../docs/verification/SCRUM-160-load-test.md) 5.5). 계정이 적으면 SSE 연결 수가 "로그인한 사용자 수"보다 적다. 연결 수가 인스턴스 상한 근처인 구간은 서버 쪽 지표로 따로 본다.
- k6의 가상 사용자 하나는 한 번에 한 요청이라, 로그인 회원이 화면을 보면서 SSE도 쥐고 있는 모습은 가상 사용자 두 몫으로 나타난다. 그래서 `baseline`에서 k6의 가상 사용자는 최대 100 + SSE 몫이다.

## 이미지

`IMAGES_ENABLED=1`일 때만 이미지를 받는다. 기본은 보내지 않는다.

- 이유(코드 확인): 이미지 응답(`/api/v1/profile-images/{memberId}/{fileName}`, `/api/v1/post-images/{id}/content`)은 `Cache-Control: no-cache` 계열이라 **매 요청 DB에서 활성 여부를 확인**하고, `If-None-Match`가 없으면 저장소에서 바이트를 읽어 온다. 운영 저장소는 외부 객체 저장소(R2 비공개 버킷)다. 부하 시험이 그쪽을 매번 두드리지 않게 기본을 껐다. 켜는 것은 그 호출(비용·제한)을 감수할 때다.
- 켜면 목록 응답이 알려 준 이미지 경로(`/api/v1/{profile-images|post-images|challenge-images}/…`)만 `BASE_URL`에 붙여 받는다. 응답에 든 주소의 호스트는 쓰지 않는다(다른 서버로 가지 않는다). 홈·게시판 목록 한 번에 최대 6개 글의 썸네일·작성자 이미지를 받는다. 이미지 요청은 `kind:image`로 따로 집계하고 합격선에서 뺀다.
- 로컬에서는 이미지 저장소를 켜지 않아 이 경로를 실행해 보지 않았다.

## 결과

`handleSummary`가 `loadtest/results/<프로필>-<시각>.json`과 `.txt`를 쓰고 같은 글을 콘솔에도 출력한다(`results/`는 `.gitignore`에 있다). 들어 있는 것:

- 합격선 판정, 흐름별 반복 수, 쓰기 충돌 수
- `kind`별: 요청 수, 초당 요청 수, 실패율, p50·p95·p99, 응답 분류(2xx·3xx·4xx·5xx·네트워크 오류) 건수
- 요청 이름별: 요청 수, 초당 요청 수, 실패율, p50·p95·p99
- 단계별(단계가 둘 이상인 프로필, 즉 `stress`만): JSON에는 `stages` 배열, 글 요약에는 표. 단계마다 `read`의 요청 수·p50·p95·p99, `write`의 요청 수·p95, `read`+`write` 실패율이다. 결과 문서 5.4의 단계별 표(read p95, write p95, 오류율)를 이 값으로 채운다. 단계가 하나뿐인 프로필(`smoke`·`baseline`·`spike`·`soak`)에는 이 부분이 없다. 쓰는 회원이 10%라 `write`는 단계마다 요청이 적을 수 있다(0건이면 p95는 `-`).

`setup`·`teardown` 요청은 이름 앞에 `setup `이 붙고 합격선·요약에 들어가지 않는다. 계획 시간보다 일찍 끝났으면 요약에 표시한다(자동 중단 또는 수동 중단의 흔적이다. 이유는 k6 출력의 `thresholds … crossed` 줄을 본다).

## 서버에서 함께 볼 것

k6는 클라이언트에서 본 값만 준다. 한계가 어디서 오는지는 서버 쪽에서 같은 시간대에 본다.

- 컨테이너 CPU·메모리: `docker stats`(앱 컨테이너와 MySQL). 앱 메모리는 한도와의 거리, MySQL은 1GB 한도와 스왑 없음에 주의한다. 앱 한도는 2026-12-21 운영 시험 중 768MiB에서 1GiB로 올렸고 JVM 최대 힙 비율은 75%에서 60%로 낮췄다([결과 문서](../docs/verification/SCRUM-160-load-test.md) 2장·5.5).
- MySQL 연결 수와 실행 중 질의: `SHOW GLOBAL STATUS LIKE 'Threads_connected'`, `SHOW GLOBAL STATUS LIKE 'Max_used_connections'`, `SHOW FULL PROCESSLIST`. 앱의 커넥션 풀(HikariCP) 대기는 앱 로그와 `/actuator/health`로 본다.
- 앱 로그의 오류·`WARN`(요청 제한 429, SSE 연결 상한, 교착 재시도).
- Redis 응답(인증 상태 저장소): 장애 시 인증이 필요한 요청이 503으로 떨어진다(`docs/verification/SCRUM-23-redis-outage.md`).
- 시험 전후 같은 지표를 비교할 수 있게 시작·끝 시각을 적어 둔다.

## 파일

| 파일 | 내용 |
| --- | --- |
| `main.js` | 진입점: 옵션(시나리오·합격선), `setup`·`teardown`, 흐름 선택, SSE 시나리오 |
| `cleanup.js` | 단독 정리 |
| `lib/config.js` | 환경 변수 해석, 원격 잠금, 프로필·비율 |
| `lib/api.js` | 요청·묶음 전송, 요청 이름·`kind` 태그, 실패 판정 |
| `lib/flows.js` | 화면별 요청 묶음과 세 가지 흐름 |
| `lib/data.js` | 로그인, 값 읽기, `[LOAD]` 데이터 만들기·지우기 |
| `lib/stages.js` | 단계 계산(순수 함수): 시간 문자열, 배율 적용, `stageAt` |
| `lib/summary.js` | 요약 파일(단계별 포함) |
| `check-stages.js` | `stageAt` 경계값 확인(요청을 보내지 않는다): `k6 run loadtest/check-stages.js`. 실패하면 종료 코드가 0이 아니다 |
| `accounts.example.json` | 계정 파일 형식(자리표시) |
