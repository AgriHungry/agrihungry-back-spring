# 챌린지 (SCRUM-112, 과제 명세 F1312·F1313)

근거: Notion 35 API 명세 6-2(CH-1~CH-11), 41-6 DB 네이밍. 마이그레이션은 [`V202612091000__create_challenge.sql`](../../src/main/resources/db/migration/V202612091000__create_challenge.sql) 하나이며 테이블 네 개를 만든다. 통합 ERD의 컬럼·제약·개수는 [erd.md](erd.md) §5.1.2·§6이다.
BE(SCRUM-112, PR #113, 인증 사진 저장소 수정 PR #114)와 FE 화면(SCRUM-113·114)을 구현해 운영에 반영했다(2026-12-09). 화면은 [화면 설계서 1.1.1](../design/screen-design.md#111-챌린지-화면-시안-ch-m)이다. 가격 맞히기(`PRICE_GUESS`)의 동작, 달성 알림, 챌린지 수정 API, 다른 회원의 인증·순위 보기는 범위 밖이다.

## 1. 테이블

| 테이블 | 한 행 | 핵심 |
| --- | --- | --- |
| `challenge` | 챌린지 하나 | `type`(1단계는 `CHECKIN`만 받고 `PRICE_GUESS`·`item_id`·`region_id`는 2단계 예약), `start_date`·`end_date`(KST, 양끝 포함), `goal_count`, `image_key`(공개 저장소, 인덱스 `idx_challenge_image_key`), `deleted_at`(soft delete) |
| `challenge_participation` | 한 회원의 한 챌린지 참여 | `UNIQUE (challenge_id, member_id)`, `joined_at`, `quit_at`(NULL이면 참여 중) |
| `challenge_checkin` | 하루 1회 인증 | `UNIQUE (participation_id, checkin_date)`, `memo`, `image_key`(비공개 저장소, 아래 "인증 사진 저장소 선택", 인덱스 `idx_challenge_checkin_image_key`) |
| `challenge_image_cleanup` | 지울 객체 하나 | `storage`(PUBLIC·PRIVATE = 어느 저장소 객체인가, 아래), `object_key` 유일, `attempts`, `next_attempt_at` |

저장하지 않는 값: 챌린지 상태(`UPCOMING`·`ONGOING`·`ENDED`), 내 상태(`JOINED`·`COMPLETED`·`FAILED`·`QUIT`), 참여자 수, 인증 수. 모두 조회할 때 KST 오늘 날짜와 행 수로 계산한다.

- 챌린지 상태: 오늘 < 시작일이면 UPCOMING, 시작일 ≤ 오늘 ≤ 종료일이면 ONGOING, 오늘 > 종료일이면 ENDED.
- 내 상태는 QUIT → COMPLETED → FAILED → JOINED 순서로 판정한다. 그만뒀으면 QUIT, 인증 수 ≥ 목표면 COMPLETED, 챌린지가 끝났는데 미달이면 FAILED, 나머지는 JOINED. 삭제된 챌린지는 상태가 ENDED로 보이므로 그만두지 않았고 미달이면 FAILED다.
- 참여자 수는 그만두지 않았고 탈퇴하지 않은 회원의 참여 행 수다(탈퇴는 참여 행을 지우므로 자연히 빠진다).
- 목록 정렬은 시작일 내림차순, 같으면 ID 내림차순이다(`idx_challenge_start_date_id`). 페이지는 1부터, 기본 20, 최대 100.

## 2. 삭제·보관

모든 FK는 `ON DELETE`·`ON UPDATE` 절이 없어 참조 중인 부모의 삭제를 거부한다.

| 사건 | 처리 |
| --- | --- |
| 챌린지 삭제(CH-4) | `deleted_at`을 채운다. 참여·인증 행은 남는다. CH-2에서 빠지고 CH-3·CH-5·CH-6·CH-8~CH-11은 `CHALLENGE_NOT_FOUND`다. CH-7에는 `deleted: true`, `status: ENDED`로 남는다. 대표 이미지는 `image_key`를 비우고 정리 대기열에 넣는다(CH-7의 `imageUrl`은 null). 참여자의 인증 사진도 같은 트랜잭션에서 정리 대기열(사진이 들어 있는 저장소 값)에 넣고 `challenge_checkin.image_key`를 NULL로 비운다(인증 행·메모는 남아 CH-7의 인증 수는 그대로다). 인증 사진의 저장소 삭제는 요청 안에서 하지 않고 스케줄러가 한다 |
| 그만두기(CH-6) | 행을 지우지 않고 `quit_at`을 채운다. 다시 참여(CH-5)하면 같은 행의 `quit_at`을 비워 이전 인증을 잇는다. `joined_at`은 바꾸지 않는다 |
| 회원 탈퇴(M-6) | 같은 트랜잭션에서 그 회원의 인증·참여 행을 hard delete하고 인증 사진을 정리 대기열(사진이 들어 있는 저장소 값)에 넣는다. 락 순서(회원 `FOR UPDATE` 먼저)와 트랜잭션 구조는 그대로다. 인증 사진은 기록만 하고 저장소 삭제는 스케줄러가 한다(프로필 이미지 1장만 커밋 뒤 바로 지운다). 그 회원이 등록한 챌린지는 건드리지 않는다 |
| 인증 삭제(CH-11)·사진 교체·`removeImage` | 이전 사진을 정리 대기열에 넣고 커밋 뒤 지운다 |

## 3. 동시성

- 락 순서는 회원(`FOR SHARE`) → 챌린지(`FOR SHARE`) → 참여(`FOR UPDATE`) → 인증이다. 탈퇴는 회원 `FOR UPDATE`를 먼저 잡으므로 같은 순서다.
- 참여(CH-5)는 `INSERT ... ON DUPLICATE KEY UPDATE`로 같은 행을 되살린다. 같은 회원의 동시 요청이 모두 200이고 행은 하나다.
- 같은 날 두 번째 인증은 `uk_challenge_checkin_participation_id_checkin_date`가 최종 방어선이다. 위반은 `ALREADY_CHECKED_IN`(409)이 되고 500으로 새지 않는다.
- 목록(CH-2·CH-7)은 N+1 없이 한 쿼리로 읽는다. 내 참여는 `LEFT JOIN`, 참여자 수는 상관 서브쿼리(그만두지 않은 활성 회원만)이고, 내 인증 수·오늘 인증 여부도 같은 쿼리에서 센다.

## 4. 이미지

| 대상 | 저장소 | 키 | 읽는 법 |
| --- | --- | --- | --- |
| 대표 이미지 | 공개 `ImageStorage` | `challenge-images/{uuid}.{ext}` | 공개 접두어 + 키. `app.image-delivery.base-url`이 있으면 `/api/v1/challenge-images/{challengeId}/{uuid.ext}`가 DB 확인 뒤 내려준다 |
| 인증 사진 | 비공개 저장소(`PostImageStorage`, 없으면 비공개 전달 구성의 `ImageStorage`) | `challenge-checkins/{participationId}/{uuid}.jpg` | 본인만: `GET /api/v1/challenges/{c}/checkins/{id}/image`(Bearer). 남의 것은 404 `CHECKIN_NOT_FOUND` |

- 검증은 기존 `ImageUploadValidator`(형식 `INVALID_IMAGE`, 20,000,000바이트 초과 `IMAGE_TOO_LARGE`)다. 대표 이미지는 JPEG·PNG·WebP, **인증 사진은 JPEG·PNG만** 받는다(WebP는 다른 확인보다 먼저 400 `INVALID_IMAGE`, 안내 문구 "JPEG, PNG 사진만 올릴 수 있습니다.").
- 인증 사진 읽기(`GET .../image`)는 DB 조회를 끝낸 뒤 저장소를 읽는다(DB 트랜잭션·커넥션을 잡은 채 저장소를 부르지 않는다). 대표 이미지 전달도 `id`로 `image_key`만 읽는 전용 조회를 쓴다.
- 인증 사진은 서버가 JPEG로 다시 인코딩해 EXIF(위치정보)를 지우고 긴 변을 1,600px로 줄여 저장한다. 디코딩이 몰리면 429, 인증 사진을 넣을 비공개 저장소가 없으면 503 `IMAGE_STORAGE_UNAVAILABLE`이다.
- **인증 사진 저장소 선택**(`CheckinPhotoStorage`, 기동 시 한 번): ① `PostImageStorage`가 설정돼 있으면(`app.post-image.storage` ≠ none) 그것. ② 아니면 `ImageStorage`가 설정돼 있고(`app.image.storage` ≠ none) **그 객체가 공개 URL로 직접 노출되지 않는 구성**, 곧 앱 전달이 켜져 있고(`app.image-delivery.base-url`) 공개 접두어가 비어 있을 때(`app.community.image-base-url`) 그것. ③ 둘 다 아니면 503. 공개 버킷 구성에서는 `ImageStorage`에 인증 사진을 넣지 않는다. 이 구성의 공개 전달(프로필·레거시 게시글·챌린지 대표 이미지)은 DB가 가리키는 키만 내보내고 각자 접두어·파일명 형식을 확인하므로 `challenge-checkins/…` 키는 어떤 공개 경로로도 나가지 않는다(테스트로 확인). 버킷의 공개 접근(r2.dev·custom domain)이 실제로 꺼져 있는지는 앱이 확인할 수 없으므로 운영에서 확인한다. 인증 사진 URL의 origin은 `app.post-image.public-base-url`, 없으면 `app.image-delivery.base-url`이다. 선택은 기동 때 고정이다: 운영 중 `POST_IMAGE_STORAGE`를 켜면 이미 `ImageStorage`에 있는 사진을 읽지 못하므로 먼저 객체를 옮겨야 한다.
- **`challenge_image_cleanup.storage`의 뜻 = "어느 저장소 객체인가"**: `PUBLIC` = `ImageStorage`(프로필·대표 이미지 저장소), `PRIVATE` = `PostImageStorage`. 객체의 공개 여부가 아니다. 대표 이미지는 항상 PUBLIC이고, 인증 사진은 사진이 실제로 들어 있는 저장소를 따른다(`ImageStorage`에 넣었으면 PUBLIC으로 기록한다. 이름이 뜻과 어긋나지만 CHECK(PUBLIC·PRIVATE)를 바꾸지 않으려는 선택이다). 읽기·교체·삭제·챌린지 삭제·탈퇴가 모두 같은 규칙을 쓴다.
- 비공개 방식을 고른 이유: 게시글 비공개 이미지 방식을 재사용해 변경이 작고, 사진이 공개 URL에 노출되지 않는다(메모·사진은 본인 API에서만 내려간다).
- 삭제 대기열은 프로필 이미지 정리와 같은 구조다: 같은 트랜잭션에서 기록 → 커밋 뒤 바로 삭제(한두 개일 때. 챌린지 삭제·탈퇴의 인증 사진은 기록만) → 실패하면 남겨 `ChallengeImageCleanupScheduler`가 백오프로 재시도한다. 스케줄러는 설정되지 않은 저장소(PUBLIC·PRIVATE를 따로 본다)의 항목을 가져가지 않는다. 지우기 전 "지금 이 키를 가리키는 행이 있는가" 확인은 두 `image_key` 인덱스를 쓴다. 설정은 `app.profile-image.cleanup.*`를 함께 쓴다. 저장소 두 곳과 참조 판정이 달라 기존 대기열과 합치지 않고 새 테이블을 두었다.

## 5. 관리자 지정 (`ADMIN_EMAILS`)

CH-1·CH-4는 `@PreAuthorize`로 ADMIN만 허용한다(일반 회원 403 `AUTH_FORBIDDEN`, 비로그인 401).

| 설정 | 동작 |
| --- | --- |
| `app.admin.emails` / 환경변수 `ADMIN_EMAILS` | 쉼표로 구분한 이메일 목록. 기본은 빈 값이며 **비어 있으면 아무것도 바꾸지 않는다**. 가입·로그인과 같은 정규화(공백 제거·소문자)를 쓴다 |
| 기동 시 한 번 | 목록에 있는 활성 회원은 ADMIN, 목록에 없는 ADMIN은 USER가 된다. 가입하지 않은 이메일은 건너뛰고 개수만 **WARN**으로 남긴다(이메일 문자열은 로그에 쓰지 않는다). 가입 때 이메일 소유를 확인하지 않으므로 그 이메일로 먼저 가입한 사람이 다음 기동 때 관리자가 된다 |
| 실행하지 않는 곳 | 가격 적재 전용 실행(`ConditionalOnServiceInstance`가 아닌 곳) |
| 실패 | 로그만 남기고 기동은 계속한다 |

- 역할은 요청마다 DB에서 읽으므로(`AccessAuthenticator`) 역할이 바뀌면 **이미 발급된 토큰·세션에도 다음 요청부터 반영된다. 재로그인이 필요 없다.** 승격 직후 같은 토큰으로 CH-1을 쓸 수 있고, 강등되면 같은 토큰이 403이 된다.
- **운영 규칙**: `ADMIN_EMAILS`에는 이미 가입돼 있고 팀이 소유한 계정의 이메일만 넣는다(미가입 이메일을 미리 적어 두지 않는다). 그 계정이 탈퇴하면 목록에서 먼저 뺀다(탈퇴 뒤 같은 이메일로 다른 사람이 가입할 수 있다).
- 목록에서 뺀다고 해서 ADMIN이 즉시 USER가 되는 것은 아니다. 서비스 인스턴스가 다시 기동할 때 맞춰진다.
- 배포 예시 파일(`.env.example`, `deploy/prod.env.example`)과 `scripts/ci/deploy-stack-check.sh`의 빈 값 허용 목록에 `ADMIN_EMAILS`를 더했다. 운영 값은 이 저장소에 넣지 않는다.

## 6. 오류 코드

| 코드 | 상태 | 언제 |
| --- | --- | --- |
| `CHALLENGE_NOT_FOUND` | 404 | 없거나 삭제된 챌린지 |
| `CHALLENGE_NOT_JOINED` | 404 | 참여한 적 없을 때의 인증 조회(CH-8), 참여한 적 없거나 그만둔 상태에서의 그만두기·인증 작성·수정·삭제. 그만둔 회원도 자기 인증 목록(CH-8)과 사진은 읽을 수 있다(읽기 전용) |
| `CHECKIN_NOT_FOUND` | 404 | 없는 인증, 남의 인증, 다른 챌린지의 인증 ID, 남의 사진 |
| `CHALLENGE_ENDED` | 409 | 종료된 챌린지에 참여·그만두기 |
| `CHALLENGE_NOT_ONGOING` | 409 | 시작 전·종료 후 인증 작성·수정·삭제 |
| `ALREADY_CHECKED_IN` | 409 | 같은 날 두 번째 인증 |

판정 순서: 챌린지 존재(404) → 종료(참여·그만두기, 409) → 참여 여부(404) → 진행 중 여부(인증 작성·수정·삭제, 409). 입력·이미지 오류는 400·413이다.
