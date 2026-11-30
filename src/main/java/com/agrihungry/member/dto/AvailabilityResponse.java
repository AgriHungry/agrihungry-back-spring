package com.agrihungry.member.dto;

/** 이메일·닉네임 사용 가능 여부. 사용 가능하면 {@code reason}은 null이다. */
public record AvailabilityResponse(boolean available, Reason reason) {

    public enum Reason {
        DUPLICATED
    }

    public static AvailabilityResponse of(boolean available) {
        return new AvailabilityResponse(available, available ? null : Reason.DUPLICATED);
    }
}
