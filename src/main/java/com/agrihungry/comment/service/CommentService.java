package com.agrihungry.comment.service;

import com.agrihungry.comment.dto.CommentResponse;
import com.agrihungry.comment.dto.CommentResponse.Mention;
import com.agrihungry.comment.mapper.CommentMapper;
import com.agrihungry.comment.mapper.CommentMapper.KeyedComment;
import com.agrihungry.comment.mapper.CommentMapper.LiveComment;
import com.agrihungry.comment.mapper.CommentMapper.MemberLock;
import com.agrihungry.comment.mapper.CommentMapper.MentionRow;
import com.agrihungry.comment.repository.CommentReader;
import com.agrihungry.comment.repository.CommentReader.CommentRow;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.global.idempotency.IdempotencyKeys;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.notification.service.NotificationWriter;
import com.agrihungry.post.domain.Viewer;
import com.agrihungry.post.dto.PostResponses.AuthorSummary;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 댓글·언급(W20, R-1~R-4). 댓글은 1단계이며 {@code createdAt ASC, commentId ASC}로 정렬한다.
 *
 * <ul>
 *   <li>삭제·없는 게시글의 댓글 목록·작성·삭제는 404 {@code POST_NOT_FOUND}(게시글 하위 접근 404).
 *   <li>삭제는 soft delete이며 목록에서 자리를 유지한다(페이지 {@code totalElements}에 포함, 게시글 {@code commentCount}에서 제외).
 *   <li>언급 ID는 중복을 한 번만 처리하고 요청 순서를 유지한다. 미존재·탈퇴 회원이 하나라도 있으면 404 {@code MEMBER_NOT_FOUND}이며 아무것도 저장하지 않는다.
 *   <li>쓰기는 W16과 같이 작성 회원 행을 공유 잠금으로 읽어 활성·최신 역할을 확인한다(JWT의 역할을 믿지 않는다). 탈퇴했으면 401 {@code AUTH_UNAUTHORIZED}.
 *   <li>알림(MENTION·COMMENT, W35)은 {@link NotificationWriter}가 같은 트랜잭션에서 저장한다. 댓글 저장이 롤백되면 알림도 남지 않는다.
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CommentService {

    static final String WITHDRAWN_NICKNAME = "탈퇴한 회원";

    private final CommentMapper comments;
    private final CommentReader reader;
    private final NotificationWriter notifications;
    private final Clock clock;

    /** R-1. 게시글 확인·건수·페이지·언급을 한 읽기 트랜잭션(같은 스냅샷)에서 읽는다. */
    @Transactional(readOnly = true)
    public PageResponse<CommentResponse> list(long postId, Viewer viewer, PageParams page) {
        if (!comments.livePostExists(postId)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        long total = comments.count(postId);
        long offset = (long) (page.page() - 1) * page.size();
        List<CommentResponse> content = List.of();
        if (offset < total) {
            List<CommentRow> rows = reader.page(postId, page.size(), offset);
            content = toResponses(rows, viewer);
        }
        return PageResponse.from(new PageImpl<>(content, PageRequest.of(page.page() - 1, page.size()), total));
    }

    /** R-2. 잠금 순서: 작성 회원 → 게시글 → 언급 회원. */
    @Transactional
    public CommentResponse create(long memberId, long postId, String content, List<Long> mentionMemberIds) {
        return create(memberId, postId, content, mentionMemberIds, null);
    }

    /**
     * 키가 있고 이 회원이 그 키로 이미 만든 댓글이 있으면 아무것도 쓰지 않고 그 댓글의 현재 상태를 돌려준다(본문은 비교하지 않음). 그 댓글이 다른 게시글 것이면 400
     * {@code INVALID_INPUT}, 삭제됐으면 404 {@code COMMENT_NOT_FOUND}다. 조회는 언급 대상 검사보다 먼저다(첫 요청 뒤 언급 대상이 탈퇴해도 첫 결과를 돌려준다).
     */
    @Transactional
    public CommentResponse create(
            long memberId, long postId, String content, List<Long> mentionMemberIds, String idempotencyKey) {
        Viewer actor = activeActor(memberId);
        if (!comments.lockLivePost(postId)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        if (idempotencyKey != null) {
            Optional<KeyedComment> existing = comments.selectByIdempotencyKey(memberId, idempotencyKey);
            if (existing.isPresent()) {
                return replay(existing.get(), postId, actor);
            }
        }
        if (!mentionMemberIds.isEmpty()
                && new HashSet<>(comments.lockActiveMembers(mentionMemberIds)).size() != mentionMemberIds.size()) {
            throw new BusinessException(ErrorCode.MEMBER_NOT_FOUND);
        }
        LocalDateTime now = now();
        long commentId = comments.insertComment(postId, memberId, content, now, idempotencyKey);
        comments.insertMentions(commentId, mentionMemberIds, now);
        notifications.commentCreated(memberId, postId, commentId, mentionMemberIds, now);
        CommentRow row = reader.find(commentId).orElseThrow();
        return toResponses(List.of(row), actor).get(0);
    }

    private CommentResponse replay(KeyedComment existing, long postId, Viewer actor) {
        if (existing.postId() != postId) {
            throw new InvalidRequestException(IdempotencyKeys.HEADER, "다른 게시글의 댓글에 이미 사용한 키입니다.");
        }
        if (existing.deleted()) {
            throw new BusinessException(ErrorCode.COMMENT_NOT_FOUND);
        }
        CommentRow row = reader.find(existing.id()).orElseThrow();
        return toResponses(List.of(row), actor).get(0);
    }

    /** R-3. 작성자 또는 ADMIN. 잠금 순서: 작성 회원 → 게시글 → 댓글. */
    @Transactional
    public void delete(long memberId, long postId, long commentId) {
        Viewer actor = activeActor(memberId);
        if (!comments.lockLivePost(postId)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        LiveComment comment = comments.lockLiveComment(postId, commentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COMMENT_NOT_FOUND));
        if (comment.memberId() != memberId && actor.role() != MemberRole.ADMIN) {
            throw new BusinessException(ErrorCode.AUTH_FORBIDDEN);
        }
        LocalDateTime now = now();
        comments.softDelete(commentId, now.isBefore(comment.createdAt()) ? comment.createdAt() : now);
    }

    /**
     * R-4. 작성자 본인만 수정한다(ADMIN도 불가). 잠금 순서: 작성 회원 → 게시글 → 댓글 → 언급 회원. 언급 목록은 요청 순서로 맞추되 바뀐 뒤쪽만 반영하고(갭 잠금·교착 회피, {@link #replaceMentions}), 본문·언급이 모두 그대로면 {@code updated_at}을
     * 바꾸지 않아 수정됨 표시가 생기지 않는다(게시글 P-5와 같은 규칙). 새로 추가된 언급에만 알림을 저장한다.
     */
    @Transactional
    public CommentResponse update(
            long memberId, long postId, long commentId, String content, List<Long> mentionMemberIds) {
        Viewer actor = activeActor(memberId);
        if (!comments.lockLivePost(postId)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        LiveComment comment = comments.lockLiveComment(postId, commentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COMMENT_NOT_FOUND));
        if (comment.memberId() != memberId) {
            throw new BusinessException(ErrorCode.AUTH_FORBIDDEN);
        }
        if (!mentionMemberIds.isEmpty()
                && new HashSet<>(comments.lockActiveMembers(mentionMemberIds)).size() != mentionMemberIds.size()) {
            throw new BusinessException(ErrorCode.MEMBER_NOT_FOUND);
        }
        List<Long> previous = comments.selectMentionedMemberIds(commentId);
        if (!content.equals(comment.content()) || !mentionMemberIds.equals(previous)) {
            LocalDateTime now = now();
            // updated_at > created_at이 수정 여부의 기준이므로 시계가 뒤처져도 이전 값보다 반드시 커야 한다.
            LocalDateTime floor =
                    comment.updatedAt().isAfter(comment.createdAt()) ? comment.updatedAt() : comment.createdAt();
            LocalDateTime editedAt = now.isAfter(floor) ? now : floor.plus(1, ChronoUnit.MICROS);
            comments.updateContent(commentId, content, editedAt);
            if (!mentionMemberIds.equals(previous)) {
                replaceMentions(commentId, previous, mentionMemberIds, editedAt);
            }
            Set<Long> existing = new HashSet<>(previous);
            List<Long> added = mentionMemberIds.stream()
                    .filter(id -> !existing.contains(id))
                    .toList();
            notifications.commentEdited(memberId, postId, commentId, added, editedAt);
        }
        CommentRow row = reader.find(commentId).orElseThrow();
        return toResponses(List.of(row), actor).get(0);
    }

    /**
     * 언급을 요청 순서({@code comment_mention.id} 순)대로 맞춘다. 이전 목록과 앞쪽이 같은 만큼은 그대로 두고, 이전의 나머지 행만 (comment_id, mentioned_member_id)
     * 유일 키로 한 행씩 지운 뒤 요청의 나머지를 이어서 넣는다. {@code DELETE ... WHERE comment_id = ?}로 통째로 지우면 일치 행이 없을 때 유일 키에 갭 잠금이 걸려, 언급이
     * 없는 서로 다른 두 댓글을 동시에 수정할 때 서로의 INSERT가 상대 갭 잠금을 기다리며 교착한다. 유일 키로 존재하는 행을 지우면 그 행의 레코드 잠금만 걸린다.
     */
    private void replaceMentions(long commentId, List<Long> previous, List<Long> requested, LocalDateTime at) {
        int keep = 0;
        while (keep < previous.size()
                && keep < requested.size()
                && previous.get(keep).equals(requested.get(keep))) {
            keep++;
        }
        for (Long removed : previous.subList(keep, previous.size())) {
            comments.deleteMention(commentId, removed);
        }
        List<Long> appended = requested.subList(keep, requested.size());
        if (!appended.isEmpty()) {
            comments.insertMentions(commentId, appended, at);
        }
    }

    private List<CommentResponse> toResponses(List<CommentRow> rows, Viewer viewer) {
        List<Long> liveIds =
                rows.stream().filter(row -> !row.deleted()).map(CommentRow::id).toList();
        Map<Long, List<Mention>> mentions = comments.mentions(liveIds).stream()
                .collect(Collectors.groupingBy(
                        MentionRow::commentId, Collectors.mapping(CommentService::mention, Collectors.toList())));
        boolean admin = viewer != null && viewer.role() == MemberRole.ADMIN;
        return rows.stream()
                .map(row -> {
                    if (row.deleted()) {
                        return new CommentResponse(
                                row.id(),
                                null,
                                null,
                                List.of(),
                                true,
                                false,
                                false,
                                kst(row.createdAt()),
                                false,
                                false,
                                kst(row.createdAt()));
                    }
                    boolean withdrawn = !"ACTIVE".equals(row.memberStatus());
                    boolean mine = viewer != null && !withdrawn && viewer.memberId() == row.memberId();
                    AuthorSummary author = new AuthorSummary(
                            withdrawn ? null : row.memberId(),
                            withdrawn ? WITHDRAWN_NICKNAME : row.nickname(),
                            withdrawn ? null : row.profileImageUrl(),
                            withdrawn);
                    return new CommentResponse(
                            row.id(),
                            author,
                            row.content(),
                            mentions.getOrDefault(row.id(), List.of()),
                            false,
                            mine,
                            mine || admin,
                            kst(row.createdAt()),
                            mine,
                            row.updatedAt().isAfter(row.createdAt()),
                            kst(row.updatedAt()));
                })
                .toList();
    }

    private static Mention mention(MentionRow row) {
        boolean withdrawn = !"ACTIVE".equals(row.memberStatus());
        return withdrawn ? new Mention(null, WITHDRAWN_NICKNAME) : new Mention(row.memberId(), row.nickname());
    }

    private Viewer activeActor(long memberId) {
        MemberLock lock = comments.lockMember(memberId)
                .filter(MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        return new Viewer(memberId, MemberRole.valueOf(lock.role()));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static String kst(LocalDateTime value) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                value.atZone(ClockConfig.KST).toOffsetDateTime());
    }
}
