package com.agrihungry.ai.tool;

import java.time.OffsetDateTime;

/**
 * 서버가 넣는 도구 실행 문맥. 모델은 이 값을 정할 수 없다.
 *
 * @param memberId 요청한 회원
 * @param requestedAt 요청 시각(Asia/Seoul). 한 질문의 모든 도구 호출이 같다
 */
public record AiToolContext(long memberId, OffsetDateTime requestedAt) {}
