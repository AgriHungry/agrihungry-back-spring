# 커뮤니티 스키마 초안 (W15, SCRUM-29)

> **초안**: W01이 아직 열려 있어 확정본이 아니다. 스키마·ERD·스키마 회귀 테스트만 다루며 컨트롤러·서비스·JPA·임시 저장·R2는 범위 밖이다.

- 근거: 35 API 명세 v2 P-1~P-9, R-1~R-3, W15 완료 기준, 41-6 DB 규칙
- 스키마: `src/main/resources/db/migration/V202612010910__create_community.sql`
- 검증: `src/test/java/com/agrihungry/community/domain/CommunitySchemaTest.java` (Testcontainers MySQL 8.4 + Flyway, W06 `MemberSchemaTest` 형식)

## 1. ERD

```mermaid
erDiagram
    member ||--o{ post : "writes"
    member ||--o{ comment : "writes"
    member ||--o{ comment_mention : "mentioned"
    member ||--o{ post_like : "likes"
    member |o--o{ post_daily_view : "views"
    post ||--o{ post_image : "has final"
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
    }
    post_image {
        BIGINT id PK
        BIGINT post_id FK
        VARCHAR(512) object_key "UK, utf8mb4_bin"
        TINYINT position "1..5, UK(post_id, position)"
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
| 개수 | 좋아요·댓글·조회수는 비정규화 컬럼 없이 관계 행을 `COUNT`한다. 댓글 수는 `idx_comment_post_id_deleted_at`, 좋아요 수는 `uk_post_like_post_member`, 조회수는 `uk_post_daily_view_member`·`uk_post_daily_view_guest`가 커버한다 |
| 목록 인덱스 | 정렬은 `created_at DESC, id DESC`(`Cursor`와 동일). 전체 `(created_at, id)`, 카테고리 `(category, created_at, id)`, 품목 `(item_id, created_at, id)`, 작성자 `(member_id, created_at, id)`. 키워드 부분 문자열 검색용 인덱스는 만들지 않는다(일반 B-tree로 `LIKE '%q%'`를 돕지 못하며 검색 방식은 별도 결정) |
| 이미지 | `post_image`는 **최종 첨부만** 저장한다. `id`는 안정 식별자라 임시 핸들이 최종 첨부가 될 때 같은 값으로 쓸 수 있다. `position` 1~5 CHECK, `(post_id, position)` 유일, `object_key`는 대소문자 구분 유일. 임시 메타데이터·최대 바이트·세션·MIME·정리는 W18(D11) 결정이며 여기서 정하지 않는다 |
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
| 조회 기록 보관 | 일별 행의 보관 기간·파기 방식이 미정이다. 파기 작업을 위해 `idx_post_daily_view_view_date`만 둔다 | D10, D25 |
| 회원 데이터 보관 (D25) | 탈퇴 회원의 게시글·댓글·좋아요·조회 기록을 언제 어떻게 익명화·파기할지 미정이다. 그 전까지 물리 삭제는 FK로 막혀 있으며, 파기 정책이 정해지면 자식부터 명시적으로 지우거나 익명화 컬럼을 추가하는 마이그레이션이 필요하다 | D25 |
| API 노출 (W16~) | 삭제된 게시글의 404 처리(목록·상세 제외), 삭제된 댓글의 null 작성자·내용, P-5 수정 시 `edited_at` 갱신, LF 정규화, 멘션 ID 검증은 API·서비스 계층이 처리한다 | W16 이후 |

## 4. 검증 메모

- `CommunitySchemaTest`는 FK, 카테고리, 코드포인트 길이, 수정/삭제 상태, 이미지 위치 1~5·중복, 좋아요·멘션 유일성, 회원 XOR 비회원, 두 UNIQUE의 독립성, KST 날짜 변경, 물리 삭제 거부, Flyway 이력(`202612010910` 성공)을 실제 MySQL로 확인한다.
- 이 테스트는 다른 스키마 테스트의 `DELETE FROM member`를 막지 않도록 시작·종료 시 자신의 행을 지운다.
