package com.agrihungry.price.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 예측 배치·결과({@code price_prediction_batch}, {@code price_prediction_result}) 읽기. BE는 읽기만 한다. SQL은
 * {@code mapper/price/PricePredictionMapper.xml}.
 *
 * <p>구간 열({@code lower_bound}·{@code upper_bound})은 검증된 예측구간이 아직 없어 읽지 않는다(price.md §6.2).
 */
@Mapper
public interface PricePredictionMapper {

    /** @param generatedAt KST 벽시계 시각. {@code SUCCEEDED}는 NOT NULL(CHECK) */
    record BatchRow(long id, LocalDate baseDate, LocalDateTime generatedAt, String modelVersion) {}

    record PointRow(LocalDate targetDate, BigDecimal price) {}

    /**
     * 최신 정상 배치 선택(price.md §6.3, W7). {@code SUCCEEDED}만 대상이며 요청한 item·지역·간격의 결과가 있는 배치 중에서 고른다. 요청 기간은 선택에 쓰지 않는다.
     */
    Optional<BatchRow> latestSucceededBatch(
            @Param("regionId") long regionId, @Param("itemId") long itemId, @Param("interval") String interval);

    /** 배치의 예측점. 대상일 오름차순. {@code from}·{@code to}는 둘 다 있거나(양끝 포함) 둘 다 {@code null}(전부). */
    List<PointRow> points(
            @Param("batchId") long batchId,
            @Param("regionId") long regionId,
            @Param("itemId") long itemId,
            @Param("interval") String interval,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);
}
