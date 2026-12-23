# 커뮤니티 스키마 (W15·W18)

게시글·댓글·반응과 이미지 수명 주기를 다룬다. 임시 업로드부터 첨부·삭제 대기까지의 동작은 [게시글 이미지](post-image.md), 전체 제약은 [통합 ERD](erd.md)에 있다.

- 근거: 35 API 명세 v2 P-1~P-9, R-1~R-3, W15 완료 기준, 41-6 DB 규칙
- 스키마는 [커뮤니티 생성](../../src/main/resources/db/migration/V202612010910__create_community.sql)과 [이미지 수명 주기 추가](../../src/main/resources/db/migration/V202612021000__post_image_lifecycle.sql), [누적 조회수 추가](../../src/main/resources/db/migration/V202612231800__add_post_view_count.sql), [중복 저장 방지 키 추가](../../src/main/resources/db/migration/V202612232000__add_idempotency_key.sql)를 따른다.
- 검증: `src/test/java/com/agrihungry/community/domain/CommunitySchemaTest.java` (Testcontainers MySQL 8.4 + Flyway, W06 `MemberSchemaTest` 형식)

## 1. ERD

```mermaid
erDiagram
    member ||--o{ post : "writes"
    member ||--o{ comment : "writes"
    member ||--o{ comment_mention : "mentioned"
    member ||--o{ post_like : "likes"
    member |o--o{ post_daily_view : "views"
    post |o--o{ post_image : "첨부"
    member |o--o{ post_image : "업로드"
    post_image |o..o| post_image_cleanup : "객체 키로 정리"
    post ||--o{ comment : "has"
    post ||--o{ post_like : "has"
    post ||--o{ post_daily_view : "has"
    comment ||--o{ comment_mention : "has"
    post {
        BIGINT id PK
        BIGINT member_id FK "작성자, 탈퇴 후에도 유지"
        VARCHAR(20) category "FREE | PEST | CROP"
        BIGINT item_id "NULL, 논리 참조(FK 없음)"
        VARCHAR(100) title
        VARCHAR(5000) content
        DATETIME(6) edited_at "NULL = 수정 안 됨"
        DATETIME(6) deleted_at "NULL = 노출"
        DATETIME(6) created_at
        DATETIME(6) updated_at
        BIGINT view_count "누적 조회수"
        VARCHAR(64) idempotency_key "NULL, (member_id, 키) 유일"
    }
    post_image {
        BIGINT id PK
        BIGINT post_id FK "NULL · 임시 업로드면 NULL"
        BIGINT member_id FK "NULL · 업로더"
        VARCHAR(512) object_key UK "utf8mb4_bin"
        VARCHAR(20) storage "DEFAULT LEGACY_PUBLIC, PRIVATE"
        VARCHAR(20) content_type "NULL"
        INT byte_size "NULL"
        TINYINT position "NULL · 1..5"
        DATETIME(6) expires_at "NULL · 임시 업로드 만료"
        DATETIME(6) created_at
    }
    post_image_cleanup {
        BIGINT id PK
        VARCHAR(512) object_key UK "utf8mb4_bin"
        VARCHAR(20) reason "UPLOAD_PENDING, CANCELLED, DETACHED, EXPIRED"
        INT attempts
        DATETIME(6) next_attempt_at
        VARCHAR(255) last_error "NULL"
        DATETIME(6) created_at
    }
    comment {
        BIGINT id PK
        BIGINT post_id FK
        BIGINT member_id FK
        VARCHAR(500) content
        DATETIME(6) deleted_at "NULL = 노출"
        DATETIME(6) created_at
        DATETIME(6) updated_at
        VARCHAR(64) idempotency_key "NULL, (member_id, 키) 유일"
    }
    comment_mention {
        BIGINT id PK
        BIGINT comment_id FK
        BIGINT mentioned_member_id FK
        DATETIME(6) created_at
    }
    post_like {
        BIGINT id PK
        BIGINT post_id FK
        BIGINT member_id FK
        DATETIME(6) created_at
    }
    post_daily_view {
        BIGINT id PK
        BIGINT post_id FK
        DATE view_date "KST"
        BIGINT member_id FK "NULL, guest_hash와 XOR"
        VARBINARY(32) guest_hash "NULL, member_id와 XOR"
        DATETIME(6) created_at
    }
```

## 2. 설계 결정

| 항목 | 결정 |
| --- | --- |
| 작성자 | `post.member_id`·`comment.member_id`는 `member(id)` 실제 FK. 회원 탈퇴는 soft(W06)라 행이 남아 소유 관계가 유지된다 |
| 길이 | `VARCHAR(n)`은 utf8mb4에서 **문자(코드포인트) 수** 기준이다(제목 100, 본문 5000, 댓글 500). 엄격 모드에서 초과 값은 거부된다. 줄바꿈은 API가 LF로 정규화한 뒤 길이를 세어 저장한다(W16 담당). DB는 CRLF를 2자로 센다 |
| 카테고리 | `category`는 `utf8mb4_0900_as_cs` 콜레이션과 CHECK로 정확히 대문자 `FREE`·`PEST`·`CROP`만 허용한다(`free`, `Pest` 거부) |
| 수정 상태 | `edited_at IS NOT NULL`이 수정됨의 유일한 기준. P-5 PATCH로 수정 가능한 값(제목·내용·카테고리·품목·첨부) 중 하나라도 바뀌면 서비스가 `edited_at`을 채운다. 첨부 변경은 `post_image` 행이 바뀌므로 서비스가 같은 트랜잭션에서 `post.edited_at`을 갱신한다. `updated_at`은 삭제 등 모든 행 변경에 갱신되는 별개 값이라 수정 여부에 쓰지 않는다 |
| soft delete | `deleted_at`을 채우고 원본 행·내용은 보존한다. API는 삭제된 게시글을 404로 숨기며(작성자·내용을 null로 내리지 않음), 작성자·내용이 null로 내려가는 것은 삭제된 댓글뿐이다. 댓글 수는 `deleted_at IS NULL`만 센다. `deleted_at`·`edited_at`은 `created_at`보다 앞설 수 없다 |
| 개수 | 좋아요·댓글 수는 비정규화 컬럼 없이 관계 행을 `COUNT`한다. 댓글 수는 `idx_comment_post_id_deleted_at`, 좋아요 수는 `uk_post_like_post_member`가 커버한다 |
| 조회수 | `post.view_count`(누적, 0 이상, SCRUM-175). `post_daily_view`에 행이 새로 들어간 트랜잭션에서만 1 올린다. 추가 시점의 행 수로 채웠다. 조회 기록을 지워도 조회수가 줄지 않는다, 보관 기간은 미결 |
| 중복 저장 방지 키 | `post.idempotency_key`·`comment.idempotency_key`는 NULL 허용 `VARCHAR(64)` `ascii_bin`(대소문자 구분)이며 `(member_id, idempotency_key)` 유일(SCRUM-176). 헤더 없이 만든 행은 NULL이고 NULL은 중복이 허용된다. 만료·정리 작업은 없다. 탈퇴 30일 뒤 개인정보 정리에서도 지우지 않는다(클라이언트가 만든 요청 식별자이며 글·댓글 행과 함께 남는다). 계약은 §5.9 |
| 목록 인덱스 | 정렬은 `created_at DESC, id DESC`(`Cursor`와 동일). 전체 `(created_at, id)`, 카테고리 `(category, created_at, id)`, 품목 `(item_id, created_at, id)`, 작성자 `(member_id, created_at, id)`. 키워드 부분 문자열 검색용 인덱스는 만들지 않는다(일반 B-tree로 `LIKE '%q%'`를 돕지 못하며 검색 방식은 별도 결정) |
| 이미지 | `position` 1~5 CHECK, `(post_id, position)` 유일, `object_key`는 대소문자 구분 유일. W18(V202612021000)부터 임시 업로드도 같은 행(같은 `id`)이며 `post_id`·`position`이 NULL이다. 상태·저장소 구분·삭제 대기열은 `post-image.md` |
| 멘션 | `comment_mention (comment_id, mentioned_member_id)` 유일. API가 받은 멘션 ID를 저장할 뿐 알림 발송은 하지 않는다. 자기 멘션·탈퇴 회원 멘션 허용 여부는 API 정책 |
| 좋아요 | `(post_id, member_id)` 유일. 취소는 해당 행 삭제(회원 데이터 삭제가 아님)로 가정한다 |
| 일별 조회 | `view_date`는 앱이 계산한 KST 날짜(DB `DEFAULT`·세션 시간대 비의존). `member_id` 또는 `guest_hash` 중 정확히 하나(CHECK). 유일성은 `(post_id, view_date, member_id)`와 `(post_id, view_date, guest_hash)` 두 개의 독립 UNIQUE(MySQL은 NULL 중복 허용). 원본 쿠키·IP는 저장하지 않고 정규화·해시한 32바이트(`VARBINARY(32)` + `LENGTH = 32` CHECK)만 저장한다 |
| 삭제 방지 | 모든 FK에 `ON DELETE`/`ON UPDATE` 절이 없다(InnoDB 기본: 거부). CASCADE·SET NULL이 없으므로 회원·게시글·댓글의 물리 삭제는 자식이 있으면 실패한다. MySQL은 참조 동작이 있는 FK 컬럼에 CHECK를 허용하지 않으므로 `post_daily_view.member_id` CHECK를 위해서도 기본 동작을 유지한다 |

## 3. 통합 가정 (확정 아님)

| 항목 | 가정 · 남은 결정 | 담당 |
| --- | --- | --- |
| 마이그레이션 순서 | W07 `V202612010900`이 먼저 병합되고 이 파일 `V202612010910`이 뒤에 온다. 이 순서가 뒤집히면(910이 먼저 배포된 환경에 900이 나중에 병합) Flyway가 기본 설정에서 out-of-order 마이그레이션을 거부하므로 병합 순서를 지킨다. 이 브랜치는 W07 파일을 포함하지 않으며 의존하지도 않는다. 이 스키마가 의존하는 것은 W06 `member`뿐이다 | 병합 담당 |
| 품목 (W26) | `post.item_id`는 FK 없는 논리 참조다. 품목 카탈로그 계약이 정해지면 FK 또는 검증 방식을 별도 마이그레이션으로 추가한다. 카테고리와 `item_id`의 조합 규칙(예: PEST·CROP만 품목 허용)도 미정이라 DB에서 강제하지 않는다 | W26 |
| 이미지 업로드 (W18, D11) | 임시 핸들→최종 첨부 전환 시 `post_image` 행이 생성된다. 임시 저장소·메타데이터·용량·MIME·정리는 이 스키마 밖. `object_key` 길이 512는 R2 키 규칙 확정 시 조정한다. MySQL UNIQUE는 지연 검사가 불가능하므로 기존 이미지 순서를 한 문장으로 맞바꾸는 방식은 W17이 삭제·재배치 등으로 처리해야 한다 | W17, W18 |
| 조회수 집계 (D10) | 어떤 조회를 집계 대상으로 삼는지(작성자 본인, 삭제 게시글 등)는 미확정이다. 로그인 전환(같은 사람이 비회원으로 본 뒤 로그인)은 스키마가 막지 않아 같은 날 회원 행과 비회원 행이 모두 생길 수 있고, 중복 제거 여부는 정책 결정이다. 해시 방식·키(솔트/페퍼)·정규화 규칙은 서비스가 정하며 이 스키마는 32바이트 길이만 전제한다 | D10 |
| 조회 기록 보관 | 일별 행의 보관 기간·파기 방식이 미정이다. 파기 작업을 위해 `idx_post_daily_view_view_date`만 둔다. 후속: 탈퇴 회원의 행은 탈퇴 30일 뒤 `member_id`를 NULL로 바꾸고 `guest_hash`를 무작위 값으로 바꿔 회원과 연결을 끊는다(SCRUM-143, [member-withdrawal-purge.md](member-withdrawal-purge.md)). 일별 행 자체의 보관 기간은 여전히 정하지 않았다 | D10, D25 |
| 회원 데이터 보관 (D25) | 탈퇴 회원의 게시글·댓글·좋아요·조회 기록을 언제 어떻게 익명화·파기할지 미정이다. 그 전까지 물리 삭제는 FK로 막혀 있으며, 파기 정책이 정해지면 자식부터 명시적으로 지우거나 익명화 컬럼을 추가하는 마이그레이션이 필요하다. 후속(SCRUM-143, [member-withdrawal-purge.md](member-withdrawal-purge.md)): 좋아요는 탈퇴 트랜잭션이 지우고, 조회 기록은 탈퇴 30일 뒤 회원 연결을 끊는다. 게시글·댓글은 지우지 않고 남기며 `member` 행은 삭제 없이 익명화한다(그래서 FK는 그대로 유지된다) | D25 |
| API 노출 (W16~) | 삭제된 게시글의 404 처리(목록·상세 제외), 삭제된 댓글의 null 작성자·내용, P-5 수정 시 `edited_at` 갱신, LF 정규화, 멘션 ID 검증은 API·서비스 계층이 처리한다 | W16 이후 |

## 4. 검증 메모

- `CommunitySchemaTest`는 FK, 카테고리, 코드포인트 길이, 수정/삭제 상태, 이미지 위치 1~5·중복, 좋아요·멘션 유일성, 회원 XOR 비회원, 두 UNIQUE의 독립성, KST 날짜 변경, 물리 삭제 거부, Flyway 이력(`202612010910` 성공)을 실제 MySQL로 확인한다.
- 이 테스트는 다른 스키마 테스트의 `DELETE FROM member`를 막지 않도록 시작·종료 시 자신의 행을 지운다.
- W16 `PostApiIntegrationTest`(Testcontainers MySQL·Redis, 실제 W08 로그인)도 같은 방식으로 `@BeforeEach`·`@AfterEach`에서 커뮤니티·팔로우·회원 행을 FK 순서로 비워 W06·W15·follow 스키마 테스트에 데이터를 남기지 않는다.

## 5. W16 게시글 API (SCRUM-30)

범위는 P-1(목록)·P-2(상세)·P-4(작성)·P-5(수정)·P-6(삭제)이며 `/api/v1/posts`다. W15 마이그레이션·테이블을 재사용하고 인증·권한은 W08 메서드 보안(`@PreAuthorize("isAuthenticated()")`)을 재사용한다. 구현은 MyBatis 매퍼(`PostMapper` 등, 규칙은 [mybatis.md](mybatis.md))이며 정렬 조각은 `PostSort` 상수뿐이다. 코드: `com.agrihungry.post`.

목록·상세·쓰기 응답과 탈퇴 작성자 표기는 [35 API 명세 v2](https://app.notion.com/p/423790e5641881b79810c68cde0ee87c)를 따른다.

### 5.1 P-1 목록 `GET /api/v1/posts` (공개)

| 항목 | 규칙 |
| --- | --- |
| 필터 | `category`(정확히 `FREE`·`PEST`·`CROP`), `itemId`(양수), `keyword`. 모두 선택이며 함께 주면 AND. 잘못된 값은 400 `INVALID_INPUT` |
| 검색어 | 줄바꿈을 LF로 정규화하고 앞뒤 공백을 제거한 뒤 비면 필터 없음(길이 상한은 두지 않는다). 제목·본문 부분 문자열이며 `%`·`_`와 이스케이프 문자(`!`, `LIKE … ESCAPE '!'`)는 문자 그대로 비교한다. 콜레이션이 `utf8mb4_0900_ai_ci`라 대소문자·악센트는 구분하지 않는다 |
| 정렬 | `sort`는 `createdAt,desc`(기본)·`viewCount,desc`·`likeCount,desc`만 허용하고 그 밖은 400. 모든 정렬의 동률은 `created_at DESC, id DESC`. 조회순은 `post.view_count`를 읽고, 좋아요순은 필터에 걸린 행만 상관 서브쿼리로 센다(전체 집계 테이블을 만들지 않지만 후보가 많으면 느릴 수 있다) |
| 페이지 | `PageParams`/`PageResponse`(page 1부터, size 기본 20·최대 100). 범위를 벗어난 페이지는 200·빈 `content`·실제 `totalElements`. 건수·ID 페이지·요약 3회 쿼리로 N+1이 없다 |
| 노출 | `deleted_at IS NULL`만. 삭제된 글은 어떤 필드로도 나오지 않는다 |
| 요약 | `postId, category, item{itemId,name}|null, title, excerpt, thumbnailUrl, author{memberId,nickname,profileImageUrl,withdrawn}, viewCount, likeCount, commentCount, edited, createdAt` |
| 요약 계산 | `excerpt`는 본문(최대 5000자) 전체를 앞에서 훑어 유니코드 공백의 연속을 한 칸으로 줄이고 앞뒤 공백을 버린 뒤 100 코드포인트에서 멈춘다(말줄임표 없음, 앞쪽 공백이 길어도 영향 없음). 조회수는 `post.view_count`, 좋아요·댓글 수는 `post_like`·삭제되지 않은 `comment` 행 수, `thumbnailUrl`은 `position`이 가장 작은 `post_image`, `edited`는 `edited_at IS NOT NULL`, 시각은 `+09:00` |
| 인증 | Authorization 헤더를 읽지 않는다. 잘못된·만료된 토큰이 있어도 비회원으로 200 |

### 5.2 P-2 상세 `GET /api/v1/posts/{postId}` (선택 인증)

- 헤더가 없으면 비회원. 헤더가 있는데 W08 인증이 실패하면 필터가 기록한 사유를 `AuthFailures.from`으로 그대로 응답한다(401 `AUTH_UNAUTHORIZED`·`AUTH_TOKEN_EXPIRED`, Redis·회원 조회 장애는 503 `AUTH_STATE_UNAVAILABLE`). `Bearer`가 아닌 헤더도 401이다.
- 응답: `postId, category, item, title, content, images[{imageId,url}], author{memberId,nickname,profileImageUrl,withdrawn,isFollowing}, viewCount, likeCount, commentCount, isLiked, isMine, canDelete, edited, createdAt, updatedAt, prevPost, nextPost`. `prevPost`·`nextPost`는 `{postId,title}` 또는 null.
- `Cache-Control: private, no-store`, `Vary: Authorization`(상세·작성·수정 응답 공통).
- `prevPost`는 전체 노출 목록(`created_at DESC, id DESC`)에서 바로 아래(더 오래된), `nextPost`는 바로 위(더 새로운) 글이며 같은 시각이면 id로 정한다. 삭제 글은 건너뛴다.
- `isLiked`는 `post_like`, `author.isFollowing`은 `follow`(`follower_id = viewer`)로 계산하며 비회원은 false. `isMine`은 작성자 일치, `canDelete`는 `isMine` 또는 `ADMIN`(인증 필터가 요청마다 DB에서 읽은 역할).
- 탈퇴한 작성자: `author.memberId` null, `nickname` ‘탈퇴한 회원’, `profileImageUrl` null, `withdrawn` true, `isFollowing` false. 게시글 소유(`post.member_id`)는 유지된다.
- 존재하지 않거나 삭제된 글(0·음수 포함)은 404 `POST_NOT_FOUND`, 숫자가 아닌 ID는 400.

### 5.3 P-4 작성 `POST /api/v1/posts` (인증)

- 201, `Location: /api/v1/posts/{postId}`(상대 경로), 본문은 같은 트랜잭션에서 읽은 P-2 응답이므로 이어지는 GET과 같다(작성자 기준). 단 W19(§7.2) 이후 이어지는 상세 GET은 일별 조회 1행을 남기므로 `viewCount`만 0 → 1로 다르다.
- 필드: `category`·`title`·`content` 필수, `itemId`·`imageIds` 선택(null은 생략과 같다).
- 정규화(저장 표현): CR·CRLF → LF를 먼저 하고 검증한다. 앞뒤 공백은 자르지 않고 그대로 저장한다. 제목 1~100, 본문 1~5000 **코드포인트**. 공백(유니코드 공백·구분자)만 있는 값, NUL, 짝 없는 서로게이트는 400. 카테고리는 대문자 정확 일치.
- `itemId`는 양의 JSON 정수이며 카탈로그에 없으면 404 `ITEM_NOT_FOUND`(PATCH에서 기존 값과 같아도 명시하면 다시 검증, 생략하면 오래된 저장 값 유지). `imageIds`는 최대 5개·양의 정수·중복 없음(위반 400).
- `imageIds`는 요청자 본인의 만료 전 임시 업로드(P-3)여야 하며 요청 순서대로 같은 id로 첨부된다. 다른 회원의 것·만료·취소·없는 ID·다른 글의 첨부는 404 `IMAGE_NOT_FOUND`이고 글도 만들어지지 않는다(`post-image.md`).

- `Idempotency-Key` 헤더(선택)는 §5.9를 따른다.

### 5.4 P-5 수정 `PATCH /api/v1/posts/{postId}` (작성자만, 관리자도 불가)

| 필드 | 생략 | `null` | 값 |
| --- | --- | --- | --- |
| `category`·`title`·`content` | 유지 | 400 | 정규화·검증 후 교체 |
| `itemId` | 유지 | 품목 해제 | 카탈로그 확인 후 교체 |
| `imageIds` | 유지 | 400 | `[]`이면 전체 해제, 아니면 요청 순서로 재배치 |

- 변경이 하나라도 있으면(정규화한 값 기준, 이미지 순서·구성 포함) `edited_at`과 `updated_at`을 같은 시각으로 채운다(`created_at`보다 앞서지 않게 보정). 변경이 없으면 행을 쓰지 않고 `{}`도 200이다.
- 이미지: 요청 ID는 **이 글의 현재 `post_image` 행** 또는 **요청자 본인의 만료 전 임시 업로드**(새 첨부, W18)여야 한다. 다른 글의 이미지·다른 회원·만료·없는 ID는 404 `IMAGE_NOT_FOUND`이고 같은 요청의 다른 변경도 롤백된다(다른 글의 이미지는 옮겨지지 않는다). `(post_id, position)` UNIQUE는 지연 검사가 안 되므로 위치가 바뀌는 행을 먼저 삭제하고 **같은 `id`·`object_key`·`created_at`으로** 새 위치에 다시 넣는다(한 트랜잭션, 이미지 id 안정). 요청에 없는 행은 삭제(첨부 해제)되며, 비공개(`PRIVATE`) 행의 객체는 같은 트랜잭션에서 삭제 대기열에 들어간다(`post-image.md`).
- 오류 순서: 본문 검증 400 → 글 없음 404 → 작성자 아님 403 `AUTH_FORBIDDEN` → 품목·이미지 404.

### 5.5 P-6 삭제 `DELETE /api/v1/posts/{postId}` (작성자 또는 ADMIN)

204. `deleted_at`·`updated_at`만 채우는 soft delete이며 글·이미지·댓글·좋아요·조회 행은 그대로 둔다. 삭제됐거나 없는 글은 404 `POST_NOT_FOUND`. 다른 일반 회원은 403.

### 5.6 동시성·권한 일관성

모든 쓰기는 한 트랜잭션에서 (1) `member` 행을 `FOR SHARE`로 읽어 `ACTIVE`와 최신 `role`을 확인하고(아니면 401 `AUTH_UNAUTHORIZED`) (2) PATCH·DELETE는 `post` 행을 `FOR UPDATE`(삭제 안 된 행만)로 잠근 뒤 (3) 쓴다. 잠금 순서는 회원 → 게시글 → 이미지로 고정이다. 탈퇴(`member` UPDATE)는 진행 중인 쓰기가 끝날 때까지 기다리고, 이미 탈퇴했다면 쓰기가 거부된다. JWT에 담긴 역할·상태를 권한 판단에 쓰지 않는다. 동시 PATCH·DELETE는 `post` 행 잠금으로 직렬화된다(결과는 삭제 상태, 수정은 성공 또는 404).

### 5.7 품목 카탈로그 fixture (W26/W33 확정 전)

- 인터페이스 `ItemCatalog`(`find`, `findAll`)와 설정 기반 어댑터 `ConfigItemCatalog`만 있다. 코드와 운영 설정에는 품목이 없다(기본 빈 목록). 카탈로그에 없는 `itemId`는 쓰기에서 404, 읽기에서 `item: null`(저장된 `item_id`는 유지)로 내린다.
- 설정: `app.community.items[n].id`(양수·중복 불가)·`.name`(비어 있으면 기동 거부). 테스트는 `@SpringBootTest(properties=…)`로 101 토마토·102 고추를 주입한다.
- `app.community.item-source`(`config` 기본 | `price-catalog`)로 구현을 고른다. `price-catalog`는 `price_item`을 읽는 `PriceItemCatalog`이며 가격 조회 API가 켜져 있어야 한다. `prod`에서도 켤 수 있으나(SCRUM-82) 기존 `post.item_id`가 있는 DB는 ID 대조가 먼저다. 품목 집합은 잠정이다(`../price/price-read-api.md` 7장). 최종 W26 카탈로그는 미정이다. 카테고리와 품목의 조합 규칙은 여전히 강제하지 않는다.

### 5.8 W18·W19 경계

| 후속 작업 | W16 적용 범위 | 후속 구현 범위 |
| --- | --- | --- |
| W18 (이미지 업로드, D11, 비공개 버킷 전달은 `../deployment/SCRUM-32-private-bucket-delivery.md`) | 최종 `post_image` 행을 읽어 `imageId`·공개 URL(`app.community.image-base-url`/`COMMUNITY_IMAGE_BASE_URL` + 인코딩한 `object_key`)로 내린다. 접두어는 호스트가 있는 공개 http(s) URL이어야 하며 userinfo·query·fragment는 기동 시 거부한다. 접두어가 비어 있거나 객체 키에 `.`·`..` 경로 조각(브라우저가 정규화)이 있으면 `url`·`thumbnailUrl`은 null이고 저장소 위치를 추측하지 않는다. 이 규칙은 `LEGACY_PUBLIC` 행에 그대로 유지된다 | **구현됨(SCRUM-32)**: 임시 업로드(P-3)·취소(P-9)·P-4/P-5 새 첨부·비공개 버킷·읽기 경로·만료·삭제 대기열. `PRIVATE` 행 URL은 API 경로다. 계약은 `post-image.md` |
| W19 (조회수, D10) | `viewCount`를 읽기만 한다(당시에는 `post_daily_view` 행 수, 현재는 `post.view_count`) | `post_daily_view` 쓰기, 비회원 쿠키 발급·해시, 집계 대상 정책, 상세 조회 시 기록 (기준선은 §7.2에서 구현, 정책은 미결) |

### 5.9 중복 저장 방지 `Idempotency-Key` (SCRUM-176, P-4 작성·R-2 댓글 작성)

응답만 끊겨 같은 저장 요청을 다시 보내도 글·댓글이 한 번만 생기게 한다.

| 항목 | 규칙 |
| --- | --- |
| 대상 | `POST /api/v1/posts`, `POST /api/v1/posts/{postId}/comments`. 헤더는 선택이며 없으면 이전과 같다(보낼 때마다 새로 만든다). 수정(PATCH)·다른 쓰기 API는 대상이 아니다 |
| 형식 | 1~64자, `[A-Za-z0-9_-]`만. 어긋나면 400 `INVALID_INPUT`(`errors[].field`는 `Idempotency-Key`). 본문 검증 400이 먼저다 |
| 범위 | 회원별이며 글과 댓글은 서로 다른 키 공간이다. 대소문자를 구분한다. 만료되지 않는다 |
| 다시 보낸 요청 | 새로 만들지 않고 처음 만든 리소스로 201, `Location`, **현재 상태**의 본문을 돌려준다. 요청 본문은 비교하지 않는다(처음 저장한 것이 남는다). 이미지 연결·언급·알림도 다시 만들지 않는다 |
| 삭제 뒤 | 처음 만든 글이 삭제됐으면 404 `POST_NOT_FOUND`, 댓글이 삭제됐으면 404 `COMMENT_NOT_FOUND`. 댓글 요청은 게시글 확인이 먼저라 게시글이 삭제됐으면 404 `POST_NOT_FOUND`. 삭제된 리소스의 키를 다시 써서 새로 만들 수는 없다 |
| 다른 게시글 | 댓글 키가 다른 게시글의 댓글에 이미 쓰였으면 400 `INVALID_INPUT`(`Idempotency-Key`) |
| 검사 순서 | 키 조회는 본문 검증·작성자 확인(댓글은 게시글 확인까지) 뒤, 품목·이미지·언급 대상 검사와 INSERT 전이다 |
| 동시 요청 | 유일 키로 한쪽만 INSERT에 성공한다. 진 쪽은 트랜잭션을 롤백하고 새 트랜잭션에서 한 번 다시 실행해 이긴 쪽의 행을 돌려준다 |
| CORS | 허용 요청 헤더에 `Idempotency-Key`를 포함한다 |

## 6. W20 댓글·언급 API (SCRUM-34, R-4는 SCRUM-87)

범위는 R-1(목록)·R-2(작성)·R-3(삭제)·R-4(수정, SCRUM-87)와 언급 자동완성용 M-14(닉네임 접두 검색)다. W15 `comment`·`comment_mention`을 그대로 쓰며 W20 자체는 마이그레이션을 추가하지 않는다(R-2의 `Idempotency-Key`는 §5.9, SCRUM-176). 코드: `com.agrihungry.comment`, `member.controller.MemberSearchController`. 알림(COMMENT·MENTION) 생성은 W35 범위라 이 절에서는 다루지 않는다(R-4 알림은 아래 표).

| 항목 | 규칙 |
| --- | --- |
| 경로·인증 | `GET /api/v1/posts/{postId}/comments`(선택 인증, P-2와 같은 방식: 전달된 토큰이 거부되면 401·503), `POST …/comments`(회원), `PATCH …/comments/{commentId}`(작성자 본인만, ADMIN도 불가), `DELETE …/comments/{commentId}`(작성자·ADMIN), `GET /api/v1/members?nickname=&size=`(회원). 응답은 `Cache-Control: private, no-store`, `Vary: Authorization` |
| 정렬·페이지 | 1단계 댓글, `created_at ASC, id ASC`(`idx_comment_post_id_created_at_id`). `PageParams`/`PageResponse` 공통 규칙(1부터, size 기본 20·최대 100, 범위 밖은 빈 `content`) |
| 게시글 | 삭제·없는 게시글의 목록·작성·삭제는 404 `POST_NOT_FOUND`(게시글 하위 접근 404) |
| 응답 | `commentId, author{memberId,nickname,profileImageUrl,withdrawn}, content, mentions[{memberId,nickname}], deleted, isMine, canDelete, createdAt(+09:00), canEdit, edited, updatedAt(+09:00)`(뒤의 셋은 SCRUM-87에서 추가, 기존 필드는 그대로). `canEdit`은 보는 사람이 작성자 본인이고 삭제되지 않았을 때만 true(ADMIN도 false), `edited`는 `updated_at > created_at`(작성 시 두 값이 같으므로 열 추가 없이 판정), `updatedAt`은 수정된 적 없으면 `createdAt`과 같다. `isMine`은 작성자 본인, `canDelete`는 본인 또는 ADMIN(필터가 요청마다 DB에서 읽은 역할). 비회원은 둘 다 false |
| 삭제 표시 | soft delete(`deleted_at`·`updated_at`만 채움, 본문·언급 행 유지). 목록에서는 자리를 유지해 `totalElements`에 포함하고 `author:null, content:null, mentions:[], deleted:true, isMine:false, canDelete:false, canEdit:false, edited:false`로 내리고 `updatedAt`은 삭제 시각(`updated_at`)을 드러내지 않도록 `createdAt`과 같게 둔다. 게시글 `commentCount`에서는 빠진다. 이미 삭제된 댓글·다른 게시글의 댓글 ID는 404 `COMMENT_NOT_FOUND` |
| 탈퇴 표시 | 삭제되지 않은 댓글의 탈퇴 작성자는 `{memberId:null, nickname:"탈퇴한 회원", profileImageUrl:null, withdrawn:true}`. 작성 후 탈퇴한 언급 대상도 같은 규칙으로 `{memberId:null, nickname:"탈퇴한 회원"}`이다(가안, 아래 미결) |
| 본문 | D09: CR·CRLF→LF 정규화 후 1~500 코드포인트, 앞뒤 공백은 그대로 저장. 공백만·NUL·짝 없는 서로게이트는 400 |
| 언급 | `mentionMemberIds`는 생략·`null`·`[]`이면 언급 없음, 양의 JSON 정수 배열만 허용(그 외 400). 중복은 한 번만 처리하고 처음 나온 순서로 저장·응답한다. 중복을 뺀 회원은 최대 10명이며 넘으면 400 `INVALID_INPUT`(`mentionMemberIds`)이다(작성·수정 공통). 미존재·탈퇴 회원이 하나라도 있으면 404 `MEMBER_NOT_FOUND`이며 댓글·언급 모두 저장하지 않는다. 자기 언급은 명세가 막지 않아 허용한다 |
| 오류 순서 | 비로그인 401 → 본문 400 → (서비스) 탈퇴 작성자 401 → 게시글 404 → 언급 대상 404(작성) / 댓글 404 → 권한 403(삭제) / 댓글 404 → 작성자 아님 403 → 언급 대상 404(수정) |
| R-4 수정 | `PATCH /api/v1/posts/{postId}/comments/{commentId}` 본문 `{content, mentionMemberIds?}`는 R-2와 같은 파서·규칙. 200과 수정된 댓글(R-1·R-2와 같은 응답, `Cache-Control: private, no-store`). 언급은 요청으로 통째로 바꾼다(생략·`null`·`[]`은 모두 지움, 중복은 한 번·요청 순서 유지, 미존재·탈퇴 회원이 하나라도 있으면 404 `MEMBER_NOT_FOUND`이고 아무것도 바꾸지 않음). 본문(LF 정규화 뒤)과 언급 목록(순서 포함)이 모두 이전과 같으면 `updated_at`을 바꾸지 않아 `edited`가 생기지 않는다(P-5와 같은 규칙). 바뀌면 `updated_at`을 `now`로 두되, `now`가 이전 `updated_at`(없으면 `created_at`)보다 늦지 않으면(시계가 뒤처졌거나 같은 마이크로초) 그 값 + 1µs로 둬 항상 이전 값·`created_at`보다 크게 한다. 저장된 언급은 요청 순서(`comment_mention.id` 순)로 읽으며, 이전 목록과 앞쪽이 같은 만큼은 행을 그대로 두고 나머지 이전 행만 유일 키 `(comment_id, mentioned_member_id)`로 한 행씩 지운 뒤 요청의 나머지를 이어 넣는다. 이전에 언급한 회원이 탈퇴했으면 응답에 `memberId:null`로만 나와 클라이언트가 다시 보낼 수 없고(보내면 404 `MEMBER_NOT_FOUND`), 그 항목을 뺀 목록을 보내면 본문이 같아도 언급 목록이 달라져 변경으로 처리된다(`edited:true`, 탈퇴 회원의 언급 행은 지워진다) |
| R-4 알림 | 같은 트랜잭션(`NotificationWriter.commentEdited`)에서 이번에 새로 추가된 언급 회원에게만 MENTION. 수정자 자신·글 작성자·이 댓글로 이미 알림(COMMENT·MENTION)을 받은 회원은 제외한다. `uk_notification_source_recipient (source_type, source_id, recipient_id)` 때문에 같은 댓글·수신자 알림은 한 건뿐이라, 언급을 뺐다가 다시 넣어도 새 알림을 만들지 않는다(기존 알림 유지, 수정은 성공). 빠진 언급의 기존 알림은 지우지 않는다 |
| 동시성 | 쓰기는 한 트랜잭션에서 작성 회원 `FOR SHARE`(ACTIVE·최신 role 확인, 아니면 401) → 게시글 `FOR SHARE`(삭제 안 된 행) → (수정·삭제) 댓글 `FOR UPDATE` → (작성·수정) 언급 회원 `FOR SHARE`(ID 오름차순) 순으로 잠근다. 진행 중인 게시글 삭제·언급 대상 탈퇴·작성자 탈퇴가 커밋될 때까지 기다린 뒤 판단하므로 삭제된 글의 댓글, 탈퇴 회원 언급이 저장되지 않는다. 같은 댓글 동시 삭제는 하나만 성공한다. 수정은 댓글 행을 잠근 뒤 언급을 읽으므로 같은 댓글의 동시 수정은 직렬화되고(나중 쪽이 앞선 쪽의 커밋을 읽고 이어서 반영), 수정과 삭제가 겹치면 삭제가 먼저 커밋된 경우 수정은 404 `COMMENT_NOT_FOUND`다. 언급이 없는 댓글에 조건만 있는 `DELETE ... WHERE comment_id = ?`를 보내면 REPEATABLE READ에서 `uk_comment_mention_comment_member`에 갭 잠금이 걸려 서로 다른 두 댓글의 동시 수정이 교착할 수 있으므로 수정은 그런 DELETE를 쓰지 않고 존재하는 행만 유일 키로 지운다 |
| M-14 | 활성 회원(`active_nickname`)만, 닉네임 접두(대소문자 무시, `%`·`_` 문자 그대로), `active_nickname ASC, id ASC`, size 기본·최대 10(0·11은 400). nickname은 앞뒤 공백 제거 후 1~12자(누락·공백·13자 이상 400). 입력 중 자모 등 닉네임 규칙 밖의 값은 빈 목록. 응답 `{content:[{memberId,nickname,profileImageUrl}]}`. 본인 제외 등 멘션 대상 범위는 팀 확인 전이라 좁히지 않았다 |

미결(팀 확인): 언급 자동완성 범위(본인·팔로우 관계 등), 작성 후 탈퇴한 언급 대상의 표시 방식(현재 탈퇴 표기 유지), 자기 언급 허용 여부, 삭제 댓글 표시 가안(D12).

## 7. W19 좋아요·일별 조회 기준선 (SCRUM-63)

SCRUM-33(W19) 중 SCRUM-63 범위다. W15 `post_like`·`post_daily_view`를 그대로 쓰며 SCRUM-63은 마이그레이션을 추가하지 않았다(누적 조회수 컬럼은 SCRUM-175에서 추가). 인증은 W08 `@PreAuthorize("isAuthenticated()")`를 재사용한다. 코드: `post.controller.PostLikeController`, `post.service.PostLikeService`, `post.mapper.PostLikeMapper`, `post.view.*`. 중복 동작·KST 날짜 경계·동시성의 독립 교차 검증(SCRUM-64)은 담당자 몫이며 이 절과 이 브랜치의 테스트는 그 검증 완료를 뜻하지 않는다.

### 7.1 P-7 좋아요 `POST /api/v1/posts/{postId}/likes` · P-8 취소 `DELETE /api/v1/posts/{postId}/likes` (인증)

| 항목 | 규칙 |
| --- | --- |
| P-7 성공 | 201, `Location: /api/v1/posts/{postId}/likes`(35 API 명세 v2 P-7, 회원 ID 없음), 본문 `{postId, isLiked: true, likeCount}`, `Cache-Control: private, no-store` |
| P-8 성공 | 204, 본문 없음. 해당 `post_like` 행을 지운다 |
| 오류 | 비로그인·거부된 토큰 401 → 탈퇴(비활성) 요청 회원 401 `AUTH_UNAUTHORIZED` → 없거나 삭제된 글(0·음수 포함) 404 `POST_NOT_FOUND` → 중복 409 `ALREADY_LIKED` / 좋아요 없음 404 `LIKE_NOT_FOUND`. 숫자가 아닌 ID 400 |
| 개수 | `likeCount`는 같은 트랜잭션에서 INSERT 직후 센 `post_like` 행 수. P-1 요약·`likeCount,desc` 정렬·P-2 상세·M-8/M-9와 같은 정의(비정규화 없음) |
| 동시성 | 한 트랜잭션에서 회원 `FOR SHARE`(ACTIVE 확인) → 게시글 `FOR SHARE`(삭제 안 된 행) → 쓰기. 게시글 삭제(`FOR UPDATE`)와 직렬화되어 삭제가 커밋된 글에 좋아요가 새로 생기지 않는다. 같은 회원의 동시 좋아요는 `uk_post_like_post_member`로 하나만 성공하고 나머지는 409 |
| 삭제 글 | 삭제된 글의 기존 좋아요 행은 지우지 않는다(P-6 보존 규칙). 삭제 글은 목록·상세에서 숨겨지므로 개수도 노출되지 않는다 |
| 가안 | 자기 글 좋아요는 명세가 막지 않아 허용한다. 좋아요 알림은 알림 종류(§6)에 없어 만들지 않는다 |

### 7.2 P-2 상세 조회 시 일별 조회 기록

| 항목 | 규칙 |
| --- | --- |
| 시점 | P-2가 인증 판정을 통과한 뒤 기록하고 상세를 읽는다. 응답 `viewCount`에 이번 조회가 포함된다. 목록(P-1)·댓글 목록 등 다른 GET은 기록하지 않는다 |
| 회원 | 같은 게시글·같은 KST 날짜(앱 `Clock`으로 계산)에 한 행(`uk_post_daily_view_member`). 날짜가 바뀌면 새 행 |
| 비회원 | 쿠키 `guest_view_id`(서버가 만든 UUID v4, `HttpOnly; SameSite=Lax; Path=/api/v1/posts; Max-Age=86400`, Secure는 `app.auth.cookie.secure`). 소문자로 정규화한 값의 SHA-256 32바이트만 `guest_hash`에 저장하고 원본 쿠키·IP는 저장하지 않는다. 같은 해시·같은 KST 날짜에 한 행(`uk_post_daily_view_guest`). 형식이 틀린 값은 무시하고 새로 발급하며, 쿠키는 상세가 200일 때만 내려간다 |
| 회원+쿠키 | 로그인 요청은 비회원 쿠키를 읽지도 발급하지도 않고 회원 행만 남긴다 |
| 미기록 | 없거나 삭제된 글(404), 거부된 토큰(401·503) |
| 쓰기 방식 | 한 트랜잭션에서 게시글 `FOR UPDATE`(삭제 안 된 행) → `INSERT`(중복 키면 아무것도 바꾸지 않음) → `post.view_count` 1 증가. 게시글을 먼저 배타 잠금해 같은 글의 동시 조회를 직렬화한다(FK 공유 잠금을 올리다 교착하지 않게). `post.updated_at`은 바꾸지 않는다. 같은 키 동시 기록은 한 행·1 증가이며, 잠금 충돌(교착·대기 초과)로 실패하면 조회 기록만 건너뛰고 상세는 200이다 |
| 배포 순서 | 마이그레이션 뒤에 이 컬럼을 올리지 않는 이전 앱이 조회를 기록하면(교체 중 병행 실행, 앱 롤백) 그만큼 조회수가 모자란다. 기록을 지운 적이 없을 때만 마이그레이션의 `UPDATE`를 다시 실행해 맞춘다 |

### 7.3 미결 (정하지 않음)

| 항목 | 현재 동작(정책 아님) |
| --- | --- |
| D10 작성자 본인 조회 | 다른 조회와 똑같이 센다 |
| 비회원으로 본 뒤 같은 날 로그인 | 비회원 행과 회원 행이 각각 남을 수 있다(병합·중복 제거 없음) |
| 쿠키 자정 만료 | 쿠키는 발급 후 24시간. 하루 판정은 DB의 KST `view_date`가 하므로 쿠키 수명과 무관하지만, 하루 중간에 쿠키가 만료되면(전날 발급분) 같은 날 새 식별자로 한 번 더 셀 수 있다 |
| 조회 기록 보관·파기 | 조회 기록을 지워도 조회수가 줄지 않는다, 보관 기간은 미결(D10·D25). 지우는 작업은 없고 `idx_post_daily_view_view_date`만 있다. 오늘(KST) 행을 지우면 같은 조회자가 다시 세어지므로 지난 날짜만 대상이 될 수 있다. 탈퇴 회원 행의 회원 연결 해제는 SCRUM-143에서 구현했다([member-withdrawal-purge.md](member-withdrawal-purge.md)) |
| 해시 페퍼(HMAC) | 쓰지 않는다. 값이 122비트 무작위라 해시에서 원본을 추측할 수 없다고 보았다. 팀이 키를 요구하면 해시 함수만 바꾸면 된다(기존 행과는 호환되지 않음) |
| 봇·크롤러 제외 | 하지 않는다 |
