package com.agrihungry.price.load;

/** 적재 거부·실패. 메시지는 고정 코드와 위치(행 번호, 지역·품목 코드, 날짜)뿐이다. 가격 원값이나 원인 예외(드라이버 메시지에 값이 섞일 수 있음)는 담지 않는다. */
public class PriceLoadException extends RuntimeException {

    private final String code;
    private final String location;

    PriceLoadException(String code) {
        this(code, null);
    }

    PriceLoadException(String code, String location) {
        super(location == null ? code : code + " (" + location + ")");
        this.code = code;
        this.location = location;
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
