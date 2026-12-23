# SCRUM-85 통합 ERD · Figma · API v2 · FE 대조 (2026-12-03)

> 후속 결과 (2026-12-23 기준): 이 대조는 마이그레이션 10개·테이블 19개·FK 27개 시점(`5207747`)의 기록이며 그대로 둔다. 이후 마이그레이션은 24개, 애플리케이션 테이블은 34개, FK는 44개가 됐고 [ERD](../db/erd.md)는 24개 마이그레이션으로 다시 검증했다(`cce84d8`). §4 1번의 "가격 API I-0~I-4가 `dev`에 없다"와 7번의 "탈퇴·소셜 로그인 API 없음"은 이후 구현돼 운영에 반영됐다([가격 조회 API](../price/price-read-api.md), [소셜 탈퇴](../deployment/SCRUM-27-social-withdrawal.md), [OAuth 롤아웃](../deployment/SCRUM-25-oauth-rollout.md)). §4의 개별 항목이 지금도 그대로인지는 다시 대조하지 않았다.

## 결론

- **ERD 원본**: [`docs/db/erd.md`](../db/erd.md). BE `dev` `5207747`의 마이그레이션 10개를 합친 테이블 19개·FK 27개다. 실제 FK, 논리적 연관, UNIQUE·인덱스, DB 밖 저장소를 나눠 적었다.
- **D2 타인 프로필의 좋아요한 글**: **Figma만 다르다.** API v2·BE·FE는 본인 전용이고, ERD에는 공개 설정을 담는 컬럼·테이블이 없다. 남은 수정은 시안의 탭 정리이며 코드·스키마 변경은 필요 없다.
- **블로커 완료 기준**(‘Figma·ERD 원본과 API/FE 대조 결과 및 남은 수정 항목이 SCRUM-85에 연결됨’): 연결할 자료는 이 문서와 ERD다. **SCRUM-85·블로커 요청에 연결하는 일은 하지 않았다.** 작성 시점에는 로컬 commit이라 push 전에는 팀이 열 수 없다.
- 범위: SCRUM-85의 ERD·화면·FE 대조 항목만 다룬다. 같은 이슈의 W02·W04 운영 인수 항목은 확인하지 않았다.

## 1. 확인한 원본

| 원본 | 식별자 | 확인 방법 |
| --- | --- | --- |
| BE 스키마·코드 | `dev` `5207747c1b821cfe234a1f8342fd6889304d7639`, [push CI 성공](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/47067834765) | 마이그레이션 전체 읽기, 격리 MySQL 8.4.13에 적용, 컨트롤러·저장소 코드 정적 확인 |
| API 명세 | Notion [35 API 명세 v2](https://app.notion.com/p/423790e5641881b79810c68cde0ee87c), 마지막 편집 2026-12-03T07:25Z | 읽기 |
| FE | `dev` [`9fb3d26d7bb2b8a8b309cb109b52338e9fa64e18`](https://github.com/AgriHungry/agrihungry-front/tree/9fb3d26d7bb2b8a8b309cb109b52338e9fa64e18), [Frontend CI 성공](https://github.com/AgriHungry/agrihungry-front/actions/runs/47074201874) | 별도 임시 복제본에서 정적 읽기. 테스트·화면은 직접 실행하지 않음 |
| Figma 실시간 | 파일 ‘서비스 와이어프레임’, node `41:1045`(D2), `79:874`(디자인 초안 통합 프레임). 링크는 SCRUM-85 블로커 요청에 있음 | 2026-12-03 18:46~18:49 KST, Figma에 로그인된 Orca 내장 브라우저에서 화면 두 번 보기. 편집 없음. **다른 노드는 실시간으로 확인하지 않음** |
| 와이어프레임 export | 저장소 밖 로컬 PNG(파일 시각 2026-12-02): B1, B2, D1, D2와 B2·C4·D1·D2·D6·E1 메모. 디자인 초안 SVG D1·D2·B1 | 이미지 보기·문자열 검색. 현재 Figma와 같다고 확인한 것은 아래 D2 `41:1045` 화면뿐 |
| 작업 요청 | Jira SCRUM-85 본문·댓글, 블로커 요청 ‘SCRUM-85 Figma D2·최신 ERD 원본과 검토 근거 확인 요청’ | 읽기. 상태·내용을 바꾸지 않음 |
| 이전 ERD | 도메인별 [`docs/db`](../db). 독립된 ERDCloud 원본이나 ERD 그림은 이번에 찾아보지 않았고, 블로커 요청에도 ‘찾지 못함’으로 적혀 있다 | — |

## 2. D2 타인 프로필 ‘좋아요한 글’

| 층 | 근거 | 판정 |
| --- | --- | --- |
| Figma D2 `41:1045` | 실시간: ‘D2 사용자 프로필 (타인)’ 390×844에 통계 4개, 팔로우 버튼, **‘작성한 글’·‘좋아요한 글’ 탭**. 로컬 PNG export(SHA-256 `eb92986abcaa10487fe2e3fdbc02b69ef9ed53b264009725bf56f767497c45d1`)와 구성이 같다 | **다름** |
| Figma 디자인 초안 | `79:874`는 26화면 통합 프레임으로 존재한다. 축소 화면(14%)에서는 D2 탭 글자를 읽지 못했다. 로컬 초안 SVG의 D2에는 ‘좋아요한 글’이 있다(그 SVG가 이 프레임의 원본인지는 확인하지 않음) | 다름으로 추정, 실시간 미확인 |
| API v2 | M-9 `GET /members/me/liked-posts` 본인 전용. “D2 모바일 시안의 ‘좋아요한 글’ 탭은 정리 대상”, 공개 설정 UI·경로는 제공 범위에서 제외 | 기준 |
| BE | `ProfileController`에 `/me/liked-posts`만 있고 타인 경로가 없다. [`LikedPostsAccessPolicy`](../../src/main/java/com/agrihungry/member/service/LikedPostsAccessPolicy.java)는 비로그인 401, 타인 403 | 일치 |
| ERD | [`post_like`](../db/erd.md#52-커뮤니티) `(post_id, member_id)` UNIQUE, `idx_post_like_member_id`. 공개 여부 컬럼·설정 테이블 없음 | 본인 전용과 일치 |
| FE | [`profileContract.js`](https://github.com/AgriHungry/agrihungry-front/blob/9fb3d26d7bb2b8a8b309cb109b52338e9fa64e18/src/features/profile/profileContract.js)의 `MY_TABS`에만 `liked`, `PUBLIC_TABS`에는 없음. 타인 화면의 `?tab=liked`는 작성글로 바뀐다. `tests/publicProfileContract.test.mjs`는 `/members/{id}/liked-posts` 404를 단정 | 일치 |

## 3. SCRUM-85 화면 확인 항목

| 항목 | Figma(와이어프레임) | API v2 | BE `dev` · ERD | FE `dev` | 판정 |
| --- | --- | --- | --- | --- | --- |
| 번호형 목록 `page=1` | 대상 아님 | 1부터, 0·음수 400 | `PageParams`: 기본 1, 최소 1, size 기본 20·최대 100 | `normalizePageResponse`가 page ≥ 1 요구 | 일치 |
| D2 타인 좋아요 목록 제외 | 탭 있음(§2) | 본인 전용 | 본인 전용 | 본인 화면만 | **Figma만 다름** |
| B1·B2 글 카드 각 2개 | export에서 각 2개 | B1·B2 `size=2` | P-1 `size` 지원 | `usePriceExplorer`가 `size: 2`, 최대 2개 표시 | 일치. 실제 가격·품목 연동은 §4 |
| KAMIS 소매가·조사 지역 코드 | export B1·B2: **‘도매가격’, 4개 권역** | 소매가, 지역 코드 | `price_region.source_region_code`. 가격 종류 컬럼은 없음. 가격 API 없음 | `priceType: RETAIL`이 아니면 응답 거부 | **Figma만 다름** |
| D32 프로필 통계 4개 | D2: 게시글·좋아요·팔로잉·팔로워 | `postCount`·`receivedLikeCount`·`followingCount`·`followerCount` | 저장 컬럼 없이 `post`·`post_like`·`follow`에서 계산([profile.md](../db/profile.md) §3) | 작성글·받은 좋아요·팔로워·팔로잉 | 일치(라벨·순서만 다름) |
| D33 실측 증감의 비교일·null | export B2: ‘전일 대비’ | 직전 **유효 거래**와 비교, `comparisonDate` 반환. 비교 불가면 세 값 null | `price_daily_actual`의 `TRADED` 행으로 계산 가능, 저장 컬럼 없음. 가격 API 없음 | null이면 ‘비교 불가’, `comparisonDate`가 있으면 표시 | API·FE 일치. 화면 문구 ‘전일 대비’는 다름. BE 응답은 미구현 |

SCRUM-85 본문의 ‘유저플로우’ 대조는 자료를 확인하지 않아 판정하지 않는다.

## 4. 그 밖의 알려진 차이

| # | 차이 | 근거 |
| --- | --- | --- |
| 1 | 가격 API I-0~I-4가 `dev`에 없다. 가격 테이블 7개는 Java 코드에서 참조하지 않는다 | 컨트롤러 매핑, [#16](https://github.com/AgriHungry/agrihungry-back-spring/pull/16) Draft 미병합. FE 실제 연결은 `VITE_PRICE_API=live`일 때만 |
| 2 | 게시글 품목 태그의 ID가 `price_item.id`와 연결되지 않는다. FE가 부르는 `GET /items`도 `dev`에 없다 | `post.item_id` FK 없음, `ConfigItemCatalog`(기본 빈 목록). API v2는 B2 관련 글을 같은 `itemId`로 조회 |
| 3 | API v2의 실측 상태 5개 중 `CLOSED`·`NO_TRADE`는 DB에 저장할 수 없다 | `ck_price_daily_actual_status`. 근거 없는 상태를 만들지 않는 선택([price.md](../db/price.md) §5.2). FE는 5개 라벨을 모두 가짐 |
| 4 | I-2·I-3 `collectedAt`의 근거 컬럼이 없다 | [price.md](../db/price.md) §8 #20 |
| 5 | 지역별 지원 품목을 담는 매핑 테이블이 없다 | `price_region`·`price_item`은 서로 독립. I-1 `region`, `ITEM_NOT_AVAILABLE_IN_REGION` |
| 6 | API v2는 프로필 이미지 교체·삭제의 정리 작업 기록을 함께 커밋한다고 적었으나 해당 기록 테이블이 없다 | `post_image_cleanup`은 게시글 이미지용. 프로필은 커밋 뒤 삭제, 실패는 로그([profile.md](../db/profile.md) §6) |
| 7 | 탈퇴(M-6)와 재시도 기록, 소셜 로그인·재인증(A-7~A-9, A-13·A-14, M-15~M-18)은 `dev`에 API가 없다 | `member.withdrawn_at`·`social_account.unlinked_at` 컬럼만 준비. 재시도·OAuth 증명 테이블 없음 |
| 8 | 가입 문서 버전 `agreements.documentVersion`은 API v2 A-3 표에 없다 | DB `member_signup_consent.document_version`, BE 제안([member-auth.md](../db/member-auth.md)) |
| 9 | D1 메모는 통계를 ‘카운트 컬럼’으로 적었다(export) | ERD에 카운트 컬럼 없음. API v2도 조회 시 계산 |
| 10 | D6 메모는 ‘1년 보관’으로 적었다(export) | API v2는 보관·파기 기준을 D25에 둠. ERD에 보관 기한 장치 없음 |

2026-12-04 후속: #6은 PR #46의 `V202612041000`(`profile_image_cleanup`)으로 기록·재시도가 생겼다([기록](SCRUM-36-profile-image-cleanup.md)). 위 표는 기준 commit 시점의 대조다.

대조 결과 차이가 아닌 것: 게시글 카테고리 3종·품목 태그 0~1개·이미지 최대 5장(`ck_post_category`, `post.item_id`, `ck_post_image_position`), 알림 4종(`ck_notification_type_source`), 팔로우 hard delete와 숫자 `memberId`(D2 메모의 확인 요청은 API v2가 숫자 ID로 정리).

## 5. 남은 수정 항목

| 대상 | 항목 | 이번 작업 |
| --- | --- | --- |
| Figma | D2의 ‘좋아요한 글’ 탭 정리(디자인 초안의 D2 포함) | 수정하지 않음 |
| Figma | B1·B2의 ‘도매가격’·4개 권역, B2 ‘전일 대비’, D1·D6 메모 | 수정하지 않음. 실시간 화면 재확인 필요 |
| SCRUM-85·블로커 요청 | ERD와 이 문서의 링크 연결 | 하지 않음(push·Jira·Notion 쓰기 없음) |
| BE 구현 | §4의 1~2, 4~7 | 기존 구현 작업의 범위. 이 문서는 범위나 정책을 새로 정하지 않는다 |
| 도메인 문서 | [`erd.md`](../db/erd.md) §10의 오래된 그림 | 고치지 않고 통합본에 기록 |

## 6. 검증과 한계

| 검증 | 결과 |
| --- | --- |
| 마이그레이션 적용 | 새 컨테이너(네트워크·포트 없음, 사용 후 삭제)에 10개 모두 성공. 테이블 19 / 컬럼 159 / FK 27 / UNIQUE 21 / 비유일 인덱스 28 / CHECK 33 / 생성 컬럼 4 |
| ERD 누락 | 컬럼 상세·인덱스·FK 표는 조회 결과에서 생성. 완성된 Markdown을 다시 읽어 테이블·컬럼·FK 이름과 양끝을 조회 결과와 대조 |
| Mermaid | `docs/db/erd.md`의 다섯 다이어그램을 `@mermaid-js/mermaid-cli`로 렌더링 |
| 링크 | 두 문서의 상대 경로와 문서 내 앵커 확인. Notion·Jira·Figma처럼 로그인이 필요한 링크는 자동 확인 대상이 아님 |
| 하지 않은 것 | Maven·FE 테스트 로컬 실행, 앱 기동, 배포 환경 확인, OAuth·KAMIS 호출, Figma 전체 화면 재확인 |

재현 명령은 [`erd.md`](../db/erd.md) §9다. 이전 SCRUM-85 기록의 로컬 API M-1·M-7 통계 일치(BE `424d449`)는 이번에 다시 실행하지 않았다.
