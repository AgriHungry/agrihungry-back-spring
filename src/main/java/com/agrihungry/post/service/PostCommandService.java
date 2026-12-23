package com.agrihungry.post.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.notification.service.NotificationWriter;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.PostPatchCommand;
import com.agrihungry.post.domain.Viewer;
import com.agrihungry.post.dto.PostResponses.PostDetail;
import com.agrihungry.post.mapper.PostImageMapper;
import com.agrihungry.post.mapper.PostImageMapper.CleanupReason;
import com.agrihungry.post.mapper.PostMapper;
import com.agrihungry.post.mapper.PostMapper.ImageRow;
import com.agrihungry.post.mapper.PostMapper.PostRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 게시글 쓰기(P-4·P-5·P-6). 모든 쓰기는 한 트랜잭션 안에서 (1) 회원 행을 공유 잠금으로 읽어 활성·역할을 확인하고 (2) PATCH·DELETE는 게시글 행을 배타 잠금으로
 * 읽은 뒤 (3) 쓴다. JWT의 역할·상태를 믿지 않으므로 동시 탈퇴·삭제가 있어도 쓰기와 권한 판단이 같은 스냅샷 위에서 일어난다. 잠금 순서는 항상 회원 → 게시글 → 이미지다.
 *
 * <p>이미지 첨부·해제(W18, D11)는 게시글 변경과 같은 트랜잭션이다. 임시 업로드 행은 {@code FOR UPDATE}로 잠근 뒤 만료·소유자를 확인하므로 동시 취소(P-9)·만료 정리·다른 글
 * 첨부와 직렬화된다. 삭제(P-6)는 soft delete라 첨부 행과 객체를 그대로 둔다(공개 읽기만 404).
 */
@Service
@RequiredArgsConstructor
public class PostCommandService {

    private final PostMapper posts;
    private final PostImageMapper postImages;
    private final PostQueryService queries;
    private final ItemCatalog catalog;
    private final NotificationWriter notifications;
    private final Clock clock;

    @Transactional
    public PostDetail create(long memberId, PostCreateCommand command) {
        return create(memberId, command, null);
    }

    /**
     * 키가 있고 이 회원이 그 키로 이미 만든 글이 있으면 아무것도 쓰지 않고 그 글의 현재 상태를 돌려준다(본문은 비교하지 않음, 삭제됐으면 404). 조회는 품목·이미지 검사보다 먼저다:
     * 첫 요청이 임시 업로드를 이미 첨부했으므로 뒤에 두면 {@code IMAGE_NOT_FOUND}가 된다.
     */
    @Transactional
    public PostDetail create(long memberId, PostCreateCommand command, String idempotencyKey) {
        Viewer actor = activeActor(memberId);
        if (idempotencyKey != null) {
            Long existing = posts.selectPostIdByIdempotencyKey(memberId, idempotencyKey);
            if (existing != null) {
                return queries.detail(existing, actor);
            }
        }
        if (command.itemId() != null) {
            requireItem(command.itemId());
        }
        LocalDateTime now = now();
        long postId = posts.insertPost(
                memberId,
                command.category().name(),
                command.itemId(),
                command.title(),
                command.content(),
                now,
                idempotencyKey);
        // 새 글에는 기존 첨부가 없으므로 요청 ID는 모두 본인의 만료 전 임시 업로드여야 한다(같은 트랜잭션, 실패 시 글도 롤백).
        apply(planImages(memberId, postId, command.imageIds()));
        // 같은 트랜잭션: 게시글이 롤백되면 FOLLOWING_POST 알림도 남지 않는다(W35).
        notifications.postCreated(memberId, postId, now);
        return queries.detail(postId, actor);
    }

    @Transactional
    public PostDetail update(long memberId, long postId, PostPatchCommand command) {
        Viewer actor = activeActor(memberId);
        PostRow post = posts.lockLivePost(postId).orElseThrow(() -> new BusinessException(ErrorCode.POST_NOT_FOUND));
        if (post.memberId() != memberId) {
            throw new BusinessException(ErrorCode.AUTH_FORBIDDEN); // 관리자도 타인의 글은 수정할 수 없다.
        }
        String category = command.category() == null
                ? post.category()
                : command.category().name();
        String title = command.title() == null ? post.title() : command.title();
        String content = command.content() == null ? post.content() : command.content();
        Long itemId = command.itemIdPresent() ? command.itemId() : post.itemId();
        // 명시한 itemId는 기존 값과 같아도 현재 카탈로그로 검증한다. 생략하면 오래된 저장 값을 그대로 유지한다.
        if (command.itemIdPresent() && itemId != null) {
            requireItem(itemId);
        }
        ImagePlan images =
                command.imageIds() == null ? ImagePlan.NONE : planImages(memberId, postId, command.imageIds());

        boolean fieldsChanged = !category.equals(post.category())
                || !title.equals(post.title())
                || !content.equals(post.content())
                || !Objects.equals(itemId, post.itemId());
        if (fieldsChanged || images.changed()) {
            LocalDateTime now = now();
            LocalDateTime editedAt = now.isBefore(post.createdAt()) ? post.createdAt() : now;
            posts.updatePost(postId, category, itemId, title, content, editedAt);
            apply(images);
        }
        return queries.detail(postId, actor);
    }

    @Transactional
    public void delete(long memberId, long postId) {
        Viewer actor = activeActor(memberId);
        PostRow post = posts.lockLivePost(postId).orElseThrow(() -> new BusinessException(ErrorCode.POST_NOT_FOUND));
        if (post.memberId() != memberId && actor.role() != MemberRole.ADMIN) {
            throw new BusinessException(ErrorCode.AUTH_FORBIDDEN);
        }
        LocalDateTime now = now();
        posts.softDelete(postId, now.isBefore(post.createdAt()) ? post.createdAt() : now);
    }

    /** 회원 행을 잠그고 활성 여부·최신 역할을 읽는다. 탈퇴했거나 없으면 세션이 유효하지 않은 것으로 본다. */
    private Viewer activeActor(long memberId) {
        PostMapper.MemberLock lock = posts.lockMember(memberId)
                .filter(PostMapper.MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        return new Viewer(memberId, MemberRole.valueOf(lock.role()));
    }

    private void requireItem(long itemId) {
        if (catalog.find(itemId).isEmpty()) {
            throw new BusinessException(ErrorCode.ITEM_NOT_FOUND);
        }
    }

    /**
     * 요청 순서대로 위치 1..n(최대 5, 파서가 검증)을 배정한다. 각 요청 ID는 다음 중 하나여야 한다. 아니면 404 {@code IMAGE_NOT_FOUND}이고 같은 요청의 다른 변경도 롤백된다.
     *
     * <ul>
     *   <li>이 게시글의 현재 첨부: 같은 id로 유지(위치만 바뀔 수 있음).
     *   <li>요청자 본인의 만료 전 임시 업로드(D11): 같은 id로 새로 첨부, 만료 해제. 다른 회원의 것·만료된 것·다른 글의 첨부는 존재를 드러내지 않고 404다.
     * </ul>
     *
     * 요청에 없는 현재 첨부는 해제(행 삭제)되며, 비공개 버킷 객체는 같은 트랜잭션에서 삭제 대기열에 들어간다. {@code LEGACY_PUBLIC} 행은 기존처럼 행만 지운다(공개
     * 버킷 객체는 이 대기열 대상이 아니다). 잠금: 게시글의 첨부 → 요청 ID 순(id 오름차순).
     *
     * <p>만료 판정 시각은 이미지 행 잠금을 얻은 <b>뒤에</b> 시계에서 읽는다. 잠금 대기(동시 취소·첨부) 중에 만료 시각이 지나면 만료로 본다.
     */
    private ImagePlan planImages(long memberId, long postId, List<Long> requested) {
        Map<Long, ImageRow> current = new LinkedHashMap<>();
        posts.lockImages(postId).forEach(row -> current.put(row.id(), row));
        if (requested.isEmpty() && current.isEmpty()) {
            return ImagePlan.NONE;
        }
        List<Long> fresh =
                requested.stream().filter(id -> !current.containsKey(id)).toList();
        Map<Long, ImageRow> candidates = new LinkedHashMap<>();
        posts.lockImagesById(fresh).forEach(row -> candidates.put(row.id(), row));
        LocalDateTime now = now();

        Set<Long> keep = new HashSet<>();
        List<ImageRow> reinsert = new ArrayList<>();
        List<Long> delete = new ArrayList<>();
        List<Attach> attach = new ArrayList<>();
        List<String> cleanup = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            long id = requested.get(i);
            int position = i + 1;
            ImageRow row = current.get(id);
            if (row != null) {
                keep.add(id);
                if (row.position() != position) {
                    delete.add(id);
                    reinsert.add(row.withPosition(position));
                }
                continue;
            }
            ImageRow candidate = candidates.get(id);
            if (candidate == null
                    || !candidate.temporary()
                    || !candidate.privateStorage()
                    || candidate.memberId() == null
                    || candidate.memberId() != memberId
                    || !candidate.expiresAt().isAfter(now)) {
                throw new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
            }
            attach.add(new Attach(id, position));
        }
        for (ImageRow row : current.values()) {
            if (!keep.contains(row.id())) {
                delete.add(row.id());
                if (row.privateStorage()) {
                    cleanup.add(row.objectKey());
                }
            }
        }
        boolean changed = !delete.isEmpty() || !attach.isEmpty();
        return new ImagePlan(
                changed, postId, List.copyOf(delete), List.copyOf(reinsert), List.copyOf(attach), List.copyOf(cleanup));
    }

    /**
     * 유니크(post_id, position)는 지연 검사가 불가능하므로 (1) 옮겨질·해제될 행을 지우고 (2) 옮겨질 행을 같은 id·값으로 새 위치에 다시 넣고 (3) 임시 업로드를 비어 있는
     * 위치에 첨부한다. 한 트랜잭션이라 중간 상태는 보이지 않는다.
     */
    private void apply(ImagePlan plan) {
        if (!plan.changed()) {
            return;
        }
        LocalDateTime now = now();
        posts.deleteImages(plan.delete());
        for (String key : plan.cleanup()) {
            postImages.enqueueCleanup(key, CleanupReason.DETACHED, now, now);
        }
        posts.insertImages(plan.postId(), plan.reinsert());
        for (Attach a : plan.attach()) {
            if (posts.attachImage(a.imageId(), plan.postId(), a.position()) != 1) {
                throw new IllegalStateException("locked temporary image changed during attach. id=" + a.imageId());
            }
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private record Attach(long imageId, int position) {}

    private record ImagePlan(
            boolean changed,
            long postId,
            List<Long> delete,
            List<ImageRow> reinsert,
            List<Attach> attach,
            List<String> cleanup) {
        static final ImagePlan NONE = new ImagePlan(false, 0L, List.of(), List.of(), List.of(), List.of());
    }
}
