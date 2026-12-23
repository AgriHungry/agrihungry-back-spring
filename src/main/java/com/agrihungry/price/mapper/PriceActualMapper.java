package com.agrihungry.price.mapper;

import com.agrihungry.price.domain.PriceStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 지역 대표 실측({@code price_daily_actual}) 읽기. 모든 조회는 유일 키 {@code (region_id, item_id, price_date)}의 범위 스캔이다. SQL은
 * {@code mapper/price/PriceActualMapper.xml}.
 *
 * <p>행이 없는 날짜는 원천 행이 없는 날(D19)이므로 어떤 상태로도 채우지 않는다. 사용 시장 이력({@code price_daily_actual_market})은 공개하지 않으므로 읽지
 * 않는다. 수집 시각으로 쓸 수 있는 값이 스키마에 없어 {@code created_at}·{@code updated_at}도 읽지 않는다(정정 때 바뀌는 행 시각은 수집 시각이 아니다).
 */
@Mapper
public interface PriceActualMapper {

    record ActualRow(long itemId, LocalDate date, PriceStatus status, BigDecimal price) {}

    record TradedPoint(LocalDate date, BigDecimal price) {}

    /** 한 행과 D33 직전 유효 거래가. 현재 행이 {@code TRADED}가 아니거나 그런 행이 없으면 {@code previous*}는 {@code null}. */
    record ComparedRow(
            long itemId,
            LocalDate date,
            PriceStatus status,
            BigDecimal price,
            LocalDate previousDate,
            BigDecimal previousPrice) {}

    /** 지역 하나의 최신 행(상태 무관). */
    record RegionActualRow(long regionId, LocalDate date, PriceStatus status, BigDecimal price) {}

    /** 한 품목의 지역별 최신 행({@link #latest}와 같은 규칙)을 한 번에 읽는다. 행이 없는 지역은 결과에 없고 순서는 정해지지 않는다. 지역이 없으면 조회하지 않는다. */
    default List<RegionActualRow> latestByRegions(long itemId, Collection<Long> regionIds) {
        if (regionIds.isEmpty()) {
            return List.of();
        }
        return selectLatestByRegions(itemId, regionIds);
    }

    /** {@link #latestByRegions} 전용. {@code regionIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<RegionActualRow> selectLatestByRegions(
            @Param("itemId") long itemId, @Param("regionIds") Collection<Long> regionIds);

    /** 지역에서 주어진 품목들의 행이 있는 가장 최근 날짜(상태 무관). 품목이 없거나 행이 없으면 빈 값. */
    default Optional<LocalDate> latestDate(long regionId, Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return Optional.empty();
        }
        return selectLatestDate(regionId, itemIds);
    }

    /** {@link #latestDate} 전용. {@code itemIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    Optional<LocalDate> selectLatestDate(@Param("regionId") long regionId, @Param("itemIds") Collection<Long> itemIds);

    /** 지역·날짜의 행(주어진 품목만)과 각 행의 직전 유효 거래가. itemId 오름차순. */
    default List<ComparedRow> rowsWithPreviousOn(long regionId, LocalDate date, Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return List.of();
        }
        return selectRowsWithPreviousOn(regionId, date, itemIds);
    }

    /** {@link #rowsWithPreviousOn} 전용. {@code itemIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<ComparedRow> selectRowsWithPreviousOn(
            @Param("regionId") long regionId,
            @Param("date") LocalDate date,
            @Param("itemIds") Collection<Long> itemIds);

    /** 기간(양끝 포함)의 행. 날짜 내림차순. */
    List<ActualRow> series(
            @Param("regionId") long regionId,
            @Param("itemId") long itemId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 요청 기간과 무관한 최신 행(상태 무관). */
    Optional<ActualRow> latest(@Param("regionId") long regionId, @Param("itemId") long itemId);

    /**
     * D33 직전 유효 거래가: 같은 지역·item(=품목·품종·등급·단위)에서 {@code before} 이전의 가장 최근 {@code TRADED} 행. MISSING·수집 실패·행 없는 날은
     * 건너뛴다. 탐색 기간 한도는 D33에 없어 두지 않는다.
     */
    Optional<TradedPoint> previousTraded(
            @Param("regionId") long regionId, @Param("itemId") long itemId, @Param("before") LocalDate before);
}
