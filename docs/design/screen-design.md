# 화면 설계서

- 기준일: 2026-12-08
- 출처: FE 저장소 `origin/main` `ad353ab`의 `src/router/index.js`·화면 이동 코드·README, 26화면 SVG 시안(v2), 초기 와이어프레임, 35 API 명세 v2의 화면-API 매핑
- 디자인 원본: Figma 서비스 와이어프레임 v2
- 기록에 있는 링크: [모바일 와이어프레임](https://www.figma.com/design/DwwXKIztOTHXKDy8BaNtIk?node-id=37-438) (v2와 같은 파일인지는 미확인)
- 화면 이미지는 저장소에 넣지 않았다.

## 계획과 실제가 다른 곳

- 시안의 일부 화면은 따로 된 화면이 아니라 한 경로 안의 단계·탭·시트·창으로 구현했다(A4, B3, B4, C3, C5, D3, D4, E2~E6).
- 시안의 로그인 필요 시트(E5), 중복 확인 버튼·`비밀번호 다시 입력`(A2), `필수 약관 모두 동의`는 만들지 않았다.
- 시안 A5는 별명 설정 화면이다. 구현한 소셜 최초 가입에는 이메일 확인 단계가 더 있다.
- 시안 D6은 "회원 정보와 글·댓글을 1년 보관"이라고 적었다. 이후 결정은 계정 식별정보를 최대 5일 안에 삭제하는 것이다([요구사항 NFR-개인정보-01](requirements.md#5-비기능-요구사항)).
- 초기 와이어프레임은 KAMIS **도매**가·4개 권역이었다. 지금은 **소매**가·조사 지역 코드다.
- 소셜 로그인 버튼과 탈퇴 본인 확인은 운영에서 꺼져 있다. 가격 예측은 운영에서 나오지 않는다.

## 1. 화면 목록

접근 조건: `누구나`(로그인 없이 가능), `비회원 전용`(로그인하면 홈 등으로 보냄), `로그인 필요`.

### 1.1 시안(A1~E6)의 화면

| ID | 화면명 | 경로 | 접근 조건 | 주요 기능 | 사용 API | 구현 형태 |
| --- | --- | --- | --- | --- | --- | --- |
| A1 | 로그인 | `/login` | 비회원 전용 | 로그인, 소셜 로그인 시작(설정 시) | A-4, A-5, A-7 | 화면. 소셜 버튼은 설정이 없으면 숨김 |
| A2 | 회원가입 | `/signup` | 비회원 전용 | 중복 확인, 약관 동의, 가입 | A-1, A-2, A-3 | 화면 |
| A3 | 비밀번호 찾기 | `/password-reset` | 비회원 전용 | 코드 발송·확인 | A-10, A-11 | 화면(1·2단계). FE 설정으로 끌 수 있고 기본 켜짐 |
| A4 | 비밀번호 재설정 | `/password-reset` | 비회원 전용 | 새 비밀번호 저장 | A-12 | A3과 같은 경로의 3단계 |
| A5 | 소셜 최초 가입 | `/auth/oauth/signup` | 비회원 전용 | 별명·약관, 필요하면 이메일 확인 | A-2, A-9, A-13, A-14 | 화면 (운영 꺼짐) |
| B1 | 홈 | `/` | 누구나 | 지역별 오늘의 소매가, 최근 글 | I-0, I-2, P-1 | 화면 |
| B2 | 가격 | `/prices` | 누구나 | 지역·품목·기간 선택, 차트·표, 예측 상태, 관련 글 | I-0, I-1, I-2, I-3, I-4, P-1 | 화면 |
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
| D6 | 회원 탈퇴 | `/profile/withdrawal` | 로그인 필요 | 안내·동의·확인 | M-1, M-6, M-15 | 화면 (소셜 계정 단계는 운영 꺼짐) |
| E1 | 알림 목록 | `/notifications` | 로그인 필요 | 목록, 읽음, 대상 이동 | N-1, N-2, N-3, N-4, N-5 | 화면 |
| E2 | 불러오는 중 | 공통 | — | 로딩 표시 | — | 공통 구성 요소 |
| E3 | 결과 없음 | 공통 | — | 빈 목록·검색 결과 없음 | — | 공통 구성 요소 |
| E4 | 오류 안내 | 공통 | — | 404·503 등 안내, 다시 시도 | — | 공통 구성 요소 |
| E5 | 로그인 필요 | 공통 | — | 로그인 유도 | — | 안내 또는 `/login` 이동. 시안의 시트는 미구현 |
| E6 | 권한 없음 | 공통 | — | 403 안내 | — | 공통 구성 요소 |

### 1.2 구현됐지만 시안(A1~E6)에 없는 화면

ID `X1`~`X4`는 이 문서에서 붙였다.

| ID | 화면명 | 경로 | 접근 조건 | 주요 기능 | 사용 API |
| --- | --- | --- | --- | --- | --- |
| X1 | 소셜 로그인 처리 | `/auth/oauth/callback` | 누구나 | 제공자 결과 확인 후 다음 화면으로 이동 (운영 꺼짐) | A-5 (A-8의 도착 화면) |
| X2 | 탈퇴 본인 확인 | `/auth/oauth/reauth` | 로그인 상태에서 진행(라우트 자체는 막지 않음) | 재인증 결과, 메일 코드, 최종 탈퇴. FE 설정이 켜진 경우에만 경로가 있다 (운영 꺼짐) | M-17, M-18, M-6 (M-16의 도착 화면) |
| X3 | 약관 문서 | `/legal/v1/terms`, `/legal/v1/privacy` | 누구나 | 이용약관, 개인정보 처리방침 | — |
| X4 | 페이지 없음 | `/:pathMatch(.*)*` | 누구나 | 홈으로 이동 | — |

개발 서버 전용 `/dev/...` 화면은 운영 빌드에 없어 제외했다.

### 1.3 시안에는 있으나 구현되지 않은 것

- 화면 단위로 빠진 것은 없다. 위 "구현 형태" 열처럼 일부는 한 화면 안의 상태로 구현했다.
- 요소 단위: E5의 로그인 시트, A2의 중복 확인 버튼(입력칸을 벗어날 때 확인), `비밀번호 다시 입력`, `필수 약관 모두 동의`.
- B2의 예측 변형 프레임은 FE에 예측 표시가 있으나 운영에는 예측이 없다.
- 시안의 다른 요소를 하나하나 대조하지는 않았다(미확인).
- 챌린지(F1312·F1313)는 BE API만 구현했고(SCRUM-112) FE 화면은 아직 없다. 시안(A1~E6)에도 챌린지 화면이 없어 이 문서의 화면 목록에 넣지 않았다. 사용 API는 [요구사항 정의서 4.5.1](requirements.md)에 있다.

### 1.4 공통 메뉴

767px 이하는 아래 고정 탭, 768px 이상은 위 메뉴다. 항목은 홈(`/`), 가격(`/prices`), 게시판(`/board`), 프로필(`/profile`), 알림(`/notifications`)이다. 비회원에게는 로그인·회원가입, 로그인 회원에게는 로그아웃이 보인다. 입력 중심 화면(로그인, 글 상세·작성 등)은 767px 이하에서 메뉴 대신 `← 뒤로` 줄을 쓴다.

로그인 필요 경로에 비회원이 들어오면 `/login?redirect=원래주소`로 보낸다.

## 2. 화면 흐름

라우터에 있는 경로 사이의 이동만 그렸다. 점선은 운영에서 꺼진 흐름이다.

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

### 2.5 알림에서 대상 화면

```mermaid
flowchart LR
    bell["알림 종"]
    noti["E1 알림 /notifications"]
    detail["C2 상세 /board/posts/:postId"]
    member["D2 회원 프로필 /members/:memberId"]
    login["A1 로그인 /login"]

    bell --> noti
    noti -->|새 글, 댓글, 언급| detail
    noti -->|팔로우| member
    noti -->|비로그인| login
    detail -->|뒤로, 767px 이하| noti
```

대상이 없는 알림은 이동 버튼 없이 안내만 한다. 게시글 상세에는 댓글 위치로 바로 가는 기능이 없다.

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
