package com.agrihungry.ai.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** {@code ai_usage_log}. SQL은 {@code mapper/ai/AiUsageLogMapper.xml}. */
@Mapper
public interface AiUsageLogMapper {

    void insert(@Param("log") NewLog log);

    /** {@code cutoff}보다 먼저 만든 행의 질문·답만 비운다. @return 비운 행 수 */
    int clearContent(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    record NewLog(
            long memberId,
            String profile,
            String model,
            String promptVersion,
            int inputTokens,
            int outputTokens,
            String tools,
            String status,
            long durationMs,
            String question,
            String answer,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "NewLog[profile=" + profile + ", status=" + status + "]";
        }
    }
}
