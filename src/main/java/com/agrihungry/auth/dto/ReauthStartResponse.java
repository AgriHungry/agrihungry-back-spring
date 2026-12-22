package com.agrihungry.auth.dto;

/** M-15 응답. FE는 이 URL로 최상위 이동한다. state 등 값은 URL 안에만 있고 따로 내려가지 않는다. */
public record ReauthStartResponse(String authorizationUrl) {

    @Override
    public String toString() {
        return "ReauthStartResponse[]";
    }
}
