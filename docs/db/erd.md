# 통합 ERD (SCRUM-85)

BE `dev`의 Flyway 마이그레이션 전체를 합친 MySQL 스키마 ERD다. Figma·API v2·FE 대조 결과는 [SCRUM-85 대조 기록](../verification/SCRUM-85-erd-crosscheck.md)에 있다(2026-12-03, 기준 commit `5207747` 시점의 별도 기록이며 이 갱신에서 고치지 않았다. 그 대조는 테이블 19개 기준이다).

제출용 테이블 생성 스크립트와 초기 데이터는 [schema.sql](schema.sql)이다.

| 항목 | 값 |
| --- | --- |
| 기준 | BE [`3c58ed2`](https://github.com/AgriHungry/agrihungry-back-spring/tree/3c58ed2)에 `V202612231800`·`V202612232000`을 더한 [Flyway 마이그레이션](../../src/main/resources/db/migration) 27개. 마지막 버전은 `V202612232000`이다 |
| 검증 | 2026-12-23 빈 MySQL 8.4.13에 버전 순서로 적용한 뒤 `information_schema`와 시드 행 수를 조회했다(§9). `V202612232000`의 열 2개·UNIQUE 2개는 DDL에서 더해 계산했고 MySQL 조회는 다시 하지 않았다 |
| 규모 | 테이블 **34**개, 컬럼 321개, FK **44**개, PK 외 UNIQUE 35개, 비유일 인덱스 59개, CHECK 65개, 생성 컬럼 6개. 카탈로그 초기 데이터는 지역 14행·품목 12행이다 |

설계 이유와 서비스 규칙은 도메인 문서에 있다: [회원·인증](member-auth.md) · [커뮤니티](community.md) · [게시글 이미지](post-image.md) · [팔로우](follow.md) · [프로필 통계](profile.md) · [알림](notification.md) · [가격](price.md) · [생성형 AI](../ai/README.md) · [유료 구독](subscription.md).

## 1. 범위

| 구분 | 내용 |
| --- | --- |
| 포함 | 회원·인증, 커뮤니티, 가격, AI, 챌린지, 출하 관찰, 구독 등 애플리케이션 테이블 34개와 그 제약 |
| Flyway 메타 테이블 | `flyway_schema_history`는 Flyway가 자동으로 만드는 이력 테이블이라 ERD에서 뺐다. §9는 SQL을 직접 적용하므로 그 테이블이 생기지 않는다 |
| DB 테이블 아님 | Redis 키, 객체 저장소(R2·로컬 디렉터리) 객체, 설정 기반 품목 목록(`app.community.items`), FE mock(§8) |
| 데이터 | `V202612051000__seed_service_price_catalog`가 서비스 가격 카탈로그 `price_region` 5행(id 101~105)·`price_item` 2행(id 101·102)을 넣고, 마지막에 두 테이블의 `AUTO_INCREMENT`를 1000으로 올린다(ID 생략 INSERT가 예약 ID를 받지 않게. 규칙: [price.md](price.md) §3.3). `V202612071000__add_service_price_regions`가 `price_region` 9행(id 106~114)을 더한다(합계 14행, `AUTO_INCREMENT`는 다시 올리지 않음). `V202612111000__add_service_price_items`가 `price_item` 10행(id 105~114)을 더한다(합계 12행, 103·104는 예약). 그 밖의 마이그레이션은 행을 넣지 않는다(`V202612021000`의 기존 행 백필 UPDATE만 있음). 로컬 전용 시드 디렉터리 `db/seed`에는 `.gitkeep`만 있다 |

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
| 202612041000 | [create_profile_image_cleanup](../../src/main/resources/db/migration/V202612041000__create_profile_image_cleanup.sql) | `profile_image_cleanup` 생성(FK 없음, `object_key` UNIQUE). 규칙: [profile.md](profile.md) §6 |
| 202612041500 | [add_notification_created_at_index](../../src/main/resources/db/migration/V202612041500__add_notification_created_at_index.sql) | `notification`에 `idx_notification_created_at_id` (created_at, id) 추가(보관 기간 정리 후보 조회, 데이터 변경 없음). 규칙: [notification.md](notification.md) §9 |
| 202612041600 | [create_auth_session_cleanup](../../src/main/resources/db/migration/V202612041600__create_auth_session_cleanup.sql) | `auth_session_cleanup` 생성(FK 없음, `member_id` UNIQUE). 규칙: [member-auth.md](member-auth.md) ‘탈퇴 뒤 Redis 세션 정리’ |
| 202612051000 | [seed_service_price_catalog](../../src/main/resources/db/migration/V202612051000__seed_service_price_catalog.sql) | 스키마 변경 없음. `price_region` 5행·`price_item` 2행을 ID 명시로 삽입한 뒤 두 테이블 `AUTO_INCREMENT = 1000`(§1 ‘데이터’). FK·제약 추가 없음. 규칙: [price.md](price.md) §3.3 |
| 202612071000 | [add_service_price_regions](../../src/main/resources/db/migration/V202612071000__add_service_price_regions.sql) | 스키마 변경 없음. `price_region` 9행(id 106~114: 수원·성남·고양·용인·천안·순천·안동·창원·제주)을 ID 명시로 삽입. `ALTER` 없음, `AUTO_INCREMENT`는 1000 그대로. 규칙: [price.md](price.md) §3.3 |
| 202612081000 | [create_provider_revocation_outbox](../../src/main/resources/db/migration/V202612081000__create_provider_revocation_outbox.sql) | `provider_revocation_outbox` 생성(FK 없음, `(member_id, provider)` UNIQUE). 규칙: [SCRUM-27 outbox·작업자](../deployment/SCRUM-27-revocation-worker.md), [탈퇴 연결](../deployment/SCRUM-27-revocation-withdrawal.md) |
| 202612081500 | [create_ai_usage_log](../../src/main/resources/db/migration/V202612081500__create_ai_usage_log.sql) | `ai_usage_log` 생성(`member` FK, 생성 컬럼 `content_created_at`). 규칙: [생성형 AI](../ai/README.md) §7 |
| 202612081800 | [add_ai_usage_log_invalid_response_status](../../src/main/resources/db/migration/V202612081800__add_ai_usage_log_invalid_response_status.sql) | `ck_ai_usage_log_status`만 바꿔 `INVALID_RESPONSE`를 더함(테이블·컬럼·개수 변화 없음, 열 COMMENT는 처음 다섯 값 그대로). SCRUM-107, Testcontainers MySQL 8.4에서 적용·값 확인. 규칙: [생성형 AI](../ai/README.md) §7 |
| 202612091000 | [create_challenge](../../src/main/resources/db/migration/V202612091000__create_challenge.sql) | `challenge`, `challenge_participation`, `challenge_checkin`, `challenge_image_cleanup` 생성(FK 6개, 정리 대기열은 FK 없음). 규칙: [챌린지](challenge.md). SCRUM-112 |
| 202612101000 | [create_watch_group](../../src/main/resources/db/migration/V202612101000__create_watch_group.sql) | `watch_group`, `watch_item` 생성(FK 4개, `UNIQUE (member_id, name)`·`UNIQUE (group_id, region_id, item_id, ship_date)`, 기준가·관측일 동시 NULL CHECK). 규칙: [출하 관찰 API](../watch/watch-group-api.md). SCRUM-118 |
| 202612111000 | [add_service_price_items](../../src/main/resources/db/migration/V202612111000__add_service_price_items.sql) | 가격 품목 10종 추가. 카탈로그는 12종이며 103·104는 예약 ID다 |
| 202612111500 | [create_subscription](../../src/main/resources/db/migration/V202612111500__create_subscription.sql) | `billing_method`, `subscription`, `subscription_payment`, `subscription_consent` 생성(FK 5개, 생성 컬럼 `live_member_id`의 UNIQUE로 회원당 살아 있는 구독 하나). 규칙: [유료 구독](subscription.md). SCRUM-129 |
| 202612141000 | [create_subscription_notice](../../src/main/resources/db/migration/V202612141000__create_subscription_notice.sql) | `subscription_notice` 생성(`subscription` FK, `UNIQUE (subscription_id, sequence_no, kind)`). SCRUM-129 |
| 202612151000 | [add_member_purged_at](../../src/main/resources/db/migration/V202612151000__add_member_purged_at.sql) | `member.purged_at`과 `idx_member_status_purged_at_withdrawn_at` 추가. 데이터는 바꾸지 않는다. 규칙: [탈퇴 회원 개인정보 정리](member-withdrawal-purge.md). SCRUM-143 |
| 202612231000 | [drop_price_source_market_observed_dates](../../src/main/resources/db/migration/V202612231000__drop_price_source_market_observed_dates.sql) | `price_source_market`의 `first_observed_date`·`last_observed_date`와 `ck_price_source_market_observed` 삭제. 두 컬럼에 값이 있으면 실패한다. 절차: [SCRUM-175](../deployment/SCRUM-175-drop-observed-dates.md). SCRUM-175 |
| 202612231800 | [add_post_view_count](../../src/main/resources/db/migration/V202612231800__add_post_view_count.sql) | `post.view_count`(누적 조회수)와 `ck_post_view_count` 추가, 기존 `post_daily_view` 행 수로 채움. 조회 기록을 지워도 조회수가 줄지 않는다, 보관 기간은 미결. 규칙: [community.md](community.md) §7.2. SCRUM-175 |
| 202612232000 | [add_idempotency_key](../../src/main/resources/db/migration/V202612232000__add_idempotency_key.sql) | `post`·`comment`에 `idempotency_key`(NULL 허용)와 `UNIQUE (member_id, idempotency_key)` 추가. 기존 행은 NULL. 규칙: [community.md](community.md) §5.9. SCRUM-176 |

## 3. 테이블 목록

‘BE 사용’은 기준 commit의 `src/main/java`와 MyBatis 매퍼(`src/main/resources/mapper`)에서 확인한 접근이다.

| # | 영역 | 테이블 | 생성(변경) | BE 사용 |
| --- | --- | --- | --- | --- |
| 1 | 회원 | `member` | 202611301000 (202612011800, 202612151000) | 읽기·쓰기. 탈퇴(M-6)는 `WITHDRAWN`·`withdrawn_at`과 프로필 이미지 해제를 쓴다([member-auth.md](member-auth.md) ‘탈퇴 DB 트랜잭션’). 보관 기간 뒤 개인정보 정리(기본 꺼짐, 운영은 2026-12-15 활성화)는 [member-withdrawal-purge.md](member-withdrawal-purge.md) |
| 2 | 인증 | `social_account` | 202611301010 | 읽기·쓰기. 소셜 최초 가입이 행을 만들고(W11, HTTP 경로는 기본 꺼짐), 탈퇴가 `unlinked_at`을 채운다. M-1 `socialProviders` 읽기. 소셜 탈퇴 재인증(M-15~M-18, 기본 꺼짐)과 폐기 기록·작업자(기본 꺼짐)가 활성 연결을 읽는다 |
| 3 | 회원 | `member_signup_consent` | 202612010900 (202612031000) | 가입(A-3) 쓰기 |
| 4 | 커뮤니티 | `post` | 202612010910 (202612231800) | 읽기·쓰기 |
| 5 | 커뮤니티 | `post_image` | 202612010910 (202612021000) | 읽기·쓰기 |
| 6 | 커뮤니티 | `post_image_cleanup` | 202612021000 | 읽기·쓰기(삭제 작업자) |
| 7 | 커뮤니티 | `comment` | 202612010910 | 읽기·쓰기 |
| 8 | 커뮤니티 | `comment_mention` | 202612010910 | 읽기·쓰기 |
| 9 | 커뮤니티 | `post_like` | 202612010910 | 읽기·쓰기 |
| 10 | 커뮤니티 | `post_daily_view` | 202612010910 | 읽기·쓰기 |
| 11 | 팔로우 | `follow` | 202612010935 | 읽기·쓰기 |
| 12 | 알림 | `notification` | 202612011500 (202612041500) | 읽기·쓰기. 보관 기간 정리 삭제는 `local`·`test`에서 켤 때만([notification.md](notification.md) §9) |
| 13 | 가격 | `price_region` | 202612011700 (202612051000·202612071000 행 삽입) | 읽기만(가격 조회 API, 적재기 카탈로그 확인). 행은 시드 마이그레이션이 넣는다 |
| 14 | 가격 | `price_item` | 202612011700 (202612051000 행 삽입) | 읽기만(가격 조회 API, 적재기 카탈로그 확인, `item-source=price-catalog`일 때 게시글 품목). 행은 시드 마이그레이션이 넣는다 |
| 15 | 가격 | `price_source_market` | 202612011700 (202612231000) | 적재기 읽기·쓰기 |
| 16 | 가격 | `price_daily_actual` | 202612011700 | 가격 조회 API 읽기, 적재기 읽기·쓰기 |
| 17 | 가격 | `price_daily_actual_market` | 202612011700 | 적재기 읽기·쓰기 |
| 18 | 가격 | `price_prediction_batch` | 202612011700 | 가격 조회 API 읽기, 적재기 읽기·쓰기 |
| 19 | 가격 | `price_prediction_result` | 202612011700 | 〃 |
| 20 | 회원 | `profile_image_cleanup` | 202612041000 | 읽기·쓰기(프로필 이미지 교체·해제·탈퇴가 넣고, 삭제 작업자가 처리) |
| 21 | 인증 | `auth_session_cleanup` | 202612041600 | 읽기·쓰기(탈퇴가 넣고, Redis 세션 정리 작업자가 처리) |
| 22 | 인증 | `provider_revocation_outbox` | 202612081000 | 읽기·쓰기. 기본 꺼짐: `app.oauth.revocation.worker.enabled=true`일 때만 탈퇴(M-6)가 넣고, 폐기 작업자가 처리 |
| 23 | AI | `ai_usage_log` | 202612081500 | 쓰기(AI 질문마다 한 행), 원문 정리 작업자가 30일 지난 `question`·`answer`를 비움. 호출하는 API는 AI-1·AI-2(SCRUM-107, 기본 꺼짐) |
| 24 | 챌린지 | `challenge` | 202612091000 | 읽기·쓰기(CH-1~CH-7). 삭제(CH-4)는 `deleted_at`을 채우는 soft delete |
| 25 | 챌린지 | `challenge_participation` | 202612091000 | 읽기·쓰기(CH-5~CH-7, 인증 API). 그만두면 `quit_at`만 채우고, 탈퇴(M-6)는 hard delete |
| 26 | 챌린지 | `challenge_checkin` | 202612091000 | 읽기·쓰기(CH-8~CH-11). 탈퇴(M-6)는 hard delete |
| 27 | 챌린지 | `challenge_image_cleanup` | 202612091000 | 읽기·쓰기(대표 이미지·인증 사진 객체 삭제 대기열. 챌린지 삭제·사진 교체·삭제·탈퇴가 넣고, 정리 작업자가 처리) |
| 28 | 출하 관찰 | `watch_group` | 202612101000 | 읽기·쓰기(WG-1~WG-5). 삭제는 hard delete(항목 먼저) |
| 29 | 출하 관찰 | `watch_item` | 202612101000 | 읽기·쓰기(WG-2·WG-3·WG-6~WG-8). 기준가는 등록 때만 쓴다 |
| 30 | 유료 구독 | `billing_method` | 202612111500 | 읽기·쓰기(시작·카드 변경이 넣고, 탈퇴·주기 처리가 삭제 표시·삭제를 적는다) |
| 31 | 유료 구독 | `subscription` | 202612111500 | 읽기·쓰기. 탈퇴(M-6)는 구독이 꺼져 있어도 읽는다 |
| 32 | 유료 구독 | `subscription_payment` | 202612111500 | 읽기·쓰기(결제 의도·결과, 환불, 유료분 사용) |
| 33 | 유료 구독 | `subscription_consent` | 202612111500 | 쓰기만(시작 요청 한 번에 한 행) |
| 34 | 유료 구독 | `subscription_notice` | 202612141000 | 읽기·쓰기(결제 결과가 넣고, 주기 처리가 메일을 보낸다) |

‘생성(변경)’은 §2의 마이그레이션 버전이다. 20~22는 이전 판 번호를 유지하려고 끝에 붙였다. 가격 테이블의 쓰기 계약은 ML 적재기 기준으로 설계되어 있다([price.md](price.md) §7). 운영 일일 배치는 실측 적재 후 참고용 예측을 적재한다. 조회 활성화 조건과 예측 선택 규칙은 [가격 조회 API](../price/price-read-api.md)에 있다.

## 4. 통합 관계도

- **실선(`--`)** = DB에 있는 FK 제약. 라벨은 FK 이름이며 실선 44개를 MySQL 제약과 대조했다. 모든 FK는 `ON DELETE`/`ON UPDATE` 절이 없어 참조 중인 부모의 삭제·키 변경을 거부한다.
- **점선(`..`)** = FK 없는 논리적 연관. 라벨이 `논리:`로 시작한다. DB가 참조 무결성을 보장하지 않는다(§7).
- `provider_revocation_outbox`는 FK가 없어 선을 긋지 않고 엔터티만 두었다(이유 §6.1, 논리적 연관 §7).

```mermaid
erDiagram
    member ||--o{ social_account : "fk_social_account_member"
    member ||--o{ ai_usage_log : "fk_ai_usage_log_member"
    member ||--o{ challenge : "fk_challenge_created_by_member"
    price_item |o--o{ challenge : "fk_challenge_price_item"
    price_region |o--o{ challenge : "fk_challenge_price_region"
    challenge ||--o{ challenge_participation : "fk_challenge_participation_challenge"
    member ||--o{ challenge_participation : "fk_challenge_participation_member"
    challenge_participation ||--o{ challenge_checkin : "fk_challenge_checkin_participation"
    member ||--o{ watch_group : "fk_watch_group_member"
    watch_group ||--o{ watch_item : "fk_watch_item_group"
    price_region ||--o{ watch_item : "fk_watch_item_price_region"
    price_item ||--o{ watch_item : "fk_watch_item_price_item"
    member ||--o| member_signup_consent : "fk_member_signup_consent_member"
    member ||--o{ billing_method : "fk_billing_method_member"
    member ||--o{ subscription : "fk_subscription_member"
    billing_method |o--o{ subscription : "fk_subscription_billing_method"
    subscription ||--o{ subscription_payment : "fk_subscription_payment_subscription"
    member ||--o{ subscription_consent : "fk_subscription_consent_member"
    subscription ||--o{ subscription_notice : "fk_subscription_notice_subscription"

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
    member |o..o{ profile_image_cleanup : "논리: member_id, profile_image_key"
    member |o..o| auth_session_cleanup : "논리: member_id"
    provider_revocation_outbox
    challenge_image_cleanup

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
        DATETIME(6) purged_at "NULL · 개인정보 정리 시각"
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
    profile_image_cleanup {
        BIGINT id PK
        BIGINT member_id "FK 없음(논리 참조) · 객체를 소유했던 회원"
        VARCHAR(512) object_key UK "utf8mb4_bin · 이전 프로필 이미지 키"
        INT attempts
        DATETIME(6) next_attempt_at
        VARCHAR(255) last_error "NULL"
        DATETIME(6) created_at
    }
    auth_session_cleanup {
        BIGINT id PK
        BIGINT member_id UK "FK 없음(논리 참조) · 탈퇴한 회원"
        INT attempts
        DATETIME(6) next_attempt_at
        VARCHAR(255) last_error "NULL"
        DATETIME(6) created_at
    }
    provider_revocation_outbox {
        BIGINT id PK
        BIGINT member_id "FK 없음(논리 참조) · 탈퇴한 회원"
        VARCHAR(20) provider "GOOGLE, NAVER"
        VARCHAR(255) subject "utf8mb4_bin · 재가입 대조용"
        VARCHAR(8208) token_ciphertext "NULL · 암호화한 access token, ascii_bin"
        INT key_version "NULL · 암호문의 키 버전"
        DATETIME(6) token_issued_at "NULL · M-16 token 수령 시각(KST)"
        VARCHAR(20) status "PENDING, IN_FLIGHT, DONE, TERMINAL, HELD_REJOINED, NEEDS_REAUTH"
        INT attempts "작업자가 가져간 횟수"
        DATETIME(6) next_attempt_at "NULL · PENDING만"
        DATETIME(6) lease_until "NULL · IN_FLIGHT 임대 만료"
        BINARY(16) claim_token "NULL · 임대마다 새 난수"
        VARCHAR(40) last_error "NULL · 고정 분류값"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

### 5.1.1 생성형 AI

```mermaid
erDiagram
    ai_usage_log {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(40) profile "용도 이름"
        VARCHAR(100) model
        VARCHAR(60) prompt_version "NULL"
        INT input_tokens
        INT output_tokens
        VARCHAR(500) tools "NULL · 쉼표 구분"
        VARCHAR(20) status "SUCCESS, TIMEOUT, UNAVAILABLE, TOOL_LIMIT, ERROR"
        BIGINT duration_ms
        TEXT question "NULL · 30일 뒤 삭제"
        TEXT answer "NULL · 30일 뒤 삭제"
        DATETIME(6) created_at
        DATETIME(6) content_created_at "NULL · 생성 컬럼, 원문이 남은 행만"
    }
```

### 5.1.2 챌린지

`challenge_image_cleanup`은 FK가 없어 선을 긋지 않았다(§6.1).

```mermaid
erDiagram
    challenge {
        BIGINT id PK
        VARCHAR(20) type "CHECKIN, PRICE_GUESS(2단계 예약)"
        VARCHAR(50) title
        VARCHAR(1000) description
        VARCHAR(512) image_key "NULL · 공개 저장소 객체 키"
        DATE start_date "KST, 포함"
        DATE end_date "KST, 포함"
        INT goal_count
        BIGINT item_id FK "NULL · 2단계 예약"
        BIGINT region_id FK "NULL · 2단계 예약"
        BIGINT created_by FK "등록한 관리자"
        DATETIME(6) created_at
        DATETIME(6) updated_at
        DATETIME(6) deleted_at "NULL · soft delete"
    }
    challenge_participation {
        BIGINT id PK
        BIGINT challenge_id FK
        BIGINT member_id FK
        DATETIME(6) joined_at "처음 참여한 시각"
        DATETIME(6) quit_at "NULL · 그만둔 시각"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    challenge_checkin {
        BIGINT id PK
        BIGINT participation_id FK
        DATE checkin_date "서버의 오늘(KST)"
        VARCHAR(200) memo "NULL"
        VARCHAR(512) image_key "NULL · 비공개 저장소 객체 키"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    challenge_image_cleanup {
        BIGINT id PK
        VARCHAR(10) storage "PUBLIC, PRIVATE"
        VARCHAR(512) object_key UK
        INT attempts
        DATETIME(6) next_attempt_at
        VARCHAR(255) last_error "NULL · 예외 클래스명"
        DATETIME(6) created_at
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
        BIGINT view_count "기본 0 · 누적 조회수"
        VARCHAR(64) idempotency_key "NULL"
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
        VARCHAR(64) idempotency_key "NULL"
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

### 5.4 출하 관찰

```mermaid
erDiagram
    watch_group {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(30) name
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    watch_item {
        BIGINT id PK
        BIGINT group_id FK
        BIGINT region_id FK
        BIGINT item_id FK
        DATE ship_date
        VARCHAR(20) label "NULL"
        DECIMAL base_price "(14,4) · NULL"
        DATE base_price_date "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

### 5.5 유료 구독

```mermaid
erDiagram
    billing_method {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(64) customer_key
        VARCHAR(1024) billing_key_cipher "NULL"
        VARCHAR(10) card_issuer_code "NULL"
        VARCHAR(4) card_last4 "NULL"
        DATETIME(6) delete_requested_at "NULL"
        DATETIME(6) deleted_at "NULL"
        INT delete_attempts
        DATETIME(6) lease_until "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    subscription {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(40) plan_code
        VARCHAR(20) status
        BIGINT billing_method_id FK "NULL"
        DATETIME(6) current_period_start "NULL"
        DATETIME(6) current_period_end "NULL"
        DATETIME(6) benefit_until "NULL"
        DATETIME(6) next_billing_at "NULL"
        TINYINT(1) cancel_scheduled
        DATETIME(6) billing_anchor_at "NULL"
        INT billing_anchor_sequence
        INT retry_count
        DATETIME(6) past_due_since "NULL"
        DATETIME(6) lease_until "NULL"
        VARCHAR(30) end_reason "NULL"
        DATETIME(6) ended_at "NULL"
        BIGINT live_member_id UK "NULL · 생성 컬럼"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    subscription_payment {
        BIGINT id PK
        BIGINT subscription_id FK
        INT sequence_no
        INT attempt_no
        VARCHAR(64) order_no UK
        INT amount
        VARCHAR(20) status
        VARCHAR(200) payment_key "NULL"
        VARCHAR(100) failure_code "NULL"
        VARCHAR(20) failure_kind "NULL"
        DATETIME(6) requested_at
        DATETIME(6) approved_at "NULL"
        DATETIME(6) paid_hold_until "NULL"
        DATETIME(6) paid_used_at "NULL"
        DATETIME(6) refund_requested_at "NULL"
        INT refund_attempts
        DATETIME(6) refunded_at "NULL"
        DATETIME(6) lease_until "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
    subscription_consent {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR(40) terms_version
        DATETIME(6) agreed_at
    }
    subscription_notice {
        BIGINT id PK
        BIGINT subscription_id FK
        INT sequence_no
        VARCHAR(30) kind
        VARCHAR(20) status
        VARCHAR(30) result_code "NULL"
        INT attempts
        DATETIME(6) next_attempt_at
        DATETIME(6) lease_until "NULL"
        DATETIME(6) finished_at "NULL"
        DATETIME(6) created_at
        DATETIME(6) updated_at
    }
```

## 6. 제약

### 6.1 FK (44)

| 제약 | 자식 컬럼 | 부모 컬럼 | 자식 NULL |
| --- | --- | --- | --- |
| `fk_social_account_member` | `social_account(member_id)` | `member(id)` | 불가 |
| `fk_ai_usage_log_member` | `ai_usage_log(member_id)` | `member(id)` | 불가 |
| `fk_challenge_created_by_member` | `challenge(created_by)` | `member(id)` | 불가 |
| `fk_challenge_price_item` | `challenge(item_id)` | `price_item(id)` | 가능 |
| `fk_challenge_price_region` | `challenge(region_id)` | `price_region(id)` | 가능 |
| `fk_challenge_participation_challenge` | `challenge_participation(challenge_id)` | `challenge(id)` | 불가 |
| `fk_challenge_participation_member` | `challenge_participation(member_id)` | `member(id)` | 불가 |
| `fk_challenge_checkin_participation` | `challenge_checkin(participation_id)` | `challenge_participation(id)` | 불가 |
| `fk_member_signup_consent_member` | `member_signup_consent(member_id)` | `member(id)` | 불가 |
| `fk_post_member` | `post(member_id)` | `member(id)` | 불가 |
| `fk_post_image_member` | `post_image(member_id)` | `member(id)` | 가능 |
| `fk_post_image_post` | `post_image(post_id)` | `post(id)` | 가능 |
| `fk_comment_member` | `comment(member_id)` | `member(id)` | 불가 |
| `fk_comment_post` | `comment(post_id)` | `post(id)` | 불가 |
| `fk_comment_mention_comment` | `comment_mention(comment_id)` | `comment(id)` | 불가 |
| `fk_comment_mention_member` | `comment_mention(mentioned_member_id)` | `member(id)` | 불가 |
| `fk_post_like_member` | `post_like(member_id)` | `member(id)` | 불가 |
| `fk_post_like_post` | `post_like(post_id)` | `post(id)` | 불가 |
| `fk_post_daily_view_member` | `post_daily_view(member_id)` | `member(id)` | 가능 |
| `fk_post_daily_view_post` | `post_daily_view(post_id)` | `post(id)` | 불가 |
| `fk_follow_followee_member` | `follow(following_id)` | `member(id)` | 불가 |
| `fk_follow_follower_member` | `follow(follower_id)` | `member(id)` | 불가 |
| `fk_notification_actor_member` | `notification(actor_id)` | `member(id)` | 불가 |
| `fk_notification_comment` | `notification(comment_id)` | `comment(id)` | 가능 |
| `fk_notification_post` | `notification(post_id)` | `post(id)` | 가능 |
| `fk_notification_recipient_member` | `notification(recipient_id)` | `member(id)` | 불가 |
| `fk_price_source_market_region` | `price_source_market(region_id)` | `price_region(id)` | 불가 |
| `fk_price_daily_actual_item` | `price_daily_actual(item_id)` | `price_item(id)` | 불가 |
| `fk_price_daily_actual_region` | `price_daily_actual(region_id)` | `price_region(id)` | 불가 |
| `fk_price_daily_actual_market_actual` | `price_daily_actual_market(daily_actual_id, region_id)` | `price_daily_actual(id, region_id)` | 불가 |
| `fk_price_daily_actual_market_market` | `price_daily_actual_market(region_id, source_market_id)` | `price_source_market(region_id, id)` | 불가 |
| `fk_price_prediction_result_batch` | `price_prediction_result(batch_id)` | `price_prediction_batch(id)` | 불가 |
| `fk_price_prediction_result_item` | `price_prediction_result(item_id)` | `price_item(id)` | 불가 |
| `fk_price_prediction_result_region` | `price_prediction_result(region_id)` | `price_region(id)` | 불가 |
| `fk_billing_method_member` | `billing_method(member_id)` | `member(id)` | 불가 |
| `fk_subscription_billing_method` | `subscription(billing_method_id)` | `billing_method(id)` | 가능 |
| `fk_subscription_member` | `subscription(member_id)` | `member(id)` | 불가 |
| `fk_subscription_consent_member` | `subscription_consent(member_id)` | `member(id)` | 불가 |
| `fk_subscription_notice_subscription` | `subscription_notice(subscription_id)` | `subscription(id)` | 불가 |
| `fk_subscription_payment_subscription` | `subscription_payment(subscription_id)` | `subscription(id)` | 불가 |
| `fk_watch_group_member` | `watch_group(member_id)` | `member(id)` | 불가 |
| `fk_watch_item_group` | `watch_item(group_id)` | `watch_group(id)` | 불가 |
| `fk_watch_item_price_item` | `watch_item(item_id)` | `price_item(id)` | 불가 |
| `fk_watch_item_price_region` | `watch_item(region_id)` | `price_region(id)` | 불가 |

`price_daily_actual_market`의 두 복합 FK는 `region_id`를 공유해 실측과 시장이 같은 지역일 때만 연결되게 한다.

`profile_image_cleanup`·`auth_session_cleanup`의 `member_id`에는 FK가 없다. 정리 기록은 회원 행의 상태·보관·파기와 무관하게 정리가 끝날 때까지 남도록 의도한 것이다(마이그레이션 주석, §7). 시드 `V202612051000`도 FK를 추가하지 않는다.

`challenge_image_cleanup`에도 FK가 없다. 정리 기록은 챌린지·회원 상태와 무관하게 객체가 지워질 때까지 남는다.

`provider_revocation_outbox.member_id`에도 FK가 없다. 마이그레이션 주석은 "`auth_session_cleanup`과 같은 이유: 회원 행의 보관·파기와 무관하게 남는다"고 적었다.

### 6.2 PK · UNIQUE · 비유일 인덱스

UNIQUE는 값의 중복을 막는 제약이고, 비유일 인덱스는 조회용이라 데이터를 제한하지 않는다. 인덱스·UNIQUE가 있다고 FK가 있는 것은 아니다(`post.item_id`, `auth_session_cleanup.member_id`).

| 테이블 | PK | UNIQUE | 비유일 인덱스 |
| --- | --- | --- | --- |
| `member` | (id) | `uk_member_active_email` (active_email)<br>`uk_member_active_nickname` (active_nickname) | `idx_member_status_purged_at_withdrawn_at` (status, purged_at, withdrawn_at) |
| `social_account` | (id) | `uk_social_account_provider_active_subject` (provider, active_subject) | `idx_social_account_member_id` (member_id) |
| `member_signup_consent` | (member_id) | — | — |
| `post` | (id) | `uk_post_member_idempotency_key` (member_id, idempotency_key) | `idx_post_category_created_at_id` (category, created_at, id)<br>`idx_post_created_at_id` (created_at, id)<br>`idx_post_item_id_created_at_id` (item_id, created_at, id)<br>`idx_post_member_id_created_at_id` (member_id, created_at, id) |
| `post_image` | (id) | `uk_post_image_object_key` (object_key)<br>`uk_post_image_post_position` (post_id, position) | `idx_post_image_expires_at` (expires_at)<br>`idx_post_image_member_id` (member_id) |
| `post_image_cleanup` | (id) | `uk_post_image_cleanup_object_key` (object_key) | `idx_post_image_cleanup_next_attempt_at` (next_attempt_at) |
| `comment` | (id) | `uk_comment_member_idempotency_key` (member_id, idempotency_key) | `idx_comment_member_id` (member_id)<br>`idx_comment_post_id_created_at_id` (post_id, created_at, id)<br>`idx_comment_post_id_deleted_at` (post_id, deleted_at) |
| `comment_mention` | (id) | `uk_comment_mention_comment_member` (comment_id, mentioned_member_id) | `idx_comment_mention_member_id` (mentioned_member_id) |
| `post_like` | (id) | `uk_post_like_post_member` (post_id, member_id) | `idx_post_like_member_id` (member_id) |
| `post_daily_view` | (id) | `uk_post_daily_view_guest` (post_id, view_date, guest_hash)<br>`uk_post_daily_view_member` (post_id, view_date, member_id) | `idx_post_daily_view_member_id` (member_id)<br>`idx_post_daily_view_view_date` (view_date) |
| `follow` | (id) | `uk_follow_follower_id_following_id` (follower_id, following_id) | `idx_follow_follower_id_created_at_id` (follower_id, created_at, id)<br>`idx_follow_following_id_created_at_id` (following_id, created_at, id) |
| `notification` | (id) | `uk_notification_source_recipient` (source_type, source_id, recipient_id) | `idx_notification_actor_id` (actor_id)<br>`idx_notification_comment_id` (comment_id)<br>`idx_notification_created_at_id` (created_at, id) — 202612041500, 보관 기간 정리 후보 조회<br>`idx_notification_post_id` (post_id)<br>`idx_notification_recipient_id_created_at_id` (recipient_id, created_at, id)<br>`idx_notification_recipient_id_read_at` (recipient_id, read_at) |
| `price_region` | (id) | `uk_price_region_source_region_code` (source_region_code) | — |
| `price_item` | (id) | `uk_price_item_codes_unit` (category_code, product_code, variety_code, grade_code, unit) | — |
| `price_source_market` | (id) | `uk_price_source_market_region_id_id` (region_id, id)<br>`uk_price_source_market_region_id_market_code` (region_id, market_code)<br>`uk_price_source_market_region_id_unknown_market_name` (region_id, unknown_market_name) | — |
| `price_daily_actual` | (id) | `uk_price_daily_actual_id_region_id` (id, region_id)<br>`uk_price_daily_actual_region_id_item_id_price_date` (region_id, item_id, price_date) | `idx_price_daily_actual_item_id` (item_id) |
| `price_daily_actual_market` | (daily_actual_id, source_market_id) | — | `idx_price_daily_actual_market_actual_region` (daily_actual_id, region_id)<br>`idx_price_daily_actual_market_region_market` (region_id, source_market_id) |
| `price_prediction_batch` | (id) | `uk_price_prediction_batch_batch_key` (batch_key) | `idx_price_prediction_batch_status_base_date_generated_at` (status, base_date, generated_at, id) |
| `price_prediction_result` | (id) | `uk_price_prediction_result_batch_item_region_target_interval` (batch_id, item_id, region_id, target_date, prediction_interval) | `idx_price_prediction_result_item_region_interval_batch` (item_id, region_id, prediction_interval, batch_id)<br>`idx_price_prediction_result_region_id` (region_id) |
| `profile_image_cleanup` | (id) | `uk_profile_image_cleanup_object_key` (object_key) | `idx_profile_image_cleanup_next_attempt_at` (next_attempt_at) |
| `auth_session_cleanup` | (id) | `uk_auth_session_cleanup_member_id` (member_id) | `idx_auth_session_cleanup_next_attempt_at` (next_attempt_at) |
| `provider_revocation_outbox` | (id) | `uk_provider_revocation_outbox_member_provider` (member_id, provider) | `idx_provider_revocation_outbox_provider_subject_status` (provider, subject, status)<br>`idx_provider_revocation_outbox_status_lease_until` (status, lease_until)<br>`idx_provider_revocation_outbox_status_next_attempt_at` (status, next_attempt_at)<br>`idx_provider_revocation_outbox_token_issued_at` (token_issued_at) |
| `ai_usage_log` | (id) | — | `idx_ai_usage_log_content_created_at` (content_created_at)<br>`idx_ai_usage_log_member_id_created_at` (member_id, created_at) |
| `challenge` | (id) | — | `fk_challenge_created_by_member` (created_by)<br>`fk_challenge_price_item` (item_id)<br>`fk_challenge_price_region` (region_id)<br>`idx_challenge_start_date_id` (start_date, id)<br>`idx_challenge_image_key` (image_key) |
| `challenge_participation` | (id) | `uk_challenge_participation_challenge_id_member_id` (challenge_id, member_id) | `idx_challenge_participation_member_id_challenge_id` (member_id, challenge_id) |
| `challenge_checkin` | (id) | `uk_challenge_checkin_participation_id_checkin_date` (participation_id, checkin_date) | `idx_challenge_checkin_image_key` (image_key) |
| `challenge_image_cleanup` | (id) | `uk_challenge_image_cleanup_object_key` (object_key) | `idx_challenge_image_cleanup_next_attempt_at` (next_attempt_at) |
| `watch_group` | (id) | `uk_watch_group_member_id_name` (member_id, name) | `idx_watch_group_member_id_updated_at_id` (member_id, updated_at, id) |
| `watch_item` | (id) | `uk_watch_item_group_id_region_id_item_id_ship_date` (group_id, region_id, item_id, ship_date) | `idx_watch_item_item_id` (item_id)<br>`idx_watch_item_region_id_item_id` (region_id, item_id) |
| `billing_method` | (id) | — | `idx_billing_method_delete_pending` (deleted_at, delete_requested_at)<br>`idx_billing_method_member_id` (member_id, id) |
| `subscription` | (id) | `uk_subscription_live_member` (live_member_id) | `fk_subscription_billing_method` (billing_method_id)<br>`idx_subscription_member_id` (member_id, id)<br>`idx_subscription_status_next_billing_at` (status, next_billing_at)<br>`idx_subscription_status_period_end` (status, cancel_scheduled, current_period_end) |
| `subscription_payment` | (id) | `uk_subscription_payment_order_no` (order_no)<br>`uk_subscription_payment_subscription_sequence` (subscription_id, sequence_no, attempt_no) | `idx_subscription_payment_status_refund_requested_at` (status, refund_requested_at)<br>`idx_subscription_payment_status_requested_at` (status, requested_at) |
| `subscription_consent` | (id) | — | `idx_subscription_consent_member_id` (member_id, id) |
| `subscription_notice` | (id) | `uk_subscription_notice_subscription_sequence_kind` (subscription_id, sequence_no, kind) | `idx_subscription_notice_status_next_attempt_at` (status, next_attempt_at) |

### 6.3 CHECK (65)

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
| `post` | `ck_post_view_count` | `view_count` ≥ 0 |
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
| `price_daily_actual` | `ck_price_daily_actual_calc_rule_version_not_blank` | 산출 규칙 버전 빈 값 금지 |
| `price_daily_actual` | `ck_price_daily_actual_status` | TRADED·MISSING·COLLECTION_FAILED별 가격·시장 수·`collection_ref` 조합 |
| `price_prediction_batch` | `ck_price_prediction_batch_not_blank` | `batch_key`·`model_version` 빈 값 금지 |
| `price_prediction_batch` | `ck_price_prediction_batch_status` | 세 상태, SUCCEEDED는 `generated_at` 필수 |
| `price_prediction_result` | `ck_price_prediction_result_amounts_positive` | 예측값·구간은 양수 |
| `price_prediction_result` | `ck_price_prediction_result_bounds` | 하한 ≤ 예측값 ≤ 상한 |
| `price_prediction_result` | `ck_price_prediction_result_interval_not_blank` | 간격 빈 값 금지 |
| `profile_image_cleanup` | `ck_profile_image_cleanup_attempts` | `attempts` ≥ 0 |
| `auth_session_cleanup` | `ck_auth_session_cleanup_attempts` | `attempts` ≥ 0 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_attempts` | `attempts` ≥ 0 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_callable` | PENDING·IN_FLIGHT는 암호문과 `token_issued_at` 필수 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_ciphertext` | 암호문은 PENDING·IN_FLIGHT·HELD_REJOINED에만 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_key_version` | 암호문과 `key_version`은 함께 있거나 함께 NULL |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_lease` | IN_FLIGHT ↔ `lease_until`·`claim_token` 둘 다 있음 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_needs_reauth` | NEEDS_REAUTH는 암호문·`token_issued_at` 없음 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_provider` | `provider`는 GOOGLE·NAVER |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_schedule` | PENDING ↔ `next_attempt_at` 있음 |
| `provider_revocation_outbox` | `ck_provider_revocation_outbox_status` | `status` 여섯 값 |
| `ai_usage_log` | `ck_ai_usage_log_amounts` | 토큰 수·`duration_ms` ≥ 0 |
| `ai_usage_log` | `ck_ai_usage_log_status` | `status` 여섯 값(`SUCCESS`·`TIMEOUT`·`UNAVAILABLE`·`TOOL_LIMIT`·`INVALID_RESPONSE`·`ERROR`) |
| `challenge` | `ck_challenge_type` | `type`은 CHECKIN·PRICE_GUESS |
| `challenge` | `ck_challenge_period` | `start_date` ≤ `end_date` |
| `challenge` | `ck_challenge_goal_count` | `goal_count` ≥ 1 |
| `challenge` | `ck_challenge_deleted_at` | `deleted_at`은 NULL이거나 `created_at` 이후 |
| `challenge_participation` | `ck_challenge_participation_quit_at` | `quit_at`은 NULL이거나 `joined_at` 이후 |
| `challenge_image_cleanup` | `ck_challenge_image_cleanup_storage` | `storage`는 PUBLIC·PRIVATE |
| `challenge_image_cleanup` | `ck_challenge_image_cleanup_attempts` | `attempts` ≥ 0 |
| `subscription` | `ck_subscription_end_reason` | `((end_reason is null) or (end_reason in ('FIRST_PAYMENT_FAILED','REFUNDED','WITHDRAWN','CANCELED','PAYMENT_FAILED')))` |
| `subscription` | `ck_subscription_retry_count` | `(retry_count >= 0)` |
| `subscription` | `ck_subscription_status` | `(status in ('PENDING','ACTIVE','PAST_DUE','REFUNDING','EXPIRED','FAILED'))` |
| `subscription_notice` | `ck_subscription_notice_attempts` | `(attempts >= 0)` |
| `subscription_notice` | `ck_subscription_notice_kind` | `(kind in ('PAYMENT_FAILED','ENDED_PAYMENT_FAILED'))` |
| `subscription_notice` | `ck_subscription_notice_status` | `(status in ('PENDING','SENT','SKIPPED','FAILED'))` |
| `subscription_payment` | `ck_subscription_payment_amount` | `(amount > 0)` |
| `subscription_payment` | `ck_subscription_payment_failure_kind` | `((failure_kind is null) or (failure_kind in ('MERCHANT','UNCONFIRMED')))` |
| `subscription_payment` | `ck_subscription_payment_status` | `(status in ('REQUESTED','SUCCEEDED','FAILED','UNKNOWN','REFUNDED'))` |
| `watch_group` | `ck_watch_group_name_not_blank` | `(name <> '')` |
| `watch_item` | `ck_watch_item_base_price` | `(((base_price is null) and (base_price_date is null)) or ((base_price is not null) and (base_price > 0) and (base_price_date is not null)))` |
| `watch_item` | `ck_watch_item_label_not_blank` | `((label is null) or (label <> ''))` |

### 6.4 생성 컬럼 · DEFAULT

| 컬럼 | 정의 | 용도 |
| --- | --- | --- |
| `member.active_email` | `status = 'ACTIVE'`일 때 `email`, 아니면 NULL (STORED) | 활성 회원에만 이메일 유일 |
| `member.active_nickname` | `status = 'ACTIVE'`일 때 `nickname` (STORED) | 활성 회원에만 닉네임 유일 |
| `social_account.active_subject` | `unlinked_at IS NULL`일 때 `subject` (STORED) | 활성 연결에만 `(provider, subject)` 유일 |
| `price_source_market.unknown_market_name` | `market_code_status = 'UNKNOWN'`일 때 `source_market_name` (STORED) | 코드 미확인 시장의 지역 내 유일 |
| `ai_usage_log.content_created_at` | `question`·`answer` 중 하나라도 있으면 `created_at`, 둘 다 NULL이면 NULL (STORED) | 원문 정리 후보 조회 |
| `subscription.live_member_id` | 상태가 PENDING·ACTIVE·PAST_DUE·REFUNDING이면 `member_id` (STORED) | 회원당 진행 중인 구독 하나 |

DB `DEFAULT`는 `member.auth_version = 0`, `post.view_count = 0`, `post_image.storage = 'LEGACY_PUBLIC'` 외에 구독 테이블의 `delete_attempts`, `cancel_scheduled`, `billing_anchor_sequence`, `retry_count`, `refund_attempts`, `subscription_notice.attempts`에 0이 있다. 시각 컬럼은 DEFAULT 없이 쓰는 쪽이 KST 값을 채운다(두 정리 대기열의 `attempts`·`next_attempt_at`, `provider_revocation_outbox`의 `status`·`attempts`·`next_attempt_at`도 DEFAULT 없음). `price_region`·`price_item`의 `AUTO_INCREMENT`는 시드 마이그레이션이 1000으로 올린다(컬럼 DEFAULT가 아닌 테이블 속성, ID를 명시한 INSERT는 막지 않음. [price.md](price.md) §3.3).

## 7. 논리적 연관 (FK 아님)

| 연관 | DB에 있는 것 | 보장 주체·주의 |
| --- | --- | --- |
| `post.item_id` → 품목 | 컬럼과 `idx_post_item_id_created_at_id`만 | 참조 대상은 `ItemCatalog`: 기본은 설정 `app.community.items`라 **`price_item.id`와 연결되지 않는다**. `app.community.item-source=price-catalog`를 고르면(`prod` 포함, SCRUM-82) `price_item.id`로 검증한다(FK는 없음, 잠정). 기존 `item_id`가 있는 DB는 전환 전에 ID 대조가 필요하다. 운영 DB는 2026-12-07 대조 시 `item_id`가 있는 글이 0건이었다 |
| `notification.source_id` → `follow.id` (`type = FOLLOW`) | `uk_notification_source_recipient`, CHECK | `follow`는 hard delete라 가리키는 행이 없을 수 있다 |
| `notification.source_id` → `post.id`·`comment.id` | CHECK가 `source_id = post_id`(FOLLOWING_POST) 또는 `= comment_id`(COMMENT·MENTION)를 강제 | 같은 값의 `post_id`·`comment_id`에 FK가 있어 간접 보장 |
| `notification.post_id` = 그 `comment`의 `post_id` | 두 FK는 각각 존재 | 두 값의 일치는 서비스가 보장 |
| `post_image_cleanup.object_key` ↔ `post_image.object_key` | 각 테이블의 UNIQUE | 삭제 작업자가 참조 행이 없는지 다시 확인한 뒤 객체를 지운다 |
| `profile_image_cleanup.member_id`·`object_key` ↔ `member.id`·`member.profile_image_key` | `uk_profile_image_cleanup_object_key`. FK 없음 | 교체·해제·탈퇴 트랜잭션이 이전 키를 넣는다. 삭제 작업자가 그 회원의 현재 `profile_image_key`가 아닌지 다시 확인한 뒤 객체를 지운다. 회원 행이 바뀌거나 없어도 기록은 남는다([profile.md](profile.md) §6) |
| `auth_session_cleanup.member_id` → `member.id` (탈퇴 회원) | `uk_auth_session_cleanup_member_id`(회원당 1행). FK 없음 | 탈퇴 트랜잭션이 넣는다. 정리 작업자가 회원이 `ACTIVE`면 Redis를 건드리지 않고 행을 버린다. 회원 id는 재사용하지 않는다([member-auth.md](member-auth.md) ‘탈퇴 뒤 Redis 세션 정리’) |
| `provider_revocation_outbox.member_id` → `member.id` (탈퇴 회원) | `uk_provider_revocation_outbox_member_provider`(회원·제공자당 1행). FK 없음 | 폐기 기록이 켜졌을 때만 탈퇴 트랜잭션이 활성 연결마다 한 행을 넣는다. 행은 탈퇴와 함께 커밋·롤백된다([SCRUM-27 탈퇴 연결](../deployment/SCRUM-27-revocation-withdrawal.md) §3) |
| `provider_revocation_outbox (provider, subject)` ↔ `social_account (provider, active_subject)` | 두 `subject` 컬럼 모두 `utf8mb4_bin`. FK 없음 | `subject`는 재가입 대조에만 쓴다. 재가입이 확인되면 작업자가 호출하지 않고 `HELD_REJOINED`로 둔다([SCRUM-27 outbox·작업자](../deployment/SCRUM-27-revocation-worker.md)) |
| `post_image.member_id` ↔ 첨부된 `post.member_id` | 두 FK는 각각 존재 | 본인 업로드만 새로 첨부하도록 서비스가 보장 |
| `price_daily_actual.valid_market_count` = 그 실측의 `price_daily_actual_market` 행 수 | 복합 FK(지역 일치)만 | 적재기(ML) 책임 |
| 실측 ↔ 예측 비교 | 둘 다 `region_id`·`item_id` FK. 서로를 참조하는 FK는 없음 | 조회 쿼리에서 결합 |
| 최신 정상 예측 | `price_prediction_batch.status`와 선택용 인덱스 | `SUCCEEDED`만 노출하는 것은 조회 규칙([price.md](price.md) §6.3) |
| 게시글·좋아요·댓글·팔로우 수, D33 증감 | 저장 컬럼 없음 | 조회 시 계산 |
| 게시글 조회수 | `post.view_count`(누적) | 조회 기록이 새로 생길 때 앱이 1 증가. 기록 행 수와의 일치는 DB 제약이 아니다 |
| `member.auth_version` ↔ Redis 세션의 `authVersion` | `member` 컬럼 | 인증 필터가 비교(§8) |
| `member.profile_image_key`, `post_image.object_key`, 두 이미지 정리 대기열의 `object_key` ↔ 저장소 객체 | 객체 키 문자열 | 객체 존재는 DB가 보장하지 않음 |

## 8. DB 테이블이 아닌 저장소 (ERD 제외)

| 저장소 | 키·식별자 | 내용·수명 |
| --- | --- | --- |
| Redis 세션 | `auth:session:{sid}`, `auth:session:{sid}:used`, `auth:member:{memberId}:sessions`, `auth:member:{memberId}:closed` | 세션·사용한 refresh 해시·회원별 세션 목록·탈퇴 회원의 생성 차단 표식(24시간). 최대 refresh 수명([member-auth.md](member-auth.md) §2). 탈퇴 뒤 정리할 회원은 MySQL `auth_session_cleanup`에 남고, Redis 키·세션 id·토큰 해시는 DB에 저장하지 않는다(지울 키는 처리 시점의 회원 세션 목록에서 읽음) |
| Redis 요청 제한 | `auth:rl:login:*`, `auth:rl:password:*`, `auth:rl:availability:*`, `auth:rl:reset:*`, `auth:rl:withdrawal-reauth:*`, `auth:rl:withdrawal-email:*` | 고정 창 카운터·재전송 간격(1분~1시간) |
| Redis AI 하루 한도 | `ai:quota:{용도}:{KST 날짜}:{memberId}` | 그날 받아들인 질문 수(48시간 뒤 만료). [생성형 AI](../ai/README.md) §6 |
| Redis 비밀번호 재설정 | `auth:pwreset:code:*`, `auth:pwreset:proof:*` | 코드(유효 5분)·증명(10분) |
| Redis 소셜 탈퇴 재인증(기본 꺼짐) | `auth:withdrawal-reauth:state:*`, `auth:withdrawal-reauth:pending:*`, `auth:withdrawal-reauth:proof:*` | 재인증 state(10분)·확인 기록(10분)·증명(5분). 폐기 캡처가 켜져 있으면 확인 기록·증명에 암호화한 access token과 수령 시각이 함께 있다([SCRUM-27 탈퇴 연결](../deployment/SCRUM-27-revocation-withdrawal.md) §2) |
| 객체 저장소(R2, 로컬 개발은 디렉터리) | `profile-images/{memberId}/…`, `post-images/…` | 이미지 바이트. 메타데이터는 `member`·`post_image`, 삭제 대기는 `post_image_cleanup`(게시글 이미지)·`profile_image_cleanup`(프로필 이미지). 객체 삭제가 확인되면 대기 행을 지운다 |
| 애플리케이션 설정 | `app.community.items[n].id/name` | 게시글 품목 태그 목록(기본 빈 목록) |

## 9. 재현

저장소 루트에서 Git Bash로 실행한다. 새 일회용 컨테이너만 만들고 지운다(포트 공개·볼륨·네트워크 없음). 기존 DB에는 실행하지 않는다.

```bash
(
set -e
export MSYS_NO_PATHCONV=1   # Windows Git Bash
NAME=erd-check-$$
docker run -d --name $NAME --network none --tmpfs /var/lib/mysql \
  -e MYSQL_ALLOW_EMPTY_PASSWORD=yes -e MYSQL_DATABASE=agrihungry mysql:8.4 \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci --default-time-zone=+09:00
trap 'docker rm -f -v "$NAME" >/dev/null' EXIT
until docker exec $NAME mysql -uroot -h127.0.0.1 -e 'select 1' >/dev/null 2>&1; do sleep 2; done
for f in src/main/resources/db/migration/V*.sql; do   # 파일명 순서 = 버전 순서
  docker exec -i $NAME mysql -uroot --default-character-set=utf8mb4 agrihungry < "$f" || { echo "FAILED $f" >&2; exit 1; }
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
# 트리거·뷰·저장 루틴, 마이그레이션이 넣은 행
Q "SELECT
 (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()) triggers_,
 (SELECT COUNT(*) FROM information_schema.views WHERE table_schema=DATABASE()) views_,
 (SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE()) routines_,
 (SELECT COUNT(*) FROM price_region) seed_regions,
 (SELECT COUNT(*) FROM price_item) seed_items"
)
```

2026-12-23 재현 결과는 위 조회 순서대로 `34 / 319 / 44 / 33 / 59 / 65 / 6`이다. 트리거·뷰·루틴은 `0 / 0 / 0`, 초기 지역·품목 행은 `14 / 12`다.

Flyway를 통한 적용과 제약 동작은 저장소의 스키마 테스트(`*SchemaTest`, 시드는 `ServiceCatalogMigrationTest`, Testcontainers MySQL 8.4)가 다루며 CI에서 실행된다. 두 정리 대기열에는 전용 `*SchemaTest`가 없고, 그 테이블을 쓰는 통합 테스트(예: `WithdrawnSessionCleanupIntegrationTest`)가 Flyway로 만든 스키마 위에서 돈다. `provider_revocation_outbox`의 CHECK·유일성은 `ProviderRevocationOutboxMapperIntegrationTest`가 다룬다([SCRUM-27 outbox·작업자](../deployment/SCRUM-27-revocation-worker.md) §3). 2026-12-08 갱신에서는 이 테스트들을 실행하지 않았다. 2026-12-06에는 로컬 JDK 25와 Testcontainers MySQL·Redis로 `MemberSchemaTest`, `FollowSchemaTest`, `CommunitySchemaTest`, `PriceSchemaTest`, `ServiceCatalogMigrationTest`, `WithdrawnSessionCleanupIntegrationTest`를 실행해 67개 테스트가 실패·스킵 0으로 통과했다. 추가로 `CommonContractWebMvcTest`, `ProfileAcceptanceCrossCheckIntegrationTest`, `PriceApiIntegrationTest`를 `verify`로 실행해 44개 테스트와 Spotless 검사가 통과했다.

## 10. 기존 도메인 ERD와의 차이

도메인 문서는 각 기능의 저장 규칙을 설명한다. 전체 컬럼과 제약은 §5·§6에서 확인할 수 있다.

| 문서 | 차이 |
| --- | --- |
| [challenge.md](challenge.md) | 챌린지 네 테이블의 상세는 그 문서가 설명하고, 이 문서가 통합본이다(이 판에서 같은 시점에 더했으므로 차이 없음) |
| [member-auth.md](member-auth.md) §1 | 회원·소셜 연결 두 테이블 중심이다. 세션 정리와 제공자 연결 폐기 대기열은 통합 관계도와 §5.1에서 함께 볼 수 있다 |
| [profile.md](profile.md) §6 | `profile_image_cleanup`(202612041000)을 글로만 설명하며 Mermaid ERD가 없다 |
| [community.md](community.md) §1 | 게시글 이미지의 임시·첨부 상태와 객체 삭제 대기열을 포함한다. 팔로우·알림 등 다른 도메인과의 연결은 통합 관계도에서 확인한다 |
| [post-image.md](post-image.md), [notification.md](notification.md) | Mermaid ERD가 없다 |
| [price.md](price.md) §1 | 관계만 있고 컬럼이 없다 |
| `V202612010935` 주석 | D14를 ‘미확정’으로 적었다. 이후 커서로 결정됐다([follow.md](follow.md) §3). 적용된 마이그레이션은 체크섬 때문에 고치지 않는다 |
