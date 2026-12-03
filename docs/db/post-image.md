# 게시글 이미지 수명주기 (W18, SCRUM-32)

근거: Notion 35 API 명세 v2 P-3·P-9·P-4·P-5, 15 결정 사항 D11 작업 결정(사용자 승인). 마이그레이션 `V202612021000`.
기능은 기본 꺼짐이다(`app.post-image.storage=none`). 켜려면 `local`(local 프로필 전용) 또는 `r2`(비공개 버킷)와 `public-base-url`을 명시한다.

## 1. 결정 요약

| 항목 | 값 |
| --- | --- |
| 형식·크기 | JPEG·PNG·WebP(시그니처 판정), 장당 20,000,000바이트(`app.image.max-bytes`, 프로필과 공용) |
| 게시글당 | 최대 5장(P-4·P-5 파서) |
| 임시 보관 | 업로드 후 24시간(`expires_at`). 만료 = 없음(404) |
| 저장소 | 비공개 R2 버킷. 객체를 공개 URL로 노출하지 않는다. 프로필과 같은 엔드포인트·버킷은 앱 전달(`app.image-delivery.base-url`)일 때만 허용, 아니면 기동 거부 |
| 소유자 | `post_image.member_id`(MySQL). HttpSession·쿠키 없음, Bearer만 |

## 2. 데이터

`post_image` 한 행이 임시 → 첨부로 바뀐다(같은 `id`, 같은 `object_key`, 객체 복사 없음).

| 상태 | `post_id` | `position` | `expires_at` | `storage` |
| --- | --- | --- | --- | --- |
| 임시 | NULL | NULL | 업로드+24h | `PRIVATE` |
| 첨부 | 글 id | 1~5 | NULL | `PRIVATE` 또는 `LEGACY_PUBLIC` |

- `LEGACY_PUBLIC`: 이 마이그레이션 이전 행(기본값). URL은 `app.community.image-base-url` + `object_key`, 앱 전달을 켜면 content 경로(§3). 삭제 대기열 대상이 아니다.
- `PRIVATE`: `member_id`·`content_type`·`byte_size` 필수(CHECK). URL은 API 경로(§3).
- `post_image_cleanup`: 비공개 버킷 객체 삭제 대기열. `object_key` 유일, `reason`(`UPLOAD_PENDING`·`CANCELLED`·`DETACHED`·`EXPIRED`), `attempts`, `next_attempt_at`, `last_error`(예외 클래스명만).

## 3. API

| # | 경로 | 인증 | 결과 |
| --- | --- | --- | --- |
| P-3 | POST `/post-images` multipart `file` | 본인 | 201 `{imageId,url,expiresAt}` + `Location`(= `url` = 미리보기 경로). 400 `INVALID_IMAGE`, 413 `IMAGE_TOO_LARGE`, 503 `IMAGE_STORAGE_UNAVAILABLE`(꺼짐·저장 실패) |
| P-9 | DELETE `/post-images/{imageId}` | 업로더 | 204. 남의 것·없음·만료 404 `IMAGE_NOT_FOUND`, 첨부됨 409 `IMAGE_ALREADY_ATTACHED` |
| 미리보기 | GET `/post-images/{imageId}/preview` | 업로더 | 만료 전 임시만 200 바이트, `private, no-store`. 그 외 404 |
| 공개 읽기 | GET `/post-images/{imageId}/content` | 없음 | 살아 있는 글에 첨부된 `PRIVATE`만 200(앱 전달이 켜지면 `LEGACY_PUBLIC` 첨부도, 프로필 저장소에서 시그니처 판정 후). `public, no-cache` + `ETag "pi-{id}"`(304도 DB 확인 후). 임시·삭제된 글 404 |
| P-4/P-5 | `imageIds` | 작성자 | 현재 첨부(유지·재배치) 또는 본인 만료 전 임시(새 첨부). 그 외 404, 글 변경 전체 롤백 |

- 바이트 응답: DB의 `content_type`, `Content-Length`=`byte_size`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; sandbox`, `Content-Disposition: inline`, `Cross-Origin-Resource-Policy: cross-origin`.
- 이미지 URL 접두어는 `app.post-image.public-base-url`(API origin)이며 요청 Host로 만들지 않는다. 미리보기는 Bearer가 필요하므로 FE는 fetch→blob으로 표시한다.
- CORS `Location` 노출 추가.

## 4. 상태 전이와 잠금

모든 전이는 행 `FOR UPDATE` 아래에서 일어난다. 잠금 순서: 회원(`FOR SHARE`) → 게시글 → 게시글의 첨부 → 요청 이미지(id 순) → 삭제 대기열.
첨부·취소의 만료 판정 시각은 이미지 행 잠금을 **얻은 뒤** 시계에서 읽는다(잠금 대기 중 만료되면 404). 만료는 `expires_at <= now`(정각 포함).

| 전이 | 트랜잭션 안에서 | 이후 |
| --- | --- | --- |
| 업로드 | ① 예약(`UPLOAD_PENDING`, 처리 시각 +1h) 커밋 → R2 PUT → ② 예약 소비(`attempts=0`일 때만) + 임시 행 INSERT | 실패 시 예약을 즉시 처리 가능으로 바꿈 |
| 첨부(P-4·P-5) | 임시 행 소유자·만료 확인 → `post_id`·`position` 설정, `expires_at` NULL. 글 INSERT/UPDATE와 같은 트랜잭션 | — |
| 해제(P-5) | 행 삭제 + `DETACHED` 예약 | 작업자 삭제 |
| 취소(P-9) | 행 삭제 + `CANCELLED` 예약 | 작업자 삭제 |
| 만료(작업자) | `SKIP LOCKED`로 만료 임시 행 삭제 + `EXPIRED` 예약 | 작업자 삭제 |
| 글 삭제(P-6) | soft delete만. 첨부 행·객체 유지 | 공개 읽기만 404 |

## 5. 삭제 작업자와 복구

- `PostImageMaintenance`(스케줄러 `app.post-image.maintenance`, 기본 1분·100건, 저장소가 꺼져 있으면 아무것도 안 함). 여러 인스턴스는 `FOR UPDATE SKIP LOCKED`로 나눠 갖는다.
- 가져가기(한 트랜잭션): 같은 `object_key`를 참조하는 `post_image` 행이 있으면 **객체를 지우지 않고** 항목만 버린다. 아니면 `attempts+1`, 5분 임대 → 커밋 → R2 DELETE(없는 키도 성공) → 항목 삭제. 실패 시 `last_error`와 지수 백오프(2^attempts분, 최대 6시간)로 무한 재시도.
- 업로드 커밋 결과가 불확실해도 안전하다: 예약 소비와 행 INSERT가 원자적이라 "참조 행"과 "삭제 예약" 중 정확히 하나만 남고, 작업자는 참조가 없을 때만 지운다. 업로드가 1시간을 넘겨 작업자가 예약을 먼저 가져가면 업로드는 503으로 끝나고 참조를 만들지 않는다.

## 6. 남은 일

- 회원당 동시 임시 업로드 수·업로드 빈도 제한 없음(남용 방지 정책 필요).
- 이미지 디코딩·EXIF(GPS) 제거 없음.
- 실패가 계속되는 삭제 항목의 알림·사망 처리 없음(`last_error`·`attempts`로 조회).
- 실제 R2 버킷(비공개, 공개 접근 끔)·토큰·스테이징 확인은 범위 밖. 단일 버킷 전환 순서·공개 경계: `../deployment/SCRUM-32-private-bucket-delivery.md`.
