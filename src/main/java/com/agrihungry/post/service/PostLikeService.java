package com.agrihungry.post.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.post.dto.LikeResult;
import com.agrihungry.post.repository.PostLikeJdbcRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 게시글 좋아요(P-7)·취소(P-8).
 *
 * <p>한 트랜잭션에서 (1) 요청 회원 행 {@code FOR SHARE}(ACTIVE가 아니면 401 {@code AUTH_UNAUTHORIZED}) → (2) 게시글 행 {@code FOR SHARE}(삭제·없음 404
 * {@code POST_NOT_FOUND}) → (3) {@code post_like} 쓰기 순서다. 회원 → 게시글 순서는 게시글·댓글 쓰기와 같아 잠금 순환이 없다. 게시글 삭제({@code FOR UPDATE})와
 * 직렬화되므로 삭제가 커밋된 글에는 좋아요가 새로 생기지 않는다. 중복은 {@code uk_post_like_post_member}가 막고 409 {@code ALREADY_LIKED}로 바꾼다.
 *
 * <p>같은 회원·같은 글의 P-8 DELETE가 행을 X 잠그는 동안 P-7 INSERT 여러 건이 중복 키 S 잠금을 기다리다가, DELETE 커밋 뒤 함께 삽입 의도 잠금을 요청하면
 * InnoDB 교착(1213)이 날 수 있다. CI에서 이 경합 중 {@code INSERT INTO post_like} 교착을 관찰했고, 위 경로는 그 관찰에 대한 해석이다. 교착 희생 트랜잭션은 InnoDB가 전부 롤백하므로 {@link DeadlockRetryTransaction}이 <b>새 트랜잭션</b>에서 잠금
 * 순서부터 다시 실행한다. 재시도는 커밋된 현재 상태를 다시 읽어 201/409/204/404를 정하므로 롤백된 시도의 결과를 응답하지 않는다. 회원 행을 {@code FOR UPDATE}로
 * 바꿔 직렬화하는 방법은 쓰지 않는다: 댓글 알림 수신자 {@code FOR SHARE}·게시글 삭제와 새 잠금 대기 순환을 만들 수 있어서다.
 *
 * <p>자기 글 좋아요는 명세가 막지 않아 허용한다(팀 확인 전 가안). 좋아요 알림은 알림 종류(§6)에 없어 만들지 않는다.
 */
@Service
@RequiredArgsConstructor
public class PostLikeService {

    private final PostLikeJdbcRepository likes;
    private final Clock clock;
    private final DeadlockRetryTransaction tx;

    public LikeResult like(long memberId, long postId) {
        return tx.execute("post-like", () -> likeOnce(memberId, postId));
    }

    public void unlike(long memberId, long postId) {
        tx.run("post-unlike", () -> unlikeOnce(memberId, postId));
    }

    private LikeResult likeOnce(long memberId, long postId) {
        lockActiveMemberAndLivePost(memberId, postId);
        try {
            likes.insert(postId, memberId, LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.ALREADY_LIKED);
        }
        return new LikeResult(postId, true, likes.count(postId));
    }

    private void unlikeOnce(long memberId, long postId) {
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
