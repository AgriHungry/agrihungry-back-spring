# 통합 ERD (SCRUM-85)

BE `dev`의 Flyway 마이그레이션 전체를 합친 MySQL 스키마 ERD다. Figma·API v2·FE 대조 결과는 [SCRUM-85 대조 기록](../verification/SCRUM-85-erd-crosscheck.md)에 있다.

| 항목 | 값 |
| --- | --- |
| 기준 commit | `dev` [`5207747c1b821cfe234a1f8342fd6889304d7639`](https://github.com/AgriHungry/agrihungry-back-spring/tree/5207747c1b821cfe234a1f8342fd6889304d7639) (2026-12-03 `git ls-remote`로 원격 `dev`와 같음을 확인, 그 커밋의 [push CI](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47067834765) 성공) |
| 원본의 우선순위 | 스키마의 원본은 [`src/main/resources/db/migration`](../../src/main/resources/db/migration)이다. 이 문서는 거기서 만든 통합 ERD이며, 어긋나면 마이그레이션이 맞다 |
| 확인 방법 | 마이그레이션 10개를 버전 순서로 새 MySQL 8.4.13 컨테이너에 적용하고 `information_schema`를 읽었다(§9). 컬럼 상세(§5)와 인덱스·FK 표(§6.1·§6.2)는 그 결과에서 만들었다 |
| 규모 | 애플리케이션 테이블 **19**개, 컬럼 159개, FK **27**개, PK 밖 UNIQUE 21개, 비유일 인덱스 28개, CHECK 33개, 생성 컬럼 4개. 트리거·뷰·저장 루틴 0개 |

설계 이유와 서비스 규칙은 도메인 문서에 있다: [회원·인증](member-auth.md) · [커뮤니티](community.md) · [게시글 이미지](post-image.md) · [팔로우](follow.md) · [프로필 통계](profile.md) · [알림](notification.md) · [가격](price.md).

## 1. 범위

| 구분 | 내용 |
| --- | --- |
| 포함 | 위 commit의 Flyway가 만드는 애플리케이션 테이블 19개와 그 제약 |
| Flyway 메타 테이블 | `flyway_schema_history`는 Flyway가 자동으로 만드는 이력 테이블이라 ERD에서 뺐다. §9는 SQL을 직접 적용하므로 그 테이블이 생기지 않는다 |
| DB 테이블 아님 | Redis 키, 객체 저장소(R2·로컬 디렉터리) 객체, 설정 기반 품목 목록(`app.community.items`), FE mock(§8) |
| 미병합 | 열린 PR은 [#16](https://github.com/AgriHungry/agrihungry-back-spring/pull/16)(가격 조회 API, Draft, head `d99c713`) 하나이며 마이그레이션을 추가하지 않는다. 원격 브랜치 중 `dev`에 없는 마이그레이션을 추가하는 것은 없었다(2026-12-03) |
| 데이터 | 마이그레이션은 행을 넣지 않는다(`V202612021000`의 기존 행 백필 UPDATE만 있음). `db/seed`에는 `.gitkeep`만 있다 |

## 2. Migration 출처

| 버전 | 파일 | 변화 |
| --- | --- | --- |
| 202611301000 | [create_member](../../src/main/resources/db/migration/V202611301000__create_member.sql) | `member` 생성 |
| 202611301010 | [create_social_account](../../src/main/resources/db/migration/V202611301010__create_social_account.sql) | `social_account` 생성 |
| 202612010900 | [create_member_signup_consent](../../src/main/resources/db/migration/V202612010900__create_member_signup_consent.sql) | `member_signup_consent` 생성 |
| 202612010910 | [create_community](../../src/main/resources/db/migration/V202612010910__create_community.sql) | `post`, `post_image`, `comment`, `comment_mention`, `post_like`, `post_daily_view` 생성 |
| 202612010935 | [create_follow](../../src/main/resources/db/migration/V202612010935__create_follow.sql) | `follow` 생성 |
| 202612011500 | [create_notification](../../src/main/resources/db/migration/V202612011500__create_notification.sql) | `notification` 생성 |
| 202612011700 | [create_price](../../src/main/resources/db/migration/V202612011700__create_price.sql) | `price_region`, `price_item`, `price_source_market`, `price_daily_actual`, `price_daily_actual_market`, `price_prediction_batch`, `price_prediction_result` 생성 |
| 202612011800 | [add_member_profile_image_key](../../src/main/resources/db/migration/V202612011800__add_member_profile_image_key.sql) | `member.profile_image_key` 추가 |
| 202612021000 | [post_image_lifecycle](../../src/main/resources/db/migration/V202612021000__post_image_lifecycle.sql) | `post_image`에 `member_id`·`storage`·`content_type`·`byte_size`·`expires_at` 추가, `post_id`·`position` NULL 허용, FK·CHECK·인덱스 추가. `post_image_cleanup` 생성 |
| 202612031000 | [add_signup_consent_document_version](../../src/main/resources/db/migration/V202612031000__add_signup_consent_document_version.sql) | `member_signup_consent.document_version` 추가 |

기준 commit 뒤에 추가된 마이그레이션(아래 표·그림·개수에는 아직 넣지 않았다. §9로 다시 확인하지 않았다):

| 버전 | 파일 | 변화 |
| --- | --- | --- |
| 202612041000 | [create_profile_image_cleanup](../../src/main/resources/db/migration/V202612041000__create_profile_image_cleanup.sql) | `profile_image_cleanup` 생성(FK 없음, `object_key` UNIQUE). 규칙: [profile.md](profile.md) §6 |
| 202612041500 | [add_notification_created_at_index](../../src/main/resources/db/migration/V202612041500__add_notification_created_at_index.sql) | `notification`에 `idx_notification_created_at_id` (created_at, id) 추가(보관 기간 정리 후보 조회, 데이터 변경 없음). 규칙: [notification.md](notification.md) §9 |
| 202612041600 | [create_auth_session_cleanup](../../src/main/resources/db/migration/V202612041600__create_auth_session_cleanup.sql) | `auth_session_cleanup` 생성(FK 없음, `member_id` UNIQUE). 규칙: [member-auth.md](member-auth.md) ‘탈퇴 뒤 Redis 세션 정리’ |
| 202612051000 | [seed_service_price_catalog](../../src/main/resources/db/migration/V202612051000__seed_service_price_catalog.sql) | 스키마 변경 없음. `price_region` 5행·`price_item` 2행 삽입(§1 ‘데이터’는 기준 commit 기준). 규칙: [price.md](price.md) §3.3 |

## 3. 테이블 목록

‘BE 사용’은 기준 commit의 `src/main/java`에서 확인한 접근이다.

| # | 영역 | 테이블 | 생성(변경) | BE 사용 |
| --- | --- | --- | --- | --- |
| 1 | 회원 | `member` | 202611301000 (202612011800) | 읽기·쓰기. 탈퇴(M-6) 쓰기는 없음 |
| 2 | 인증 | `social_account` | 202611301010 | 읽기만(M-1 `socialProviders`). 행을 만드는 OAuth 흐름 없음 |
| 3 | 회원 | `member_signup_consent` | 202612010900 (202612031000) | 가입(A-3) 쓰기 |
| 4 | 커뮤니티 | `post` | 202612010910 | 읽기·쓰기 |
| 5 | 커뮤니티 | `post_image` | 202612010910 (202612021000) | 읽기·쓰기 |
| 6 | 커뮤니티 | `post_image_cleanup` | 202612021000 | 읽기·쓰기(삭제 작업자) |
| 7 | 커뮤니티 | `comment` | 202612010910 | 읽기·쓰기 |
| 8 | 커뮤니티 | `comment_mention` | 202612010910 | 읽기·쓰기 |
| 9 | 커뮤니티 | `post_like` | 202612010910 | 읽기·쓰기 |
| 10 | 커뮤니티 | `post_daily_view` | 202612010910 | 읽기·쓰기 |
| 11 | 팔로우 | `follow` | 202612010935 | 읽기·쓰기 |
| 12 | 알림 | `notification` | 202612011500 | 읽기·쓰기 |
| 13 | 가격 | `price_region` | 202612011700 | Java 코드에 참조 없음 |
| 14 | 가격 | `price_item` | 202612011700 | 〃 |
| 15 | 가격 | `price_source_market` | 202612011700 | 〃 |
| 16 | 가격 | `price_daily_actual` | 202612011700 | 〃 |
| 17 | 가격 | `price_daily_actual_market` | 202612011700 | 〃 |
| 18 | 가격 | `price_prediction_batch` | 202612011700 | 〃 |
| 19 | 가격 | `price_prediction_result` | 202612011700 | 〃 |

‘생성(변경)’은 §2의 마이그레이션 버전이다. 가격 테이블의 쓰기 주체는 ML 배치로 설계되어 있다([price.md](price.md) §7).

## 4. 통합 관계도

- **실선(`--`)** = DB에 있는 FK 제약. 라벨이 제약 이름이며 27개 전부다. 모든 FK는 `ON DELETE`/`ON UPDATE` 절이 없어 참조 중인 부모의 삭제·키 변경을 거부한다.
- **점선(`..`)** = FK 없는 논리적 연관. 라벨이 `논리:`로 시작한다. DB가 참조 무결성을 보장하지 않는다(§7).

```mermaid
erDiagram
    member ||--o{ social_account : "fk_social_account_member"
    member ||--o| member_signup_consent : "fk_member_signup_consent_member"

    member ||--o{ post : "fk_post_member"
    member |o--o{ post_image : "fk_post_image_member"
    post |o--o{ post_image : "fk_post_image_post"
    post ||--o{ comment : "fk_comment_post"
    member ||--o{ comment : "fk_comment_member"
    comment ||--o{ comment_mention : "fk_comment_mention_comment"
    member ||--o{ comment_mention : "fk_comment_mention_member"
    post ||--o{ post_like : "fk_post_like_post"
    member ||--o{ post_like : "fk_post_like_member"
    post ||--o{ post_daily_view : "fk_post_daily_view_post"
    member |o--o{ post_daily_view : "fk_post_daily_view_member"

    member ||--o{ follow : "fk_follow_follower_member"
    member ||--o{ follow : "fk_follow_followee_member"

    member ||--o{ notification : "fk_notification_recipient_member"
    member ||--o{ notification : "fk_notification_actor_member"
    post |o--o{ notification : "fk_notification_post"
    comment |o--o{ notification : "fk_notification_comment"

    follow |o..o{ notification : "논리: FOLLOW source_id"
    post_image |o..o| post_image_cleanup : "논리: object_key"

    price_region ||--o{ price_source_market : "fk_price_source_market_region"
    price_region ||--o{ price_daily_actual : "fk_price_daily_actual_region"
    price_item ||--o{ price_daily_actual : "fk_price_daily_actual_item"
    price_daily_actual ||--o{ price_daily_actual_market : "fk_price_daily_actual_market_actual"
    price_source_market ||--o{ price_daily_actual_market : "fk_price_daily_actual_market_market"
    price_prediction_batch ||--o{ price_prediction_result : "fk_price_prediction_result_batch"
    price_item ||--o{ price_prediction_result : "fk_price_prediction_result_item"
    price_region ||--o{ price_prediction_result : "fk_price_prediction_result_region"
```

## 5. 컬럼 상세

`PK`·`FK`는 실제 제약, `UK`는 그 컬럼 하나로 된 UNIQUE다. 여러 컬럼 UNIQUE는 §6.2에 있다. 설명에 `NULL`이 없으면 `NOT NULL`이다. Mermaid 문법 때문에 `DECIMAL(14,4)`는 `DECIMAL` + 설명 `(14,4)`, `SMALLINT UNSIGNED`는 `SMALLINT_UNSIGNED`로 적었다.

### 5.1 회원·인증

```mermaid
erDiagram
    member {
        BIGINT id PK
        VARCHAR(255) email "소문자 정규화"
        DATETIME(6) email_verified_at "NULL"
        VARCHAR(255) password_hash "NULL · 소셜 전용 계정은 NULL"
        VARCHAR(12) nickname
        VARCHAR(255) bio "NULL"
        VARCHAR(512) profile_image_url "NULL · 공개 URL"
        VARCHAR(512) profile_image_key "NULL · 저장소 객체 키, utf8mb4_bin"
        VARCHAR(20) role "USER, ADMIN"
        VARCHAR(20) status "ACTIVE, WITHDRAWN"
        INT auth_version "DEFAULT 0, 세션 무효화"
        DATETIME(6) withdrawn_at "NULL"
        VARCHAR(255) active_email UK "NULL · 생성 컬럼"
        VARCHAR(12) active_nickname UK "NULL · 생성 컬럼"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    social_account {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(20) provider "GOOGLE, NAVER"
        VARCHAR(255) subject "utf8mb4_bin"
        VARCHAR(255) provider_email "NULL"
        DATETIME(6) unlinked_at "NULL"
        VARCHAR(255) active_subject "NULL · 생성 컬럼"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    member_signup_consent {
        BIGINT member_id PK,FK
        TINYINT terms_accepted "필수 = 1"
        TINYINT privacy_accepted "필수 = 1"
        TINYINT marketing_accepted "0 또는 1"
        VARCHAR(32) document_version "NULL · ascii_bin"
        DATETIME(6) accepted_at
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

### 5.2 커뮤니티

```mermaid
erDiagram
    post {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(20) category "FREE, PEST, CROP"
        BIGINT item_id "NULL · FK 없음(논리 참조)"
        VARCHAR(100) title
        VARCHAR(5000) content
        DATETIME(6) edited_at "NULL"
        DATETIME(6) deleted_at "NULL · soft delete"
        DATETIME(6) created_at
        DATETIME(6) updated_at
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
        DATETIME(6) deleted_at "NULL · soft delete"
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
        DATE view_date "KST 날짜"
        BIGINT member_id FK "NULL · guest_hash와 택일"
        VARBINARY(32) guest_hash "NULL · member_id와 택일, 32바이트"
        DATETIME(6) created_at
    }
```

### 5.3 팔로우·알림

```mermaid
erDiagram
    follow {
        BIGINT id PK
        BIGINT follower_id FK "팔로우하는 회원"
        BIGINT following_id FK "대상 회원"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    notification {
        BIGINT id PK
        BIGINT recipient_id FK
        BIGINT actor_id FK
        VARCHAR(20) type "FOLLOW, FOLLOWING_POST, COMMENT, MENTION"
        VARCHAR(20) source_type "FOLLOW, POST, COMMENT"
        BIGINT source_id "원천 행 ID, FK 없음"
        BIGINT post_id FK "NULL"
        BIGINT comment_id FK "NULL"
        DATETIME(6) read_at "NULL · 미읽음"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

### 5.4 가격

```mermaid
erDiagram
    price_region {
        BIGINT id PK
        VARCHAR(10) source_region_code UK "원천 지역코드"
        VARCHAR(50) name
        TINYINT(1) active
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    price_item {
        BIGINT id PK
        VARCHAR(10) category_code
        VARCHAR(10) product_code
        VARCHAR(10) variety_code
        VARCHAR(10) grade_code
        VARCHAR(20) unit "단위가 다르면 다른 item"
        VARCHAR(50) product_name
        VARCHAR(50) variety_name
        VARCHAR(50) grade_name
        TINYINT(1) active
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    price_source_market {
        BIGINT id PK
        BIGINT region_id FK
        VARCHAR(10) market_code "NULL · 미확인"
        VARCHAR(10) market_code_status "CONFIRMED, UNKNOWN"
        VARCHAR(100) source_market_name
        VARCHAR(100) unknown_market_name "NULL · 생성 컬럼"
        DATE first_observed_date "NULL"
        DATE last_observed_date "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    price_daily_actual {
        BIGINT id PK
        BIGINT region_id FK
        BIGINT item_id FK
        DATE price_date
        VARCHAR(20) status "TRADED, MISSING, COLLECTION_FAILED"
        DECIMAL price "NULL · (14,4) TRADED만"
        SMALLINT_UNSIGNED valid_market_count
        SMALLINT_UNSIGNED missing_market_count
        VARCHAR(40) calc_rule_version
        VARCHAR(128) collection_ref "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    price_daily_actual_market {
        BIGINT daily_actual_id PK,FK
        BIGINT source_market_id PK,FK
        BIGINT region_id FK "복합 FK용"
        DATETIME(6) created_at
    }
    price_prediction_batch {
        BIGINT id PK
        VARCHAR(64) batch_key UK
        DATE base_date
        VARCHAR(64) model_version
        VARCHAR(20) status "RUNNING, SUCCEEDED, FAILED"
        DATETIME(6) generated_at "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    price_prediction_result {
        BIGINT id PK
        BIGINT batch_id FK
        BIGINT item_id FK
        BIGINT region_id FK
        DATE target_date
        VARCHAR(20) prediction_interval "허용 값 미정"
        DECIMAL predicted_price "(14,4)"
        DECIMAL lower_bound "NULL · (14,4)"
        DECIMAL upper_bound "NULL · (14,4)"
        DATETIME(6) created_at
    }
```

## 6. 제약

### 6.1 FK (27)

| 제약 | 자식 컬럼 | 부모 컬럼 | 자식 NULL |
| --- | --- | --- | --- |
| `fk_social_account_member` | `social_account(member_id)` | `member(id)` | 불가 |
| `fk_member_signup_consent_member` | `member_signup_consent(member_id)` | `member(id)` | 불가 |
| `fk_post_member` | `post(member_id)` | `member(id)` | 불가 |
| `fk_post_image_member` | `post_image(member_id)` | `member(id)` | 허용 |
| `fk_post_image_post` | `post_image(post_id)` | `post(id)` | 허용 |
| `fk_comment_member` | `comment(member_id)` | `member(id)` | 불가 |
| `fk_comment_post` | `comment(post_id)` | `post(id)` | 불가 |
| `fk_comment_mention_comment` | `comment_mention(comment_id)` | `comment(id)` | 불가 |
| `fk_comment_mention_member` | `comment_mention(mentioned_member_id)` | `member(id)` | 불가 |
| `fk_post_like_member` | `post_like(member_id)` | `member(id)` | 불가 |
| `fk_post_like_post` | `post_like(post_id)` | `post(id)` | 불가 |
| `fk_post_daily_view_member` | `post_daily_view(member_id)` | `member(id)` | 허용 |
| `fk_post_daily_view_post` | `post_daily_view(post_id)` | `post(id)` | 불가 |
| `fk_follow_followee_member` | `follow(following_id)` | `member(id)` | 불가 |
| `fk_follow_follower_member` | `follow(follower_id)` | `member(id)` | 불가 |
| `fk_notification_actor_member` | `notification(actor_id)` | `member(id)` | 불가 |
| `fk_notification_comment` | `notification(comment_id)` | `comment(id)` | 허용 |
| `fk_notification_post` | `notification(post_id)` | `post(id)` | 허용 |
| `fk_notification_recipient_member` | `notification(recipient_id)` | `member(id)` | 불가 |
| `fk_price_source_market_region` | `price_source_market(region_id)` | `price_region(id)` | 불가 |
| `fk_price_daily_actual_item` | `price_daily_actual(item_id)` | `price_item(id)` | 불가 |
| `fk_price_daily_actual_region` | `price_daily_actual(region_id)` | `price_region(id)` | 불가 |
| `fk_price_daily_actual_market_actual` | `price_daily_actual_market(daily_actual_id, region_id)` | `price_daily_actual(id, region_id)` | 불가 |
| `fk_price_daily_actual_market_market` | `price_daily_actual_market(region_id, source_market_id)` | `price_source_market(region_id, id)` | 불가 |
| `fk_price_prediction_result_batch` | `price_prediction_result(batch_id)` | `price_prediction_batch(id)` | 불가 |
| `fk_price_prediction_result_item` | `price_prediction_result(item_id)` | `price_item(id)` | 불가 |
| `fk_price_prediction_result_region` | `price_prediction_result(region_id)` | `price_region(id)` | 불가 |

`price_daily_actual_market`의 두 복합 FK는 `region_id`를 공유해 실측과 시장이 같은 지역일 때만 연결되게 한다.

### 6.2 PK · UNIQUE · 비유일 인덱스

UNIQUE는 값의 중복을 막는 제약이고, 비유일 인덱스는 조회용이라 데이터를 제한하지 않는다. 인덱스가 있다고 FK가 있는 것은 아니다(`post.item_id`).

| 테이블 | PK | UNIQUE | 비유일 인덱스 |
| --- | --- | --- | --- |
| `member` | (id) | `uk_member_active_email` (active_email)<br>`uk_member_active_nickname` (active_nickname) | — |
| `social_account` | (id) | `uk_social_account_provider_active_subject` (provider, active_subject) | `idx_social_account_member_id` (member_id) |
| `member_signup_consent` | (member_id) | — | — |
| `post` | (id) | — | `idx_post_category_created_at_id` (category, created_at, id)<br>`idx_post_created_at_id` (created_at, id)<br>`idx_post_item_id_created_at_id` (item_id, created_at, id)<br>`idx_post_member_id_created_at_id` (member_id, created_at, id) |
| `post_image` | (id) | `uk_post_image_object_key` (object_key)<br>`uk_post_image_post_position` (post_id, position) | `idx_post_image_expires_at` (expires_at)<br>`idx_post_image_member_id` (member_id) |
| `post_image_cleanup` | (id) | `uk_post_image_cleanup_object_key` (object_key) | `idx_post_image_cleanup_next_attempt_at` (next_attempt_at) |
| `comment` | (id) | — | `idx_comment_member_id` (member_id)<br>`idx_comment_post_id_created_at_id` (post_id, created_at, id)<br>`idx_comment_post_id_deleted_at` (post_id, deleted_at) |
| `comment_mention` | (id) | `uk_comment_mention_comment_member` (comment_id, mentioned_member_id) | `idx_comment_mention_member_id` (mentioned_member_id) |
| `post_like` | (id) | `uk_post_like_post_member` (post_id, member_id) | `idx_post_like_member_id` (member_id) |
| `post_daily_view` | (id) | `uk_post_daily_view_guest` (post_id, view_date, guest_hash)<br>`uk_post_daily_view_member` (post_id, view_date, member_id) | `idx_post_daily_view_member_id` (member_id)<br>`idx_post_daily_view_view_date` (view_date) |
| `follow` | (id) | `uk_follow_follower_id_following_id` (follower_id, following_id) | `idx_follow_follower_id_created_at_id` (follower_id, created_at, id)<br>`idx_follow_following_id_created_at_id` (following_id, created_at, id) |
| `notification` | (id) | `uk_notification_source_recipient` (source_type, source_id, recipient_id) | `idx_notification_actor_id` (actor_id)<br>`idx_notification_comment_id` (comment_id)<br>`idx_notification_post_id` (post_id)<br>`idx_notification_recipient_id_created_at_id` (recipient_id, created_at, id)<br>`idx_notification_recipient_id_read_at` (recipient_id, read_at) |
| `price_region` | (id) | `uk_price_region_source_region_code` (source_region_code) | — |
| `price_item` | (id) | `uk_price_item_codes_unit` (category_code, product_code, variety_code, grade_code, unit) | — |
| `price_source_market` | (id) | `uk_price_source_market_region_id_id` (region_id, id)<br>`uk_price_source_market_region_id_market_code` (region_id, market_code)<br>`uk_price_source_market_region_id_unknown_market_name` (region_id, unknown_market_name) | — |
| `price_daily_actual` | (id) | `uk_price_daily_actual_id_region_id` (id, region_id)<br>`uk_price_daily_actual_region_id_item_id_price_date` (region_id, item_id, price_date) | `idx_price_daily_actual_item_id` (item_id) |
| `price_daily_actual_market` | (daily_actual_id, source_market_id) | — | `idx_price_daily_actual_market_actual_region` (daily_actual_id, region_id)<br>`idx_price_daily_actual_market_region_market` (region_id, source_market_id) |
| `price_prediction_batch` | (id) | `uk_price_prediction_batch_batch_key` (batch_key) | `idx_price_prediction_batch_status_base_date_generated_at` (status, base_date, generated_at, id) |
| `price_prediction_result` | (id) | `uk_price_prediction_result_batch_item_region_target_interval` (batch_id, item_id, region_id, target_date, prediction_interval) | `idx_price_prediction_result_item_region_interval_batch` (item_id, region_id, prediction_interval, batch_id)<br>`idx_price_prediction_result_region_id` (region_id) |

### 6.3 CHECK (33)

| 테이블 | CHECK | 의미 |
| --- | --- | --- |
| `member` | `ck_member_role` | `role`은 USER·ADMIN |
| `member` | `ck_member_status` | ACTIVE ↔ `withdrawn_at` NULL, WITHDRAWN ↔ 값 있음 |
| `social_account` | `ck_social_account_provider` | `provider`는 GOOGLE·NAVER |
| `member_signup_consent` | `ck_member_signup_consent_marketing` | 마케팅 동의는 0·1 |
| `member_signup_consent` | `ck_member_signup_consent_required` | 약관·개인정보 동의는 1 |
| `post` | `ck_post_category` | 대문자 FREE·PEST·CROP |
| `post` | `ck_post_deleted_at` | `deleted_at` ≥ `created_at` |
| `post` | `ck_post_edited_at` | `edited_at` ≥ `created_at` |
| `post_image` | `ck_post_image_position` | `position` 1~5 |
| `post_image` | `ck_post_image_private` | PRIVATE는 업로더·형식(JPEG·PNG·WebP)·크기 > 0 필수 |
| `post_image` | `ck_post_image_state` | 첨부(글·순서 있음, 만료 없음) 또는 임시(글·순서 없음, 만료 있음, PRIVATE) |
| `post_image` | `ck_post_image_storage` | `storage`는 LEGACY_PUBLIC·PRIVATE |
| `post_image_cleanup` | `ck_post_image_cleanup_attempts` | `attempts` ≥ 0 |
| `post_image_cleanup` | `ck_post_image_cleanup_reason` | `reason` 네 값 |
| `comment` | `ck_comment_deleted_at` | `deleted_at` ≥ `created_at` |
| `post_daily_view` | `ck_post_daily_view_guest_hash` | `guest_hash`는 32바이트 |
| `post_daily_view` | `ck_post_daily_view_viewer` | `member_id`와 `guest_hash` 중 정확히 하나 |
| `follow` | `ck_follow_not_self` | 자기 팔로우 금지 |
| `notification` | `ck_notification_not_self` | 수신자 ≠ actor |
| `notification` | `ck_notification_read_at` | `read_at` ≥ `created_at` |
| `notification` | `ck_notification_type_source` | 종류별 `source_type`·`post_id`·`comment_id`·`source_id` 조합 |
| `price_region` | `ck_price_region_code_not_blank` | 지역코드 빈 값 금지 |
| `price_item` | `ck_price_item_codes_not_blank` | 코드·단위 빈 값 금지 |
| `price_source_market` | `ck_price_source_market_code_status` | CONFIRMED는 시장코드 필수, UNKNOWN은 NULL |
| `price_source_market` | `ck_price_source_market_name_not_blank` | 시장명 빈 값 금지 |
| `price_source_market` | `ck_price_source_market_observed` | 최초 관측일 ≤ 마지막 관측일 |
| `price_daily_actual` | `ck_price_daily_actual_calc_rule_version_not_blank` | 산출 규칙 버전 빈 값 금지 |
| `price_daily_actual` | `ck_price_daily_actual_status` | TRADED·MISSING·COLLECTION_FAILED별 가격·시장 수·`collection_ref` 조합 |
| `price_prediction_batch` | `ck_price_prediction_batch_not_blank` | `batch_key`·`model_version` 빈 값 금지 |
| `price_prediction_batch` | `ck_price_prediction_batch_status` | 세 상태, SUCCEEDED는 `generated_at` 필수 |
| `price_prediction_result` | `ck_price_prediction_result_amounts_positive` | 예측값·구간은 양수 |
| `price_prediction_result` | `ck_price_prediction_result_bounds` | 하한 ≤ 예측값 ≤ 상한 |
| `price_prediction_result` | `ck_price_prediction_result_interval_not_blank` | 간격 빈 값 금지 |

### 6.4 생성 컬럼 · DEFAULT

| 컬럼 | 정의 | 용도 |
| --- | --- | --- |
| `member.active_email` | `status = 'ACTIVE'`일 때 `email`, 아니면 NULL (STORED) | 활성 회원에만 이메일 유일 |
| `member.active_nickname` | `status = 'ACTIVE'`일 때 `nickname` (STORED) | 활성 회원에만 닉네임 유일 |
| `social_account.active_subject` | `unlinked_at IS NULL`일 때 `subject` (STORED) | 활성 연결에만 `(provider, subject)` 유일 |
| `price_source_market.unknown_market_name` | `market_code_status = 'UNKNOWN'`일 때 `source_market_name` (STORED) | 코드 미확인 시장의 지역 내 유일 |

DB `DEFAULT`는 `member.auth_version = 0`, `post_image.storage = 'LEGACY_PUBLIC'` 둘뿐이다. 시각 컬럼은 DEFAULT 없이 쓰는 쪽이 KST 값을 채운다.

## 7. 논리적 연관 (FK 아님)

| 연관 | DB에 있는 것 | 보장 주체·주의 |
| --- | --- | --- |
| `post.item_id` → 품목 | 컬럼과 `idx_post_item_id_created_at_id`만 | 참조 대상은 `ItemCatalog`: 기본은 설정 `app.community.items`라 **`price_item.id`와 연결되지 않는다**. 개발·테스트에서 `app.community.item-source=price-catalog`를 고르면 `price_item.id`로 검증한다(FK는 없음, 잠정) |
| `notification.source_id` → `follow.id` (`type = FOLLOW`) | `uk_notification_source_recipient`, CHECK | `follow`는 hard delete라 가리키는 행이 없을 수 있다 |
| `notification.source_id` → `post.id`·`comment.id` | CHECK가 `source_id = post_id`(FOLLOWING_POST) 또는 `= comment_id`(COMMENT·MENTION)를 강제 | 같은 값의 `post_id`·`comment_id`에 FK가 있어 간접 보장 |
| `notification.post_id` = 그 `comment`의 `post_id` | 두 FK는 각각 존재 | 두 값의 일치는 서비스가 보장 |
| `post_image_cleanup.object_key` ↔ `post_image.object_key` | 각 테이블의 UNIQUE | 삭제 작업자가 참조 행이 없는지 다시 확인한 뒤 객체를 지운다 |
| `post_image.member_id` ↔ 첨부된 `post.member_id` | 두 FK는 각각 존재 | 본인 업로드만 새로 첨부하도록 서비스가 보장 |
| `price_daily_actual.valid_market_count` = 그 실측의 `price_daily_actual_market` 행 수 | 복합 FK(지역 일치)만 | 적재기(ML) 책임 |
| 실측 ↔ 예측 비교 | 둘 다 `region_id`·`item_id` FK. 서로를 참조하는 FK는 없음 | 조회 쿼리에서 결합 |
| 최신 정상 예측 | `price_prediction_batch.status`와 선택용 인덱스 | `SUCCEEDED`만 노출하는 것은 조회 규칙([price.md](price.md) §6.3) |
| 게시글·좋아요·댓글·조회·팔로우 수, D33 증감 | 저장 컬럼 없음 | 조회 시 계산 |
| `member.auth_version` ↔ Redis 세션의 `authVersion` | `member` 컬럼 | 인증 필터가 비교(§8) |
| `member.profile_image_key`, `post_image.object_key` ↔ 저장소 객체 | 객체 키 문자열 | 객체 존재는 DB가 보장하지 않음 |

## 8. DB 테이블이 아닌 저장소 (ERD 제외)

| 저장소 | 키·식별자 | 내용·수명 |
| --- | --- | --- |
| Redis 세션 | `auth:session:{sid}`, `auth:session:{sid}:used`, `auth:member:{memberId}:sessions`, `auth:member:{memberId}:closed` | 세션·사용한 refresh 해시·회원별 세션 목록·탈퇴 회원의 생성 차단 표식(24시간). 최대 refresh 수명([member-auth.md](member-auth.md) §2) |
| Redis 요청 제한 | `auth:rl:login:*`, `auth:rl:password:*`, `auth:rl:availability:*`, `auth:rl:reset:*` | 고정 창 카운터·재전송 간격(1분~1시간) |
| Redis 비밀번호 재설정 | `auth:pwreset:code:*`, `auth:pwreset:proof:*` | 코드(유효 5분)·증명(10분) |
| 객체 저장소(R2, 로컬 개발은 디렉터리) | `profile-images/{memberId}/…`, `post-images/…` | 이미지 바이트. 메타데이터는 `member`·`post_image`·`post_image_cleanup` |
| 애플리케이션 설정 | `app.community.items[n].id/name` | 게시글 품목 태그 목록(기본 빈 목록) |

## 9. 재현

저장소 루트에서 Git Bash로 실행한다. 새 일회용 컨테이너만 만들고 지운다(포트 공개·볼륨·네트워크 없음). 기존 DB에는 실행하지 않는다.

```bash
export MSYS_NO_PATHCONV=1   # Windows Git Bash
NAME=erd-check-$$
docker run -d --name $NAME --network none --tmpfs /var/lib/mysql \
  -e MYSQL_ALLOW_EMPTY_PASSWORD=yes -e MYSQL_DATABASE=agrihungry mysql:8.4 \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci --default-time-zone=+09:00
until docker exec $NAME mysql -uroot -h127.0.0.1 -e 'select 1' >/dev/null 2>&1; do sleep 2; done
for f in src/main/resources/db/migration/V*.sql; do   # 파일명 순서 = 버전 순서
  docker exec -i $NAME mysql -uroot --default-character-set=utf8mb4 agrihungry < "$f" || { echo "FAILED $f"; break; }
done
Q() { docker exec $NAME mysql -uroot agrihungry -e "$1"; }
# 개수: tables, columns, fk, unique(PK 제외), non-unique index, check, generated
Q "SELECT
 (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()) tables_,
 (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()) columns_,
 (SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE()) fks,
 (SELECT COUNT(DISTINCT table_name,index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND non_unique=0 AND index_name<>'PRIMARY') uniques,
 (SELECT COUNT(DISTINCT table_name,index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND non_unique=1) indexes_,
 (SELECT COUNT(*) FROM information_schema.check_constraints WHERE constraint_schema=DATABASE()) checks_,
 (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND generation_expression<>'') generated_"
# 상세 목록
Q "SELECT table_name,column_name,column_type,is_nullable,column_default FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position"
Q "SELECT table_name,index_name,non_unique,GROUP_CONCAT(column_name ORDER BY seq_in_index) cols FROM information_schema.statistics WHERE table_schema=DATABASE() GROUP BY table_name,index_name,non_unique ORDER BY 1,3,2"
Q "SELECT table_name,constraint_name,column_name,referenced_table_name,referenced_column_name FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND referenced_table_name IS NOT NULL ORDER BY 1,2,ordinal_position"
Q "SELECT constraint_name,check_clause FROM information_schema.check_constraints WHERE constraint_schema=DATABASE() ORDER BY 1"
docker rm -f -v $NAME
```

기대 개수: `19 / 159 / 27 / 21 / 28 / 33 / 4`.

Flyway를 통한 적용과 제약 동작은 저장소의 스키마 테스트(`*SchemaTest`, Testcontainers MySQL 8.4)가 다루며 위 CI에서 실행된다. 이 문서를 만들 때 로컬에서 Maven 테스트를 다시 돌리지는 않았다.

## 10. 기존 도메인 ERD와의 차이

기존 문서는 고치지 않았다. 컬럼·관계의 최신 통합본은 이 문서다.

| 문서 | 차이 |
| --- | --- |
| [member-auth.md](member-auth.md) §1 | `member` 그림에 `profile_image_key`(202612011800)가 없다 |
| [community.md](community.md) §1 | `post_image` 그림이 202612021000 이전 형태다(`member_id` FK·`storage`·`content_type`·`byte_size`·`expires_at` 없음, `post_id` 필수로 표시). `post_image_cleanup`이 없다 |
| [post-image.md](post-image.md), [notification.md](notification.md) | Mermaid ERD가 없다 |
| [price.md](price.md) §1 | 관계만 있고 컬럼이 없다 |
| `V202612010935` 주석 | D14를 ‘미확정’으로 적었다. 이후 커서로 결정됐다([follow.md](follow.md) §3). 적용된 마이그레이션은 체크섬 때문에 고치지 않는다 |
