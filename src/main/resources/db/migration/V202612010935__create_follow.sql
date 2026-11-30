-- 팔로우 관계 (W23, SCRUM-37 스키마만, 35 API 명세 v2 M-10~M-13·M-6 탈퇴 처리, 16 삭제 정책, 41-6 DB 네이밍)
-- W06 member(V202611301000)에만 의존한다. API·서비스·JPA는 이 마이그레이션의 범위가 아니다.
--
-- 행 하나 = follower_member_id가 followee_member_id를 팔로우하는 유효 관계.
--  * 팔로우 해제(M-13)와 탈퇴(M-6)는 행을 물리 삭제(hard delete)한다. 해제 이력·soft delete 컬럼을 두지 않는다.
--  * 회원은 soft delete(status = WITHDRAWN)라 member 행이 남는다. 탈퇴 트랜잭션이 양방향 관계 행을 지운다.
--  * FK에 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE가 없으므로 member 물리 삭제는
--    관계 행이 남아 있으면 실패하며, 자기 팔로우 CHECK도 참조 동작이 없는 FK 컬럼이라 MySQL에서 허용된다.
-- 개수(D32 followerCount·followingCount)는 비정규화 컬럼 없이 관계 행을 COUNT한다. 자세한 기준은 docs/db/follow.md.
-- 목록 정렬 방식(D14 팔로잉 탭 커서/번호)은 미확정이며, 두 방식이 공통으로 쓰는 (created_at, id) 순서만 인덱스로 지원한다.
-- 시간 컬럼은 KST DATETIME(6)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

CREATE TABLE follow (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    follower_member_id BIGINT      NOT NULL COMMENT '팔로우하는 회원(viewer)',
    followee_member_id BIGINT      NOT NULL COMMENT '팔로우 대상 회원(M-12 경로의 memberId)',
    created_at         DATETIME(6) NOT NULL COMMENT '관계 생성 시각. 팔로워·팔로잉 목록 정렬 기준',
    updated_at         DATETIME(6) NOT NULL COMMENT '41-6 공통 컬럼. 관계 행은 수정하지 않으므로 created_at과 같다',
    PRIMARY KEY (id),
    CONSTRAINT fk_follow_follower_member FOREIGN KEY (follower_member_id) REFERENCES member (id),
    CONSTRAINT fk_follow_followee_member FOREIGN KEY (followee_member_id) REFERENCES member (id),
    -- 중복 팔로우 차단(ALREADY_FOLLOWING). follower 기준 팔로잉 수·isFollowing 조회도 이 인덱스가 커버한다.
    CONSTRAINT uk_follow_follower_member_id_followee_member_id UNIQUE (follower_member_id, followee_member_id),
    -- 자기 팔로우 차단(CANNOT_FOLLOW_SELF). API는 이 제약 전에 400으로 거부하며 DB는 최종 방어선이다.
    CONSTRAINT ck_follow_not_self CHECK (follower_member_id <> followee_member_id),
    -- M-11 팔로워 목록과 팔로워 수: followee 기준, 관계 생성 순서(created_at DESC, id DESC).
    INDEX idx_follow_followee_member_id_created_at_id (followee_member_id, created_at, id),
    -- M-10 팔로잉 목록: follower 기준, 관계 생성 순서. D14 결정(커서/번호)과 무관하게 같은 정렬을 쓴다.
    INDEX idx_follow_follower_member_id_created_at_id (follower_member_id, created_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
