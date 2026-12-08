package com.agrihungry.ai;

/** 토큰 사용량. 제공처가 알려 주지 않으면 0이다. */
public record AiUsage(int inputTokens, int outputTokens) {

    public static final AiUsage NONE = new AiUsage(0, 0);

    public AiUsage plus(AiUsage other) {
        return new AiUsage(inputTokens + other.inputTokens, outputTokens + other.outputTokens);
    }
}
