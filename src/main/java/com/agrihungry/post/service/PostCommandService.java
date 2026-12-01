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
import com.agrihungry.post.repository.PostJdbcRepository;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import com.agrihungry.post.repository.PostJdbcRepository.PostRow;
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
 */
@Service
@RequiredArgsConstructor
public class PostCommandService {

    private final PostJdbcRepository posts;
    private final PostQueryService queries;
    private final ItemCatalog catalog;
    private final NotificationWriter notifications;
    private final Clock clock;

    @Transactional
    public PostDetail create(long memberId, PostCreateCommand command) {
        Viewer actor = activeActor(memberId);
        if (command.itemId() != null) {
            requireItem(command.itemId());
        }
        // W18 전에는 최종 첨부가 있을 수 없다. 새 게시글에 붙일 수 있는 이미지는 없으므로 비어 있지 않으면 거부한다.
        if (!command.imageIds().isEmpty()) {
            throw new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
        }
        LocalDateTime now = now();
        long postId = posts.insertPost(
                memberId, command.category().name(), command.itemId(), command.title(), command.content(), now);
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
        ImagePlan images = command.imageIds() == null ? ImagePlan.NONE : planImages(postId, command.imageIds());

        boolean fieldsChanged = !category.equals(post.category())
                || !title.equals(post.title())
                || !content.equals(post.content())
                || !Objects.equals(itemId, post.itemId());
        if (fieldsChanged || images.changed()) {
            LocalDateTime now = now();
            LocalDateTime editedAt = now.isBefore(post.createdAt()) ? post.createdAt() : now;
            posts.updatePost(postId, category, itemId, title, content, editedAt);
            // 유니크(post_id, position)는 지연 검사가 불가능하므로 옮겨질 행을 먼저 지우고 같은 id로 다시 넣는다. 한 트랜잭션이라 중간 상태는 보이지 않는다.
            posts.deleteImages(images.delete());
            posts.insertImages(postId, images.insert());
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
        PostJdbcRepository.MemberLock lock = posts.lockMember(memberId)
                .filter(PostJdbcRepository.MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        return new Viewer(memberId, MemberRole.valueOf(lock.role()));
    }

    private void requireItem(long itemId) {
        if (catalog.find(itemId).isEmpty()) {
            throw new BusinessException(ErrorCode.ITEM_NOT_FOUND);
        }
    }

    /**
     * 요청 순서대로 위치 1..n을 배정한다. 요청 ID는 이 게시글의 현재 최종 첨부여야 하며(다른 글·없는 ID는 IMAGE_NOT_FOUND) 요청에 없는 첨부는 해제된다.
     * 해제된 행의 객체(R2) 정리는 W18 소관이다.
     */
    private ImagePlan planImages(long postId, List<Long> requested) {
        List<ImageRow> current = posts.lockImages(postId);
        Map<Long, ImageRow> byId = new LinkedHashMap<>();
        current.forEach(row -> byId.put(row.id(), row));
        Set<Long> keep = new HashSet<>();
        List<ImageRow> insert = new ArrayList<>();
        List<Long> delete = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            ImageRow row = byId.get(requested.get(i));
            if (row == null) {
                throw new BusinessException(ErrorCode.IMAGE_NOT_FOUND);
            }
            keep.add(row.id());
            int position = i + 1;
            if (row.position() != position) {
                delete.add(row.id());
                insert.add(new ImageRow(row.id(), row.objectKey(), position, row.createdAt()));
            }
        }
        byId.keySet().stream().filter(id -> !keep.contains(id)).forEach(delete::add);
        return new ImagePlan(!delete.isEmpty(), List.copyOf(delete), List.copyOf(insert));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private record ImagePlan(boolean changed, List<Long> delete, List<ImageRow> insert) {
        static final ImagePlan NONE = new ImagePlan(false, List.of(), List.of());
    }
}
