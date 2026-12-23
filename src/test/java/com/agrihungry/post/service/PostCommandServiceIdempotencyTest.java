package com.agrihungry.post.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.notification.service.NotificationWriter;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.Viewer;
import com.agrihungry.post.dto.PostResponses.PostDetail;
import com.agrihungry.post.mapper.PostImageMapper;
import com.agrihungry.post.mapper.PostMapper;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PostCommandServiceIdempotencyTest {

    private final PostMapper posts = mock(PostMapper.class);
    private final PostImageMapper postImages = mock(PostImageMapper.class);
    private final PostQueryService queries = mock(PostQueryService.class);
    private final ItemCatalog catalog = mock(ItemCatalog.class);
    private final NotificationWriter notifications = mock(NotificationWriter.class);

    @Test
    @DisplayName("이미 쓴 키면 품목·이미지 검사와 INSERT·알림 없이 처음 글의 현재 상태를 돌려준다")
    void replaysWithoutChecksOrWrites() {
        when(posts.lockMember(7L)).thenReturn(Optional.of(new PostMapper.MemberLock("USER", "ACTIVE")));
        when(posts.selectPostIdByIdempotencyKey(7L, "k")).thenReturn(11L);
        PostDetail existing = mock(PostDetail.class);
        when(queries.detail(11L, new Viewer(7L, MemberRole.USER))).thenReturn(existing);
        PostCommandService service =
                new PostCommandService(posts, postImages, queries, catalog, notifications, Clock.systemUTC());

        PostDetail result =
                service.create(7L, new PostCreateCommand(PostCategory.FREE, "t", "c", 999L, List.of(5L)), "k");

        assertThat(result).isSameAs(existing);
        verify(posts).lockMember(7L);
        verify(posts).selectPostIdByIdempotencyKey(7L, "k");
        verifyNoMoreInteractions(posts);
        verifyNoInteractions(catalog, notifications, postImages);
    }
}
