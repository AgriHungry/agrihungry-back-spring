-- 프로필 이미지 객체 키 (W18, SCRUM-32, 35 API 명세 v2 M-3·M-4)
-- M-3(교체)·M-4(해제)가 이전 저장소(R2) 객체를 지우려면 URL이 아닌 객체 키가 필요하다.
-- profile_image_url은 기존 읽기 경로(M-1·M-7·작성자 요약·댓글·알림·검색)가 그대로 쓰는 공개 URL이며 업로드 시 같은 트랜잭션에서 함께 채운다.
-- profile_image_key가 NULL인데 profile_image_url만 있는 행(이 마이그레이션 이전 값, 외부 URL)은 서비스가 만든 객체가 아니므로 삭제 대상이 아니다.
-- 임시 업로드 메타데이터·정리 주기·R2/DB 복구(D11)는 여기서 정하지 않는다.
ALTER TABLE member
    ADD COLUMN profile_image_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL
        COMMENT '서비스가 업로드한 프로필 이미지 객체 키(대소문자 구분). NULL이면 소유 객체 없음'
        AFTER profile_image_url;
