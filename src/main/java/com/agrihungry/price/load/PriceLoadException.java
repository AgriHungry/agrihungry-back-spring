package com.agrihungry.price.load;

/** 적재 거부·실패. 메시지는 고정 코드와 위치(행 번호, 지역·품목 코드, 날짜)뿐이다. 가격 원값이나 원인 예외(드라이버 메시지에 값이 섞일 수 있음)는 담지 않는다. */
public class PriceLoadException extends RuntimeException {

    private final String code;
    private final String location;
    private final boolean failure;

    PriceLoadException(String code) {
        this(code, null);
    }

    PriceLoadException(String code, String location) {
        this(code, location, false);
    }

    private PriceLoadException(String code, String location, boolean failure) {
        super(location == null ? code : code + " (" + location + ")");
        this.code = code;
        this.location = location;
        this.failure = failure;
    }

    /** 입력 거부가 아니라 실행 실패(DB 오류·예상 못 한 오류)를 가리키는 예외. 기록의 {@code outcome}이 {@code FAILED}인 경우다. */
    static PriceLoadException failure(String code, String location) {
        return new PriceLoadException(code, location, true);
    }

    /** {@code true}면 기록의 {@code outcome}이 {@code FAILED}, 아니면 {@code REJECTED}다. */
    public boolean isFailure() {
        return failure;
    }

    public String code() {
        return code;
    }

    public String location() {
        return location;
    }

    static void require(boolean condition, String code) {
        require(condition, code, null);
    }

    static void require(boolean condition, String code, String location) {
        if (!condition) {
            throw new PriceLoadException(code, location);
        }
    }
}
