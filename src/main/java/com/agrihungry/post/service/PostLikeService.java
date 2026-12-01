package com.agrihungry.post.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.post.dto.LikeResult;
import com.agrihungry.post.repository.PostLikeJdbcRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 게시글 좋아요(P-7)·취소(P-8).
 *
 * <p>한 트랜잭션에서 (1) 요청 회원 행 {@code FOR SHARE}(ACTIVE가 아니면 401 {@code AUTH_UNAUTHORIZED}) → (2) 게시글 행 {@code FOR SHARE}(삭제·없음 404
 * {@code POST_NOT_FOUND}) → (3) {@code post_like} 쓰기 순서다. 회원 → 게시글 순서는 게시글·댓글 쓰기와 같아 잠금 순환이 없다. 게시글 삭제({@code FOR UPDATE})와
 * 직렬화되므로 삭제가 커밋된 글에는 좋아요가 새로 생기지 않는다. 중복은 {@code uk_post_like_post_member}가 막고 409 {@code ALREADY_LIKED}로 바꾼다.
 *
 * <p>자기 글 좋아요는 명세가 막지 않아 허용한다(팀 확인 전 가안). 좋아요 알림은 알림 종류(§6)에 없어 만들지 않는다.
 */
@Service
@RequiredArgsConstructor
public class PostLikeService {

    private final PostLikeJdbcRepository likes;
    private final Clock clock;

    @Transactional
    public LikeResult like(long memberId, long postId) {
        lockActiveMemberAndLivePost(memberId, postId);
        try {
            likes.insert(postId, memberId, LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.ALREADY_LIKED);
        }
        return new LikeResult(postId, true, likes.count(postId));
    }

    @Transactional
    public void unlike(long memberId, long postId) {
        lockActiveMemberAndLivePost(memberId, postId);
        if (likes.delete(postId, memberId) == 0) {
            throw new BusinessException(ErrorCode.LIKE_NOT_FOUND);
        }
    }

    private void lockActiveMemberAndLivePost(long memberId, long postId) {
        if (!"ACTIVE".equals(likes.lockMemberStatus(memberId))) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        if (!likes.lockLivePost(postId)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
    }
}
