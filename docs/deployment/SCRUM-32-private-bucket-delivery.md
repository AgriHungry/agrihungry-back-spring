# 단일 비공개 R2 버킷과 앱 이미지 전달 (SCRUM-32)

결정(사용자): `agrimate-asset` 버킷 하나를 **비공개**로 쓰고 공개 이미지는 앱 경로로 전달한다. r2.dev 공개 URL은 비활성, custom domain은 없다.

> 이 문서의 어떤 절차도 실제 R2·운영 서버·기존 DB에 실행하지 않았다. 코드는 가짜 HTTP 클라이언트·메모리 저장소·임시 MySQL로만 검증했다. 실제 R2 확인(§6)은 별도 실행이다.

> 후속 결과 (2026-12-23 기준): 위 "실제 R2·운영 서버에 실행하지 않았다"는 구현 시점의 기록이다. 이후 실제 R2 격리 확인이 있었고([SCRUM-27 R2 탈퇴 확인](../verification/SCRUM-27-r2-withdrawal.md), 2026-12-05), 운영에서는 2026-12-17 QA에서 프로필 이미지 업로드·교체·삭제와 게시글 이미지가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 1-14, 6-3). §6 항목별 결과와 운영에서 이미지 저장소를 켠 날짜·실제 설정 값은 기록을 찾지 못했다.

## 1. 설정

| 환경 변수 | 목표 값 |
| --- | --- |
| `IMAGE_STORAGE` / `POST_IMAGE_STORAGE` | `r2` / `r2` |
| `R2_BUCKET` / `POST_IMAGE_R2_BUCKET` | 둘 다 `agrimate-asset` |
| `R2_*`·`POST_IMAGE_R2_*`의 계정·키 | 이 버킷 Object Read & Write 토큰(비밀 값은 호스트에서만) |
| `IMAGE_DELIVERY_BASE_URL` | API 서버 공개 origin(예: `https://api.agrimate.site`) — **새 설정** |
| `POST_IMAGE_PUBLIC_BASE_URL` | 같은 API origin |
| `COMMUNITY_IMAGE_BASE_URL` | **비움** |

기동 거부(fail-closed):

- `IMAGE_DELIVERY_BASE_URL`과 `COMMUNITY_IMAGE_BASE_URL`을 함께 지정.
- 프로필·게시글 저장소가 같은 R2 엔드포인트·버킷인데 `IMAGE_DELIVERY_BASE_URL`이 없음.

앱은 **버킷의 공개 접근이 실제로 꺼졌는지 확인하지 못한다.** r2.dev가 켜져 있으면 키를 아는 사람은 앱을 거치지 않고 임시·삭제 객체까지 읽을 수 있다.

## 2. 공개 경계

버킷 객체를 읽는 경로는 셋뿐이며 모두 매 요청 DB 상태를 먼저 확인한다. 객체 키를 아는 것만으로는 아무것도 읽지 못한다.

| 경로 | 인증 | 200 조건 |
| --- | --- | --- |
| GET `/api/v1/profile-images/{memberId}/{file}` (새 경로) | 없음 | 앱 전달 켜짐 + `{file}`이 **활성 회원의 현재** `profile_image_key` 파일명. 교체·해제·탈퇴·고아·다른 회원 경로는 404 |
| GET `/api/v1/post-images/{imageId}/content` | 없음 | 삭제되지 않은 게시글에 첨부된 `PRIVATE`. `LEGACY_PUBLIC` 첨부는 앱 전달이 켜졌을 때만. 임시·삭제된 글은 404 |
| GET `/api/v1/post-images/{imageId}/preview` | Bearer, 업로더 본인 | 만료 전 임시 `PRIVATE`만. `private, no-store` |

- 공개 응답: `Cache-Control: public, no-cache` + `ETag`. 304도 DB 확인을 통과해야 한다. 이미 브라우저에 받은 사본은 회수할 수 없다.
- `Content-Type`은 JPEG·PNG·WebP만이다. 게시글 `PRIVATE`는 업로드 때 판정해 DB에 둔 값, 프로필·레거시는 객체 앞부분 시그니처로 매번 판정한다(객체의 선언 Content-Type·확장자는 믿지 않음). 공통 헤더 `nosniff`, `Content-Security-Policy: default-src 'none'; sandbox`, `Cross-Origin-Resource-Policy: cross-origin`, `Content-Disposition: inline`(파일명에 객체 키 없음).
- 오류: 404 `IMAGE_NOT_FOUND`(대상 아님·객체 없음·이미지 아님·크기 초과), 503 `IMAGE_STORAGE_UNAVAILABLE`(저장소 실패·미설정).
- 자원: 본문은 스트림으로 전달한다. 프로필·레거시는 길이가 0이거나 `app.image.max-bytes`(20,000,000)를 넘으면 내보내지 않는다. R2 연결·소켓·호출 제한 시간은 기존 설정을 쓴다.

## 3. 이전 URL 호환

DB 마이그레이션은 없고 기존 행을 고치거나 객체를 지우지 않는다.

| 데이터 | 앱 전달을 켠 뒤 |
| --- | --- |
| `member.profile_image_key`가 있는 행 | 저장된 과거 공개 URL과 무관하게 읽을 때 앱 URL을 만든다 |
| `profile_image_key`가 없고 `profile_image_url`만 있는 행 | 저장 URL을 그대로 내린다(서비스 객체인지 알 수 없음). **과거 r2.dev 주소라면 r2.dev를 끈 뒤 깨진다** |
| `post_image.storage = LEGACY_PUBLIC` 첨부 | `url`이 앱 content 경로가 되고 **프로필 저장소(`R2_BUCKET`)** 에서 `object_key`(앞 `/` 제거)로 읽는다 |
| 클라이언트·외부에 저장된 과거 r2.dev 링크 | 앱이 리다이렉트할 수 없다. r2.dev를 끄면 동작하지 않는다 |

## 4. 전환 전 조사 (읽기 전용, DB 담당자가 실행)

```sql
SELECT status, profile_image_key IS NOT NULL AS owned_key,
       SUBSTRING_INDEX(SUBSTRING_INDEX(profile_image_url, '/', 3), '/', -1) AS url_host, COUNT(*) AS members
  FROM member
 WHERE profile_image_url IS NOT NULL OR profile_image_key IS NOT NULL
 GROUP BY status, owned_key, url_host;

SELECT storage, post_id IS NULL AS temporary, COUNT(*) AS images FROM post_image GROUP BY storage, temporary;

SELECT id, post_id, object_key FROM post_image WHERE storage = 'LEGACY_PUBLIC';
```

- `owned_key = 0`이면서 `url_host`가 과거 버킷 주소인 행이 있으면 r2.dev를 끄기 전에 처리 방법을 정한다. 이 코드는 URL에서 키를 추측해 채우지 않는다.
- 과거 객체가 `agrimate-asset`이 아닌 버킷에 있으면 §5의 1단계 복사가 필요하다.

## 5. 전환 순서

공개 접근이 켜진 버킷에 임시 게시글 객체가 들어가는 구간을 만들지 않는 순서다.

1. §4 조사. 과거 객체가 다른 버킷에 있으면 **같은 키로** `agrimate-asset`에 복사하고 개수·크기를 대조한다. 원본은 지우지 않는다. 게시글 이미지를 이미 별도 비공개 버킷에서 켰다면 `post-images/`도 같은 방식으로, 업로드를 멈춘 상태에서 복사한다.
2. `agrimate-asset`의 r2.dev가 아직 켜져 있으면 `POST_IMAGE_STORAGE`는 이 버킷으로 켜지 않는다. 이미 이 버킷에 임시 게시글 객체가 있다면 이 순서를 따르지 말고 r2.dev부터 끈다(그동안 과거 공개 URL 이미지는 깨진다).
3. 새 앱 배포: `IMAGE_STORAGE=r2`, `R2_BUCKET=agrimate-asset`, `IMAGE_DELIVERY_BASE_URL` 지정, `COMMUNITY_IMAGE_BASE_URL` 비움. 응답의 이미지 URL이 앱 경로이고 200인지 확인한다.
4. r2.dev를 끄고(custom domain 없음 확인) 과거 공개 URL과 임의 객체 URL이 읽히지 않는지 확인한다.
5. 게시글 이미지 켜기: `POST_IMAGE_STORAGE=r2`, `POST_IMAGE_R2_BUCKET=agrimate-asset`, `POST_IMAGE_PUBLIC_BASE_URL`.

**롤백**: 이전 앱은 같은 버킷 구성에서 기동을 거부하고 프로필 앱 경로가 없다. 전환 뒤 업로드한 회원의 `profile_image_url`에는 앱 URL이 저장돼 있어 이전 앱에서는 404다(`profile_image_key`는 남는다). 롤백하려면 `POST_IMAGE_STORAGE=none`으로 내려야 한다. **임시 객체가 있는 버킷의 r2.dev는 롤백 중에도 다시 켜지 않는다.**

## 6. 남은 실제 검증과 한계

자동 검증의 범위는 전달 설정에 따라 다르다.

| 상태 | 확인하는 것 | 확인하지 않는 것 |
| --- | --- | --- |
| 켬(`IMAGE_DELIVERY_BASE_URL` 지정) | Java 테스트: URL 생성·공개 판정·설정 거부(단위), SQL·HTTP 경로(`ImageDeliveryIntegrationTest`, Docker가 있는 환경의 `ci`, 메모리 저장소·임시 MySQL) | 컨테이너 이미지·compose·Caddy로 켠 상태의 기동과 전달, 실제 R2, 켠 상태에서의 롤백 |
| 끔(빈 값, 예시 기본값) | Java 테스트(`application-test.yml`의 기본값이 꺼짐), 격리 컨테이너 점검 `deploy-stack`·`https-stack`·`restore`·`app-rollback`(저장소 none). 빈 값 전달은 `deploy-stack`·`app-rollback`이, 전달 경로의 404는 `app-rollback`만 본다 | 이미지 업로드·전달 |

격리 컨테이너 점검의 통과는 켠 상태가 동작한다는 근거가 아니다.

실제 R2에서 확인할 것(미실행):

- 토큰으로 `agrimate-asset`의 PUT·GET·DELETE, GET 응답의 `Content-Length`, 없는 키의 `NoSuchKey` 처리.
- r2.dev 비활성·custom domain 없음 상태에서 익명 읽기가 불가능한지.
- 배포된 API(Caddy 경유)에서 프로필 업로드→앱 URL 200→교체 뒤 이전 URL 404, 게시글 임시 미리보기(Bearer)→첨부→content 200→글 삭제 404.
- FE origin에서 `<img>` 표시와 임시 미리보기 fetch→blob.

한계:

- 공개 전달에 요청 빈도·동시성 제한이 없다. 모든 조회가 앱 스레드·대역폭과 R2 읽기 요청을 쓴다. 304를 제외하면 `HEAD`도 객체를 연다.
- 이미지 디코딩·EXIF(GPS) 제거가 없어 업로드한 메타데이터가 그대로 공개된다(D11 미결).
- 고아 객체 정리, 탈퇴 시 객체 삭제(M-6)는 범위 밖이다. 비공개 버킷에서 고아 객체는 앱으로 읽히지 않는다.
