package com.agrihungry.watch.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 관찰 항목의 시세·예측 읽기(가격 테이블은 읽기만 한다). SQL은 {@code mapper/watch/WatchPriceMapper.xml}.
 *
 * <p>그룹 상세·목록은 항목이 여러 개여도 계열 묶음 하나로 한 번씩 읽는다(항목마다 조회하지 않는다). 가격 조회 API가 꺼져도 이 매퍼는 만들어지지만 호출자가 부르지 않는다.
 */
@Mapper
public interface WatchPriceMapper {

    /** 시세 계열 (지역, 품목). */
    record SeriesKey(long regionId, long itemId) {}

    /** 계열의 최신 {@code TRADED} 실측. */
    record LatestRow(long regionId, long itemId, LocalDate date, BigDecimal price) {}

    /**
     * 계열의 최신 정상 예측 배치(I-4와 같은 선택, price.md §6.3 W7)와 그 배치에서 이 계열·간격의 대상일 범위.
     *
     * @param generatedAt KST 벽시계 시각
     */
    record BatchRow(
            long regionId,
            long itemId,
            long batchId,
            LocalDate baseDate,
            LocalDateTime generatedAt,
            String modelVersion,
            LocalDate minTargetDate,
            LocalDate maxTargetDate) {}

    /** 예측점 조회 키(배치, 계열, 대상일). */
    record PointKey(long batchId, long regionId, long itemId, LocalDate targetDate) {}

    record PointRow(long batchId, long regionId, long itemId, LocalDate targetDate, BigDecimal price) {}

    /** 계열마다 {@code price_date <= today}인 가장 최근 {@code TRADED} 행 하나. 행이 없는 계열은 결과에 없다. 계열이 없으면 조회하지 않는다. */
    default List<LatestRow> latestTraded(Collection<SeriesKey> series, LocalDate today) {
        if (series.isEmpty()) {
            return List.of();
        }
        return selectLatestTraded(series, today);
    }

    /** {@link #latestTraded} 전용. {@code series}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<LatestRow> selectLatestTraded(@Param("series") Collection<SeriesKey> series, @Param("today") LocalDate today);

    /** 계열마다 간격 라벨의 결과가 있는 최신 {@code SUCCEEDED} 배치 하나. 그런 배치가 없는 계열은 결과에 없다. 계열이 없으면 조회하지 않는다. */
    default List<BatchRow> latestBatches(Collection<SeriesKey> series, String interval) {
        if (series.isEmpty()) {
            return List.of();
        }
        return selectLatestBatches(series, interval);
    }

    /** {@link #latestBatches} 전용. 직접 부르지 않는다. */
    List<BatchRow> selectLatestBatches(
            @Param("series") Collection<SeriesKey> series, @Param("interval") String interval);

    /** 주어진 (배치, 계열, 대상일)의 예측점. 키가 없으면 조회하지 않는다. */
    default List<PointRow> points(Collection<PointKey> keys, String interval) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return selectPoints(keys, interval);
    }

    /** {@link #points} 전용. 직접 부르지 않는다. */
    List<PointRow> selectPoints(@Param("keys") Collection<PointKey> keys, @Param("interval") String interval);
}
