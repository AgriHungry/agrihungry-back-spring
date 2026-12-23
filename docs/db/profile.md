# 프로필·내 글·좋아요한 글 조회 기준 (W22, SCRUM-36)

근거: Notion 35 API 명세 v2 §2(M-1·M-2·M-7~M-9)·§3 카운트, 15 결정 사항 D32(확정)·D13·D14(결정완료·변경 가능)·D01/D25(탈퇴), 16 서비스·설계 정책.
새 테이블·마이그레이션은 없다. W06 `member`·`social_account`, W15 `post`·`post_like`, W23 `follow`를 읽고 M-2만 `member.nickname`·`bio`를 쓴다.

## 1. 엔드포인트

| # | 경로 | 인증 | 비고 |
| --- | --- | --- | --- |
| M-1 | GET `/members/me` | 본인 | `MyProfile`. 비활성 회원이면 401 |
| M-2 | PATCH `/members/me` | 본인 | `{nickname?, bio?}` → `MyProfile`. 생략 유지 |
| M-7 | GET `/members/{memberId}` | 선택 | `PublicProfile`. 탈퇴·미존재 404 `MEMBER_NOT_FOUND`. 거부된 토큰은 게스트로 내리지 않고 401/503 |
| M-8 | GET `/members/{memberId}/posts` | 공개 | `Page<PostSummary>`. 탈퇴·미존재 회원 404 |
| M-9 | GET `/members/me/liked-posts` | 본인 | `Page<PostSummary>`. 권한 검사 `LikedPostsAccessPolicy`(본인 전용) |

## 2. 노출 차이

- 본인(M-1)만: `email`, `socialProviders`(연결 해제되지 않은 제공자, 알파벳순), `hasPassword`, `role`, `createdAt`(오프셋 포함 ISO-8601).
- 공개(M-7)만: `joinedAt`(KST `YYYY-MM-DD`), `isMe`, `isFollowing`(게스트 false, 본인 false).
- 공개 응답은 이메일·소셜 subject·제공자 이메일·권한·비밀번호 여부를 담지 않는다. 통합 테스트가 응답 키 집합을 고정한다.

## 3. D32 통계 (M-1·M-7 공통 쿼리)

| 통계 | 정의 | 같은 값이어야 하는 곳 |
| --- | --- | --- |
| `postCount` | 삭제되지 않은 본인 글 수 | M-8 `totalElements` |
| `receivedLikeCount` | 삭제되지 않은 본인 글의 `post_like` 행 수 | P-1·M-8 `likeCount` 합 |
| `followingCount` | 상대가 활성인 팔로잉 관계 수 | M-10 목록 |
| `followerCount` | 상대가 활성인 팔로워 관계 수 | M-11 목록, M-12 응답 |

조회 시 계산하며 저장형 카운트는 없다. 한 SELECT로 읽으므로 네 값은 같은 스냅샷이다.

## 4. 임시 한계 (완료 선행 미완료)

- W19(SCRUM-33, 좋아요·조회 집계): P-7·P-8과 일별 조회 기준선은 SCRUM-63에서 구현됐다(`community.md` §7). 프로필 테스트는 여전히 좋아요 행을 직접 넣는다. 자기 글 좋아요는 현재 허용하며(가안이었고 2026-12-17 운영 QA 6-10에서 이대로 두기로 했다) `receivedLikeCount`는 그 관계 행을 그대로 센다. `viewCount`는 P-1과 같은 `post_daily_view` 행 수다.
- W13/M-6 탈퇴 서비스: 이 문서를 쓸 때는 미구현이었고, 이후 `MemberWithdrawalService`가 구현됐다(SCRUM-27). 탈퇴 트랜잭션이 그 회원이 누른 좋아요와 양방향 팔로우 관계를 hard delete하므로([member-auth.md](member-auth.md) ‘탈퇴 DB 트랜잭션’, [follow.md](follow.md) §7.4), 탈퇴 회원이 남긴 좋아요는 `receivedLikeCount`와 P-1 `likeCount`에서 함께 빠진다. 팔로우 통계는 그와 별개로 비활성 상대를 쿼리에서 제외한다. 탈퇴와의 경합은 회원 행 잠금(M-2 `FOR UPDATE`)으로 직렬화하며, 테스트는 `docs/db/follow.md`의 잠금 규칙을 따르는 독립 트랜잭션으로 재현했다.
- W23(SCRUM-37): M-10~M-13이 구현돼 팔로우 통계가 그 기준과 같다([follow.md](follow.md) §7).
- 프로필 이미지 URL은 저장값(`profile_image_url`)을 그대로 내린다(비공개 버킷 앱 전달이면 §6 규칙). M-3·M-4는 아래 §6.

## 6. 프로필 이미지 M-3·M-4 (W18, SCRUM-32)

| # | 경로 | 응답 |
| --- | --- | --- |
| M-3 | PUT `/members/me/profile-image` (multipart `file`) | 200 `{profileImageUrl}` |
| M-4 | DELETE `/members/me/profile-image` | 204 (이미지가 없어도 204) |

- 마이그레이션 `V202612011800`: `member.profile_image_key`(서비스가 올린 객체 키, `utf8mb4_bin`). `profile_image_url`은 기존 읽기 경로용으로 같은 트랜잭션에서 함께 채운다. 키가 없는 기존 URL은 서비스 소유가 아니므로 저장소에서 지우지 않는다.
- 누락·빈 파일과 허용되지 않은 시그니처는 400 `INVALID_IMAGE`로 응답한다. 파일 또는 multipart 한도 초과는 413 `IMAGE_TOO_LARGE`다. 현재 파일 상한은 D11 확정 전까지 20,000,000바이트다. 저장 Content-Type은 JPEG·PNG·WebP 시그니처로 판단한다.
- 순서: 검증 → 활성 확인(401) → 트랜잭션 밖 업로드(새 키 `profile-images/{memberId}/{UUID}.{ext}`) → 회원 행 `FOR UPDATE`·활성 재확인·갱신·이전 키 삭제 기록 → 커밋 뒤 이전 객체 삭제. 본문 실패(롤백 확정)면 새 객체를 지우고, 커밋 단계 실패(결과 불명)면 지우지 않고 로그만 남긴다. 이전 객체 삭제 실패는 응답에 영향 없이 기록이 남아 다시 시도한다(아래).
- 이전 객체 정리(SCRUM-36, API v2 "교체·삭제에서 DB 연결 해제와 파일 정리 작업 기록을 함께 커밋하고 R2 삭제를 재시도합니다", D11). 마이그레이션 `V202612041000`: `profile_image_cleanup`.
  - M-3·M-4는 키를 바꾸는 트랜잭션에서 이전 키(이 회원의 `profile-images/{memberId}/` 아래만)를 넣고, 커밋 뒤 바로 한 번 지운다. 키 없는 기존 URL은 기록하지 않는다.
  - `ProfileImageCleanup`: 짧은 트랜잭션에서 `FOR UPDATE SKIP LOCKED`로 잠그고 `attempts+1`·5분 임대 → 커밋 → 소유 접두어와 현재 참조(`member.profile_image_key`) 확인, 참조 중이면 객체를 두고 항목만 버림 → 저장소 삭제(없는 키도 성공) → 항목 삭제. 실패하면 `last_error`(예외 클래스명)와 지수 백오프(2^attempts분, 최대 6시간)로 횟수 제한 없이 재시도한다. 임대·백오프 규칙은 게시글 이미지 대기열([post-image.md](post-image.md) §5)과 같다.
  - 스케줄러 `app.profile-image.cleanup`(env `PROFILE_IMAGE_CLEANUP_ENABLED`, 기본 켜짐, 1분·한 번에 20건). 저장소가 `none`이면 가져가지 않고 기록만 쌓인다. 복원본·복제본 DB에서는 끄고 저장소를 분리한다. 끄더라도 요청 커밋 직후의 즉시 삭제는 동작한다.
- 비공개 버킷 앱 전달(`app.image-delivery.base-url`): URL은 `{base}/api/v1/profile-images/{memberId}/{UUID}.{ext}`이며 활성 회원의 현재 이미지만 200이다. `profile_image_key`가 있는 기존 행은 모든 읽기 경로에서 이 URL로 내려가고(DB 변경 없음), 키가 없는 URL은 그대로다. 상세: `../deployment/SCRUM-32-private-bucket-delivery.md`.
- 저장소 포트 `ImageStorage`(`app.image.storage`, env `IMAGE_STORAGE`). 업로드에는 `COMMUNITY_IMAGE_BASE_URL` 또는 `IMAGE_DELIVERY_BASE_URL`도 필요하다. URL을 만들 수 없거나 저장소가 미설정 또는 쓰기 실패 상태면 503 `IMAGE_STORAGE_UNAVAILABLE`로 응답한다.
  - `none`(모든 프로필 기본): 아무 데도 쓰지 않는다.
  - `local`: `local` 프로필 전용(`IMAGE_LOCAL_DIRECTORY`). 다른 프로필에서 선택하면 기동 거부.
  - `r2`: 명시적으로 선택했을 때만. `R2_ACCOUNT_ID`·`R2_BUCKET`·`R2_ACCESS_KEY_ID`·`R2_SECRET_ACCESS_KEY`(선택 `R2_ENDPOINT`)가 모두 유효해야 기동한다. 검증은 바인딩이 아니라 빈 생성 시 하므로 기동 실패 로그에 비밀 값이 찍히지 않고, 설정 `toString`도 키를 가린다.
  - R2 어댑터(`R2ImageStorage`, AWS SDK for Java v2 BOM `aws-sdk.version`): 계정 엔드포인트 `https://<account>.r2.cloudflarestorage.com`, 리전 `auto`, path-style, chunked 인코딩 끔, 요청·응답 체크섬 `WHEN_REQUIRED`, 정적 자격 증명만(기본 자격 증명 체인 미사용). 판정한 Content-Type·Content-Length로 PutObject, 해제·교체 시 DeleteObject. 연결 5초·읽기 30초·시도 60초·전체 120초 제한(설정 가능). SDK 예외는 `ImageStorageException`(키·버킷만 기록). 컨텍스트 종료 시 SDK·HTTP 클라이언트를 닫는다. 생성 시 네트워크 호출 없음. 테스트는 가짜 HTTP 클라이언트로 요청 형태만 검증하며 실제 계정에 접속하지 않는다.
  - 버킷 생성·공개 도메인·CORS·수명주기 규칙 등 R2 쪽 준비는 이 코드 범위 밖이다.
- 남은 것: "20 MB" 바이트 환산(현재 두 해석의 공통 하한), 이미지 디코딩·EXIF 제거 여부. **커밋되지 않은 새 업로드**(롤백 뒤 보상 삭제 실패, 커밋 결과 불명, 업로드 뒤 프로세스 종료)와 이 마이그레이션 전에 삭제에 실패한 객체는 대기열에 없다. 탈퇴(M-6, SCRUM-27)는 이 문서를 쓸 때 미구현이었고 이후 구현됐다. `MemberWithdrawalService`가 탈퇴 트랜잭션에서 키·URL을 비우고 `ProfileImageCleanup.record`를 부르며, 커밋 뒤 `deleteNow`로 객체를 지운다. P-3·P-9(임시 게시글 이미지)와 P-4·P-5 새 첨부 연결도 이후 SCRUM-32에서 구현됐다([post-image.md](post-image.md)).

## 5. 가안 (팀 확인 필요)

- M-2 `bio`는 가안이 아니라 15 D13 결정(2026-12-02 승인, 결정완료·변경 가능)이다: 최대 255 유니코드 코드포인트, NUL·짝 없는 서로게이트 거부, 명시적 `null` 삭제, 필드 생략 유지. 줄바꿈 정규화·공백 처리는 하지 않는다. 컬럼 `VARCHAR(255)`와 같아 마이그레이션은 없다.
- M-8·M-9 정렬: API v2대로 게시글 `createdAt DESC, postId DESC`. M-9는 좋아요 시각 순서가 아니다.
- M-9 공개 설정: 저장 위치·기본값·공개 경로는 범위 밖. 확장 시 새 경로가 `LikedPostsAccessPolicy`를 바꿔 재사용한다.
- 비활성 본인의 M-1·M-2는 401(팔로우·게시글 쓰기와 같은 규칙).
