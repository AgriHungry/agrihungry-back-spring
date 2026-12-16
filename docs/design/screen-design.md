# 화면 설계서

- 기준일: 2026-12-16 (운영 상태와 출하 지켜보기·구독 화면은 2026-12-16, 챌린지 화면은 2026-12-09)
- 출처: FE 저장소 `origin/main` `af5bb25`(SCRUM-113·114 반영)의 `src/router/index.js`·화면 이동 코드·README(2026-12-16 추가분 X6~X10과 가입 문서 경로는 FE `origin/dev` `5b1965d`의 `src/router/index.js`·`subscriptionRoutes.js`·`docs/scrum119-shipment-watch.md`, 읽기만 함), 26화면 SVG 시안(v2), 챌린지 시안 묶음(`v2_challenge_mobile` 13장·`v2_challenge_pc` 4장), 초기 와이어프레임, 35 API 명세 v2의 화면-API 매핑. 챌린지 화면과 메뉴는 `src/router/index.js`·`mainNav.js`·`AccountMenu.vue`·`views/challenges/`·README에서 확인했다.
- 디자인 원본: Figma 서비스 와이어프레임 v2. 챌린지 시안은 같은 파일의 디자인 초안 페이지에 있으며 A1~E6과 별도 묶음이다.
- 기록에 있는 링크: [모바일 와이어프레임](https://www.figma.com/design/DwwXKIztOTHXKDy8BaNtIk?node-id=37-438) (v2와 같은 파일인지는 미확인)
- 화면 이미지는 저장소에 넣지 않았다.

## 계획과 실제가 다른 곳

- 시안의 일부 화면은 따로 된 화면이 아니라 한 경로 안의 단계·탭·시트·창으로 구현했다(A4, B3, B4, C3, C5, D3, D4, E2~E6).
- 시안의 로그인 필요 시트(E5), 중복 확인 버튼·`비밀번호 다시 입력`(A2), `필수 약관 모두 동의`는 만들지 않았다.
- 시안 A5는 별명 설정 화면이다. 구현한 소셜 최초 가입에는 이메일 확인 단계가 더 있다.
- 시안 D6은 "회원 정보와 글·댓글을 1년 보관"이라고 적었다. 이후 결정은 탈퇴 30일 뒤 계정 식별정보를 하루 한 번 지우는 것이다(2026-12-15, 앞선 "최대 5일" 결정을 대신함. [요구사항 NFR-개인정보-01](requirements.md#5-비기능-요구사항)). 가입 문서는 v3를 2026-12-16에 시행했다(아래 X3).
- 초기 와이어프레임은 KAMIS **도매**가·4개 권역이었다. 지금은 **소매**가·조사 지역 코드다.
- 소셜 로그인(2026-12-10부터)과 소셜 탈퇴 본인 확인, 가격 예측은 2026-12-16 기준 운영에서 제공한다(이전 판은 "운영 꺼짐").
- FE는 2026-12-14~15에 디자인 v5.1 시안(SCRUM-128~140)을 화면에 적용했다(FE `origin/dev`). 이 문서의 화면 모양 서술은 v2 시안과 2026-12-09의 FE 기준이며 v5.1과 하나하나 대조하지 않았다(미확인). 경로와 화면 구성은 위 라우터 기준으로 다시 확인했다.
- 출하 전 시세 지켜보기(X6·X7)와 유료 구독(X8~X10)은 12-09 이후 더한 화면이다. 두 기능은 FE 설정 스위치(`VITE_SHIPMENT_WATCH`, `VITE_SUBSCRIPTION`)가 켜져야 경로가 생기며, 운영에서 제공한다는 사실은 전달받은 것이다(2026-12-16).
- 챌린지(F1312·F1313) 화면은 시안 A1~E6이 아니라 챌린지 시안(CH-M*)을 따르며, 시안과 다르게 만든 점은 1.3절에 있다. 운영 FE는 `VITE_CHALLENGE=true`로 챌린지가 켜져 있다.
- 주요 메뉴가 바뀌었다(SCRUM-113). 알림은 주요 메뉴에서 빠지고 로그인하면 헤더 오른쪽의 프로필 버튼 메뉴에 있다(1.4절).

## 1. 화면 목록

접근 조건: `누구나`(로그인 없이 가능), `비회원 전용`(로그인하면 홈 등으로 보냄), `로그인 필요`.

### 1.1 시안(A1~E6)의 화면

| ID | 화면명 | 경로 | 접근 조건 | 주요 기능 | 사용 API | 구현 형태 |
| --- | --- | --- | --- | --- | --- | --- |
| A1 | 로그인 | `/login` | 비회원 전용 | 로그인, 소셜 로그인 시작(설정 시) | A-4, A-5, A-7 | 화면. 소셜 버튼은 설정이 없으면 숨김 |
| A2 | 회원가입 | `/signup` | 비회원 전용 | 중복 확인, 약관 동의, 가입 | A-1, A-2, A-3 | 화면 |
| A3 | 비밀번호 찾기 | `/password-reset` | 비회원 전용 | 코드 발송·확인 | A-10, A-11 | 화면(1·2단계). FE 설정으로 끌 수 있고 기본 켜짐 |
| A4 | 비밀번호 재설정 | `/password-reset` | 비회원 전용 | 새 비밀번호 저장 | A-12 | A3과 같은 경로의 3단계 |
| A5 | 소셜 최초 가입 | `/auth/oauth/signup` | 비회원 전용 | 별명·약관, 필요하면 이메일 확인 | A-2, A-9, A-13, A-14 | 화면 (운영 제공, 2026-12-10부터) |
| B1 | 홈 | `/` | 누구나 | 지역별 오늘의 소매가, 최근 글 | I-0, I-2, P-1 | 화면 |
| B2 | 가격 | `/prices` | 누구나 | 지역·품목·기간 선택, 차트·표, 예측(참고용), 관련 글, 출하 전 시세 지켜보기 담기(스위치가 켜졌을 때. 로그인 필요) | I-0, I-1, I-2, I-3, I-4, P-1, WG-1, WG-2, WG-6 | 화면 |
| B3 | 품목 선택 | `/prices` | 누구나 | 품목 바꾸기 | I-1, I-2 | B2의 시트(767px 이하) |
| B4 | 가격 기록 없음 | `/prices` | 누구나 | 기록 없음 안내, 다른 지역 선택 | I-3 | B2의 상태 |
| C1 | 게시판 목록 | `/board` | 누구나 | 분류·품목·검색·정렬, 페이지 | P-1, I-1 | 화면 |
| C2 | 게시글 상세 | `/board/posts/:postId` | 누구나(작성·반응은 로그인) | 본문, 좋아요, 공유, 댓글, 팔로우, 이전·다음 | P-2, P-7, P-8, R-1, R-2, R-3, R-4, M-12, M-13, M-14 | 화면 |
| C3 | 내 글 관리 | `/board/posts/:postId` | 로그인(작성자·관리자) | 수정 이동, 삭제 | P-2 | C2의 시트(767px 이하) 또는 버튼 |
| C4 | 글 작성·수정 | `/board/new`, `/board/posts/:postId/edit` | 로그인 필요 | 분류·품목·제목·본문·사진 | I-1, P-2, P-3, P-4, P-5, P-9 | 화면 |
| C5 | 삭제 확인 | `/board/posts/:postId` | 로그인(작성자·관리자) | 삭제 확인 | P-6 | C2의 확인 창 |
| D1 | 내 프로필 | `/profile` | 로그인 필요 | 정보·통계, 작성 글·좋아요한 글, 로그아웃 | M-1, M-8, M-9, A-6 | 화면 |
| D2 | 회원 프로필 | `/members/:memberId` | 누구나 | 공개 정보, 작성 글, 팔로우 | M-7, M-8, M-12, M-13 | 화면 |
| D3 | 팔로우 목록 | `/profile`, `/members/:memberId` | D1·D2와 같음 | 팔로잉·팔로워 | M-10, M-11, M-12, M-13 | 별도 화면 없이 D1·D2의 탭 |
| D4 | 프로필 수정 | `/profile` | 로그인 필요 | 사진·별명·소개 | M-1, M-2, M-3, M-4 | D1의 접기 상태 |
| D5 | 비밀번호 변경 | `/profile/password` | 로그인 필요 | 비밀번호 변경 | M-5 | 화면 |
| D6 | 회원 탈퇴 | `/profile/withdrawal` | 로그인 필요 | 안내·동의·확인(구독이 있으면 함께 끝난다는 안내) | M-1, M-6, M-15 | 화면 (소셜 계정 단계는 운영 제공, 2026-12-16 기준) |
| E1 | 알림 목록 | `/notifications` | 로그인 필요 | 목록, 읽음, 대상 이동 | N-1, N-2, N-3, N-4, N-5 | 화면 |
| E2 | 불러오는 중 | 공통 | — | 로딩 표시 | — | 공통 구성 요소 |
| E3 | 결과 없음 | 공통 | — | 빈 목록·검색 결과 없음 | — | 공통 구성 요소 |
| E4 | 오류 안내 | 공통 | — | 404·503 등 안내, 다시 시도 | — | 공통 구성 요소 |
| E5 | 로그인 필요 | 공통 | — | 로그인 유도 | — | 안내 또는 `/login` 이동. 시안의 시트는 미구현 |
| E6 | 권한 없음 | 공통 | — | 403 안내 | — | 공통 구성 요소 |

### 1.1.1 챌린지 화면 (시안 CH-M*)

ID `CH1`~`CH3`와 홈 카드 `B1-CH`는 이 문서에서 붙였다. 시안은 `v2_challenge_mobile` 13장(CH-M1a·b·c, CH-M2~CH-M11)과 `v2_challenge_pc` 4장이다. 대응은 FE 코드 주석에 적힌 시안 번호와, 시안을 보고 확인한 결과(2026-12-09)를 따른다. 챌린지 화면은 FE 설정 `VITE_CHALLENGE=true`일 때만 경로가 있고(운영 켜짐), 꺼지면 세 경로는 `X4` 페이지 없음이다. API 번호는 [요구사항 정의서 4.5.1](requirements.md#451-챌린지)과 [챌린지 DB](../db/challenge.md)의 CH-n이다.

| ID | 화면명 | 경로 | 접근 조건 | 주요 기능 | 사용 API | 구현 형태 | 대응 시안 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| CH1 | 챌린지 목록 | `/challenges` | 누구나(내 챌린지 탭의 내용은 로그인 필요, 비회원은 로그인 안내) | `전체 (N)`·`내 챌린지 (N)` 탭, 상태 필터(전체·진행 중·예정·종료), 카드(대표 이미지·기간·상태·참여자 수·목표·내 달성도), 쪽 이동, 관리자에게만 `챌린지 등록` 버튼 | CH-2, CH-7, M-1(관리자 여부) | 화면. 탭·필터·쪽은 주소 query | CH-M2, CH-M3, CH-M10, PC 목록 |
| CH2 | 챌린지 상세 | `/challenges/:challengeId` | 누구나(참여·인증은 로그인 필요) | 참여·그만두기·다시 참여, `오늘 했어요` 인증, 달성도(`3 / 8회`와 막대), 내 인증 기록(`N회차`·메모·사진)의 수정·삭제, 관리자 삭제 | CH-3, CH-5, CH-6, CH-8, CH-9, CH-10, CH-11, CH-4(관리자), 인증 사진 읽기 | 화면. 기록 수정은 상세 안의 패널, 그만두기·삭제는 확인 창 | CH-M4~CH-M8, CH-M10, PC 상세(참여 중, CH-M5) |
| CH3 | 챌린지 등록 | `/challenges/new` | 로그인 필요. 관리자만 쓰고 일반 회원에게는 권한 안내 | 제목·설명·기간·목표 횟수·대표 이미지(선택) 입력, 등록 뒤 상세로 이동 | CH-1, M-1(관리자 여부) | 화면 | CH-M9, PC 등록 |
| B1-CH | 홈의 `진행 중인 내 챌린지` 카드 | `/` (B1 안) | 로그인한 회원에게만. 없거나 읽기에 실패하면 그리지 않음 | 진행 중이고 참여 중이며 삭제되지 않은 챌린지 최대 2개, 달성도, 오늘 인증 전이면 `인증하러 가기` | CH-7 | B1 안의 카드 | 시안에 없음. 시안 검토 뒤 추가(2026-12-09 결정) |

- 기록 수정 패널은 시안 CH-M7에 대응한다.
- 시안 CH-M1a·b·c는 SCRUM-113의 공통 헤더·메뉴([1.4](#14-공통-메뉴))에 해당한다: CH-M1a는 로그인 상태 홈(헤더 프로필 버튼과 배지, 챌린지 탭), CH-M1b는 프로필 메뉴가 펼쳐진 모습, CH-M1c는 비로그인 상태다.
- 시안 CH-M11은 오류·제한 안내(로그인 필요, 종료된 챌린지, 삭제된 챌린지, 사진 형식·크기, 잠시 뒤 다시 시도)를 한 장에 모은 것으로 별도 화면이 아니라 각 화면의 안내에 해당한다.
- PC 시안 4장은 진입(헤더·메뉴), 목록(CH-M2), 상세 참여 중(CH-M5), 등록(CH-M9)이다.
- 홈 카드(B1-CH)는 시안에 없고 시안 검토 뒤 추가했다(2026-12-09 결정). 목록 탭의 개수 표시와 인증 기록의 `N회차`도 같은 결정이다.
- 상세는 상태에 따라 안내가 달라진다: 참여 전, 참여 중, 오늘 인증 완료, 예정(미리 참여, 인증은 시작일부터), 달성, 종료 미달성, 그만둠, 종료. 삭제된 챌린지는 목록에서 빠지고, 참여했던 회원의 `내 챌린지`에만 `삭제된 챌린지`로 남는다. 그만둔 회원도 자기 인증 기록과 사진은 읽기 전용으로 본다(수정·삭제는 참여 중이고 진행 중일 때만, FE `origin/main` `af5bb25`, PR #98).

### 1.2 구현됐지만 시안(A1~E6)에 없는 화면

ID `X1`~`X5`는 이 문서에서 붙였다.

| ID | 화면명 | 경로 | 접근 조건 | 주요 기능 | 사용 API |
| --- | --- | --- | --- | --- | --- |
| X1 | 소셜 로그인 처리 | `/auth/oauth/callback` | 누구나 | 제공자 결과 확인 후 다음 화면으로 이동 (운영 제공, 2026-12-10부터) | A-5 (A-8의 도착 화면) |
| X2 | 탈퇴 본인 확인 | `/auth/oauth/reauth` | 로그인 상태에서 진행(라우트 자체는 막지 않음) | 재인증 결과, 메일 코드, 최종 탈퇴. FE 설정이 켜진 경우에만 경로가 있다 (운영 제공, 2026-12-16 기준) | M-17, M-18, M-6 (M-16의 도착 화면) |
| X3 | 약관 문서 | `/legal/v1/terms`, `/legal/v1/privacy`, `/legal/v2/terms`, `/legal/v2/privacy` | 누구나 | 이용약관, 개인정보 처리방침. 버전마다 경로가 따로 있고 시행한 원문은 바꾸지 않는다. v3는 2026-12-16에 시행했다(운영 확인을 전달받음). 이 문서를 쓰며 읽은 FE `origin/dev` `5b1965d`에는 v1·v2 경로만 있어 v3의 경로는 확인하지 못했다 | — |
| X4 | 페이지 없음 | `/:pathMatch(.*)*` | 누구나 | 홈으로 이동 | — |
| X5 | AI 농사 도우미 | `/ai` | 회원 전용이나 가드로 보내지 않고 화면이 로그인 안내 뒤 `/login?redirect=…`로 보낸다. FE 설정 `VITE_AI_CHAT=true`일 때만 경로가 있고 꺼져 있으면 X4. 운영은 켜져 있다 | 시세 질문 대화(근거·"시험용 자료" 표시), 남은 횟수 안내, 사진 출하 준비 코칭(여러 작물이 섞이면 후보 확인 단계). 운영에서 확인(2026-12-09). 1200px 이상은 이 경로 대신 홈·가격 화면의 오른쪽 패널. 진입은 홈·가격 화면의 `AI 도우미` 버튼과 가격 화면의 `이 시세 물어보기`. 대화는 탭 메모리에만 둔다(SCRUM-109) | AI-1, AI-3, AI-2([AI 문서](../ai/README.md)). 요구사항 FR-AI-01~03, 유스케이스 UC-28~31 |

| X6 | 출하 지켜보기 목록 | `/watch` | 로그인 필요. FE 설정 `VITE_SHIPMENT_WATCH=true`일 때만 경로가 있고 꺼져 있으면 X4. 운영은 제공(2026-12-16) | 내 관찰 그룹 카드(이름, 작물 수, 가까운 출하일 D-n, 상태 요약), 새 그룹 만들기(이름만). 진입은 헤더 프로필 메뉴의 `출하 지켜보기`와 가격 화면(B2)의 `출하 전 시세 지켜보기` 시트 | WG-1, WG-2, WG-6. 요구사항 FR-예정-01, 유스케이스 UC-32·33 |
| X7 | 관찰 그룹 상세 | `/watch/:groupId` | X6과 같음 | 그룹 이름·삭제(그룹 관리 시트), 작물 카드(품목·지역·출하 예정일 D-n·메모, 등록 때 기준가 대비 최신 실측 변화 7가지 상태, 참고용 표식을 붙인 예측 상태), 작물 추가·출하일·메모 수정·빼기 | WG-3~WG-8 |
| X8 | agrimate 플러스 안내 | `/subscription` | 로그인 필요. FE 설정 `VITE_SUBSCRIPTION`이 켜졌을 때만 경로가 있음. 운영은 제공(2026-12-16, 토스페이먼츠 테스트 키) | 요금제·혜택, 약관 버전 동의 뒤 카드 등록창을 열어 구독 시작. 프로필에서 들어온다 | `GET /api/v1/subscription/plan`, `GET /api/v1/subscription`, `POST /api/v1/subscription/billing-auth`, `POST /api/v1/subscription`. 요구사항 FR-구독-01·02, 유스케이스 UC-34·35 |
| X9 | 구독 관리 | `/subscription/manage` | X8과 같음 | 구독 상태·다음 결제·카드·환불 가능 기한, 카드 변경, 구독 해지·해지 취소, 환불 요청(확인 창), 결제 내역. 카드 변경과 결제 실패 상태는 운영에서 확인하지 않음 | `GET /api/v1/subscription`, `.../cancel`, `.../resume`, `.../refund`, `.../payment-method`, `.../payments`. 요구사항 FR-구독-03~06, 유스케이스 UC-36~38 |
| X10 | 카드 등록 결과 | `/subscription/card/success`, `/subscription/card/fail` | X8과 같으나 가드로 보내지 않음(주소의 인증 값을 먼저 지우고, 비로그인이면 로그인으로 보냈다가 돌아온다) | 결제사 카드 등록창에서 돌아오는 주소. 결과에 따라 구독 시작·카드 변경을 이어 간다 | `POST /api/v1/subscription`, `PUT /api/v1/subscription/payment-method` |

개발 서버 전용 `/dev/...` 화면(개발용 가짜 카드 등록 `/dev/subscription/fake-card` 포함)은 운영 빌드에 없어 제외했다.

### 1.3 시안에는 있으나 구현되지 않은 것

- 화면 단위로 빠진 것은 없다. 위 "구현 형태" 열처럼 일부는 한 화면 안의 상태로 구현했다.
- 요소 단위: E5의 로그인 시트, A2의 중복 확인 버튼(입력칸을 벗어날 때 확인), `비밀번호 다시 입력`, `필수 약관 모두 동의`.
- B2의 예측 변형 프레임은 FE에 예측 표시가 있고, 운영은 2026-12-16 기준 예측을 제공한다.
- 시안의 다른 요소를 하나하나 대조하지는 않았다(미확인).
- 챌린지(F1312·F1313)는 시안 A1~E6에 없고 별도 시안(CH-M*)이 있으며, 화면은 1.1.1절 목록에 넣었다(SCRUM-114). 챌린지 시안과 다르게 만든 점:
  - 상세(CH2)와 등록(CH3)은 시안의 집중형 상단 바 대신 기존 공통 헤더를 그대로 둔다.
  - 인증 기록 수정은 별도 화면이 아니라 상세 안의 패널이다.
  - 사진 크기 한도는 시안의 10MB가 아니라 20,000,000바이트다(BE의 이미지 검증과 같다). 대표 이미지는 JPEG·PNG·WebP, 인증 사진은 JPEG·PNG만 받는다.
  - 위 외의 시안 요소를 하나하나 대조하지는 않았다(미확인).
- 가격 맞히기(`PRICE_GUESS`), 달성 알림, 챌린지 수정, 다른 회원의 인증 보기는 화면도 API도 없다.
- 운영 확인(2026-12-09, 실제 BE, 관리자 계정, 확인용 챌린지): 챌린지 등록·대표 이미지·참여·인증·메모·사진 첨부와 본인 읽기·그만두기·재참여·목록 탭 개수·홈 카드·관리자 삭제는 정상이었다(인증 사진 첨부는 PR #114 수정 뒤). 확인하지 않은 것: 일반 회원 계정, 실기기, 스크린리더.

### 1.4 공통 메뉴

767px 이하는 아래 고정 탭, 768px 이상은 위 메뉴다(SCRUM-113). 주요 메뉴는 홈(`/`), 가격(`/prices`), 게시판(`/board`), 프로필(`/profile`), 챌린지(`/challenges`)다. 챌린지는 FE 설정 `VITE_CHALLENGE=true`일 때만 다섯 번째에 생기며(운영 켜짐), 꺼지면 4개다. 알림(`/notifications`)은 주요 메뉴에서 빠졌다.

비회원에게는 헤더에 로그인·회원가입이 보인다. 로그인하면 그 자리에 프로필 이미지 버튼이 보이고(읽지 않은 알림이 있으면 수 배지), 누르면 `내 프로필`·`알림`(읽지 않음 N)·`로그아웃` 메뉴가 펼쳐진다. 출하 지켜보기 스위치가 켜지면 `내 프로필` 다음에 `출하 지켜보기`(`/watch`)가 더해지고, 구독 스위치가 켜지면 프로필의 계정 메뉴 한 줄에서 `/subscription`으로 들어간다(FE `origin/dev`). 입력 중심 화면(로그인, 글 상세·작성 등)은 767px 이하에서 메뉴 대신 `← 뒤로` 줄을 쓴다. 챌린지 화면도 공통 헤더를 유지한다(상세에는 `← 챌린지 목록으로` 링크가 있다).

로그인 필요 경로에 비회원이 들어오면 `/login?redirect=원래주소`로 보낸다.

## 2. 화면 흐름

라우터에 있는 경로 사이의 이동만 그렸다. 2.1·2.6의 점선은 외부 제공자(소셜 로그인)를 거치는 흐름이다. 이전 판에서는 운영에서 꺼진 흐름이었으며 2026-12-16 기준 운영에서 제공한다.

### 2.1 가입·로그인

```mermaid
flowchart LR
    home["B1 홈 /"]
    login["A1 로그인 /login"]
    signup["A2 회원가입 /signup"]
    reset["A3·A4 /password-reset"]
    legal["X3 약관 /legal/v1"]
    provider["외부 제공자 화면"]
    callback["X1 /auth/oauth/callback"]
    social["A5 /auth/oauth/signup"]

    home --> login
    home --> signup
    login --> signup
    signup -->|가입 완료| login
    signup -->|새 창| legal
    login --> reset
    reset -->|변경 완료| login
    login -->|로그인 성공| home
    login -.->|소셜 시작| provider
    provider -.-> callback
    callback -.->|로그인 성공| home
    callback -.->|처음 가입| social
    callback -.->|실패 또는 이메일 충돌| login
    social -.->|가입 완료| login
    social -.->|이메일 가입으로| signup
```

로그인 성공 뒤에는 `redirect`가 있으면 원래 화면으로 간다.

### 2.2 가격 조회

```mermaid
flowchart LR
    home["B1 홈 /"]
    prices["B2 가격 /prices"]
    sheet["B3 품목 선택 시트"]
    empty["B4 기록 없음 상태"]
    board["C1 게시판 /board"]
    detail["C2 상세 /board/posts/:postId"]

    home -->|자세히 보기, 품목 줄| prices
    home -->|게시판 바로가기| board
    home -->|최근 글| detail
    prices -->|바꾸기| sheet
    sheet -->|선택| prices
    prices -->|기록이 없을 때| empty
    empty -->|다른 지역 선택| prices
    prices -->|관련 글| detail
    prices -->|품목 글 더 보기| board
```

### 2.3 게시글 작성·상세·댓글

```mermaid
flowchart LR
    board["C1 게시판 /board"]
    detail["C2 상세 /board/posts/:postId"]
    create["C4 글쓰기 /board/new"]
    edit["C4 수정 /board/posts/:postId/edit"]
    manage["C3 내 글 관리"]
    confirm["C5 삭제 확인"]
    member["D2 회원 프로필 /members/:memberId"]
    login["A1 로그인 /login"]

    board -->|글 선택| detail
    board -->|글쓰기| create
    create -->|등록| detail
    create -->|취소| board
    detail -->|목록으로| board
    detail -->|품목 태그| board
    detail -->|이전 글, 다음 글| detail
    detail -->|내 글| manage
    manage -->|수정| edit
    edit -->|저장 또는 취소| detail
    detail -->|삭제| confirm
    confirm -->|삭제 완료| board
    detail -->|댓글 작성, 수정, 삭제| detail
    detail -->|작성자, 언급 선택| member
    detail -->|비로그인 반응| login
    create -.->|비로그인 접근| login
```

이 그림의 점선은 운영 꺼짐이 아니라 접근 제한에 따른 이동이다.

### 2.4 프로필·팔로우

```mermaid
flowchart LR
    me["D1 내 프로필 /profile"]
    editState["D4 프로필 수정 상태"]
    tabs["D3 팔로잉·팔로워 탭"]
    member["D2 회원 프로필 /members/:memberId"]
    detail["C2 상세 /board/posts/:postId"]
    password["D5 /profile/password"]
    noti["E1 알림 /notifications"]
    login["A1 로그인 /login"]

    me -->|프로필 수정하기| editState
    editState -->|뒤로| me
    editState -->|비밀번호 변경하기| password
    password -->|돌아가기| me
    password -->|다시 로그인 필요| login
    me --> tabs
    tabs -->|회원 선택| member
    me -->|작성 글, 좋아요한 글| detail
    me -->|공개 프로필 보기| member
    me -->|알림으로 이동| noti
    member -->|작성 글| detail
    member -->|팔로우 탭에서 회원 선택| member
    member -->|내 프로필 관리| me
    member -->|로그인하고 팔로우| login
```

### 2.5 헤더 프로필 메뉴에서 알림, 대상 화면

```mermaid
flowchart LR
    avatar["헤더 프로필 버튼(미읽음 수 배지)"]
    menu["프로필 메뉴: 내 프로필·알림·로그아웃"]
    me["D1 내 프로필 /profile"]
    noti["E1 알림 /notifications"]
    detail["C2 상세 /board/posts/:postId"]
    member["D2 회원 프로필 /members/:memberId"]
    login["A1 로그인 /login"]

    avatar -->|누름| menu
    menu -->|알림 읽지 않음 N| noti
    menu -->|내 프로필| me
    noti -->|새 글, 댓글, 언급| detail
    noti -->|팔로우| member
    noti -->|비로그인| login
    detail -->|뒤로, 767px 이하| noti
```

알림은 주요 메뉴가 아니라 로그인한 회원의 헤더 프로필 메뉴에서 연다(SCRUM-113). 대상이 없는 알림은 이동 버튼 없이 안내만 한다. 게시글 상세에는 댓글 위치로 바로 가는 기능이 없다.

### 2.6 탈퇴

```mermaid
flowchart LR
    me["D1 내 프로필 /profile"]
    editState["D4 프로필 수정 상태"]
    withdraw["D6 /profile/withdrawal"]
    provider["외부 제공자 화면"]
    reauth["X2 /auth/oauth/reauth"]
    home["B1 홈 /"]
    login["A1 로그인 /login"]

    me --> editState
    editState -->|회원 탈퇴 안내 보기| withdraw
    withdraw -->|취소| me
    withdraw -->|비밀번호 계정, 탈퇴 완료| home
    withdraw -.->|소셜 계정, 본인 확인| provider
    provider -.-> reauth
    reauth -.->|탈퇴 완료| home
    reauth -.->|처음부터 다시| withdraw
    reauth -.->|로그인이 풀림| login
```

### 2.7 챌린지

챌린지 경로는 FE 설정 `VITE_CHALLENGE=true`(운영 켜짐)일 때만 있다. 괄호는 사용하는 API다.

```mermaid
flowchart LR
    home["B1 홈 / (진행 중인 내 챌린지 카드)"]
    nav["주요 메뉴 챌린지"]
    list["CH1 목록 /challenges"]
    detail["CH2 상세 /challenges/:challengeId"]
    form["CH3 등록 /challenges/new"]
    login["A1 로그인 /login"]
    join["참여 (CH-5)"]
    checkin["오늘 했어요 인증 (CH-9)"]
    note["메모·사진 덧붙이기·수정·삭제 (CH-10·CH-11)"]
    quit["그만두기 (CH-6)"]
    remove["관리자 삭제 (CH-4)"]

    nav --> list
    home -->|카드 선택, 인증하러 가기| detail
    home -->|내 챌린지 전체 보기| list
    list -->|카드 선택| detail
    list -->|관리자: 챌린지 등록| form
    form -->|"등록 (CH-1)"| detail
    detail -->|목록으로| list
    detail -->|비로그인 참여| login
    detail --> join
    join --> checkin
    checkin --> note
    detail --> quit
    quit -.->|종료 전 다시 참여| join
    detail -->|관리자| remove
    remove -->|삭제 완료| list
```

점선은 같은 화면 안에서 상태가 돌아오는 흐름이다. 목록은 CH-2(전체)와 CH-7(내 챌린지)로, 상세는 CH-3과 CH-8(내 인증 기록)로 읽는다. 일반 회원이 `/challenges/new`에 들어오면 권한 안내만 보이고, 비회원은 `/login?redirect=원래주소`로 간다.

### 2.8 출하 전 시세 지켜보기

경로는 FE 설정 `VITE_SHIPMENT_WATCH=true`(운영 제공, 2026-12-16)일 때만 있다. 괄호는 사용하는 API다.

```mermaid
flowchart LR
    menu["헤더 프로필 메뉴 출하 지켜보기"]
    prices["B2 가격 /prices"]
    sheet["출하 전 시세 지켜보기 시트"]
    list["X6 목록 /watch"]
    detail["X7 상세 /watch/:groupId"]
    login["A1 로그인 /login"]

    menu --> list
    prices -->|로그인| sheet
    prices -->|비로그인| login
    sheet -->|"담기 (WG-6 또는 WG-2)"| detail
    sheet -->|가격 화면으로 돌아가기| prices
    list -->|"그룹 만들기 (WG-2)"| detail
    list -->|그룹 선택| detail
    detail -->|"이름·삭제 (WG-4·5), 작물 추가·수정·빼기 (WG-6~8)"| detail
    detail -->|그룹 삭제 뒤| list
```

### 2.9 유료 구독

경로는 FE 설정 `VITE_SUBSCRIPTION`이 켜졌을 때만 있다(운영 제공, 2026-12-16, 테스트 키). 카드 변경은 운영에서 확인하지 않았다.

```mermaid
flowchart LR
    me["D1 내 프로필 /profile"]
    plan["X8 안내 /subscription"]
    toss["결제사 카드 등록창"]
    result["X10 카드 등록 결과"]
    manage["X9 관리 /subscription/manage"]

    me -->|계정 메뉴| plan
    plan -->|"약관 동의, 카드 등록"| toss
    toss --> result
    result -->|구독 관리로 가기| manage
    result -->|시작 실패, 다시 시도| plan
    manage -->|카드 변경| toss
    result -->|카드 변경 실패, 구독 관리에서 다시 시도| manage
    manage -->|해지·해지 취소·환불 확인 창| manage
    manage -->|프로필| me
```
