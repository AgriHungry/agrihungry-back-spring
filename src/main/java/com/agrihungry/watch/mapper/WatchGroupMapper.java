package com.agrihungry.watch.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 관찰 그룹·항목 SQL(WG-1~WG-8, V202612101000). SQL은 {@code mapper/watch/WatchGroupMapper.xml}.
 *
 * <p><b>소유권</b>: 그룹·항목을 읽고 바꾸고 지우는 모든 문장이 {@code watch_group.member_id} 조건을 갖는다. 다른 회원의 행은 없는 것과 같다(호출자가 404로 답한다).
 * 항목 문장은 경로의 그룹 ID 조건도 함께 갖는다.
 *
 * <p>잠금 순서: 회원(그룹 생성만) → 그룹 → 항목. 탈퇴({@code MemberWithdrawalService})의 회원 배타 잠금과 같은 방향이다.
 */
@Mapper
public interface WatchGroupMapper {

    /** 생성한 ID를 받는 자리. */
    class GeneratedKey {
        private Long id;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }
    }

    record GroupRow(long id, String name, LocalDateTime createdAt, LocalDateTime updatedAt) {}

    /**
     * WG-1 한 행. 항목 수와 가까운 출하일을 같은 문장에서 계산한다.
     *
     * @param nextShipDate {@code ship_date >= today}인 가장 이른 날짜. 없으면 {@code null}
     */
    record GroupSummaryRow(
            long id,
            String name,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            int itemCount,
            LocalDate nextShipDate) {}

    /** 항목 한 행과 그 지역·품목 카탈로그 열(비활성이어도 읽는다). */
    record WatchItemRow(
            long id,
            long groupId,
            long regionId,
            String regionCode,
            String regionName,
            boolean regionActive,
            long itemId,
            String productName,
            String varietyName,
            String gradeName,
            String unit,
            boolean itemActive,
            LocalDate shipDate,
            String label,
            BigDecimal basePrice,
            LocalDate basePriceDate,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /** WG-7 쓰기 검증용 최소 열. */
    record ItemState(long id, long regionId, long itemId, LocalDate shipDate, String label) {}

    // ------------------------------------------------------------------ 조회

    Optional<GroupRow> selectOwned(@Param("memberId") long memberId, @Param("groupId") long groupId);

    /** WG-1. {@code updated_at} 내림차순, 같으면 ID 내림차순. */
    List<GroupSummaryRow> selectSummaries(@Param("memberId") long memberId, @Param("today") LocalDate today);

    /**
     * 회원의 항목. {@code groupId}·{@code watchItemId}가 {@code null}이면 그 조건을 걸지 않는다. 출하일 오름차순, 같으면 ID 오름차순.
     */
    List<WatchItemRow> selectItems(
            @Param("memberId") long memberId, @Param("groupId") Long groupId, @Param("watchItemId") Long watchItemId);

    // ------------------------------------------------------------------ 그룹 쓰기

    /** 그룹 생성을 회원별로 직렬화한다(개수 제한). 회원 상태를 돌려준다. */
    Optional<String> lockMember(@Param("memberId") long memberId);

    int countGroups(@Param("memberId") long memberId);

    /** 같은 회원의 같은 이름(컬럼 콜레이션 as_cs: 대소문자 구분) 그룹 ID. {@code exceptGroupId}는 제외한다({@code null}이면 제외 없음). */
    Optional<Long> selectGroupIdByName(
            @Param("memberId") long memberId, @Param("name") String name, @Param("exceptGroupId") Long exceptGroupId);

    void insertGroup(
            @Param("key") GeneratedKey key,
            @Param("memberId") long memberId,
            @Param("name") String name,
            @Param("now") LocalDateTime now);

    /** 내 그룹을 배타 잠금으로 읽는다. 없거나 다른 회원 그룹이면 빈 값. */
    Optional<Long> lockOwned(@Param("memberId") long memberId, @Param("groupId") long groupId);

    int updateName(
            @Param("memberId") long memberId,
            @Param("groupId") long groupId,
            @Param("name") String name,
            @Param("now") LocalDateTime now);

    /** 항목이 바뀌었을 때 그룹의 {@code updated_at}을 갱신한다. */
    int touch(@Param("memberId") long memberId, @Param("groupId") long groupId, @Param("now") LocalDateTime now);

    int deleteItemsOfGroup(@Param("memberId") long memberId, @Param("groupId") long groupId);

    int deleteGroup(@Param("memberId") long memberId, @Param("groupId") long groupId);

    // ------------------------------------------------------------------ 항목 쓰기

    int countItems(@Param("memberId") long memberId, @Param("groupId") long groupId);

    /** 같은 그룹의 같은 (지역, 품목, 출하일) 항목 ID. {@code exceptItemId}는 제외한다({@code null}이면 제외 없음). */
    Optional<Long> selectItemIdByKey(
            @Param("memberId") long memberId,
            @Param("groupId") long groupId,
            @Param("regionId") long regionId,
            @Param("itemId") long itemId,
            @Param("shipDate") LocalDate shipDate,
            @Param("exceptItemId") Long exceptItemId);

    /** 그룹 소유를 같은 문장에서 확인한다(다른 회원 그룹이면 0행). */
    int insertItem(
            @Param("key") GeneratedKey key,
            @Param("memberId") long memberId,
            @Param("groupId") long groupId,
            @Param("regionId") long regionId,
            @Param("itemId") long itemId,
            @Param("shipDate") LocalDate shipDate,
            @Param("label") String label,
            @Param("basePrice") BigDecimal basePrice,
            @Param("basePriceDate") LocalDate basePriceDate,
            @Param("now") LocalDateTime now);

    /** 경로 그룹에 속한 내 항목을 배타 잠금으로 읽는다. */
    Optional<ItemState> lockItem(
            @Param("memberId") long memberId, @Param("groupId") long groupId, @Param("watchItemId") long watchItemId);

    /** WG-7. 출하일·메모만 바꾼다. 기준가 열은 이 문장에 없다. */
    int updateItem(
            @Param("memberId") long memberId,
            @Param("groupId") long groupId,
            @Param("watchItemId") long watchItemId,
            @Param("shipDate") LocalDate shipDate,
            @Param("label") String label,
            @Param("now") LocalDateTime now);

    int deleteItem(
            @Param("memberId") long memberId, @Param("groupId") long groupId, @Param("watchItemId") long watchItemId);
}
