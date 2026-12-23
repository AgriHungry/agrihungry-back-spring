# REST API 명세

- 2026-12-23, BE `1937a69` 기준이다. 컨트롤러·요청 파서·응답 형·예외 처리 코드에서 정리했다. 어긋나면 코드가 옳다.
- 기본 경로는 `/api/v1`이다. 아래 표의 경로에는 기본 경로를 붙였다.
- 엔드포인트는 (메서드, 경로) 기준 **91개**다. 기능이 꺼졌을 때 같은 경로를 맡는 컨트롤러는 따로 세지 않는다.
- 로컬에서 실행하면 Swagger UI `http://localhost:8080/swagger-ui.html`에서 볼 수 있다([README 13장](../../README.md#13-실행-방법)). 운영 주소에서는 열리지 않는다.
- "번호"는 설계 명세(35 API 명세 v2)의 번호다. 대응하는 번호가 없으면 비워 둔다.

## 1. 공통 계약

### 1.1 인증

- 회원 API는 `Authorization: Bearer <access token>` 헤더로 인증한다. 서버는 토큰과 함께 세션과 회원 상태를 확인한다. 쿼리 파라미터로는 자격 증명을 받지 않는다.
- access token은 로그인(A-4)·재발급(A-5)·비밀번호 변경(M-5) 응답의 `{accessToken, tokenType: "Bearer", expiresIn}`로 받는다. `expiresIn`은 남은 초다.
- refresh token은 본문에 없고 `HttpOnly; SameSite=Lax; Path=/api/v1/auth` 쿠키로만 내려간다. 쿠키 이름과 `Secure` 여부는 설정을 따른다. 재발급할 때마다 새 값으로 바뀐다.
- 소셜 로그인·가입·탈퇴 재인증은 별도의 `HttpOnly` 쿠키를 쓴다.
- refresh 쿠키나 가입 증명·재인증 쿠키를 쓰는 요청은 `Origin`을 확인한다. 설정한 origin과 정확히 같지 않으면 403 `AUTH_FORBIDDEN`이다. A-5·A-9·A-13·A-14·M-15·M-17·M-18은 `Origin`이 반드시 있어야 하고, A-6은 refresh 쿠키가 있을 때 반드시 있어야 한다.
- CORS는 `/api/v1/**`에서 설정한 origin만 허용하고 자격 증명을 허용한다. 허용 요청 헤더는 `Authorization`, `Content-Type`, `Accept`, `Idempotency-Key`이고, 노출 응답 헤더는 `Retry-After`, `Location`이다.

### 1.2 권한 표기

| 표기 | 뜻 |
| --- | --- |
| 공개 | 인증 없이 부른다. `Authorization` 헤더를 확인하지 않는다 |
| 선택 | 헤더가 없으면 비회원으로 응답한다. 헤더를 보냈는데 인증에 실패하면 401 또는 503이다 |
| 회원 | 로그인한 회원 |
| 작성자 | 로그인한 회원 중 그 리소스를 만든 회원 |
| 관리자 | `ADMIN` 역할 |
| 쿠키 | 표에 적은 쿠키로 확인한다 |

회원·작성자·관리자 API의 공통 인증 오류는 401 `AUTH_UNAUTHORIZED`·`AUTH_TOKEN_EXPIRED`, 503 `AUTH_STATE_UNAVAILABLE`이다. 401에는 `WWW-Authenticate: Bearer`가 붙는다. 표의 "오류 코드" 열에는 이 세 코드를 되풀이하지 않는다.

### 1.3 오류 응답

오류는 `application/problem+json`(RFC 9457)이다.

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "요청 값이 올바르지 않습니다.",
  "instance": "/api/v1/posts",
  "code": "INVALID_INPUT",
  "errors": [{ "field": "title", "message": "title은(는) 필수입니다." }]
}
```

화면은 `code`로 분기한다. `errors`는 필드별 검증 오류가 있을 때만 붙는다. 429에는 `Retry-After`(초) 헤더가 붙을 수 있다. 공통 처리기는 처리하지 못한 예외를 500 `INTERNAL_ERROR`로 응답하고 내부 정보를 담지 않는다.

공통 오류 코드는 다음과 같다. 도메인 코드는 각 절의 표에 적었다.

| 코드 | HTTP | 뜻 |
| --- | --- | --- |
| `INVALID_INPUT` | 400 | 값·형식 오류, 필수 값 누락, 본문 파싱 실패 |
| `INVALID_CURSOR` | 400 | 형식이 틀렸거나 다른 목록·다른 대상의 커서 |
| `AUTH_UNAUTHORIZED` | 401 | 인증이 필요하거나 자격 증명을 쓸 수 없다 |
| `AUTH_TOKEN_EXPIRED` | 401 | access token 만료 |
| `AUTH_FORBIDDEN` | 403 | 권한이 없거나 허용하지 않는 `Origin` |
| `RESOURCE_NOT_FOUND` | 404 | 없는 경로 |
| `METHOD_NOT_ALLOWED` | 405 | 지원하지 않는 메서드 |
| `NOT_ACCEPTABLE` | 406 | 지원하지 않는 응답 형식 |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | 지원하지 않는 요청 형식 |
| `TOO_MANY_REQUESTS` | 429 | 요청 제한 초과 |
| `INTERNAL_ERROR` | 500 | 처리하지 못한 서버 오류 |
| `AUTH_STATE_UNAVAILABLE` | 503 | 인증·요청 제한 저장소를 일시적으로 쓸 수 없다 |

multipart 요청이 깨졌으면 400 `INVALID_IMAGE`, 컨테이너의 업로드 한도를 넘으면 413 `IMAGE_TOO_LARGE`다.

### 1.4 목록 형식

번호 방식은 `?page=&size=`를 받는다. `page`는 1부터(기본 1), `size`는 기본 20·최대 100이다. 범위를 벗어난 유효한 페이지는 200과 빈 `content`다. 게시글·댓글·좋아요한 글·챌린지 목록이 이 방식이다.

```json
{ "content": [], "page": 1, "size": 20, "totalElements": 0, "totalPages": 0 }
```

커서 방식은 `?cursor=&size=`를 받는다. 첫 요청은 `cursor`를 생략하고, 다음 요청은 응답의 `nextCursor`를 그대로 보낸다. 마지막 페이지는 `nextCursor: null`이다. `size`는 기본 20·최대 100이다. 팔로워·팔로잉·알림 목록이 이 방식이다.

```json
{ "content": [], "nextCursor": null }
```

### 1.5 일시·날짜와 값

- JSON 필드는 camelCase다.
- 일시는 오프셋을 붙인 ISO 8601 문자열이다. 날짜는 `YYYY-MM-DD`다. 서비스의 "오늘"은 Asia/Seoul 날짜다.
- nullable 필드를 생략하지 않고 `null`로 내리는 응답이 있다(가격·AI·출하 지켜보기·알림의 `target`).

### 1.6 중복 저장 방지(`Idempotency-Key`)

`POST /api/v1/posts`(P-4)와 `POST /api/v1/posts/{postId}/comments`(R-2)는 선택 헤더 `Idempotency-Key`를 받는다.

- 값은 1~64자의 영문·숫자·`_`·`-`다. 아니면 400 `INVALID_INPUT`이다.
- 같은 회원이 같은 키로 이미 만든 글·댓글이 있으면 아무것도 새로 쓰지 않고 그 글·댓글의 현재 상태를 201로 돌려준다. 본문은 비교하지 않는다.
- 그 글이 삭제됐으면 404 `POST_NOT_FOUND`, 댓글이 삭제됐으면 404 `COMMENT_NOT_FOUND`다. 다른 게시글의 댓글에 쓴 키를 다시 쓰면 400 `INVALID_INPUT`이다.
- 헤더를 보내지 않으면 중복을 검사하지 않는다.

### 1.7 기능 스위치

기본으로 꺼져 있는 기능은 다음처럼 응답한다. 켜는 방법은 각 상세 문서와 `application.yml`을 따른다.

| 기능 | 꺼졌을 때 |
| --- | --- |
| 가격 조회(I-0~I-4) | 503 `PRICE_API_UNAVAILABLE`. 파라미터를 읽지 않는다 |
| 가격 예측(I-4)의 구간 라벨 미설정 | I-4만 503 `PRICE_API_UNAVAILABLE` |
| 구독 | 구독의 모든 경로가 인증·본문과 무관하게 503 `SUBSCRIPTION_UNAVAILABLE` |
| AI 시세·사진 코칭 | 503 `AI_UNAVAILABLE` |
| 소셜 로그인·가입(A-7~A-9) | 503 `OAUTH_UNAVAILABLE` |
| 소셜 가입 이메일 확인(A-13·A-14) | 503 `SIGNUP_EMAIL_UNAVAILABLE` |
| 소셜 탈퇴 재인증(M-15~M-18) | M-15·M-16·M-18은 503 `REAUTH_UNAVAILABLE`, M-17은 400 `REAUTH_REQUIRED`, M-6의 `reauthToken`은 400 `REAUTH_TOKEN_INVALID` |
| 비밀번호 재설정 메일 수단 없음 | A-10은 503 `PASSWORD_RESET_UNAVAILABLE` |
| 이미지 저장소 미설정 | 업로드가 503 `IMAGE_STORAGE_UNAVAILABLE` |

## 2. 인증·가입

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| A-1 | `GET /api/v1/members/email-availability` | 공개 | 쿼리 `email`(필수, 이메일 형식, 255자 이하) | 200 `{available, reason}`(`reason`은 `DUPLICATED` 또는 `null`) | `INVALID_INPUT`, `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |
| A-2 | `GET /api/v1/members/nickname-availability` | 공개 | 쿼리 `nickname`(필수, 한글 완성형·영문·숫자 2~12자) | 200 `{available, reason}` | `INVALID_INPUT`, `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |
| A-3 | `POST /api/v1/members` | 공개 | `email`, `password`(10자 이상, UTF-8 72바이트 이하), `nickname`, `agreements{terms, privacy, marketing?, documentVersion?}`. `terms`·`privacy`는 `true`여야 한다. `documentVersion`의 필수 여부는 설정을 따른다 | 201 `{memberId, email, nickname, createdAt}`, `Location: /api/v1/members/{memberId}` | `INVALID_INPUT`, `TERMS_REQUIRED`, `TERMS_VERSION_MISMATCH`, `EMAIL_DUPLICATED`, `NICKNAME_DUPLICATED` |
| A-4 | `POST /api/v1/auth/login` | 공개 | JSON `email`, `password`(1~1000자) | 200 토큰 응답, refresh 쿠키 | `INVALID_INPUT`, `AUTH_INVALID_CREDENTIALS`, `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |
| A-5 | `POST /api/v1/auth/refresh` | 쿠키(refresh) | JSON 빈 객체 `{}` | 200 토큰 응답, 새 refresh 쿠키 | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `AUTH_UNAUTHORIZED`, `AUTH_REFRESH_REUSED`, `AUTH_STATE_UNAVAILABLE`, `AUTH_REFRESH_OUTCOME_UNKNOWN` |
| A-6 | `POST /api/v1/auth/logout` | 쿠키(refresh) 또는 Bearer | JSON 빈 객체 `{}` | 204, refresh 쿠키 삭제. 현재 기기의 세션만 끝낸다 | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `AUTH_STATE_UNAVAILABLE` |

- 토큰이 담긴 응답은 `Cache-Control: no-store`다.
- A-5가 401이면 refresh 쿠키를 지운다. 503이면 쿠키를 건드리지 않는다. `AUTH_REFRESH_OUTCOME_UNKNOWN`이면 기존 쿠키로 자동 재시도하지 말고 다시 로그인한다.
- A-6은 쓸 수 있는 자격 증명이 없어도 204다. access token과 refresh 쿠키가 서로 다른 세션이면 400이다.

## 3. 비밀번호

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| M-5 | `PATCH /api/v1/members/me/password` | 회원 | JSON `currentPassword`(1~1000자), `newPassword`(A-3 규칙) | 200 토큰 응답과 새 refresh 쿠키. 변경은 됐지만 현재 세션을 잇지 못하면 200 `{passwordChanged: true, reauthenticationRequired: true}`와 쿠키 삭제 | `INVALID_INPUT`, `PASSWORD_NOT_SET`(400), `INVALID_CURRENT_PASSWORD`(400), `TOO_MANY_REQUESTS`, `PASSWORD_CHANGE_OUTCOME_UNKNOWN`(503) |
| A-10 | `POST /api/v1/auth/password-reset/codes` | 공개 | JSON `email` | 202 `{expiresIn}`. 대상이 아닌 이메일도 응답이 같다 | `INVALID_INPUT`, `TOO_MANY_REQUESTS`, `PASSWORD_RESET_UNAVAILABLE`(503), `AUTH_STATE_UNAVAILABLE` |
| A-11 | `POST /api/v1/auth/password-reset/verifications` | 공개 | JSON `email`, `code`(숫자 6자리) | 200 `{resetToken, expiresIn}` | `INVALID_INPUT`, `RESET_CODE_INVALID`(400), `RESET_CODE_EXPIRED`(400), `AUTH_STATE_UNAVAILABLE` |
| A-12 | `PATCH /api/v1/auth/password-reset` | 공개(재설정 토큰) | JSON `resetToken`(200자 이하), `newPassword`(A-3 규칙) | 204. 기존 세션은 더 쓸 수 없고 새 비밀번호로 로그인한다 | `INVALID_INPUT`, `RESET_TOKEN_INVALID`(400), `PASSWORD_RESET_OUTCOME_UNKNOWN`(503), `AUTH_STATE_UNAVAILABLE` |

`..._OUTCOME_UNKNOWN`은 반영 여부를 알 수 없다는 뜻이다. 자동으로 다시 보내지 말고 새 비밀번호로 로그인해 확인한다.

## 4. 탈퇴

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| M-6 | `POST /api/v1/members/me/withdrawal` | 회원 | JSON `agreed`(`true`)와 `password` 또는 `reauthToken` 중 정확히 하나(각 1~1000자) | 204, refresh 쿠키 삭제 | `INVALID_INPUT`, `INVALID_CURRENT_PASSWORD`, `REAUTH_REQUIRED`(400), `REAUTH_TOKEN_INVALID`(400), `TOO_MANY_REQUESTS` |
| M-15 | `POST /api/v1/auth/oauth2/{provider}/reauth` | 회원 | `provider`는 `google`·`naver`. 본문 없음. `Origin` 필요 | 200 `{authorizationUrl}`, 시작 쿠키 | `UNSUPPORTED_PROVIDER`(400), `REAUTH_UNAVAILABLE`(503), `AUTH_FORBIDDEN`, `TOO_MANY_REQUESTS` |
| M-16 | `GET /api/v1/auth/oauth2/{provider}/reauth/callback` | 쿠키(시작) | 제공자가 돌려준 쿼리 | 302 FE 주소 `?status=SUCCESS\|NEED_EMAIL_CODE\|FAILED` | `UNSUPPORTED_PROVIDER`, `REAUTH_UNAVAILABLE` |
| M-17 | `POST /api/v1/members/me/withdrawal-verifications` | 회원 + 쿠키(확인) | JSON `{}` 또는 `{code}`(숫자 6자리 문자열). `Origin` 필요 | 200 `{reauthToken, expiresIn}` | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `REAUTH_REQUIRED`, `REAUTH_TOKEN_INVALID`, `EMAIL_CODE_INVALID`(400), `EMAIL_CODE_EXPIRED`(400), `TOO_MANY_REQUESTS` |
| M-18 | `POST /api/v1/members/me/withdrawal-verifications/email-codes` | 회원 + 쿠키(확인) | JSON `{}`. `Origin` 필요 | 202 `{expiresIn}`. 저장된 검증 이메일로 코드를 보낸다 | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `REAUTH_REQUIRED`, `REAUTH_UNAVAILABLE`, `TOO_MANY_REQUESTS` |

비밀번호가 있는 계정은 `password`로, 없는 계정은 M-15 → M-16 → (필요하면 M-18) → M-17로 받은 `reauthToken`으로 탈퇴한다. `reauthToken`은 한 번만 쓸 수 있다.

## 5. 소셜 로그인

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| A-7 | `GET /api/v1/auth/oauth2/{provider}` | 공개 | `provider`는 `google`·`naver` | 302 제공자 인증 화면, 시도 쿠키 | `UNSUPPORTED_PROVIDER`, `OAUTH_UNAVAILABLE`(503), `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |
| A-8 | `GET /api/v1/auth/oauth2/{provider}/callback` | 쿠키(시도) | 제공자가 돌려준 쿼리 | 302 FE 주소 `?status=SUCCESS\|NEED_PROFILE\|NEED_EMAIL_VERIFICATION\|EMAIL_CONFLICT\|FAILED`. `SUCCESS`면 refresh 쿠키, 가입이 필요하면 가입 증명 쿠키 | `UNSUPPORTED_PROVIDER`, `OAUTH_UNAVAILABLE` |
| A-9 | `POST /api/v1/auth/oauth2/signup` | 쿠키(가입 증명) | JSON `nickname`, `agreements`(A-3과 같다). `Origin` 필요 | 201 A-3과 같은 본문과 `Location`, 증명 쿠키 삭제. 토큰은 주지 않는다 | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `OAUTH_UNAVAILABLE`, `SIGNUP_TOKEN_INVALID`(400), `EMAIL_VERIFICATION_REQUIRED`(400), `TERMS_REQUIRED`, `TERMS_VERSION_MISMATCH`, `SOCIAL_EMAIL_CONFLICT`(409), `NICKNAME_DUPLICATED`, `AUTH_STATE_UNAVAILABLE` |
| A-13 | `POST /api/v1/auth/oauth2/signup-email/codes` | 쿠키(가입 증명) | JSON `email`(문자열). `Origin` 필요 | 202 `{expiresIn}` | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `SIGNUP_EMAIL_UNAVAILABLE`(503), `SIGNUP_TOKEN_INVALID`, `OAUTH_UNAVAILABLE`, `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |
| A-14 | `POST /api/v1/auth/oauth2/signup-email/verifications` | 쿠키(가입 증명) | JSON `code`(숫자 6자리 문자열). `Origin` 필요 | 204. 같은 증명 쿠키로 A-9를 부른다 | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `SIGNUP_EMAIL_UNAVAILABLE`, `SIGNUP_TOKEN_INVALID`, `OAUTH_UNAVAILABLE`, `EMAIL_CODE_INVALID`, `EMAIL_CODE_EXPIRED`, `TOO_MANY_REQUESTS`, `AUTH_STATE_UNAVAILABLE` |

- 리다이렉트 주소의 쿼리에는 `status`만 넣는다. 토큰과 증명은 쿠키로만 보낸다.
- `SUCCESS`를 받은 FE는 A-5를 불러 access token을 받는다. 같은 이메일의 계정이 있어도 자동으로 연결하지 않는다.

## 6. 회원·프로필·검색

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| M-1 | `GET /api/v1/members/me` | 회원 | 없음 | 200 `{memberId, nickname, bio, profileImageUrl, postCount, receivedLikeCount, followingCount, followerCount, email, socialProviders, hasPassword, role, createdAt, tier}` | 공통 인증 오류 |
| M-2 | `PATCH /api/v1/members/me` | 회원 | JSON `nickname?`(A-2 규칙, `null` 불가), `bio?`(255자 이하, `null`이면 지움). 생략한 값은 유지하고 모르는 키는 무시한다 | 200 M-1과 같은 본문 | `INVALID_INPUT`, `NICKNAME_DUPLICATED` |
| M-3 | `PUT /api/v1/members/me/profile-image` | 회원 | multipart `file`(JPEG·PNG·WebP, 20,000,000바이트 이하) | 200 `{profileImageUrl}` | `INVALID_IMAGE`, `IMAGE_TOO_LARGE`(413), `IMAGE_STORAGE_UNAVAILABLE`(503) |
| M-4 | `DELETE /api/v1/members/me/profile-image` | 회원 | 없음 | 204. 이미지가 없어도 같다 | 공통 인증 오류 |
| M-7 | `GET /api/v1/members/{memberId}` | 선택 | 경로 `memberId` | 200 `{memberId, nickname, bio, profileImageUrl, postCount, receivedLikeCount, followingCount, followerCount, joinedAt, isMe, isFollowing}` | `MEMBER_NOT_FOUND`(404) |
| M-8 | `GET /api/v1/members/{memberId}/posts` | 공개 | `page`, `size` | 200 번호 방식 `PostSummary` 목록 | `INVALID_INPUT`, `MEMBER_NOT_FOUND` |
| M-9 | `GET /api/v1/members/me/liked-posts` | 회원 | `page`, `size` | 200 번호 방식 `PostSummary` 목록 | `INVALID_INPUT` |
| M-14 | `GET /api/v1/members` | 회원 | 쿼리 `nickname`(필수, 앞뒤 공백 제거 후 1~12자), `size?`(1~10, 기본 10) | 200 `{content: [{memberId, nickname, profileImageUrl}]}`. 닉네임 접두 검색 | `INVALID_INPUT` |

본인·조회자별 응답은 `Cache-Control: private, no-store`다.

## 7. 팔로우

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| M-10 | `GET /api/v1/members/{memberId}/followings` | 선택 | `cursor`, `size` | 200 커서 방식 `{memberId, nickname, bio, profileImageUrl, isFollowing, isMe}` 목록 | `INVALID_INPUT`, `INVALID_CURSOR`, `MEMBER_NOT_FOUND` |
| M-11 | `GET /api/v1/members/{memberId}/followers` | 선택 | `cursor`, `size` | 200 M-10과 같은 형식 | `INVALID_INPUT`, `INVALID_CURSOR`, `MEMBER_NOT_FOUND` |
| M-12 | `POST /api/v1/members/{memberId}/followers` | 회원 | 본문 없음 | 201 `{memberId, isFollowing: true, followerCount}`, `Location: /api/v1/members/{memberId}/followers/{내 ID}` | `CANNOT_FOLLOW_SELF`(400), `ALREADY_FOLLOWING`(409), `MEMBER_NOT_FOUND` |
| M-13 | `DELETE /api/v1/members/{memberId}/followers` | 회원 | 본문 없음 | 204 | `NOT_FOLLOWING`(404), `MEMBER_NOT_FOUND` |

## 8. 게시글

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| P-1 | `GET /api/v1/posts` | 공개 | `category?`(`FREE`·`PEST`·`CROP`), `itemId?`(양수), `keyword?`, `sort?`(`createdAt,desc` 기본, `viewCount,desc`, `likeCount,desc`), `page`, `size` | 200 번호 방식 `PostSummary` 목록 | `INVALID_INPUT` |
| P-2 | `GET /api/v1/posts/{postId}` | 선택 | 경로 `postId` | 200 `PostDetail`. 비회원에게는 조회 식별 쿠키를 줄 수 있다 | `POST_NOT_FOUND`(404) |
| P-4 | `POST /api/v1/posts` | 회원 | JSON `category`, `title`(1~100자), `content`(1~5000자), `itemId?`(양의 정수), `imageIds?`(최대 5, 중복 불가). 헤더 `Idempotency-Key?` | 201 `PostDetail`, `Location: /api/v1/posts/{postId}` | `INVALID_INPUT`, `ITEM_NOT_FOUND`(404), `IMAGE_NOT_FOUND`(404), `POST_NOT_FOUND`(같은 키의 글이 삭제된 경우) |
| P-5 | `PATCH /api/v1/posts/{postId}` | 작성자 | P-4의 필드 중 바꿀 것. `itemId: null`은 해제, `imageIds`는 전체 목록을 교체하며 `null` 불가 | 200 `PostDetail` | `INVALID_INPUT`, `POST_NOT_FOUND`, `AUTH_FORBIDDEN`, `ITEM_NOT_FOUND`, `IMAGE_NOT_FOUND` |
| P-6 | `DELETE /api/v1/posts/{postId}` | 작성자 또는 관리자 | 없음 | 204(삭제 표시) | `POST_NOT_FOUND`, `AUTH_FORBIDDEN` |

- `PostSummary`: `postId, category, item{itemId, name}, title, excerpt, thumbnailUrl, author{memberId, nickname, profileImageUrl, withdrawn}, viewCount, likeCount, commentCount, edited, createdAt`.
- `PostDetail`: `PostSummary`에서 `excerpt`·`thumbnailUrl`을 빼고 `content, images[{imageId, url}], author.isFollowing, isLiked, isMine, canDelete, updatedAt, prevPost{postId, title}, nextPost{postId, title}`를 더한다.
- 제목·본문은 CR·CRLF를 LF로 바꿔 저장하고 앞뒤 공백은 자르지 않는다. 공백뿐인 값은 400이다.
- `viewCount`는 누적 값이다. 같은 게시글·KST 날짜·식별자(회원 또는 비회원 쿠키)당 한 번만 올린다.

## 9. 게시글 이미지

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| P-3 | `POST /api/v1/post-images` | 회원 | multipart `file`(JPEG·PNG·WebP, 20,000,000바이트 이하) | 201 `{imageId, url, expiresAt}`, `Location`(= `url`) | `INVALID_IMAGE`, `IMAGE_TOO_LARGE`, `IMAGE_STORAGE_UNAVAILABLE` |
| P-9 | `DELETE /api/v1/post-images/{imageId}` | 회원(업로더) | 게시글에 붙이기 전의 이미지 | 204 | `IMAGE_NOT_FOUND`, `IMAGE_ALREADY_ATTACHED`(409) |
| | `GET /api/v1/post-images/{imageId}/preview` | 회원(업로더) | 만료 전 임시 업로드 | 200 이미지 바이트(`private, no-store`) | `IMAGE_NOT_FOUND`, `IMAGE_STORAGE_UNAVAILABLE` |
| | `GET /api/v1/post-images/{imageId}/content` | 공개 | 삭제되지 않은 게시글에 붙은 이미지 | 200 이미지 바이트와 `ETag`, 재검증 시 304 | `IMAGE_NOT_FOUND`, `IMAGE_STORAGE_UNAVAILABLE` |

업로드한 이미지는 `expiresAt` 전에 P-4·P-5의 `imageIds`로 붙여야 한다. 클라이언트는 경로를 조립하지 않고 서버가 준 URL을 쓴다. 미리보기는 `Authorization` 헤더가 필요해 `<img src>`로 바로 읽을 수 없다.

## 10. 좋아요

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| P-7 | `POST /api/v1/posts/{postId}/likes` | 회원 | 본문 없음 | 201 `{postId, isLiked: true, likeCount}`, `Location: /api/v1/posts/{postId}/likes` | `POST_NOT_FOUND`, `ALREADY_LIKED`(409) |
| P-8 | `DELETE /api/v1/posts/{postId}/likes` | 회원 | 본문 없음 | 204 | `POST_NOT_FOUND`, `LIKE_NOT_FOUND`(404) |

## 11. 댓글

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| R-1 | `GET /api/v1/posts/{postId}/comments` | 선택 | `page`, `size` | 200 번호 방식 `Comment` 목록 | `INVALID_INPUT`, `POST_NOT_FOUND` |
| R-2 | `POST /api/v1/posts/{postId}/comments` | 회원 | JSON `content`(1~500자), `mentionMemberIds?`(양의 정수 배열, 중복을 뺀 최대 10명). 헤더 `Idempotency-Key?` | 201 `Comment`, `Location: /api/v1/posts/{postId}/comments/{commentId}` | `INVALID_INPUT`, `POST_NOT_FOUND`, `MEMBER_NOT_FOUND`, `COMMENT_NOT_FOUND`(같은 키의 댓글이 삭제된 경우) |
| R-4 | `PATCH /api/v1/posts/{postId}/comments/{commentId}` | 작성자(관리자도 불가) | R-2의 본문. 언급은 보낸 목록으로 교체한다 | 200 `Comment` | `INVALID_INPUT`, `POST_NOT_FOUND`, `COMMENT_NOT_FOUND`(404), `AUTH_FORBIDDEN`, `MEMBER_NOT_FOUND` |
| R-3 | `DELETE /api/v1/posts/{postId}/comments/{commentId}` | 작성자 또는 관리자 | 없음 | 204(삭제 표시) | `POST_NOT_FOUND`, `COMMENT_NOT_FOUND`, `AUTH_FORBIDDEN` |

- `Comment`: `commentId, author, content, mentions[{memberId, nickname}], deleted, isMine, canDelete, createdAt, canEdit, edited, updatedAt`.
- 삭제된 댓글은 목록에 자리가 남고 `author`·`content`가 `null`이다. 탈퇴한 회원은 `memberId: null`, 닉네임 "탈퇴한 회원"으로 내려간다.

## 12. 알림과 알림 스트림

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| N-1 | `GET /api/v1/notifications` | 회원 | `cursor`, `size` | 200 커서 방식 `Notification` 목록 | `INVALID_INPUT`, `INVALID_CURSOR` |
| N-2 | `GET /api/v1/notifications/unread-count` | 회원 | 없음 | 200 `{count}` | 공통 인증 오류 |
| N-3 | `PATCH /api/v1/notifications/{notificationId}` | 회원 | JSON `{read: true}`(`true`만) | 200 `Notification` | `INVALID_INPUT`, `NOTIFICATION_NOT_FOUND`(404) |
| N-4 | `POST /api/v1/notifications/read-all` | 회원 | 본문 없음 | 204 | 공통 인증 오류 |
| N-5 | `GET /api/v1/notifications/stream` | 회원 | 없음 | 200 `text/event-stream` | `TOO_MANY_REQUESTS`(연결 수 상한) |

- `Notification`: `notificationId, type, actor, target, message, read, createdAt`. `type`은 `FOLLOW`·`FOLLOWING_POST`·`COMMENT`·`MENTION`이다. 대상 글이 삭제됐으면 `target`이 `null`이고, 댓글만 삭제됐으면 `commentId: null, commentDeleted: true`다.
- 스트림은 알림이 바뀌었다는 신호(이벤트 `notification-change`, 데이터 `{}`)와 주석 heartbeat만 보낸다. 신호를 받으면 N-1·N-2를 다시 부른다. 자세한 계약은 [알림 문서 8장](../db/notification.md)에 있다.

## 13. 가격·예측

상세 규칙은 [가격 조회 API](../price/price-read-api.md)에 있다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| I-0 | `GET /api/v1/price-regions` | 공개 | 없음 | 200 `[{regionCode, name}]` | `PRICE_API_UNAVAILABLE`(503) |
| I-1 | `GET /api/v1/items` | 공개 | `region?` | 200 `[{itemId, name, kind, grade, unit}]` | `INVALID_INPUT`, `REGION_NOT_FOUND`(404), `PRICE_API_UNAVAILABLE` |
| I-2 | `GET /api/v1/prices/latest` | 공개 | `region`(필수) | 200 `{region, baseDate, source, priceType, currency, collectedAt, items}` | `INVALID_INPUT`, `REGION_NOT_FOUND`, `PRICE_API_UNAVAILABLE` |
| I-3 | `GET /api/v1/prices` | 공개 | `itemId`, `region`, `from`, `to`(모두 필수, 기간 최대 4년) | 200 `{item, region, unit, source, priceType, currency, collectedAt, latest, prices}` | `INVALID_INPUT`, `REGION_NOT_FOUND`, `ITEM_NOT_FOUND`, `ITEM_NOT_AVAILABLE_IN_REGION`(404), `PRICE_API_UNAVAILABLE` |
| I-4 | `GET /api/v1/price-predictions` | 공개 | `itemId`, `region`(필수), `from`, `to`(함께 지정하거나 함께 생략) | 200 `{item, region, unit, source, priceType, currency, available, baseDate, generatedAt, modelVersion, interval, predictions}` | `INVALID_INPUT`, `REGION_NOT_FOUND`, `ITEM_NOT_FOUND`, `ITEM_NOT_AVAILABLE_IN_REGION`, `PRICE_API_UNAVAILABLE` |

## 14. 출하 지켜보기

상세 규칙은 [출하 지켜보기 API](../watch/watch-group-api.md)에 있다. 상세 문서와 코드는 이 API를 WG-1~WG-8로 부른다. 다른 회원의 그룹·항목은 없는 것과 같게 404다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| | `GET /api/v1/watch-groups` | 회원 | 없음 | 200 `{groups}` | 공통 인증 오류 |
| | `POST /api/v1/watch-groups` | 회원 | JSON `name`(1~30자), `items?`(최대 30, 항목 형식은 아래 추가 요청과 같다) | 201 그룹 상세, `Location` | `INVALID_INPUT`, `WATCH_GROUP_NAME_DUPLICATED`(409), `WATCH_GROUP_LIMIT_EXCEEDED`(409, 회원당 20개), `WATCH_ITEM_DUPLICATED`(409), `REGION_NOT_FOUND`, `ITEM_NOT_FOUND`, `ITEM_NOT_AVAILABLE_IN_REGION`, `PRICE_API_UNAVAILABLE` |
| | `GET /api/v1/watch-groups/{groupId}` | 회원 | 경로 `groupId` | 200 그룹 상세 | `WATCH_GROUP_NOT_FOUND`(404) |
| | `PATCH /api/v1/watch-groups/{groupId}` | 회원 | JSON `name` | 200 그룹 상세 | `INVALID_INPUT`, `WATCH_GROUP_NOT_FOUND`, `WATCH_GROUP_NAME_DUPLICATED` |
| | `DELETE /api/v1/watch-groups/{groupId}` | 회원 | 없음 | 204 | `WATCH_GROUP_NOT_FOUND` |
| | `POST /api/v1/watch-groups/{groupId}/items` | 회원 | JSON `regionCode`, `itemId`, `shipDate`(오늘~365일 뒤), `label?`(20자 이하) | 201 항목, `Location` | `INVALID_INPUT`, `WATCH_GROUP_NOT_FOUND`, `WATCH_ITEM_LIMIT_EXCEEDED`(409, 그룹당 30개), `WATCH_ITEM_DUPLICATED`, `REGION_NOT_FOUND`, `ITEM_NOT_FOUND`, `ITEM_NOT_AVAILABLE_IN_REGION`, `PRICE_API_UNAVAILABLE` |
| | `PATCH /api/v1/watch-groups/{groupId}/items/{watchItemId}` | 회원 | JSON `shipDate?`, `label?`(하나 이상) | 200 항목 | `INVALID_INPUT`, `WATCH_GROUP_NOT_FOUND`, `WATCH_ITEM_NOT_FOUND`(404), `WATCH_ITEM_DUPLICATED` |
| | `DELETE /api/v1/watch-groups/{groupId}/items/{watchItemId}` | 회원 | 없음 | 204 | `WATCH_GROUP_NOT_FOUND`, `WATCH_ITEM_NOT_FOUND` |

## 15. 챌린지

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| CH-1 | `POST /api/v1/challenges` | 관리자 | multipart `title`(50자 이하), `description`(1000자 이하), `startDate`(오늘 이후), `endDate`(기간 최대 366일), `goalCount`(1 이상, 기간의 날 수 이하), `image?`, `type?`(`CHECKIN`만) | 201 `ChallengeDetail`, `Location` | `INVALID_INPUT`, `AUTH_FORBIDDEN`, `INVALID_IMAGE`, `IMAGE_TOO_LARGE`, `IMAGE_STORAGE_UNAVAILABLE` |
| CH-2 | `GET /api/v1/challenges` | 선택 | `status?`(`UPCOMING`·`ONGOING`·`ENDED`), `page`, `size` | 200 번호 방식 `ChallengeSummary` 목록 | `INVALID_INPUT` |
| CH-3 | `GET /api/v1/challenges/{challengeId}` | 선택 | 경로 `challengeId` | 200 `ChallengeDetail` | `CHALLENGE_NOT_FOUND`(404) |
| CH-4 | `DELETE /api/v1/challenges/{challengeId}` | 관리자 | 없음 | 204(삭제 표시) | `AUTH_FORBIDDEN`, `CHALLENGE_NOT_FOUND` |
| CH-5 | `PUT /api/v1/challenges/{challengeId}/participation` | 회원 | 본문 없음 | 200 `ChallengeDetail`. 이미 참여 중이어도 200 | `CHALLENGE_NOT_FOUND`, `CHALLENGE_ENDED`(409) |
| CH-6 | `DELETE /api/v1/challenges/{challengeId}/participation` | 회원 | 본문 없음 | 204 | `CHALLENGE_NOT_FOUND`, `CHALLENGE_ENDED`, `CHALLENGE_NOT_JOINED`(404) |
| CH-7 | `GET /api/v1/members/me/challenges` | 회원 | `page`, `size` | 200 번호 방식 `ChallengeSummary` 목록. 그만둔 것과 삭제된 것도 포함 | `INVALID_INPUT` |
| CH-8 | `GET /api/v1/challenges/{challengeId}/checkins` | 회원(본인 기록) | 경로 `challengeId` | 200 `{content: [Checkin]}`(날짜 내림차순) | `CHALLENGE_NOT_FOUND`, `CHALLENGE_NOT_JOINED` |
| CH-9 | `POST /api/v1/challenges/{challengeId}/checkins` | 회원(참여 중) | multipart `memo?`(200자 이하), `image?`(JPEG·PNG) | 201 `Checkin`, `Location` | `INVALID_INPUT`, `INVALID_IMAGE`, `IMAGE_TOO_LARGE`, `IMAGE_STORAGE_UNAVAILABLE`, `TOO_MANY_REQUESTS`(사진 처리 자리 없음), `CHALLENGE_NOT_FOUND`, `CHALLENGE_NOT_JOINED`, `CHALLENGE_NOT_ONGOING`(409), `ALREADY_CHECKED_IN`(409) |
| CH-10 | `PATCH /api/v1/challenges/{challengeId}/checkins/{checkinId}` | 회원(본인 기록) | multipart `memo?`(빈 값이면 삭제), `image?`, `removeImage?`(`true`·`false`). `image`와 `removeImage=true`는 함께 보낼 수 없다 | 200 `Checkin` | `INVALID_INPUT`, `INVALID_IMAGE`, `IMAGE_TOO_LARGE`, `IMAGE_STORAGE_UNAVAILABLE`, `TOO_MANY_REQUESTS`, `CHALLENGE_NOT_FOUND`, `CHECKIN_NOT_FOUND`(404), `CHALLENGE_NOT_JOINED`, `CHALLENGE_NOT_ONGOING` |
| CH-11 | `DELETE /api/v1/challenges/{challengeId}/checkins/{checkinId}` | 회원(본인 기록) | 없음 | 204 | `CHALLENGE_NOT_FOUND`, `CHECKIN_NOT_FOUND`, `CHALLENGE_NOT_JOINED`, `CHALLENGE_NOT_ONGOING` |
| | `GET /api/v1/challenges/{challengeId}/checkins/{checkinId}/image` | 회원(본인 기록) | 없음 | 200 JPEG 바이트(`private, no-store`) | `CHALLENGE_NOT_FOUND`, `CHECKIN_NOT_FOUND`, `IMAGE_NOT_FOUND`, `IMAGE_STORAGE_UNAVAILABLE` |

- `ChallengeSummary`: `challengeId, type, title, imageUrl, startDate, endDate, goalCount, status, participantCount, deleted, my`. `ChallengeDetail`은 여기에 `description, canDelete, createdAt`을 더한다.
- `my`는 `{status(JOINED·COMPLETED·FAILED·QUIT), checkinCount, checkedInToday, joinedAt}`이고, 참여한 적이 없으면 `null`이다.
- `Checkin`: `checkinId, date, memo, imageUrl, createdAt, updatedAt`. 인증은 진행 중인 날에 하루 한 번이며 날짜는 서버의 오늘이다. 메모·사진은 본인에게만 내려간다.

## 16. AI 시세 대화·남은 횟수

상세 계약은 [AI 시세 질문 API](../ai/chat-api.md)에 있다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| AI-1 | `POST /api/v1/ai/chat` | 회원 | JSON `messages[{role, content}]`(최대 20개, `role`은 `user`·`assistant`, 마지막은 `user`) | 200 `{answer, evidence, links}` | `INVALID_INPUT`, `AI_QUOTA_EXCEEDED`(429), `AI_UNAVAILABLE`(503), `AI_TIMEOUT`(504) |
| AI-3 | `GET /api/v1/ai/usage` | 회원 | 없음 | 200 `{profiles: {"price-chat": {available, dailyLimit, remaining}, "crop-coaching": {…}}}` | `AI_UNAVAILABLE` |

대화는 서버에 저장하지 않는다. 클라이언트가 최근 대화를 함께 보낸다. 길이 상한은 상세 문서에 있다.

## 17. AI 사진 코칭

상세 계약은 [AI 사진 코칭 API](../ai/crop-coaching-api.md)에 있다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| AI-2 | `POST /api/v1/ai/crop-coaching` | 회원 | multipart. 사진 단계는 `image`(JPEG·PNG, 10,000,000바이트 이하), 확인 단계는 `confirmToken`+`crop`(30자 이하). 두 단계 모두 `regionCode?`(숫자) | 200 `{status, candidates, confirmToken, crop, supportedItemId, priceSupported, checklist, marketNote, notice, aiGenerated}` | `INVALID_INPUT`, `INVALID_IMAGE`, `IMAGE_TOO_LARGE`, `AI_CONFIRM_TOKEN_INVALID`(400), `AI_QUOTA_EXCEEDED`, `AI_UNAVAILABLE`, `AI_TIMEOUT` |

`status`는 `COACHED`·`NEEDS_CONFIRMATION`·`NOT_A_CROP`이다.

## 18. 구독

상세 계약은 [구독 API 계약](../subscription/subscription-contract.md)에 있다. 시작과 카드 변경은 합쳐 회원별 요청 제한이 있다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| | `GET /api/v1/subscription/plan` | 공개 | 없음 | 200 요금제 | `SUBSCRIPTION_UNAVAILABLE`(503) |
| | `GET /api/v1/subscription` | 회원 | 없음 | 200 내 구독 | `SUBSCRIPTION_UNAVAILABLE` |
| | `GET /api/v1/subscription/payments` | 회원 | 없음 | 200 `{payments}` | `SUBSCRIPTION_UNAVAILABLE` |
| | `POST /api/v1/subscription/billing-auth` | 회원 | 본문 없음 | 200 `{customerKey}` | `SUBSCRIPTION_UNAVAILABLE` |
| | `POST /api/v1/subscription` | 회원 | JSON `authKey`(300자 이하), `termsVersion`(40자 이하) | 201 내 구독(`ACTIVE`), 결제 확인 중이면 202(`PENDING`) | `INVALID_INPUT`, `TOO_MANY_REQUESTS`, `SUBSCRIPTION_TERMS_VERSION_MISMATCH`(400), `SUBSCRIPTION_ALREADY_EXISTS`(409), `SUBSCRIPTION_PAYMENT_DECLINED`(400), `SUBSCRIPTION_PAYMENT_UNAVAILABLE`(503), `SUBSCRIPTION_UNAVAILABLE`, `AUTH_STATE_UNAVAILABLE` |
| | `POST /api/v1/subscription/cancel` | 회원 | 본문 없음 | 200 내 구독 | `SUBSCRIPTION_NOT_FOUND`(404), `SUBSCRIPTION_STATE_CONFLICT`(409), `SUBSCRIPTION_UNAVAILABLE` |
| | `POST /api/v1/subscription/resume` | 회원 | 본문 없음 | 200 내 구독 | `SUBSCRIPTION_NOT_FOUND`, `SUBSCRIPTION_STATE_CONFLICT`, `SUBSCRIPTION_UNAVAILABLE` |
| | `POST /api/v1/subscription/refund` | 회원 | 본문 없음 | 200 내 구독, 결과 확인 중이면 202(`REFUNDING`) | `SUBSCRIPTION_NOT_FOUND`, `SUBSCRIPTION_STATE_CONFLICT`, `SUBSCRIPTION_REFUND_PERIOD_EXPIRED`(409), `SUBSCRIPTION_REFUND_PAID_USAGE`(409), `SUBSCRIPTION_REFUND_DECLINED`(409), `SUBSCRIPTION_PAYMENT_UNAVAILABLE`, `SUBSCRIPTION_UNAVAILABLE` |
| | `PUT /api/v1/subscription/payment-method` | 회원 | JSON `authKey`(300자 이하) | 200 내 구독. 결제하지 않는다 | `INVALID_INPUT`, `TOO_MANY_REQUESTS`, `SUBSCRIPTION_NOT_FOUND`, `SUBSCRIPTION_STATE_CONFLICT`, `SUBSCRIPTION_PAYMENT_DECLINED`, `SUBSCRIPTION_PAYMENT_UNAVAILABLE`, `SUBSCRIPTION_UNAVAILABLE`, `AUTH_STATE_UNAVAILABLE` |

## 19. 이미지 전달

게시글 이미지의 읽기 경로는 9장, 인증 사진의 읽기 경로는 15장에 있다. 아래는 공개 읽기 경로다. 서버가 내려 준 URL을 그대로 쓰며, `ETag`로 재검증하면 304다.

| 번호 | 메서드와 경로 | 권한 | 요청 | 성공 응답 | 오류 코드 |
| --- | --- | --- | --- | --- | --- |
| | `GET /api/v1/profile-images/{memberId}/{fileName}` | 공개 | 활성 회원의 현재 프로필 이미지 | 200 이미지 바이트 | `IMAGE_NOT_FOUND`, `IMAGE_STORAGE_UNAVAILABLE` |
| | `GET /api/v1/challenge-images/{challengeId}/{fileName}` | 공개 | 삭제되지 않은 챌린지의 현재 대표 이미지 | 200 이미지 바이트 | `IMAGE_NOT_FOUND`, `IMAGE_STORAGE_UNAVAILABLE` |
