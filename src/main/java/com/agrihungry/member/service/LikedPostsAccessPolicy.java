package com.agrihungry.member.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

/**
 * 좋아요한 글 목록(M-9)의 공개 권한 검사. API v2는 목록 조회와 공개 권한 검사를 분리하고 기본 권한을 <b>본인 전용</b>으로 둔다.
 *
 * <p>현재는 공개 설정 UI와 공개 조회 경로가 범위 밖이므로 소유자 본인만 허용한다. 이후 공개 설정이 생기면 새 공개 경로(예: 타인의 좋아요한 글)가 이 검사만 바꿔
 * 재사용할 수 있다. 공개 설정의 저장 위치·기본값은 정해지지 않았다(팀 확인).
 */
@Component
public class LikedPostsAccessPolicy {

    /**
     * @param viewerId 로그인한 조회자. 게스트는 {@code null}
     * @param ownerId 좋아요 목록의 주인
     */
    public void check(Long viewerId, long ownerId) {
        if (viewerId == null) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        if (viewerId != ownerId) {
            throw new BusinessException(ErrorCode.AUTH_FORBIDDEN);
        }
    }
}
