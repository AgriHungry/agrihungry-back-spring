# 프로필·내 글·좋아요한 글 조회 기준 (W22, SCRUM-36)

근거: Notion 35 API 명세 v2 §2(M-1·M-2·M-7~M-9)·§3 카운트, 15 결정 사항 D32(확정)·D13(미정)·D01/D25(탈퇴), 16 서비스·설계 정책.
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

- W19(SCRUM-33, 좋아요·조회 집계): P-7·P-8과 일별 조회 기준선은 SCRUM-63에서 구현됐다(`community.md` §7). 프로필 테스트는 여전히 좋아요 행을 직접 넣는다. 자기 글 좋아요는 현재 허용(가안)이며 `receivedLikeCount`는 그 관계 행을 그대로 센다. `viewCount`는 P-1과 같은 `post_daily_view` 행 수다.
- W13/M-6 탈퇴 서비스 미구현: 탈퇴 시 좋아요·팔로우 관계 삭제가 아직 없다. 그 전까지 탈퇴 회원이 남긴 좋아요는 P-1 `likeCount`와 똑같이 `receivedLikeCount`에 포함되고, 팔로우 통계는 비활성 상대를 쿼리에서 제외한다. 탈퇴와의 경합은 회원 행 잠금(M-2 `FOR UPDATE`)으로 직렬화하며, 테스트는 `docs/db/follow.md`의 잠금 규칙을 따르는 독립 트랜잭션으로 재현했다.
- W23(SCRUM-37) 진행 중: 팔로우 통계는 현재 dev의 M-10~M-13 기준과 맞췄다.
- 프로필 이미지 URL은 저장값을 그대로 내린다(W18 R2 수명주기 미구현).

## 5. 가안 (팀 확인 필요)

- M-2 `bio`(15 D13 미정): 허용 문자·최대 길이 미확정. 현재는 저장 컬럼 상한 255 코드포인트와 저장할 수 없는 문자(NUL, 짝 없는 서로게이트)만 거부하고 줄바꿈 정규화·공백 처리를 하지 않는다. `null`은 지우기(API v2 가안).
- M-8·M-9 정렬: API v2대로 게시글 `createdAt DESC, postId DESC`. M-9는 좋아요 시각 순서가 아니다.
- M-9 공개 설정: 저장 위치·기본값·공개 경로는 범위 밖. 확장 시 새 경로가 `LikedPostsAccessPolicy`를 바꿔 재사용한다.
- 비활성 본인의 M-1·M-2는 401(팔로우·게시글 쓰기와 같은 규칙).
