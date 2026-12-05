package com.agrihungry.post.service;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.catalog.ItemCatalog.CatalogItem;
import com.agrihungry.post.config.PostImageUrls;
import com.agrihungry.post.domain.PostFilter;
import com.agrihungry.post.domain.PostSort;
import com.agrihungry.post.domain.Viewer;
import com.agrihungry.post.dto.PostResponses.AuthorDetail;
import com.agrihungry.post.dto.PostResponses.AuthorSummary;
import com.agrihungry.post.dto.PostResponses.ImageRef;
import com.agrihungry.post.dto.PostResponses.ItemRef;
import com.agrihungry.post.dto.PostResponses.PostDetail;
import com.agrihungry.post.dto.PostResponses.PostRef;
import com.agrihungry.post.dto.PostResponses.PostSummary;
import com.agrihungry.post.mapper.PostMapper;
import com.agrihungry.post.mapper.PostMapper.PostLink;
import com.agrihungry.post.repository.PostReader;
import com.agrihungry.post.repository.PostReader.AuthorRow;
import com.agrihungry.post.repository.PostReader.DetailRow;
import com.agrihungry.post.repository.PostReader.SummaryRow;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 게시글 조회(P-1·P-2). 목록은 건수·ID·요약 3회, 상세는 본문·이미지·이전·다음 4회의 고정된 쿼리만 쓴다. 쓰기 서비스의 읽기 확인도 같은 매핑을 쓰므로 GET과 응답이 같다.
 */
@Service
@RequiredArgsConstructor
public class PostQueryService {

    static final String WITHDRAWN_NICKNAME = "탈퇴한 회원";
    private static final int EXCERPT_LENGTH = 100;

    private final PostMapper posts;
    private final PostReader reader;
    private final ItemCatalog catalog;
    private final PostImageUrls imageUrls;

    @Transactional(readOnly = true)
    public PageResponse<PostSummary> list(PostFilter filter, PostSort sort, PageParams page) {
        long total = posts.count(filter);
        long offset = (long) (page.page() - 1) * page.size();
        List<PostSummary> content = List.of();
        if (offset < total) {
            content = summariesInOrder(posts.pageIds(filter, sort, page.size(), offset));
        }
        return PageResponse.from(new PageImpl<>(content, PageRequest.of(page.page() - 1, page.size()), total));
    }

    /**
     * 주어진 게시글 ID 순서 그대로 {@code PostSummary}를 만든다(요약 1회 + 카탈로그 조회). 삭제된 글은 빠진다. P-1과 프로필 목록(M-8·M-9)이 같은 요약·작성자 표시·카운트
     * 정의를 쓰도록 공개한다. 호출자의 트랜잭션 안에서 호출해야 ID 조회와 같은 스냅샷을 읽는다.
     */
    public List<PostSummary> summariesInOrder(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, SummaryRow> rows =
                reader.summaries(ids).stream().collect(Collectors.toMap(SummaryRow::id, row -> row));
        Set<Long> itemIds = rows.values().stream()
                .map(SummaryRow::itemId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, CatalogItem> items = catalog.findAll(itemIds);
        return ids.stream()
                .map(rows::get)
                .filter(Objects::nonNull)
                .map(row -> summary(row, items))
                .toList();
    }

    @Transactional(readOnly = true)
    public PostDetail detail(long postId, Viewer viewer) {
        Long viewerId = viewer == null ? null : viewer.memberId();
        DetailRow row =
                reader.detail(postId, viewerId).orElseThrow(() -> new BusinessException(ErrorCode.POST_NOT_FOUND));
        List<ImageRef> images = posts.images(postId).stream()
                .map(image -> new ImageRef(image.id(), imageUrls.url(image.id(), image.storage(), image.objectKey())))
                .toList();
        PostRef prev = posts.previous(row.createdAt(), row.id())
                .map(PostQueryService::ref)
                .orElse(null);
        PostRef next =
                posts.next(row.createdAt(), row.id()).map(PostQueryService::ref).orElse(null);
        CatalogItem found =
                row.itemId() == null ? null : catalog.find(row.itemId()).orElse(null);
        AuthorRow author = row.author();
        boolean mine = viewer != null && viewer.memberId() == author.memberId();
        boolean admin = viewer != null && viewer.role() == MemberRole.ADMIN;
        boolean withdrawn = author.withdrawn();
        AuthorDetail authorDetail = new AuthorDetail(
                withdrawn ? null : author.memberId(),
                withdrawn ? WITHDRAWN_NICKNAME : author.nickname(),
                withdrawn ? null : author.profileImageUrl(),
                withdrawn,
                !withdrawn && row.following());
        return new PostDetail(
                row.id(),
                row.category(),
                item(row.itemId(), found),
                row.title(),
                row.content(),
                images,
                authorDetail,
                row.viewCount(),
                row.likeCount(),
                row.commentCount(),
                row.liked(),
                mine,
                mine || admin,
                row.edited(),
                kst(row.createdAt()),
                kst(row.updatedAt()),
                prev,
                next);
    }

    private PostSummary summary(SummaryRow row, Map<Long, CatalogItem> items) {
        AuthorRow author = row.author();
        boolean withdrawn = author.withdrawn();
        return new PostSummary(
                row.id(),
                row.category(),
                item(row.itemId(), row.itemId() == null ? null : items.get(row.itemId())),
                row.title(),
                excerpt(row.content()),
                row.thumbnail() == null
                        ? null
                        : imageUrls.url(
                                row.thumbnail().id(),
                                row.thumbnail().storage(),
                                row.thumbnail().objectKey()),
                new AuthorSummary(
                        withdrawn ? null : author.memberId(),
                        withdrawn ? WITHDRAWN_NICKNAME : author.nickname(),
                        withdrawn ? null : author.profileImageUrl(),
                        withdrawn),
                row.viewCount(),
                row.likeCount(),
                row.commentCount(),
                row.edited(),
                kst(row.createdAt()));
    }

    /** 카탈로그에 없는 품목은 이름을 알 수 없으므로 {@code null}로 내린다(저장된 itemId는 유지). */
    private static ItemRef item(Long itemId, CatalogItem found) {
        return itemId == null || found == null ? null : new ItemRef(found.itemId(), found.name());
    }

    /**
     * 유니코드 공백(줄바꿈 포함)의 연속을 한 칸으로 줄이고 앞뒤 공백을 버린 뒤 앞 100 코드포인트만 쓴다. 본문 전체(최대 5000자)를 앞에서부터 한 번 훑으며 100개가 차면 멈추므로
     * 앞부분에 공백이 아무리 길어도 의미 있는 텍스트가 잘려 나가지 않는다.
     */
    static String excerpt(String content) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        boolean pendingSpace = false;
        for (int i = 0; i < content.length() && count < EXCERPT_LENGTH; ) {
            int cp = content.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                count++;
                pendingSpace = false;
                if (count >= EXCERPT_LENGTH) {
                    break;
                }
            }
            out.appendCodePoint(cp);
            count++;
        }
        return out.toString();
    }

    private static PostRef ref(PostLink link) {
        return new PostRef(link.id(), link.title());
    }

    /** DB의 KST 벽시계 시각을 {@code +09:00} 오프셋 문자열로 바꾼다. */
    static String kst(LocalDateTime value) {
        return value == null
                ? null
                : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                        value.atZone(JpaAuditingConfig.KST).toOffsetDateTime());
    }
}
