package com.agrihungry.post.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.post.domain.PostFilter;
import com.agrihungry.post.domain.PostSort;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 게시글 SQL. 값은 모두 이름 있는 파라미터로 바인딩하고, SQL에 이어 붙는 조각(정렬 등)은 코드 상수뿐이다. 스키마는 W15({@code V202612010910})를 그대로 쓴다.
 *
 * <p>쓰기 트랜잭션은 서비스가 열고, 잠금 조회({@link #lockMember}·{@link #lockLivePost}·{@link #lockImages})는 그 안에서만 호출한다.
 */
@Repository
@RequiredArgsConstructor
public class PostJdbcRepository {

    private static final String LIKE_ESCAPE = "!";

    private final NamedParameterJdbcTemplate jdbc;
    private final ProfileImageUrls profileImages;

    public record MemberLock(String role, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    public record PostRow(
            long id,
            long memberId,
            String category,
            Long itemId,
            String title,
            String content,
            LocalDateTime createdAt) {}

    /**
     * {@code post_image} 한 행(V202612021000). 임시 업로드는 {@code postId}·{@code position}이 {@code null}이고 {@code expiresAt}이 있다.
     *
     * @param storage {@code LEGACY_PUBLIC}(기존 공개 URL 규칙) 또는 {@code PRIVATE}(비공개 게시글 이미지 버킷)
     */
    public record ImageRow(
            long id,
            Long postId,
            Long memberId,
            String objectKey,
            String storage,
            String contentType,
            Integer byteSize,
            Integer position,
            LocalDateTime expiresAt,
            LocalDateTime createdAt) {

        public static final String PRIVATE = "PRIVATE";

        public boolean privateStorage() {
            return PRIVATE.equals(storage);
        }

        public boolean temporary() {
            return postId == null;
        }

        public ImageRow withPosition(int newPosition) {
            return new ImageRow(
                    id, postId, memberId, objectKey, storage, contentType, byteSize, newPosition, expiresAt, createdAt);
        }
    }

    /** 목록 썸네일(위치가 가장 작은 첨부). */
    public record ThumbnailRow(long id, String storage, String objectKey) {}

    public record AuthorRow(long memberId, String status, String nickname, String profileImageUrl) {
        public boolean withdrawn() {
            return !"ACTIVE".equals(status);
        }
    }

    public record SummaryRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            AuthorRow author,
            long viewCount,
            long likeCount,
            long commentCount,
            ThumbnailRow thumbnail) {}

    public record DetailRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            AuthorRow author,
            long viewCount,
            long likeCount,
            long commentCount,
            boolean liked,
            boolean following) {}

    public record PostLink(long id, String title) {}

    // ---------------------------------------------------------------- 잠금·쓰기

    /** 회원 행을 공유 잠금으로 읽는다. 같은 트랜잭션이 끝날 때까지 탈퇴(UPDATE)가 기다린다. */
    public Optional<MemberLock> lockMember(long memberId) {
        return first(jdbc.query(
                "SELECT role, status FROM member WHERE id = :id FOR SHARE",
                new MapSqlParameterSource("id", memberId),
                (rs, i) -> new MemberLock(rs.getString("role"), rs.getString("status"))));
    }

    /** 삭제되지 않은 게시글 행을 배타 잠금으로 읽는다. */
    public Optional<PostRow> lockLivePost(long postId) {
        return first(jdbc.query(
                "SELECT id, member_id, category, item_id, title, content, created_at FROM post"
                        + " WHERE id = :id AND deleted_at IS NULL FOR UPDATE",
                new MapSqlParameterSource("id", postId),
                (rs, i) -> new PostRow(
                        rs.getLong("id"),
                        rs.getLong("member_id"),
                        rs.getString("category"),
                        rs.getObject("item_id", Long.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getObject("created_at", LocalDateTime.class))));
    }

    public long insertPost(
            long memberId, String category, Long itemId, String title, String content, LocalDateTime now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                "INSERT INTO post (member_id, category, item_id, title, content, created_at, updated_at)"
                        + " VALUES (:memberId, :category, :itemId, :title, :content, :now, :now)",
                new MapSqlParameterSource()
                        .addValue("memberId", memberId)
                        .addValue("category", category)
                        .addValue("itemId", itemId, Types.BIGINT)
                        .addValue("title", title)
                        .addValue("content", content)
                        .addValue("now", now),
                keys,
                new String[] {"id"});
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("post id was not generated");
        }
        return key.longValue();
    }

    public void updatePost(
            long postId, String category, Long itemId, String title, String content, LocalDateTime editedAt) {
        jdbc.update(
                "UPDATE post SET category = :category, item_id = :itemId, title = :title, content = :content,"
                        + " edited_at = :editedAt, updated_at = :editedAt WHERE id = :id AND deleted_at IS NULL",
                new MapSqlParameterSource()
                        .addValue("id", postId)
                        .addValue("category", category)
                        .addValue("itemId", itemId, Types.BIGINT)
                        .addValue("title", title)
                        .addValue("content", content)
                        .addValue("editedAt", editedAt));
    }

    public void softDelete(long postId, LocalDateTime deletedAt) {
        jdbc.update(
                "UPDATE post SET deleted_at = :at, updated_at = :at WHERE id = :id AND deleted_at IS NULL",
                new MapSqlParameterSource().addValue("id", postId).addValue("at", deletedAt));
    }

    public List<ImageRow> lockImages(long postId) {
        return jdbc.query(
                "SELECT " + IMAGE_COLUMNS + " FROM post_image WHERE post_id = :postId ORDER BY position FOR UPDATE",
                new MapSqlParameterSource("postId", postId),
                IMAGE_MAPPER);
    }

    /** 요청한 이미지 행을 id 순서로 잠근다(첨부 대상 임시 업로드 포함). 게시글 이미지 잠금({@link #lockImages}) 뒤에 부른다. */
    public List<ImageRow> lockImagesById(Collection<Long> imageIds) {
        if (imageIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT " + IMAGE_COLUMNS + " FROM post_image WHERE id IN (:ids) ORDER BY id FOR UPDATE",
                new MapSqlParameterSource("ids", imageIds),
                IMAGE_MAPPER);
    }

    /** 잠근 임시 업로드를 첨부로 바꾼다(같은 id, 만료 해제). 이미 첨부된 행은 바꾸지 않는다. */
    public int attachImage(long imageId, long postId, int position) {
        return jdbc.update(
                "UPDATE post_image SET post_id = :postId, position = :position, expires_at = NULL"
                        + " WHERE id = :id AND post_id IS NULL",
                new MapSqlParameterSource()
                        .addValue("id", imageId)
                        .addValue("postId", postId)
                        .addValue("position", position));
    }

    public void deleteImages(Collection<Long> imageIds) {
        if (imageIds.isEmpty()) {
            return;
        }
        jdbc.update("DELETE FROM post_image WHERE id IN (:ids)", new MapSqlParameterSource("ids", imageIds));
    }

    /** 안정 식별자(id)와 나머지 값을 모두 유지한 채 새 위치로 다시 넣는다. 호출 전에 같은 행이 삭제되어 있어야 한다. */
    public void insertImages(long postId, List<ImageRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = rows.stream()
                .map(row -> new MapSqlParameterSource()
                        .addValue("id", row.id())
                        .addValue("postId", postId)
                        .addValue("memberId", row.memberId(), Types.BIGINT)
                        .addValue("objectKey", row.objectKey())
                        .addValue("storage", row.storage())
                        .addValue("contentType", row.contentType(), Types.VARCHAR)
                        .addValue("byteSize", row.byteSize(), Types.INTEGER)
                        .addValue("position", row.position())
                        .addValue("createdAt", row.createdAt()))
                .toArray(SqlParameterSource[]::new);
        jdbc.batchUpdate(
                "INSERT INTO post_image (id, post_id, member_id, object_key, storage, content_type, byte_size,"
                        + " position, expires_at, created_at) VALUES (:id, :postId, :memberId, :objectKey, :storage,"
                        + " :contentType, :byteSize, :position, NULL, :createdAt)",
                batch);
    }

    // ---------------------------------------------------------------- 목록

    public long count(PostFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = where(filter, params);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM post p WHERE " + where, params, Long.class);
        return total == null ? 0 : total;
    }

    public List<Long> pageIds(PostFilter filter, PostSort sort, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = where(filter, params);
        params.addValue("limit", limit).addValue("offset", offset);
        return jdbc.queryForList(
                "SELECT p.id FROM post p WHERE " + where + " ORDER BY " + sort.orderBy()
                        + " LIMIT :limit OFFSET :offset",
                params,
                Long.class);
    }

    /** 한 번의 쿼리로 목록 한 페이지의 요약을 모두 읽는다(행마다 추가 조회하지 않는다). 순서는 호출자가 맞춘다. */
    public List<SummaryRow> summaries(Collection<Long> ids) {
        return jdbc.query(
                "SELECT p.id, p.category, p.item_id, p.title, p.content,"
                        + " p.edited_at IS NOT NULL AS edited, p.created_at,"
                        + " m.id AS author_id, m.status AS author_status, m.nickname AS author_nickname,"
                        + " m.profile_image_url AS author_image, m.profile_image_key AS author_image_key,"
                        + " (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id) AS view_count,"
                        + " (SELECT COUNT(*) FROM post_like l WHERE l.post_id = p.id) AS like_count,"
                        + " (SELECT COUNT(*) FROM comment c WHERE c.post_id = p.id AND c.deleted_at IS NULL)"
                        + " AS comment_count,"
                        + " t.id AS thumbnail_id, t.storage AS thumbnail_storage, t.object_key AS thumbnail_key"
                        + " FROM post p JOIN member m ON m.id = p.member_id"
                        + " LEFT JOIN post_image t ON t.post_id = p.id AND t.position ="
                        + " (SELECT MIN(t2.position) FROM post_image t2 WHERE t2.post_id = p.id)"
                        + " WHERE p.id IN (:ids) AND p.deleted_at IS NULL",
                new MapSqlParameterSource("ids", ids),
                (rs, i) -> new SummaryRow(
                        rs.getLong("id"),
                        rs.getString("category"),
                        rs.getObject("item_id", Long.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getBoolean("edited"),
                        rs.getObject("created_at", LocalDateTime.class),
                        author(rs),
                        rs.getLong("view_count"),
                        rs.getLong("like_count"),
                        rs.getLong("comment_count"),
                        rs.getObject("thumbnail_id") == null
                                ? null
                                : new ThumbnailRow(
                                        rs.getLong("thumbnail_id"),
                                        rs.getString("thumbnail_storage"),
                                        rs.getString("thumbnail_key"))));
    }

    // ---------------------------------------------------------------- 상세

    public Optional<DetailRow> detail(long postId, Long viewerId) {
        return first(jdbc.query(
                "SELECT p.id, p.category, p.item_id, p.title, p.content, p.edited_at IS NOT NULL AS edited,"
                        + " p.created_at, p.updated_at,"
                        + " m.id AS author_id, m.status AS author_status, m.nickname AS author_nickname,"
                        + " m.profile_image_url AS author_image, m.profile_image_key AS author_image_key,"
                        + " (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id) AS view_count,"
                        + " (SELECT COUNT(*) FROM post_like l WHERE l.post_id = p.id) AS like_count,"
                        + " (SELECT COUNT(*) FROM comment c WHERE c.post_id = p.id AND c.deleted_at IS NULL)"
                        + " AS comment_count,"
                        + " EXISTS (SELECT 1 FROM post_like ml WHERE ml.post_id = p.id AND ml.member_id = :viewerId)"
                        + " AS liked,"
                        + " EXISTS (SELECT 1 FROM follow f WHERE f.follower_id = :viewerId"
                        + " AND f.following_id = p.member_id) AS following"
                        + " FROM post p JOIN member m ON m.id = p.member_id"
                        + " WHERE p.id = :id AND p.deleted_at IS NULL",
                new MapSqlParameterSource().addValue("id", postId).addValue("viewerId", viewerId, Types.BIGINT),
                (rs, i) -> new DetailRow(
                        rs.getLong("id"),
                        rs.getString("category"),
                        rs.getObject("item_id", Long.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getBoolean("edited"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject("updated_at", LocalDateTime.class),
                        author(rs),
                        rs.getLong("view_count"),
                        rs.getLong("like_count"),
                        rs.getLong("comment_count"),
                        rs.getBoolean("liked"),
                        rs.getBoolean("following"))));
    }

    public List<ImageRow> images(long postId) {
        return jdbc.query(
                "SELECT " + IMAGE_COLUMNS + " FROM post_image WHERE post_id = :postId ORDER BY position",
                new MapSqlParameterSource("postId", postId),
                IMAGE_MAPPER);
    }

    /** 전체 노출 목록(created_at DESC, id DESC)에서 바로 아래(더 오래된) 게시글. */
    public Optional<PostLink> previous(LocalDateTime createdAt, long id) {
        return link(
                "SELECT p.id, p.title FROM post p WHERE p.deleted_at IS NULL"
                        + " AND (p.created_at < :createdAt OR (p.created_at = :createdAt AND p.id < :id))"
                        + " ORDER BY p.created_at DESC, p.id DESC LIMIT 1",
                createdAt,
                id);
    }

    /** 전체 노출 목록에서 바로 위(더 새로운) 게시글. */
    public Optional<PostLink> next(LocalDateTime createdAt, long id) {
        return link(
                "SELECT p.id, p.title FROM post p WHERE p.deleted_at IS NULL"
                        + " AND (p.created_at > :createdAt OR (p.created_at = :createdAt AND p.id > :id))"
                        + " ORDER BY p.created_at ASC, p.id ASC LIMIT 1",
                createdAt,
                id);
    }

    // ---------------------------------------------------------------- 내부

    private Optional<PostLink> link(String sql, LocalDateTime createdAt, long id) {
        return first(jdbc.query(
                sql,
                new MapSqlParameterSource().addValue("createdAt", createdAt).addValue("id", id),
                (rs, i) -> new PostLink(rs.getLong("id"), rs.getString("title"))));
    }

    public static final String IMAGE_COLUMNS =
            "id, post_id, member_id, object_key, storage, content_type, byte_size, position, expires_at, created_at";

    public static final RowMapper<ImageRow> IMAGE_MAPPER = (rs, i) -> new ImageRow(
            rs.getLong("id"),
            rs.getObject("post_id", Long.class),
            rs.getObject("member_id", Long.class),
            rs.getString("object_key"),
            rs.getString("storage"),
            rs.getString("content_type"),
            rs.getObject("byte_size", Integer.class),
            rs.getObject("position", Integer.class),
            rs.getObject("expires_at", LocalDateTime.class),
            rs.getObject("created_at", LocalDateTime.class));

    private AuthorRow author(ResultSet rs) throws SQLException {
        return new AuthorRow(
                rs.getLong("author_id"),
                rs.getString("author_status"),
                rs.getString("author_nickname"),
                profileImages.read(
                        rs.getLong("author_id"), rs.getString("author_image_key"), rs.getString("author_image")));
    }

    private static String where(PostFilter filter, MapSqlParameterSource params) {
        StringBuilder where = new StringBuilder("p.deleted_at IS NULL");
        if (filter.category() != null) {
            where.append(" AND p.category = :category");
            params.addValue("category", filter.category().name());
        }
        if (filter.itemId() != null) {
            where.append(" AND p.item_id = :itemId");
            params.addValue("itemId", filter.itemId());
        }
        if (filter.keyword() != null) {
            where.append(" AND (p.title LIKE :keyword ESCAPE '")
                    .append(LIKE_ESCAPE)
                    .append("' OR p.content LIKE :keyword ESCAPE '")
                    .append(LIKE_ESCAPE)
                    .append("')");
            params.addValue("keyword", "%" + escapeLike(filter.keyword()) + "%");
        }
        return where.toString();
    }

    /** LIKE 와일드카드({@code %}, {@code _})와 이스케이프 문자 자체를 문자 그대로 검색하도록 이스케이프한다. */
    static String escapeLike(String keyword) {
        return keyword.replace(LIKE_ESCAPE, LIKE_ESCAPE + LIKE_ESCAPE)
                .replace("%", LIKE_ESCAPE + "%")
                .replace("_", LIKE_ESCAPE + "_");
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
