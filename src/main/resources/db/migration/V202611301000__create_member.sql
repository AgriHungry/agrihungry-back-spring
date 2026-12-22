-- 회원 (W06, 35 API 명세 v2 §1·§2, 16 회원·인증, 41-6 DB 네이밍)
-- 탈퇴는 soft delete(status = WITHDRAWN). 이메일·닉네임 유일성은 활성 회원에만 적용한다.
-- MySQL은 부분 인덱스가 없으므로 활성일 때만 값을 갖는 생성 컬럼에 UNIQUE를 건다(NULL은 중복 허용).
-- 따라서 탈퇴 직후 같은 이메일·닉네임으로 새 회원(새 id)을 만들 수 있다.
CREATE TABLE member (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    email             VARCHAR(255) NOT NULL COMMENT '로그인·연락 이메일. 서비스에서 소문자로 정규화해 저장',
    email_verified_at DATETIME(6)  NULL COMMENT '서비스가 소유권을 확인한 시각. 소셜 탈퇴 재확인 메일 발송 기준(M-18)',
    password_hash     VARCHAR(255) NULL COMMENT 'DelegatingPasswordEncoder 해시({bcrypt}...). 소셜 전용 계정은 NULL',
    nickname          VARCHAR(12)  NOT NULL COMMENT '한글 완성형·영문·숫자 2~12자',
    bio               VARCHAR(255) NULL COMMENT '자기소개. 허용 문자·최대 길이는 팀 확인 후 조정',
    profile_image_url VARCHAR(512) NULL,
    role              VARCHAR(20)  NOT NULL COMMENT 'USER, ADMIN',
    status            VARCHAR(20)  NOT NULL COMMENT 'ACTIVE, WITHDRAWN',
    auth_version      INT          NOT NULL DEFAULT 0 COMMENT '비밀번호 재설정 등 전체 세션 무효화 시 증가. Redis 세션의 값과 비교',
    withdrawn_at      DATETIME(6)  NULL,
    active_email      VARCHAR(255) GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN email END) STORED,
    active_nickname   VARCHAR(12)  GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN nickname END) STORED,
    created_at        DATETIME(6)  NOT NULL,
    updated_at        DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_member_active_email UNIQUE (active_email),
    CONSTRAINT uk_member_active_nickname UNIQUE (active_nickname),
    CONSTRAINT ck_member_role CHECK (role IN ('USER', 'ADMIN')),
    CONSTRAINT ck_member_status CHECK (
        (status = 'ACTIVE' AND withdrawn_at IS NULL)
        OR (status = 'WITHDRAWN' AND withdrawn_at IS NOT NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
